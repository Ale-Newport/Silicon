package io.github.alenewport.silicon.toolchain;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.asm.ObjectFile;
import io.github.alenewport.silicon.asm.riscv.Assembler;
import io.github.alenewport.silicon.cc.SiliconC;
import io.github.alenewport.silicon.cc.Source;
import io.github.alenewport.silicon.cpu.riscv.RiscvMachine;
import io.github.alenewport.silicon.elf.ElfFile;
import io.github.alenewport.silicon.elf.ElfLoader;
import io.github.alenewport.silicon.elf.ElfObjects;
import io.github.alenewport.silicon.elf.ElfWriter;
import io.github.alenewport.silicon.elf.Linker;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Test helper: the whole toolchain as separate stages. SiliconC sources are compiled bare-metal
 * with the runtime libraries, every object goes through an ELF relocatable file and back, the
 * linked image through an ELF executable, and the executable runs on a {@link RiscvMachine}.
 */
final class Pipeline {
    private Pipeline() { }

    static final int RAM = 16 << 20;
    static final int STACK_TOP = (int) (RiscvMachine.RAM_BASE + RAM);
    static final long MAX_STEPS = 50_000_000;

    /** How the guest stopped: exit code, a0 (main's full result for SiliconC programs) and UART output. */
    record Run(RiscvMachine.StopReason stop, int exitCode, int a0, String out, long steps) { }

    /** Compiles {@code sources} (with lib/string.sc, lib/fmt.sc and lib/uart.sc) to RV32IM assembly with a bare-metal _start. */
    static String compile(SiliconC.Options level, Source... sources) {
        List<Source> all = new ArrayList<>(List.of(sources));
        for (String lib : List.of("lib/string.sc", "lib/fmt.sc", "lib/uart.sc")) all.add(Source.resource(lib));
        SiliconC.Result r = SiliconC.compile(all, level.withBareMetal(STACK_TOP, (int) RiscvMachine.SYSCON_BASE));
        assertTrue(r.ok(), () -> r.diagnostics().toString());
        return r.assembly();
    }

    static byte[] build(String... asmSources) { return build(32, asmSources); }

    /** Assembles sources, round-trips each object through an ELF relocatable, links and writes an executable. */
    static byte[] build(int xlen, String... asmSources) {
        List<ObjectFile> objs = new ArrayList<>();
        for (int i = 0; i < asmSources.length; i++) {
            ObjectFile o = Assembler.assemble("in" + i + ".s", asmSources[i], xlen);
            objs.add(ElfObjects.toObject(ElfFile.parse(ElfWriter.relocatable(o)), "in" + i + ".o"));
        }
        return ElfWriter.executable(Linker.link(objs));
    }

    /** Loads an ELF executable into a fresh machine and runs it, feeding {@code input} to the UART. */
    static Run run(byte[] elf, String input) {
        ElfFile file = ElfFile.parse(elf);
        RiscvMachine m = new RiscvMachine(file.xlen(), RAM);
        ElfLoader.Program p = ElfLoader.load(file, m.bus());
        m.cpu().reset(p.entry());
        byte[] in = input.getBytes(StandardCharsets.UTF_8);
        int fed = 0;
        long steps = 0;
        RiscvMachine.StopReason stop;
        do {
            for (; m.uart().rxFree() > 0 && fed <= in.length; fed++) m.uart().receive(fed < in.length ? in[fed] : 4); // then EOT
            stop = m.run(10_000);
            steps += 10_000;
        } while (stop == RiscvMachine.StopReason.BUDGET_EXHAUSTED && steps < MAX_STEPS);
        return new Run(stop, m.exitCode(), (int) m.cpu().reg(10), new String(m.uart().takeOutput(), StandardCharsets.UTF_8), m.cpu().instret());
    }

    static Run runC(SiliconC.Options level, Source... sources) { return run(build(compile(level, sources)), ""); }
}
