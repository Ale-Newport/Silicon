package io.github.alenewport.silicon.cpu.riscv;

import io.github.alenewport.silicon.dev.BlockDevice;
import io.github.alenewport.silicon.dev.DiskImage;
import io.github.alenewport.silicon.dev.Framebuffer;
import io.github.alenewport.silicon.dev.Keyboard;
import io.github.alenewport.silicon.dev.Mouse;
import io.github.alenewport.silicon.dev.Plic;
import io.github.alenewport.silicon.dev.Rtc;
import io.github.alenewport.silicon.gpu.Gpu;
import io.github.alenewport.silicon.machine.Stateful;

/**
 * The complete Silicon reference computer: a {@link RiscvMachine} (hart, RAM, CLINT, UART,
 * syscon) plus a PLIC, keyboard, mouse, block storage, RTC, framebuffer and virtual GPU.
 *
 * <pre>
 * 0x0010_0000 syscon        0x0200_0000 CLINT        0x0C00_0000 PLIC
 * 0x1000_0000 UART (irq 1)  0x1000_1000 keyboard (2) 0x1000_2000 mouse (3)
 * 0x1000_3000 disk (4)      0x1000_4000 RTC (5)      0x2000_0000 framebuffer (6)
 * 0x3000_0000 GPU (7)       0x8000_0000 RAM
 * </pre>
 * PLIC context 0 drives the hart's machine external interrupt, context 1 the supervisor one.
 */
public final class RiscvComputer {
    public static final long PLIC_BASE = 0x0C00_0000L, KEYBOARD_BASE = 0x1000_1000L, MOUSE_BASE = 0x1000_2000L,
            DISK_BASE = 0x1000_3000L, RTC_BASE = 0x1000_4000L, FRAMEBUFFER_BASE = 0x2000_0000L, GPU_BASE = 0x3000_0000L;
    public static final int IRQ_UART = 1, IRQ_KEYBOARD = 2, IRQ_MOUSE = 3, IRQ_DISK = 4, IRQ_RTC = 5, IRQ_VSYNC = 6, IRQ_GPU = 7;
    /** Guest clock used by cycle-driven devices (RTC, vsync): 10 MHz. */
    public static final int CLOCK_HZ = 10_000_000;

    /** Complete computer state: the machine plus every platform device, disk contents, VRAM and pixels included. */
    public record Snapshot(RiscvMachine.Snapshot machine, Stateful.State plic, Stateful.State keyboard, Stateful.State mouse,
                           Stateful.State disk, Stateful.State rtc, Stateful.State framebuffer, Stateful.State gpu) implements Stateful.State {
        @Override
        public long bytesExcluding(Stateful.State a, Stateful.State b) {
            Snapshot x = Stateful.castOrNull(a, Snapshot.class), y = Stateful.castOrNull(b, Snapshot.class);
            return machine.bytesExcluding(x == null ? null : x.machine, y == null ? null : y.machine)
                    + plic.bytes() + keyboard.bytes() + mouse.bytes() + rtc.bytes()
                    + disk.bytesExcluding(x == null ? null : x.disk, y == null ? null : y.disk)
                    + framebuffer.bytesExcluding(x == null ? null : x.framebuffer, y == null ? null : y.framebuffer)
                    + gpu.bytesExcluding(x == null ? null : x.gpu, y == null ? null : y.gpu);
        }
    }

    private final RiscvMachine machine;
    private final Plic plic = new Plic("plic");
    private final Keyboard keyboard;
    private final Mouse mouse;
    private final BlockDevice disk;
    private final Rtc rtc;
    private final Framebuffer framebuffer;
    private final Gpu gpu;
    private int plicSeen = -1; // PLIC version and UART level when the hart's external interrupts were last set
    private boolean uartSeen;

    public RiscvComputer(int xlen, int ramSize, DiskImage diskImage, int width, int height) {
        machine = new RiscvMachine(xlen, ramSize);
        keyboard = new Keyboard("keyboard", plic.line(IRQ_KEYBOARD));
        mouse = new Mouse("mouse", width, height, plic.line(IRQ_MOUSE));
        disk = new BlockDevice("disk", machine.bus(), diskImage, false, plic.line(IRQ_DISK));
        rtc = new Rtc("rtc", CLOCK_HZ, plic.line(IRQ_RTC));
        framebuffer = new Framebuffer("framebuffer", width, height, 2, CLOCK_HZ / 60, plic.line(IRQ_VSYNC));
        gpu = new Gpu("gpu", framebuffer, plic.line(IRQ_GPU));
        machine.bus().map(PLIC_BASE, plic).map(KEYBOARD_BASE, keyboard).map(MOUSE_BASE, mouse).map(DISK_BASE, disk)
                .map(RTC_BASE, rtc).map(FRAMEBUFFER_BASE, framebuffer).map(GPU_BASE, gpu);
        machine.setTickHook(this::updateInterrupts);
        machine.setIdleQuantum(CLOCK_HZ / 1000);
    }

    public RiscvComputer(DiskImage disk) { this(32, 64 << 20, disk, 320, 240); }

    /** Routes device interrupt levels: UART to the PLIC, PLIC contexts to the hart. */
    private void updateInterrupts() {
        boolean uart = machine.uart().interruptPending();
        if (uart == uartSeen && plic.version() == plicSeen) return; // runs after every instruction; usually nothing changed
        plic.setLevel(IRQ_UART, uart);
        uartSeen = uart;
        plicSeen = plic.version();
        machine.cpu().setExternalInterrupt(plic.interruptPending(0), plic.interruptPending(1));
    }

    public RiscvMachine machine() { return machine; }
    public RiscvCpu cpu() { return machine.cpu(); }
    public Plic plic() { return plic; }
    public Keyboard keyboard() { return keyboard; }
    public Mouse mouse() { return mouse; }
    public BlockDevice disk() { return disk; }
    public Rtc rtc() { return rtc; }
    public Framebuffer framebuffer() { return framebuffer; }
    public Gpu gpu() { return gpu; }

    public Snapshot snapshot() { return snapshot(null); }

    /** Saves the complete state, sharing unchanged pages (RAM, disk, VRAM, pixels) with {@code previous}, which may be null. */
    public Snapshot snapshot(Snapshot previous) {
        boolean p = previous != null;
        return new Snapshot(machine.snapshot(p ? previous.machine : null), plic.saveState(), keyboard.saveState(), mouse.saveState(),
                disk.saveState(p ? previous.disk : null), rtc.saveState(), framebuffer.saveState(p ? previous.framebuffer : null),
                gpu.saveState(p ? previous.gpu : null));
    }

    /** Restores a snapshot of this computer; interrupt line levels and the hart's pending bits come from the snapshot. */
    public void restore(Snapshot s) {
        plic.restoreState(s.plic);
        keyboard.restoreState(s.keyboard);
        mouse.restoreState(s.mouse);
        disk.restoreState(s.disk);
        rtc.restoreState(s.rtc);
        framebuffer.restoreState(s.framebuffer);
        gpu.restoreState(s.gpu);
        plic.restoreState(s.plic); // device restores re-drove their lines; put back the exact saved levels
        machine.restore(s.machine);
    }

    public RiscvMachine.StopReason run(long maxSteps) {
        plicSeen = -1; // the hart may have been restored or reset on its own since the last run
        updateInterrupts();
        return machine.run(maxSteps);
    }
}
