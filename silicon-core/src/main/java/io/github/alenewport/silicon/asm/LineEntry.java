package io.github.alenewport.silicon.asm;

/**
 * One source-map record: {@code size} bytes at {@code offset} (section offset in objects, absolute
 * address in linked images) were produced by {@code file:line}.
 */
public record LineEntry(long offset, int size, String file, int line) { }
