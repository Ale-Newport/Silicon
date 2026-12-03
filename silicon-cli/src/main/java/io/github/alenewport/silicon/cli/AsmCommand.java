package io.github.alenewport.silicon.cli;

import io.github.alenewport.silicon.asm.riscv.Assembler;
import io.github.alenewport.silicon.elf.ElfWriter;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** {@code silicon asm}: RISC-V assembly to an ELF relocatable object. */
@Command(name = "asm", mixinStandardHelpOptions = true,
        description = "Assemble RISC-V assembly into an ELF relocatable object.")
final class AsmCommand implements Callable<Integer> {
    @Parameters(index = "0", description = "Assembly source (.s).")
    Path source;

    @Option(names = "-o", paramLabel = "FILE", description = "Output object (default: the source name with .o).")
    Path output;

    @Option(names = "--rv64", description = "Assemble for RV64 (default: RV32).")
    boolean rv64;

    @Override
    public Integer call() throws Exception {
        var obj = Assembler.assemble(source.toString(), Toolchain.readText(source), rv64 ? 64 : 32);
        Toolchain.write(output != null ? output : Toolchain.withExtension(source, ".o"), ElfWriter.relocatable(obj));
        return 0;
    }
}
