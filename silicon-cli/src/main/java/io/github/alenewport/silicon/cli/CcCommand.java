package io.github.alenewport.silicon.cli;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** {@code silicon cc}: SiliconC to RV32IM assembly or to a linked bare-metal executable. */
@Command(name = "cc", mixinStandardHelpOptions = true,
        description = {"Compile SiliconC files into a bare-metal RV32IM ELF executable (or assembly with -S).",
                "All files form one program. The runtime libraries lib/string.sc, lib/fmt.sc, lib/uart.sc and "
                        + "lib/csr.sc (+ lib/csr.s) are included unless --nostdlib is given."})
final class CcCommand implements Callable<Integer> {
    @Parameters(arity = "1..*", paramLabel = "FILE", description = "SiliconC sources (.sc).")
    List<Path> sources;

    @Option(names = "-O", paramLabel = "LEVEL", defaultValue = "1", description = "Optimization level: -O0 or -O1 (default: -O${DEFAULT-VALUE}).")
    int level;

    @Option(names = "-S", description = "Stop after compiling and write assembly (default output: the first source with .s).")
    boolean assembly;

    @Option(names = "-o", paramLabel = "FILE", description = "Output file ('-' for standard output; default: a.out, or FILE.s with -S).")
    Path output;

    @Option(names = "--nostdlib", description = "Do not compile or link the runtime libraries.")
    boolean nostdlib;

    @Override
    public Integer call() throws Exception {
        if (level != 0 && level != 1) throw new SiliconCli.Failure("unsupported optimization level -O" + level + " (use -O0 or -O1)", 2);
        byte[] result = assembly
                ? Toolchain.compile(sources, level == 1, !nostdlib).getBytes(StandardCharsets.UTF_8)
                : Toolchain.buildC(sources, level == 1, !nostdlib);
        Toolchain.write(output != null ? output : assembly ? Toolchain.withExtension(sources.getFirst(), ".s") : Path.of("a.out"), result);
        return 0;
    }
}
