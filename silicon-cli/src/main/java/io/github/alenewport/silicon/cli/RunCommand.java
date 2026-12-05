package io.github.alenewport.silicon.cli;

import io.github.alenewport.silicon.asm.riscv.Assembler;
import io.github.alenewport.silicon.asm.riscv.Disassembler;
import io.github.alenewport.silicon.cpu.riscv.Csr;
import io.github.alenewport.silicon.cpu.riscv.RiscvCpu;
import io.github.alenewport.silicon.cpu.riscv.RiscvMachine;
import io.github.alenewport.silicon.cpu.riscv.RiscvMachine.StopReason;
import io.github.alenewport.silicon.dev.riscv.Uart;
import io.github.alenewport.silicon.elf.ElfFile;
import io.github.alenewport.silicon.elf.ElfLoader;
import io.github.alenewport.silicon.elf.ElfObjects;
import io.github.alenewport.silicon.elf.ElfWriter;
import io.github.alenewport.silicon.elf.Linker;
import io.github.alenewport.silicon.machine.ExecutionListener;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** {@code silicon run}: runs an ELF executable, assembly or SiliconC program on the RISC-V machine. */
@Command(name = "run", mixinStandardHelpOptions = true,
        description = {"Run a RISC-V ELF file, assembly (.s) or SiliconC (.sc) program on the RISC-V machine.",
                "The machine has 16 MiB of RAM by default (see --ram). The UART is connected to standard output and standard input "
                        + "(an EOT byte, 0x04, follows the end of input).",
                "Exit status: the guest's syscon exit code (low 8 bits), 124 when the cycle budget runs out, "
                        + "125 when the guest traps with no handler or waits forever, 1 for unusable input."})
final class RunCommand implements Callable<Integer> {
    static final int TIMEOUT = 124, GUEST_FAILURE = 125, EOT = 4;
    private static final long SLICE = 10_000;
    private static final String[] CAUSES = {"instruction address misaligned", "instruction access fault", "illegal instruction",
        "breakpoint", "load address misaligned", "load access fault", "store address misaligned", "store access fault",
        "ecall from U-mode", "ecall from S-mode", "cause 10", "ecall from M-mode", "instruction page fault", "load page fault",
        "cause 14", "store page fault"};

    @Parameters(index = "0", description = "ELF executable (or object), .s or .sc file.")
    Path file;

    @Option(names = "--max-cycles", paramLabel = "N", defaultValue = "1000000000", converter = Toolchain.Number.class,
            description = "Guest cycle budget (default: ${DEFAULT-VALUE}).")
    long maxCycles;

    @Option(names = "--ram", paramLabel = "SIZE", defaultValue = "16M", converter = Toolchain.RamSize.class,
            description = "Guest RAM: bytes, or K/M/G with an optional B or iB suffix (default: 16M; range: 1M-256M).")
    int ramSize;

    @Option(names = "--trace", paramLabel = "N", defaultValue = "0", description = "Print the first N executed instructions to stderr.")
    long trace;

    @Option(names = "-O", paramLabel = "LEVEL", defaultValue = "1", description = "Optimization level for .sc files: -O0 or -O1 (default: -O${DEFAULT-VALUE}).")
    int level;

    @Option(names = "--rv64", description = "Assemble a .s file for RV64 (default: RV32).")
    boolean rv64;

    private long traced;

    @Override
    public Integer call() throws Exception {
        if (maxCycles <= 0) throw new SiliconCli.Failure("--max-cycles must be positive", 2);
        if (trace < 0) throw new SiliconCli.Failure("--trace must not be negative", 2);
        if (level != 0 && level != 1) throw new SiliconCli.Failure("unsupported optimization level -O" + level + " (use -O0 or -O1)", 2);
        ElfFile elf = ElfFile.parse(executable(ramSize));

        RiscvMachine m = new RiscvMachine(elf.xlen(), ramSize);
        ElfLoader.Program program = ElfLoader.load(elf, m.bus());
        RiscvCpu cpu = m.cpu();
        cpu.reset(program.entry());
        m.addBreakpoint(0); // a trap with no handler goes to mtvec = 0, where there is no memory
        ExecutionListener tracer = trace > 0 ? tracer(new Disassembler(elf.xlen())) : null;
        if (tracer != null) cpu.addListener(tracer);

        BlockingQueue<Integer> input = new ArrayBlockingQueue<>(1 << 16);
        AtomicBoolean inputEnded = new AtomicBoolean();
        Thread reader = startReader(System.in, input, inputEnded);
        try {
            while (true) {
                feed(m.uart(), input, inputEnded);
                long left = maxCycles - cpu.cycles();
                StopReason stop = left <= 0 ? StopReason.BUDGET_EXHAUSTED : m.run(Math.min(SLICE, left));
                byte[] out = m.uart().takeOutput();
                System.out.write(out);
                System.out.flush();
                if (tracer != null && traced >= trace) cpu.removeListener(tracer);
                if (!cpu.isHalted() && cpu.pc() == 0) throw new SiliconCli.Failure(trapMessage(cpu), GUEST_FAILURE);
                switch (stop) {
                    case HALTED -> { return m.exitCode() & 0xFF; }
                    case WFI_IDLE -> throw new SiliconCli.Failure("guest waits for an interrupt that can never arrive (pc 0x"
                            + Long.toHexString(cpu.pc()) + ")", GUEST_FAILURE);
                    case BUDGET_EXHAUSTED -> {
                        if (cpu.cycles() >= maxCycles)
                            throw new SiliconCli.Failure("cycle budget of " + maxCycles + " exhausted (pc 0x" + Long.toHexString(cpu.pc())
                                    + "); raise it with --max-cycles", TIMEOUT);
                    }
                    case BREAKPOINT -> { }
                }
            }
        } finally {
            reader.interrupt();
        }
    }

    /** The ELF executable to run: the file itself, or built from an object, assembly or SiliconC source. */
    private byte[] executable(int ramSize) throws IOException {
        String ext = Toolchain.extension(file);
        if (ext.equals("sc")) return Toolchain.buildC(List.of(file), level == 1, true, ramSize);
        if (ext.equals("s") || ext.equals("asm"))
            return ElfWriter.executable(Linker.link(List.of(Assembler.assemble(file.toString(), Toolchain.readText(file), rv64 ? 64 : 32))));
        byte[] data = Toolchain.read(file);
        if (!Toolchain.isElf(data)) throw new SiliconCli.Failure(file + ": not an ELF file, .s or .sc source", 1);
        ElfFile elf = Toolchain.parseElf(file, data);
        if (elf.type() == ElfFile.ET_REL) return ElfWriter.executable(Linker.link(List.of(ElfObjects.toObject(elf, file.toString()))));
        return data;
    }

    private ExecutionListener tracer(Disassembler d) {
        return r -> {
            if (traced++ < trace) System.err.printf("trace: %8x: %08x  %s\n", r.pc(), r.raw(), d.disassemble((int) r.raw(), r.pc()));
        };
    }

    private static String trapMessage(RiscvCpu cpu) {
        long cause = cpu.readCsr(Csr.MCAUSE), epc = cpu.readCsr(Csr.MEPC);
        if (cause == 0 && epc == 0) return "guest jumped to address 0";
        boolean interrupt = (cause >>> cpu.xlen() - 1 & 1) != 0;
        long code = cause & 0xFF;
        String what = interrupt ? "interrupt " + code : code < CAUSES.length ? CAUSES[(int) code] : "cause " + code;
        return "guest trap with no handler: " + what + " at pc 0x" + Long.toHexString(epc)
                + " (mtval 0x" + Long.toHexString(cpu.readCsr(Csr.MTVAL)) + ")";
    }

    /** Copies standard input into a bounded queue on a daemon thread, so the guest never blocks the host. */
    static Thread startReader(InputStream in, BlockingQueue<Integer> queue, AtomicBoolean ended) {
        return Thread.ofPlatform().daemon().name("silicon-run-stdin").start(() -> {
            byte[] buf = new byte[4096];
            try {
                for (int n; (n = in.read(buf)) > 0; ) for (int i = 0; i < n; i++) queue.put(buf[i] & 0xFF);
            } catch (IOException | InterruptedException e) {
                // treat as end of input
            } finally {
                ended.set(true);
            }
        });
    }

    /** Fills the UART receive FIFO from the input queue; once input has ended, offers EOT whenever the FIFO is empty. */
    private static void feed(Uart uart, BlockingQueue<Integer> input, AtomicBoolean ended) {
        while (uart.rxFree() > 0) {
            Integer b = input.poll();
            if (b != null) {
                uart.receive(b);
                continue;
            }
            if (ended.get() && input.isEmpty() && uart.rxFree() == Uart.RX_FIFO_SIZE) uart.receive(EOT);
            return;
        }
    }
}
