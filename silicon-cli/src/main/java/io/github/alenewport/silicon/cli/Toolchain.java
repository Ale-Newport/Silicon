package io.github.alenewport.silicon.cli;

import io.github.alenewport.silicon.asm.ObjectFile;
import io.github.alenewport.silicon.asm.riscv.Assembler;
import io.github.alenewport.silicon.cc.SiliconC;
import io.github.alenewport.silicon.cc.Source;
import io.github.alenewport.silicon.cpu.riscv.RiscvMachine;
import io.github.alenewport.silicon.elf.ElfException;
import io.github.alenewport.silicon.elf.ElfFile;
import io.github.alenewport.silicon.elf.ElfWriter;
import io.github.alenewport.silicon.elf.Linker;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import picocli.CommandLine;

/** Shared steps of the RISC-V toolchain commands: bounded file input, compiling, assembling and linking. */
final class Toolchain {
    private Toolchain() { }

    /** Largest input file any command reads. */
    static final long MAX_INPUT = 64L << 20;
    /** Default RAM of the machine {@code silicon run} creates; compiled programs put their stack at its top. */
    static final int RAM_SIZE = 16 << 20;
    static final int MIN_RAM_SIZE = 1 << 20, MAX_RAM_SIZE = 256 << 20;
    /** SiliconC runtime libraries compiled with every program unless {@code --nostdlib}. */
    static final List<String> STDLIB = List.of("lib/string.sc", "lib/fmt.sc", "lib/uart.sc", "lib/csr.sc");

    /**
     * Reads a whole file, refusing directories and anything over {@link #MAX_INPUT} bytes (counted
     * while reading, so endless devices and pipes are refused too).
     */
    static byte[] read(Path file) throws IOException {
        if (Files.isDirectory(file)) throw new IllegalArgumentException(file + ": is a directory");
        try (InputStream in = Files.newInputStream(file)) {
            byte[] data = in.readNBytes((int) MAX_INPUT + 1);
            if (data.length > MAX_INPUT) throw new IllegalArgumentException(file + ": larger than " + (MAX_INPUT >> 20) + " MiB");
            return data;
        }
    }

    /** Reads a UTF-8 text file (bounded like {@link #read}). */
    static String readText(Path file) throws IOException {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(read(file))).toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException(file + ": not UTF-8 text");
        }
    }

    /** Writes an output file; {@code -} means standard output. */
    static void write(Path file, byte[] data) throws IOException {
        if (file.toString().equals("-")) {
            System.out.write(data);
            System.out.flush();
        } else {
            Files.write(file, data);
        }
    }

    /** Parses ELF bytes read from {@code file}, naming the file in errors. */
    static ElfFile parseElf(Path file, byte[] data) {
        try {
            return ElfFile.parse(data);
        } catch (ElfException e) {
            throw new SiliconCli.Failure(file + ": " + e.getMessage(), 1);
        }
    }

    static boolean isElf(byte[] data) {
        return data.length >= 4 && data[0] == 0x7F && data[1] == 'E' && data[2] == 'L' && data[3] == 'F';
    }

    /** {@code dir/name.ext} for {@code dir/name.anything}. */
    static Path withExtension(Path file, String ext) {
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return file.resolveSibling((dot > 0 ? name.substring(0, dot) : name) + ext);
    }

    static String extension(Path file) {
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
    }

    /**
     * Compiles SiliconC files as one program with a bare-metal {@code _start} (stack at the top of
     * the {@code run} machine's RAM, exit through its syscon). Diagnostics go to stderr.
     */
    static String compile(List<Path> files, boolean optimize, boolean stdlib) throws IOException {
        return compile(files, optimize, stdlib, RAM_SIZE);
    }

    static String compile(List<Path> files, boolean optimize, boolean stdlib, int ramSize) throws IOException {
        List<Source> sources = new ArrayList<>();
        for (Path f : files) sources.add(new Source(f.toString(), readText(f)));
        if (stdlib) for (String lib : STDLIB) sources.add(Source.resource(lib));
        SiliconC.Options level = optimize ? SiliconC.Options.O1 : SiliconC.Options.O0;
        SiliconC.Result r = SiliconC.compile(sources, level.withBareMetal((int) (RiscvMachine.RAM_BASE + ramSize), (int) RiscvMachine.SYSCON_BASE));
        r.diagnostics().forEach(System.err::println);
        if (!r.ok()) throw new SiliconCli.Failure(null, 1);
        return r.assembly();
    }

    /** The objects every compiled program is linked with: lib/csr.s (unless {@code --nostdlib}). */
    static List<ObjectFile> runtimeObjects(boolean stdlib) {
        if (!stdlib) return List.of();
        try (InputStream in = Source.class.getResourceAsStream("/silicon/cc/lib/csr.s")) {
            if (in == null) throw new IllegalStateException("missing bundled lib/csr.s");
            return List.of(Assembler.assemble("lib/csr.s", new String(in.readAllBytes(), StandardCharsets.UTF_8), 32));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Compiles, assembles and links SiliconC files into an ELF executable. */
    static byte[] buildC(List<Path> files, boolean optimize, boolean stdlib) throws IOException {
        return buildC(files, optimize, stdlib, RAM_SIZE);
    }

    /** Compiles, assembles and links SiliconC files using the supplied RAM size for the bare-metal stack top. */
    static byte[] buildC(List<Path> files, boolean optimize, boolean stdlib, int ramSize) throws IOException {
        String asm = compile(files, optimize, stdlib, ramSize);
        List<ObjectFile> objs = new ArrayList<>();
        objs.add(Assembler.assemble(files.getFirst() + ".s", asm, 32));
        objs.addAll(runtimeObjects(stdlib));
        return ElfWriter.executable(Linker.link(objs));
    }

    /** Parses an address or other unsigned number: decimal, {@code 0x} hex or {@code 0b} binary, {@code _} allowed. */
    static long parseNumber(String text) {
        String s = text.replace("_", "").toLowerCase(Locale.ROOT);
        try {
            if (s.startsWith("0x")) return Long.parseUnsignedLong(s.substring(2), 16);
            if (s.startsWith("0b")) return Long.parseUnsignedLong(s.substring(2), 2);
            return Long.parseUnsignedLong(s);
        } catch (NumberFormatException e) {
            throw new CommandLine.TypeConversionException("'" + text + "' is not a number (decimal, 0x hex or 0b binary)");
        }
    }

    /** picocli converter for {@link #parseNumber}. */
    static final class Number implements CommandLine.ITypeConverter<Long> {
        @Override public Long convert(String value) { return parseNumber(value); }
    }

    /** Parses a RAM size as bytes or a decimal K/M/G amount, with an optional B or iB suffix. */
    static int parseRamSize(String text) {
        String s = text.trim().toLowerCase(Locale.ROOT).replace("_", "");
        try {
            if (s.endsWith("ib")) s = s.substring(0, s.length() - 2);
            else if (s.endsWith("b")) s = s.substring(0, s.length() - 1);
            long multiplier = 1;
            if (!s.isEmpty()) {
                char unit = s.charAt(s.length() - 1);
                if (unit == 'k' || unit == 'm' || unit == 'g') {
                    multiplier = unit == 'k' ? 1L << 10 : unit == 'm' ? 1L << 20 : 1L << 30;
                    s = s.substring(0, s.length() - 1);
                }
            }
            long bytes = Math.multiplyExact(Long.parseUnsignedLong(s), multiplier);
            if (bytes < MIN_RAM_SIZE || bytes > MAX_RAM_SIZE)
                throw new CommandLine.TypeConversionException("--ram must be between 1M and 256M");
            return (int) bytes;
        } catch (NumberFormatException | ArithmeticException e) {
            throw new CommandLine.TypeConversionException("'" + text + "' is not a valid RAM size (use bytes, K, M or G)");
        }
    }

    /** picocli converter for {@link #parseRamSize(String)}. */
    static final class RamSize implements CommandLine.ITypeConverter<Integer> {
        @Override public Integer convert(String value) { return parseRamSize(value); }
    }
}
