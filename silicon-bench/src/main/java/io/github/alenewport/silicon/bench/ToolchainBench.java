package io.github.alenewport.silicon.bench;

import io.github.alenewport.silicon.asm.ObjectFile;
import io.github.alenewport.silicon.asm.riscv.Assembler;
import io.github.alenewport.silicon.cc.SiliconC;
import io.github.alenewport.silicon.cc.Source;
import io.github.alenewport.silicon.elf.Linker;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

/** Host-side toolchain speed: SiliconC -O1 compile, assemble and link of a bundled example plus the runtime libraries. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 2)
@Fork(1)
public class ToolchainBench {
    @Param({"sort", "bfs"})
    String program;

    private List<Source> sources;

    @Setup
    public void setup() {
        sources = List.of(Source.resource("examples/" + program + ".sc"), Source.resource("lib/string.sc"), Source.resource("lib/fmt.sc"));
    }

    @Benchmark
    public int compileAssembleLink() {
        SiliconC.Result r = SiliconC.compile(sources, SiliconC.Options.O1.withBareMetal(0x8040_0000, 0x0010_0000));
        if (!r.ok()) throw new IllegalStateException(r.diagnostics().toString());
        ObjectFile o = Assembler.assemble(program + ".s", r.assembly(), 32);
        return Linker.link(List.of(o)).image().length;
    }
}
