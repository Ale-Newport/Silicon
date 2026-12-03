package io.github.alenewport.silicon.cc;

import io.github.alenewport.silicon.cc.ir.Ir;
import java.util.List;

/** Entry point of the SiliconC compiler. */
public final class SiliconC {
    private SiliconC() { }

    /** Compilation output; {@code ir} is null when there were errors. */
    public record Result(List<Diagnostic> diagnostics, Ir.Module ir) {
        public boolean ok() { return ir != null; }

        public List<Diagnostic> errors() { return diagnostics.stream().filter(Diagnostic::isError).toList(); }
    }

    /** Parses and type-checks the sources as one program and returns all diagnostics. */
    public static List<Diagnostic> check(List<Source> sources) { return compile(sources).diagnostics(); }

    /** Compiles the sources (as one program) to IR. */
    public static Result compile(List<Source> sources) {
        Diagnostics diag = new Diagnostics();
        try {
            Sema.Program p = Sema.analyze(Parser.parse(sources, diag), diag);
            if (diag.hasErrors()) return new Result(diag.list(), null);
            return new Result(diag.list(), Lower.lower(p));
        } catch (Diagnostics.Abort e) {
            return new Result(diag.list(), null);
        }
    }
}
