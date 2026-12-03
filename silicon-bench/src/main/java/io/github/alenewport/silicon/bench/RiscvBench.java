package io.github.alenewport.silicon.bench;

import io.github.alenewport.silicon.asm.riscv.Assembler;
import io.github.alenewport.silicon.cc.SiliconC;
import io.github.alenewport.silicon.cc.Source;
import io.github.alenewport.silicon.cpu.riscv.RiscvMachine;
import io.github.alenewport.silicon.elf.LinkedImage;
import io.github.alenewport.silicon.elf.Linker;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

/**
 * Instruction-level RISC-V throughput: runs a SiliconC program (compiled once, -O1) from reset to
 * power-off on a fresh RV32 machine per operation. The {@code instructions} counter turns the
 * result into retired guest instructions per second. Machine creation is included, so short
 * programs (matmul) report fewer instructions per second than long ones.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 2, time = 2)
@Measurement(iterations = 3, time = 3)
@Fork(1)
public class RiscvBench {
    static final int RAM = 1 << 20;

    @Param({"sieve", "matmul", "sort"})
    String program;

    private byte[] image;
    private long entry;

    @AuxCounters(AuxCounters.Type.OPERATIONS)
    @State(Scope.Thread)
    public static class Retired {
        public long instructions;
    }

    @Setup
    public void setup() {
        SiliconC.Result r = SiliconC.compile(List.of(Source.resource("examples/" + program + ".sc")),
                SiliconC.Options.O1.withBareMetal((int) RiscvMachine.RAM_BASE + RAM, (int) RiscvMachine.SYSCON_BASE));
        if (!r.ok()) throw new IllegalStateException(r.diagnostics().toString());
        LinkedImage img = Linker.link(List.of(Assembler.assemble(program + ".s", r.assembly(), 32)));
        if (img.base() != RiscvMachine.RAM_BASE) throw new IllegalStateException("image not linked at RAM base");
        image = img.image();
        entry = img.entry();
    }

    @Benchmark
    public int run(Retired retired) {
        RiscvMachine m = new RiscvMachine(32, RAM);
        m.loadBinary(image);
        m.cpu().reset(entry);
        if (m.run(500_000_000) != RiscvMachine.StopReason.HALTED) throw new IllegalStateException(program + " did not finish");
        retired.instructions += m.cpu().instret();
        return m.exitCode();
    }
}
