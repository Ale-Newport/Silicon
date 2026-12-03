package io.github.alenewport.silicon.isa;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

/** Small schemas and helpers shared by the ISA tests. */
final class TestIsas {
    private TestIsas() { }

    /**
     * A 16-bit test machine: 16 registers r0..r15, PC, SP, flags Z/C/N/V, 64 KiB of bytes.
     * Instruction {@code T rd, imm} (format X: op 15:12, rd 11:8, imm 7:0 signed) runs
     * {@code semantics}; {@code HLT} is 0xF000.
     */
    static String machine(String endian, String tInstruction) {
        return """
                {
                  "name": "Test", "id": "test", "wordSize": 16, "addressWidth": 16, "endianness": "%s",
                  "memory": { "cells": 65536, "cellBits": 8 },
                  "registers": [
                    { "name": "PC", "width": 16, "role": "pc" },
                    { "name": "SP", "width": 16, "role": "sp" },
                    { "name": "F", "width": 4, "role": "flags", "flags": { "Z": 0, "C": 1, "N": 2, "V": 3 } }
                  ],
                  "registerFile": { "name": "R", "count": 16, "width": 16 },
                  "formats": [
                    { "name": "X", "length": 16, "fields": [
                      { "name": "op", "bits": "15:12", "kind": "opcode" },
                      { "name": "rd", "bits": "11:8", "kind": "register" },
                      { "name": "imm", "bits": "7:0", "kind": "simm" } ] },
                    { "name": "H", "length": 16, "fields": [ { "name": "op", "bits": "15:12", "kind": "opcode" } ] }
                  ],
                  "instructions": [
                    %s,
                    { "mnemonic": "HLT", "format": "H", "fixed": { "op": 15 }, "semantics": "halt;" }
                  ]
                }
                """.formatted(endian, tInstruction);
    }

    static String tInstruction(String semantics) {
        return "{ \"mnemonic\": \"T\", \"format\": \"X\", \"fixed\": { \"op\": 1 }, \"syntax\": \"rd, imm\", \"semantics\": \""
                + semantics.replace("\"", "\\\"") + "\" }";
    }

    static IsaSpec withSemantics(String semantics) {
        return IsaLoader.load(machine("little", tInstruction(semantics)));
    }

    /** Assembles {@code source} into a fresh CPU reset at address 0. */
    static IsaCpu cpu(IsaSpec spec, String source) {
        IsaCpu cpu = new IsaCpu(spec);
        cpu.load(Assembler.assembleOrThrow(spec, source));
        cpu.reset(0);
        return cpu;
    }

    /** Asserts there is an error containing {@code text} at exactly line/column. */
    static void assertDiag(List<Diagnostic> ds, int line, int col, String text) {
        for (Diagnostic d : ds)
            if (d.isError() && d.line() == line && d.column() == col && d.message().contains(text)) return;
        fail("no error '" + text + "' at " + line + ":" + col + " in " + ds);
    }

    /** 1-based line and column of the first occurrence of {@code needle} in {@code text}. */
    static int[] pos(String text, String needle) {
        int i = text.indexOf(needle);
        assertTrue(i >= 0, "needle not found: " + needle);
        int line = 1, start = 0;
        for (int k = 0; k < i; k++) if (text.charAt(k) == '\n') { line++; start = k + 1; }
        return new int[]{line, i - start + 1};
    }
}
