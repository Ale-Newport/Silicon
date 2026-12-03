package io.github.alenewport.silicon.cc;

import io.github.alenewport.silicon.cc.ir.Ir;
import io.github.alenewport.silicon.cc.ir.Optimizer;
import java.util.List;

/** Entry point of the SiliconC compiler. */
public final class SiliconC {
    private SiliconC() { }

    /** Compiler options. */
    public record Options(Optimizer.Options optimize) {
        /** No optimization. */
        public static final Options O0 = new Options(Optimizer.Options.NONE);
        /** All optimizations. */
        public static final Options O1 = new Options(Optimizer.Options.ALL);
    }

    /** Compilation output; {@code ir} is null when there were errors. */
    public record Result(List<Diagnostic> diagnostics, Ir.Module ir) {
        public boolean ok() { return ir != null; }

        public List<Diagnostic> errors() { return diagnostics.stream().filter(Diagnostic::isError).toList(); }
    }

    /** Parses and type-checks the sources as one program and returns all diagnostics. */
    public static List<Diagnostic> check(List<Source> sources) { return compile(sources, Options.O0).diagnostics(); }

    /** Compiles the sources (as one program) to optimized IR. */
    public static Result compile(List<Source> sources, Options options) {
        Diagnostics diag = new Diagnostics();
        try {
            Sema.Program p = Sema.analyze(Parser.parse(sources, diag), diag);
            if (diag.hasErrors()) return new Result(diag.list(), null);
            Ir.Module m = Lower.lower(p);
            Optimizer.optimize(m, options.optimize());
            return new Result(diag.list(), m);
        } catch (Diagnostics.Abort e) {
            return new Result(diag.list(), null);
        }
    }
}
