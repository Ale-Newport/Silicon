package io.github.alenewport.silicon.asm;

/**
 * A relocation within a section.
 *
 * @param type   ELF relocation type (for RISC-V see {@code asm.riscv.Relocs})
 * @param symbol index into {@link ObjectFile#symbols()}, or -1 when the relocation has no symbol
 */
public record Relocation(long offset, int type, int symbol, long addend) { }
