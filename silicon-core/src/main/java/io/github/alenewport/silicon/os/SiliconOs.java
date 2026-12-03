package io.github.alenewport.silicon.os;

import io.github.alenewport.silicon.asm.ObjectFile;
import io.github.alenewport.silicon.asm.riscv.Assembler;
import io.github.alenewport.silicon.cc.Diagnostic;
import io.github.alenewport.silicon.cc.SiliconC;
import io.github.alenewport.silicon.cc.Source;
import io.github.alenewport.silicon.cpu.riscv.RiscvComputer;
import io.github.alenewport.silicon.dev.DiskImage;
import io.github.alenewport.silicon.elf.ElfWriter;
import io.github.alenewport.silicon.elf.LinkedImage;
import io.github.alenewport.silicon.elf.Linker;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Builds SiliconOS from the guest sources bundled under {@code silicon/os/} and boots it on a
 * {@link RiscvComputer}. Everything is compiled with SiliconC, assembled and linked in-process, so
 * the result depends only on the bundled sources (building twice gives identical bytes).
 *
 * <ul>
 *   <li>{@link #firmware()}: the M-mode firmware, a flat image for {@code 0x8000_0000};</li>
 *   <li>{@link #kernel()}: the S-mode kernel, a flat image for {@code 0x8010_0000};</li>
 *   <li>{@link #buildDisk()}: an SFS disk with the kernel, the user programs (ELF executables
 *       linked at {@code 0x0001_0000}) and the text files;</li>
 *   <li>{@link #newComputer()}: a computer with that disk and the firmware loaded, ready to run.</li>
 * </ul>
 */
public final class SiliconOs {
    public static final long FIRMWARE_BASE = 0x8000_0000L, KERNEL_BASE = 0x8010_0000L, USER_BASE = 0x0001_0000L;
    public static final int DISK_SECTORS = 8192, DIR_SECTORS = 8;

    /** User programs installed on the disk; the kernel starts {@code shell} as process 1. */
    public static final List<String> PROGRAMS = List.of("shell", "hello", "spin", "fault", "errtest", "gui",
            "bench", "bench_arith", "bench_sort", "bench_matmul", "bench_recurse", "bench_compress", "bench_image", "bench_graph",
            "bench_parallel");
    /** Plain files copied to the disk from {@code silicon/os/files/}. */
    public static final List<String> FILES = List.of("readme.txt");

    private static final List<String> KERNEL_SOURCES = List.of("kernel/defs.sc", "kernel/console.sc", "kernel/mem.sc",
            "kernel/fs.sc", "kernel/proc.sc", "kernel/trap.sc", "kernel/syscall.sc", "kernel/main.sc", "lib/heap.sc");
    private static final List<String> USER_SOURCES = List.of("user/ulib.sc", "lib/heap.sc");

    private static byte[] firmware, kernel, disk;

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

    /** The kernel image (S-mode), to be placed at {@link #KERNEL_BASE}. */
    public static synchronized byte[] kernel() {
        if (kernel == null) kernel = build("kernel", KERNEL_SOURCES, List.of("kernel/entry.s"), false, KERNEL_BASE).image();
        return kernel.clone();
    }

    /** A user program as an ELF executable. */
    public static byte[] program(String name) {
        List<String> sc = new ArrayList<>(USER_SOURCES);
        if (name.equals("gui")) sc.add("user/font.sc");
        sc.add("user/" + name + ".sc");
        return ElfWriter.executable(build(name, sc, List.of("user/crt0.s"), false, USER_BASE));
    }

    /** The complete SFS disk image: kernel, {@link #PROGRAMS} (executable) and {@link #FILES}. */
    public static synchronized byte[] buildDisk() {
        if (disk == null) {
            Map<String, byte[]> files = new LinkedHashMap<>();
            for (String p : PROGRAMS) files.put(p, program(p));
            for (String f : FILES) files.put(f, resource("files/" + f));
            disk = SfsImage.build(kernel(), files, java.util.Set.copyOf(PROGRAMS), DISK_SECTORS, DIR_SECTORS);
        }
        return disk.clone();
    }

    /** A computer (RV32, 64 MiB RAM, 320x240 framebuffer) with the SiliconOS disk, about to boot. */
    public static RiscvComputer newComputer() { return newComputer(buildDisk()); }

    /** A computer booting the firmware with the given SFS disk image. */
    public static RiscvComputer newComputer(byte[] diskImage) {
        RiscvComputer c = new RiscvComputer(DiskImage.of(diskImage));
        c.machine().loadBinary(firmware());
        return c;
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
