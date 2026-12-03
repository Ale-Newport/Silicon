package io.github.alenewport.silicon.cc;

import java.util.List;

/** Entry point of the SiliconC compiler. */
public final class SiliconC {
    private SiliconC() { }

    /** Parses and type-checks the sources as one program and returns all diagnostics. */
    public static List<Diagnostic> check(List<Source> sources) {
        Diagnostics diag = new Diagnostics();
        try {
            Sema.analyze(Parser.parse(sources, diag), diag);
        } catch (Diagnostics.Abort e) {
            // too many errors; report what we have
        }
        return diag.list();
    }
}
