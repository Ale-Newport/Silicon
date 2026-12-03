package io.github.alenewport.silicon.cc;

import io.github.alenewport.silicon.cc.ir.Ir;
import io.github.alenewport.silicon.cc.ir.Optimizer;
import io.github.alenewport.silicon.cc.rv32.RvCodegen;
import java.util.List;

/** Entry point of the SiliconC compiler. */
public final class SiliconC {
    private SiliconC() { }

    /**
     * Compiler options.
     *
     * @param optimize  which IR optimizations to run
     * @param bareMetal when non-null, also emit a {@code _start} entry point (see {@link RvCodegen.BareMetal})
     */
    public record Options(Optimizer.Options optimize, RvCodegen.BareMetal bareMetal) {
        /** No optimization. */
        public static final Options O0 = new Options(Optimizer.Options.NONE, null);
        /** All optimizations. */
        public static final Options O1 = new Options(Optimizer.Options.ALL, null);

        public Options withBareMetal(int stackTop, int sysconAddress) {
            return new Options(optimize, new RvCodegen.BareMetal(stackTop, sysconAddress));
        }
    }

    /**
     * Compilation output. On errors {@code ir} and {@code assembly} are null. The source map relates
     * lines of {@code assembly} to source positions.
     */
    public record Result(List<Diagnostic> diagnostics, Ir.Module ir, String assembly, List<RvCodegen.SourceLine> sourceMap) {
        public boolean ok() { return ir != null; }

        public List<Diagnostic> errors() { return diagnostics.stream().filter(Diagnostic::isError).toList(); }
    }

    /** Parses and type-checks the sources as one program and returns all diagnostics. */
    public static List<Diagnostic> check(List<Source> sources) { return compile(sources, Options.O0).diagnostics(); }

    /** Compiles the sources (as one program) to optimized IR and RV32IM assembly. */
    public static Result compile(List<Source> sources, Options options) {
        Diagnostics diag = new Diagnostics();
        try {
            Sema.Program p = Sema.analyze(Parser.parse(sources, diag), diag);
            if (options.bareMetal() != null && p.functions().stream().noneMatch(f -> f.name.equals("main")))
                diag.error(new Pos(sources.isEmpty() ? "<input>" : sources.getFirst().name(), 1, 1), "bare-metal mode needs a definition of 'main'");
            if (diag.hasErrors()) return new Result(diag.list(), null, null, List.of());
            Ir.Module m = Lower.lower(p);
            Optimizer.optimize(m, options.optimize());
            RvCodegen.Output asm = RvCodegen.generate(m, options.bareMetal());
            return new Result(diag.list(), m, asm.assembly(), asm.sourceMap());
        } catch (Diagnostics.Abort e) {
            return new Result(diag.list(), null, null, List.of());
        }
    }
}
