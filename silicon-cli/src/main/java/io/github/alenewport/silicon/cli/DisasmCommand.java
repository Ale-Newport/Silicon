package io.github.alenewport.silicon.cli;

import io.github.alenewport.silicon.asm.riscv.Disassembler;
import io.github.alenewport.silicon.elf.ElfFile;
import io.github.alenewport.silicon.elf.ElfFile.ElfSymbol;
import io.github.alenewport.silicon.elf.ElfFile.SectionHeader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** {@code silicon disasm}: listing of an ELF file's code sections or of a raw binary. */
@Command(name = "disasm", mixinStandardHelpOptions = true,
        description = "Disassemble the code sections of a RISC-V ELF file, or a raw binary.")
final class DisasmCommand implements Callable<Integer> {
    private static final int CHUNK = 1 << 16;

    @Parameters(index = "0", description = "ELF executable or object, or a raw binary.")
    Path file;

    @Option(names = "--base", paramLabel = "ADDR", defaultValue = "0x80000000", converter = Toolchain.Number.class,
            description = "Address of the first byte of a raw binary (default: ${DEFAULT-VALUE}).")
    long base;

    @Option(names = "--rv64", description = "Decode a raw binary as RV64 (ELF files say which they are).")
    boolean rv64;

    @Override
    public Integer call() throws Exception {
        PrintWriter out = new PrintWriter(System.out, false, StandardCharsets.UTF_8);
        byte[] data = Toolchain.read(file);
        if (!Toolchain.isElf(data)) {
            list(out, new Disassembler(rv64 ? 64 : 32), data, base);
            return 0;
        }
        ElfFile elf = Toolchain.parseElf(file, data);
        boolean relocatable = elf.type() == ElfFile.ET_REL;
        Map<Integer, Map<Long, String>> labelsBySection = new HashMap<>(); // symbols() decodes the table on every call
        for (ElfSymbol s : elf.symbols()) {
            if (s.name().isEmpty() || s.type() > ElfFile.STT_FUNC) continue;
            Map<Long, String> labels = labelsBySection.computeIfAbsent(s.shndx(), k -> new HashMap<>());
            if (s.bind() != ElfFile.STB_LOCAL || !labels.containsKey(s.value())) labels.put(s.value(), s.name());
        }
        int sections = 0;
        for (SectionHeader sh : elf.sections()) {
            if ((sh.flags() & ElfFile.SHF_EXECINSTR) == 0 || sh.type() != ElfFile.SHT_PROGBITS || sh.size() == 0) continue;
            Map<Long, String> labels = labelsBySection.getOrDefault(sh.index(), Map.of());
            byte[] code = elf.contents(sh);
            out.printf("%sDisassembly of section %s:\n", sections++ == 0 ? "" : "\n", sh.name());
            list(out, new Disassembler(elf.xlen(), true, labels::get), code, relocatable ? 0 : sh.addr());
        }
        if (sections == 0) System.err.println("warning: " + file + " has no code sections");
        return 0;
    }

    /** Prints the listing in chunks so a large input never becomes one huge string. */
    private void list(PrintWriter out, Disassembler d, byte[] code, long at) {
        for (int i = 0; i < code.length; i += CHUNK)
            out.print(d.listing(Arrays.copyOfRange(code, i, Math.min(code.length, i + CHUNK)), at + i));
        out.flush();
        if (code.length % 4 != 0) System.err.println("warning: " + file + ": " + code.length % 4 + " trailing byte(s) not shown");
    }
}
