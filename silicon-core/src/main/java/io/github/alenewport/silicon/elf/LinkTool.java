package io.github.alenewport.silicon.elf;

import io.github.alenewport.silicon.asm.AsmException;
import io.github.alenewport.silicon.asm.ObjectFile;
import io.github.alenewport.silicon.asm.riscv.Assembler;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Command-line front end for scripts (such as {@code tools/riscv-tests/build.sh}):
 *
 * <pre>
 * LinkTool [--xlen 32|64] [--base ADDR] [--entry SYM] [--flat OUT] [--elf OUT] [--obj OUT] [--print SYM]... INPUT...
 * </pre>
 *
 * Inputs ending in {@code .o} are ELF relocatable objects; anything else is assembly source for the
 * Silicon assembler ({@code --xlen}, default: that of the first object, else 32). {@code --obj}
 * writes the single assembled input as an ELF object instead of linking. Prints
 * {@code entry 0x...} and one {@code SYM 0x...} line per {@code --print}; exits with status 1 and
 * the diagnostics on stderr when assembly or linking fails.
 */
public final class LinkTool {
    private LinkTool() { }

    public static void main(String[] args) throws IOException {
        try {
            run(args);
        } catch (AsmException | LinkException | ElfException | IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.exit(1);
        }
    }

    static void run(String[] args) throws IOException {
        long base = Linker.DEFAULT_BASE;
        int xlen = 0;
        String entry = null;
        Path flat = null, elf = null, obj = null;
        List<String> print = new ArrayList<>(), inputs = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (a.startsWith("--") && i + 1 >= args.length) throw new IllegalArgumentException(a + " needs a value");
            switch (a) {
                case "--xlen" -> xlen = Integer.parseInt(args[++i]);
                case "--base" -> base = Long.decode(args[++i]);
                case "--entry" -> entry = args[++i];
                case "--flat" -> flat = Path.of(args[++i]);
                case "--elf" -> elf = Path.of(args[++i]);
                case "--obj" -> obj = Path.of(args[++i]);
                case "--print" -> print.add(args[++i]);
                default -> {
                    if (a.startsWith("--")) throw new IllegalArgumentException("unknown option " + a);
                    inputs.add(a);
                }
            }
        }
        if (inputs.isEmpty()) throw new IllegalArgumentException("usage: LinkTool [options] INPUT...");
        List<ObjectFile> objects = new ArrayList<>();
        List<String> sources = new ArrayList<>();
        for (String in : inputs) {
            if (in.endsWith(".o")) {
                ObjectFile o = ElfObjects.read(Path.of(in));
                if (xlen == 0) xlen = o.xlen();
                objects.add(o);
            } else {
                sources.add(in);
            }
        }
        if (xlen == 0) xlen = 32;
        for (String s : sources) {
            if (Files.size(Path.of(s)) > Assembler.MAX_SOURCE_CHARS) throw new IllegalArgumentException(s + " is too large");
            objects.add(Assembler.assemble(Path.of(s).getFileName().toString(), Files.readString(Path.of(s)), xlen));
        }
        if (obj != null) {
            if (objects.size() != 1) throw new IllegalArgumentException("--obj takes exactly one input");
            Files.write(obj, ElfWriter.relocatable(objects.getFirst()));
            return;
        }
        LinkedImage img = Linker.link(objects, base, entry);
        if (flat != null) Files.write(flat, img.image());
        if (elf != null) Files.write(elf, ElfWriter.executable(img));
        System.out.printf("entry 0x%x%n", img.entry());
        System.out.printf("memsize %d%n", img.memSize());
        for (String p : print) {
            Long v = img.symbol(p);
            if (v == null) throw new IllegalArgumentException("symbol " + p + " is not defined");
            System.out.printf("%s 0x%x%n", p, v);
        }
    }
}
