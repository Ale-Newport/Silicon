package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.asm.riscv.Disassembler;
import io.github.alenewport.silicon.cpu.riscv.Csr;
import io.github.alenewport.silicon.cpu.riscv.RiscvComputer;
import io.github.alenewport.silicon.cpu.riscv.RiscvCpu;
import io.github.alenewport.silicon.cpu.riscv.RiscvMachine;
import io.github.alenewport.silicon.debug.TimeTravelDebugger;
import io.github.alenewport.silicon.debug.TimeTravelDebugger.Reason;
import io.github.alenewport.silicon.debug.TimeTravelDebugger.Stop;
import io.github.alenewport.silicon.mem.Ram;
import io.github.alenewport.silicon.os.SfsImage;
import io.github.alenewport.silicon.os.SiliconOs;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Runs SiliconOS on a {@link RiscvComputer} on one dedicated worker thread, always through a
 * {@link TimeTravelDebugger} so the run is recorded and can be rewound. The UI sends commands and
 * reads the latest immutable {@link Frame}. Frames are rendered from machine state (framebuffer
 * pixels, the UART output buffer), never from listeners, so a rewound or replayed point shows exactly
 * what the guest had displayed at that point.
 *
 * <p>Guest input (keyboard, mouse, serial) is only delivered while the computer runs; it goes through
 * the debugger so replay is exact. Input given after rewinding starts a new timeline.
 */
final class ComputerEngine implements AutoCloseable {
    static final long TICK_MS = 16;
    private static final long BUDGET_NANOS = 12_000_000;
    /** Checkpoint memory for time travel. The first checkpoint alone is a full machine (about 77 MiB). */
    static final long MEMORY_BUDGET = 192L << 20;
    static final long MAX_DISK_BYTES = 64L << 20;
    /** Characters of terminal output kept in a frame (the tail of the UART output). */
    static final int TERMINAL_CHARS = 64 * 1024;
    /** UART output bytes rendered for the terminal: older output cannot reach the shown tail (short of heavy backspacing). */
    static final int TERMINAL_BYTES = 4 * TERMINAL_CHARS;
    /** While running, the terminal is re-rendered at most this often (about 10 Hz). */
    private static final long TERMINAL_NANOS = 100_000_000;
    /** Guest cycles per 60 Hz frame at the computer's 10 MHz clock. */
    static final long REAL_TIME_SPEED = RiscvComputer.CLOCK_HZ / 60;
    private static final int RECENT = 12;

    /**
     * What the UI may read. {@code pixels} is the displayed framebuffer page as opaque ARGB; the
     * same array object is reused while the picture does not change. History fields describe the
     * recorded instruction range [{@code historyStart}, {@code historyEnd}].
     */
    record Frame(long serial, boolean powered, boolean running, boolean halted, int exitCode, int width, int height, int[] pixels,
                 String terminal, long cycles, long instret, long pc, String instruction, List<String> recent,
                 long historyStart, long historyEnd, long memoryUsed, long speed, String message, String error, String disk) {
        double guestSeconds() { return (double) cycles / RiscvComputer.CLOCK_HZ; }
    }

    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "silicon-computer");
        t.setDaemon(true);
        return t;
    });
    private final Disassembler disassembler = new Disassembler(32);
    private volatile Frame frame = new Frame(0, false, false, false, 0, 320, 240, new int[320 * 240], "", 0, 0, 0, "", List.of(), 0, 0, 0,
            REAL_TIME_SPEED, "Press Power On to boot SiliconOS.", null, "");

    // Worker-thread state.
    private RiscvComputer computer;
    private TimeTravelDebugger dbg;
    private boolean running;
    private long speed = REAL_TIME_SPEED;
    private Set<Long> breakpoints = Set.of();
    private final ArrayDeque<Integer> serial = new ArrayDeque<>();
    private long frontier, serialNo;
    private int lastX = -1, lastY = -1;
    private String message = frame.message(), error, diskName = "";
    private int[] lastPixels;
    private byte[] lastOutput;
    private String lastTerminal = "";
    private long nextTerminal = System.nanoTime();

    ComputerEngine() {
        worker.scheduleAtFixedRate(this::tick, TICK_MS, TICK_MS, TimeUnit.MILLISECONDS);
    }

    Frame frame() { return frame; }

    // ---- commands (any thread) -------------------------------------------------------------

    /** Boots the bundled SiliconOS disk. */
    void powerOn() { submit(() -> boot(SiliconOs.buildDisk(), "SiliconOS (bundled)")); }

    /** Reboots, keeping what the guest wrote to the disk (like power-cycling a real computer). */
    void reset() { submit(() -> { if (computer != null) boot(computer.disk().disk().bytes(), diskName); }); }

    /** Reads, checks and boots a disk image file. */
    void bootFile(Path file) {
        submit(() -> {
            try {
                if (!Files.isRegularFile(file)) throw new IllegalArgumentException("not a regular file");
                byte[] image;
                try (InputStream in = Files.newInputStream(file)) { // the size may change while reading
                    image = in.readNBytes((int) MAX_DISK_BYTES + 1);
                }
                if (image.length > MAX_DISK_BYTES) throw new IllegalArgumentException("the file is larger than " + (MAX_DISK_BYTES >> 20) + " MiB");
                String problem = checkDisk(image);
                if (problem != null) throw new IllegalArgumentException(problem);
                boot(image, file.getFileName().toString());
            } catch (IOException | IllegalArgumentException e) {
                error = "Cannot boot " + file.getFileName() + ": " + e.getMessage();
            }
        });
    }

    /** Writes the disk as it is at the current point (rewound or not) to a file. */
    void saveDisk(Path file) {
        submit(() -> {
            if (computer == null) return;
            error = null;
            try {
                writeAtomically(file, computer.disk().disk().bytes());
                message = "Saved the disk image to " + file.getFileName() + ".";
            } catch (IOException e) {
                error = "Cannot save the disk image: " + e.getMessage();
            }
        });
    }

    void setRunning(boolean on) {
        submit(() -> {
            running = on && computer != null && !computer.cpu().isHalted();
            error = null;
            if (running) message = "Running.";
            else if (computer != null) message = "Paused. Step, reverse or drag the timeline to travel in time.";
        });
    }

    void setSpeed(long cyclesPerFrame) { submit(() -> speed = Math.max(1, cyclesPerFrame)); }

    void setBreakpoints(Set<Long> pcs) {
        Set<Long> copy = Set.copyOf(pcs);
        submit(() -> {
            if (dbg != null) {
                for (long pc : breakpoints) dbg.removeBreakpoint(pc);
                for (long pc : copy) dbg.addBreakpoint(pc);
            }
            breakpoints = copy;
        });
    }

    void key(boolean press, int code) {
        submit(() -> {
            if (!accepting()) return;
            branch();
            if (press) dbg.pressKey(code);
            else dbg.releaseKey(code);
        });
    }

    /** Moves the guest mouse to framebuffer pixel (x, y). */
    void mouseMove(int x, int y) {
        submit(() -> {
            if (!accepting() || x == lastX && y == lastY) return;
            branch();
            lastX = x;
            lastY = y;
            dbg.moveMouse(x, y);
        });
    }

    void mouseButton(boolean press, int button) {
        submit(() -> {
            if (!accepting()) return;
            branch();
            if (press) dbg.pressMouseButton(button);
            else dbg.releaseMouseButton(button);
        });
    }

    /** Sends text to the guest's UART (serial console); bytes wait while its 16-byte FIFO is full. */
    void serial(String text) {
        byte[] b = text.getBytes(StandardCharsets.ISO_8859_1);
        submit(() -> {
            if (!accepting()) return;
            for (byte x : b) serial.add(x & 0xFF);
            feedSerial();
        });
    }

    void step() { travel(() -> dbg.stepInstruction()); }

    void reverseStep() { travel(() -> dbg.reverseStep(1)); }

    void reverseContinue() { travel(() -> dbg.reverseContinue()); }

    /** Jumps to the earliest point where {@code instret} instructions had retired (within the recorded history). */
    void goTo(long instret) { travel(() -> dbg.goTo(Math.clamp(instret, dbg.historyStart(), frontier))); }

    /** Waits until every command sent so far has run (for tests and scripted demos). */
    void sync() {
        try {
            worker.submit(() -> { }).get(60, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("computer thread is not responding", e);
        }
    }

    @Override
    public void close() { worker.shutdownNow(); }

    /** Writes to a temporary file next to {@code file}, then moves it over, so a failed save keeps the old file. */
    private static void writeAtomically(Path file, byte[] bytes) throws IOException {
        Path tmp = Files.createTempFile(file.toAbsolutePath().getParent(), ".silicon-disk-", ".tmp");
        try {
            Files.write(tmp, bytes);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** Null if {@code image} is a bootable SiliconOS (SFS) disk image, otherwise what is wrong with it. */
    static String checkDisk(byte[] image) {
        if (image.length > MAX_DISK_BYTES) return "the image is larger than " + (MAX_DISK_BYTES >> 20) + " MiB";
        try {
            if (SfsImage.kernel(image).length == 0) return "the image has no kernel";
            if (SfsImage.list(image).stream().noneMatch(f -> f.name().equals("shell") && (f.flags() & SfsImage.FLAG_EXEC) != 0))
                return "the image has no executable 'shell' program";
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    /**
     * Turns UART output into terminal text: printable ASCII, newlines and tabs are kept, backspace
     * removes the previous character on the line, {@code ESC [ 2 J} clears the screen and other escape
     * sequences are dropped. Only the last {@link #TERMINAL_BYTES} bytes (from a line start) are read and
     * the last {@link #TERMINAL_CHARS} characters (from a line start) are kept.
     */
    static String renderTerminal(byte[] out) {
        int from = Math.max(0, out.length - TERMINAL_BYTES);
        for (int i = from; i > 0 && i < out.length; i++) {
            if (out[i - 1] == '\n') {
                from = i;
                break;
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < out.length; i++) {
            int c = out[i] & 0xFF;
            if (c == 0x1B) {
                if (i + 1 < out.length && out[i + 1] == '[') {
                    int j = i + 2;
                    while (j < out.length && (out[j] < 0x40 || out[j] > 0x7E)) j++;
                    if (j < out.length && out[j] == 'J' && j == i + 3 && out[i + 2] == '2') sb.setLength(0);
                    i = j;
                }
            } else if (c == '\b') {
                if (!sb.isEmpty() && sb.charAt(sb.length() - 1) != '\n') sb.setLength(sb.length() - 1);
            } else if (c == '\n' || c == '\t' || c >= 0x20 && c < 0x7F) sb.append((char) c);
        }
        if (sb.length() > TERMINAL_CHARS) {
            int cut = sb.indexOf("\n", sb.length() - TERMINAL_CHARS);
            sb.delete(0, cut < 0 ? sb.length() - TERMINAL_CHARS : cut + 1);
        }
        return sb.toString();
    }

    // ---- worker ------------------------------------------------------------------------------

    private void submit(Runnable r) {
        worker.execute(() -> {
            try {
                r.run();
            } catch (RuntimeException e) {
                running = false;
                error = "Internal error: " + e;
            }
            publish();
        });
    }

    private void boot(byte[] image, String name) {
        computer = SiliconOs.newComputer(image);
        dbg = new TimeTravelDebugger(computer, TimeTravelDebugger.Config.DEFAULT.withCheckpoints(100_000, MEMORY_BUDGET));
        for (long pc : breakpoints) dbg.addBreakpoint(pc);
        diskName = name;
        running = true;
        frontier = 0;
        nextTerminal = System.nanoTime();
        serial.clear();
        lastX = lastY = -1;
        error = null;
        message = "Booting " + name + "...";
    }

    private boolean accepting() { return running && dbg != null; }

    /** Input at an earlier point discards the recorded future (the debugger does that); keep the history end in step. */
    private void branch() { frontier = Math.min(frontier, dbg.instret()); }

    private void feedSerial() {
        while (!serial.isEmpty() && computer.machine().uart().rxFree() > 0) {
            branch();
            dbg.uartReceive(serial.poll());
        }
    }

    private void travel(java.util.function.Supplier<Stop> op) {
        submit(() -> {
            if (dbg == null || running) return;
            error = null;
            Stop s = op.get();
            frontier = Math.max(frontier, dbg.instret());
            message = describe(s);
        });
    }

    private static String describe(Stop s) {
        String at = " at pc 0x" + Long.toHexString(s.pc()) + ", instruction " + s.instret() + ".";
        return switch (s.reason()) {
            case STEPPED -> "Stopped" + at;
            case BREAKPOINT -> "Breakpoint" + at;
            case WATCHPOINT -> "Watchpoint" + at;
            case HALTED -> "The computer is powered off" + at;
            case IDLE -> "The hart waits for an interrupt that nothing can raise" + at;
            case LIMIT -> "Gave up after too many steps" + at;
            case START_OF_HISTORY -> "Reached the start of the recorded history" + at;
        };
    }

    private void tick() {
        if (!running || dbg == null) return;
        try {
            long target = dbg.cycles() + speed, deadline = System.nanoTime() + BUDGET_NANOS;
            feedSerial();
            while (running && dbg.cycles() < target && System.nanoTime() < deadline) {
                Stop s = dbg.resume(Math.min(20_000, target - dbg.cycles())); // every step takes at least one cycle
                if (s.reason() != Reason.LIMIT) {
                    running = false;
                    message = describe(s);
                }
                frontier = Math.max(frontier, dbg.instret());
                feedSerial();
            }
            frontier = Math.max(frontier, dbg.instret());
        } catch (RuntimeException e) {
            running = false;
            error = "Internal error: " + e;
        }
        publish();
    }

    private void publish() {
        if (computer == null) {
            frame = new Frame(++serialNo, false, false, false, 0, 320, 240, frame.pixels(), "", 0, 0, 0, "", List.of(), 0, 0, 0, speed, message, error, "");
            return;
        }
        int[] px = computer.framebuffer().frame();
        if (lastPixels != null && Arrays.equals(px, lastPixels)) px = lastPixels;
        else lastPixels = px;
        long now = System.nanoTime();
        if (!running || now - nextTerminal >= 0) { // a paused or rewound point always shows exactly what the guest had
            nextTerminal = now + TERMINAL_NANOS;
            byte[] out = computer.machine().uart().output();
            if (!Arrays.equals(out, lastOutput)) {
                lastOutput = out;
                lastTerminal = renderTerminal(out);
            }
        }
        RiscvCpu cpu = computer.cpu();
        boolean paused = !running;
        frame = new Frame(++serialNo, true, running, cpu.isHalted(), computer.machine().exitCode(), computer.framebuffer().width(),
                computer.framebuffer().height(), px, lastTerminal, cpu.cycles(), cpu.instret(), cpu.pc(),
                paused ? instructionAt(cpu.pc()) : "", paused ? recent() : List.of(), dbg.historyStart(), Math.max(frontier, cpu.instret()),
                dbg.bytesUsed(), speed, message, error, diskName);
    }

    /** The last retired instructions, oldest first, as "instret  pc  text" lines. */
    private List<String> recent() {
        List<TimeTravelDebugger.TraceEntry> t = dbg.trace();
        List<String> out = new ArrayList<>();
        for (TimeTravelDebugger.TraceEntry e : t.subList(Math.max(0, t.size() - RECENT), t.size()))
            out.add(String.format("%,d  %08x  %s", e.instret(), e.pc(), disassembler.disassemble((int) e.raw(), e.pc())));
        return List.copyOf(out);
    }

    /** Disassembly of the instruction at virtual address {@code pc}, translated with an Sv32 walk when paging is on. */
    private String instructionAt(long pc) {
        RiscvCpu cpu = computer.cpu();
        long pa = pc, satp = cpu.readCsr(Csr.SATP);
        if (cpu.privilege() != Csr.PRV_M && (satp >>> 31 & 1) != 0) {
            long table = (satp & 0x3F_FFFF) << 12;
            pa = -1;
            for (int level = 1; level >= 0; level--) {
                long pte = ramWord(table + ((pc >>> (12 + 10 * level)) & 0x3FF) * 4);
                if (pte < 0 || (pte & 1) == 0) break;
                long ppn = pte >>> 10;
                if ((pte & 0xA) == 0) { // neither R nor X: pointer to the next level
                    table = ppn << 12;
                    continue;
                }
                pa = level == 1 ? (ppn >>> 10) << 22 | (pc & 0x3F_FFFF) : ppn << 12 | (pc & 0xFFF);
                break;
            }
        }
        long w = pa < 0 ? -1 : ramWord(pa);
        return w < 0 ? "(address not mapped to RAM)" : disassembler.disassemble((int) w, pc);
    }

    /** The 32-bit word at physical address {@code pa} in RAM, or -1 outside RAM. Reads RAM directly (no bus side effects). */
    private long ramWord(long pa) {
        Ram ram = computer.machine().ram();
        long off = pa - RiscvMachine.RAM_BASE;
        return off < 0 || off + 4 > ram.size() ? -1 : ram.read(off, 4);
    }
}
