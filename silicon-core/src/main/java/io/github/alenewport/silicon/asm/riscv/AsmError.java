package io.github.alenewport.silicon.asm.riscv;

/** An assembly error at a source column (0 = the statement's column); turned into a Diagnostic. */
final class AsmError extends RuntimeException {
    final int col;

    AsmError(int col, String message) {
        super(message, null, false, false);
        this.col = col;
    }
}
