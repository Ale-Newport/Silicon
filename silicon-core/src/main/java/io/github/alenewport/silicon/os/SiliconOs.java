package io.github.alenewport.silicon.os;

import io.github.alenewport.silicon.asm.ObjectFile;
import io.github.alenewport.silicon.asm.riscv.Assembler;
import io.github.alenewport.silicon.cc.Diagnostic;
import io.github.alenewport.silicon.cc.SiliconC;
import io.github.alenewport.silicon.cc.Source;
import io.github.alenewport.silicon.elf.LinkedImage;
import io.github.alenewport.silicon.elf.Linker;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Builds SiliconOS from the guest sources bundled under {@code silicon/os/}. Everything is compiled
 * with SiliconC, assembled and linked in-process, so the result depends only on the bundled sources.
 *
 * <ul>
 *   <li>{@link #firmware()}: the M-mode firmware, a flat image for {@code 0x8000_0000}.</li>
 * </ul>
 */
public final class SiliconOs {
    public static final long FIRMWARE_BASE = 0x8000_0000L, KERNEL_BASE = 0x8010_0000L;

    private static byte[] firmware;

    private SiliconOs() { }

    /** The firmware image (M-mode), to be placed at {@link #FIRMWARE_BASE}. */
    public static synchronized byte[] firmware() {
        if (firmware == null) {
            LinkedImage img = build("firmware", List.of("firmware/fw.sc"), List.of("firmware/fw.s"), true, FIRMWARE_BASE);
            if (img.memSize() > KERNEL_BASE - FIRMWARE_BASE) throw new IllegalStateException("firmware overlaps the kernel");
            firmware = img.image();
        }
        return firmware.clone();
    }

    private static LinkedImage build(String what, List<String> scFiles, List<String> asmFiles, boolean firmwareLibs, long base) {
        List<Source> sources = new ArrayList<>();
        for (String f : scFiles) sources.add(new Source(f, text(f)));
        sources.add(Source.resource("lib/string.sc"));
        sources.add(Source.resource("lib/fmt.sc"));
        if (firmwareLibs) sources.add(Source.resource("lib/csr.sc"));
        SiliconC.Result r = SiliconC.compile(sources, SiliconC.Options.O1);
        if (!r.ok())
            throw new IllegalStateException("SiliconOS " + what + " does not compile:\n"
                    + r.errors().stream().map(Diagnostic::toString).collect(Collectors.joining("\n")));
        List<ObjectFile> objects = new ArrayList<>();
        for (String a : asmFiles) objects.add(Assembler.assemble(a, text(a), 32));
        if (firmwareLibs) objects.add(Assembler.assemble("lib/csr.s", Source.resource("lib/csr.s").text(), 32));
        objects.add(Assembler.assemble(what + ".s", r.assembly(), 32));
        return Linker.link(objects, base, "_start");
    }

    private static String text(String path) { return new String(resource(path), StandardCharsets.UTF_8); }

    private static byte[] resource(String path) {
        try (InputStream in = SiliconOs.class.getResourceAsStream("/silicon/os/" + path)) {
            if (in == null) throw new IllegalStateException("missing SiliconOS resource " + path);
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
