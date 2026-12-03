package io.github.alenewport.silicon.cli;

import io.github.alenewport.silicon.cpu.riscv.RiscvComputer;
import io.github.alenewport.silicon.cpu.riscv.RiscvMachine.StopReason;
import io.github.alenewport.silicon.dev.riscv.Uart;
import io.github.alenewport.silicon.os.SfsImage;
import io.github.alenewport.silicon.os.SiliconOs;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/** {@code silicon boot}: boots SiliconOS on the RISC-V computer with its console on the terminal. */
@Command(name = "boot", mixinStandardHelpOptions = true,
        description = {"Boot SiliconOS on the simulated RISC-V computer. The serial console is connected to standard "
                + "input and output: type shell commands such as help, ls, hello or bench. Input is passed on once the "
                + "shell has printed its first prompt.",
                "Stops when the guest powers off (the shell's 'exit'), or once standard input has ended and the guest "
                        + "has printed nothing for --idle-cycles. Exit status: the guest's exit code, 124 when "
                        + "--max-cycles runs out, 1 for unusable input."})
final class BootCommand implements Callable<Integer> {
    private static final long SLICE = 100_000;

    @Option(names = "--disk", paramLabel = "FILE", description = "Boot from this SFS disk image instead of the built-in one.")
    Path disk;

    @Option(names = "--save-disk", paramLabel = "FILE", description = "Write the disk image here when the run ends, keeping files the guest created.")
    Path saveDisk;

    @Option(names = "--write-disk", paramLabel = "FILE", description = "Only write the built-in disk image to FILE and exit.")
    Path writeDisk;

    @Option(names = "--max-cycles", paramLabel = "N", defaultValue = "0", converter = Toolchain.Number.class,
            description = "Guest cycle budget; 0 (the default) means no limit.")
    long maxCycles;

    @Option(names = "--idle-cycles", paramLabel = "N", defaultValue = "50000000", converter = Toolchain.Number.class,
            description = "After input ends, stop when the guest has been silent this long (default: ${DEFAULT-VALUE}, 5 s of guest time).")
    long idleCycles;

    @Override
    public Integer call() throws Exception {
        if (maxCycles < 0 || idleCycles <= 0) throw new SiliconCli.Failure("--max-cycles must not be negative and --idle-cycles must be positive", 2);
        if (writeDisk != null) {
            Files.write(writeDisk, SiliconOs.buildDisk());
            return 0;
        }
        RiscvComputer c;
        try {
            if (disk == null) c = SiliconOs.newComputer();
            else {
                byte[] image = Toolchain.read(disk);
                if (SfsImage.kernel(image).length == 0) throw new IllegalArgumentException("it holds no kernel");
                c = SiliconOs.newComputer(image);
            }
        } catch (IllegalArgumentException e) {
            throw new SiliconCli.Failure(disk + ": not a usable disk image (" + e.getMessage() + ")", 1);
        }
        BlockingQueue<Integer> input = new ArrayBlockingQueue<>(1 << 16);
        AtomicBoolean inputEnded = new AtomicBoolean();
        Thread reader = RunCommand.startReader(System.in, input, inputEnded);
        Uart uart = c.machine().uart();
        long lastOutput = 0;
        boolean shellReady = false;
        try {
            while (true) {
                // Hold typed-ahead input until the shell's first prompt: earlier bytes reach a kernel that is still booting.
                if (shellReady) for (Integer b; uart.rxFree() > 0 && (b = input.poll()) != null; ) uart.receive(b);
                StopReason stop = c.run(SLICE);
                byte[] out = uart.takeOutput();
                long now = c.cpu().cycles();
                if (out.length > 0) {
                    System.out.write(out);
                    System.out.flush();
                    lastOutput = now;
                    shellReady |= new String(out, java.nio.charset.StandardCharsets.ISO_8859_1).contains("$ ");
                }
                if (stop == StopReason.HALTED) return c.machine().exitCode() & 0xFF;
                if (maxCycles > 0 && now >= maxCycles)
                    throw new SiliconCli.Failure("cycle budget of " + maxCycles + " exhausted; raise it with --max-cycles", RunCommand.TIMEOUT);
                if (inputEnded.get() && input.isEmpty() && now - lastOutput >= idleCycles) return 0;
            }
        } finally {
            reader.interrupt();
            if (saveDisk != null) Files.write(saveDisk, c.disk().disk().bytes());
        }
    }
}
