package io.github.alenewport.silicon.cli;

import io.github.alenewport.silicon.asm.ObjectFile;
import io.github.alenewport.silicon.elf.ElfObjects;
import io.github.alenewport.silicon.elf.ElfWriter;
import io.github.alenewport.silicon.elf.Linker;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** {@code silicon link}: ELF relocatable objects to an ELF executable. */
@Command(name = "link", mixinStandardHelpOptions = true,
        description = "Link RISC-V ELF relocatable objects into an ELF executable.")
final class LinkCommand implements Callable<Integer> {
    @Parameters(arity = "1..*", paramLabel = "OBJECT", description = "Relocatable objects (.o).")
    List<Path> objects;

    @Option(names = "-o", paramLabel = "FILE", defaultValue = "a.out", description = "Output executable (default: ${DEFAULT-VALUE}).")
    Path output;

    @Option(names = "--base", paramLabel = "ADDR", defaultValue = "0x80000000", converter = Toolchain.Number.class,
            description = "Load address of the first section (default: ${DEFAULT-VALUE}).")
    long base;

    @Option(names = "--entry", paramLabel = "SYM", description = "Entry symbol (default: _start, else the start of the code).")
    String entry;

    @Override
    public Integer call() throws Exception {
        List<ObjectFile> objs = new ArrayList<>();
        for (Path p : objects) objs.add(ElfObjects.toObject(Toolchain.parseElf(p, Toolchain.read(p)), p.toString()));
        Toolchain.write(output, ElfWriter.executable(Linker.link(objs, base, entry)));
        return 0;
    }
}
