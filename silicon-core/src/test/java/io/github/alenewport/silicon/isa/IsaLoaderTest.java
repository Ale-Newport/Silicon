package io.github.alenewport.silicon.isa;

import static io.github.alenewport.silicon.isa.TestIsas.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class IsaLoaderTest {
    private static final String OK = machine("little", tInstruction("R[rd] = R[rd] + imm;"));

    private static List<Diagnostic> errors(String json) {
        IsaLoader.Result r = IsaLoader.parse(json);
        assertFalse(r.ok(), "expected errors");
        return r.diagnostics();
    }

    private static void expect(String json, String needle, String message) { expect(json, needle, 0, message); }

    /** Expects an error at {@code offset} characters after the start of {@code needle}. */
    private static void expect(String json, String needle, int offset, String message) {
        int[] p = pos(json, needle);
        assertDiag(errors(json), p[0], p[1] + offset, message);
    }

    @Test
    void bundledIsasAreValid() {
        for (String id : IsaLoader.BUNDLED) {
            IsaLoader.Result r = IsaLoader.parse(IsaLoader.resource(id + ".json"));
            assertTrue(r.ok(), id + ": " + r.diagnostics());
            assertEquals(id, r.spec().id());
        }
        assertEquals(16, IsaLoader.bundled("nibble4").instructions().size());
        assertTrue(IsaLoader.parse(OK).ok());
    }

    @Test
    void jsonSyntaxErrorHasPosition() {
        String bad = "{\n  \"name\": \"x\"\n  \"id\": \"y\"\n}";
        assertDiag(errors(bad), 3, 3, "expected '}'");
        assertDiag(errors("{\"a\": [1, 2,]}"), 1, 13, "unexpected character");
        assertDiag(errors("{\"a\": 1, \"a\": 2}"), 1, 10, "duplicate key");
        assertDiag(errors("[1, [2, \"oops"), 1, 9, "unterminated string");
    }

    @Test
    void unknownKeysAndMissingParts() {
        String typo = OK.replace("\"addressWidth\"", "\"adressWidth\"");
        expect(typo, "\"adressWidth\"", "unknown key \"adressWidth\"");
        assertTrue(errors(typo).stream().anyMatch(d -> d.message().contains("missing \"addressWidth\"")));
        String noPc = OK.replace("\"role\": \"pc\"", "\"role\": \"sp\"");
        assertTrue(errors(noPc).stream().anyMatch(d -> d.message().contains("role \"pc\"")));
        String noWidth = OK.replace("{ \"name\": \"PC\", \"width\": 16,", "{ \"name\": \"PC\",");
        expect(noWidth, "{ \"name\": \"PC\"", "the pc register must be addressWidth");
        expect(OK.replace("\"wordSize\": 16", "\"wordSize\": 12"), "\"wordSize\": 12", 12, "wordSize must be 4, 8, 16, 32 or 64");
        expect(OK.replace("\"cells\": 65536", "\"cells\": 70000"), "70000", "16-bit addresses reach only 65536");
    }

    @Test
    void overlappingFields() {
        String j = OK.replace("\"bits\": \"7:0\"", "\"bits\": \"8:0\"");
        expect(j, "\"8:0\"", "field 'imm' overlaps field 'rd'");
    }

    @Test
    void fieldOutsideFormat() {
        String j = OK.replace("\"bits\": \"15:12\", \"kind\": \"opcode\" },\n", "\"bits\": \"16:12\", \"kind\": \"opcode\" },\n");
        expect(j, "\"16:12\"", "exceed the 16-bit format");
    }

    @Test
    void hugeBitIndexIsAnErrorNotACrash() {
        String j = OK.replace("\"bits\": \"15:12\", \"kind\": \"opcode\" },\n", "\"bits\": \"99999999999:12\", \"kind\": \"opcode\" },\n");
        expect(j, "\"99999999999:12\"", "bits must look like");
    }

    @Test
    void deepSemanticsIsAnErrorNotACrash() {
        for (String s : new String[] {"Z = " + "~".repeat(20_000) + "Z;", "R[rd] = R[rd]" + " + R[rd]".repeat(20_000) + ";",
                "if (Z) ".repeat(20_000) + "halt;", "Z = " + "(".repeat(20_000) + "Z" + ")".repeat(20_000) + ";"})
            assertTrue(errors(machine("little", tInstruction(s))).stream().anyMatch(d -> d.message().contains("nested too deeply")));
    }

    @Test
    void fixedValueOverflowsField() {
        String j = OK.replace("\"fixed\": { \"op\": 1 }", "\"fixed\": { \"op\": 16 }");
        expect(j, "\"op\": 16 }", 6, "does not fit the 4-bit field 'op'");
        assertEquals(1, errors(j).size(), "no cascading errors");
    }

    @Test
    void ambiguousEncodingsAreReported() {
        String dup = "{ \"mnemonic\": \"U\", \"format\": \"X\", \"fixed\": { \"op\": 1 }, \"syntax\": \"rd, imm\", \"semantics\": \"\" }";
        String j = machine("little", tInstruction("R[rd] = 0;") + ",\n" + dup);
        int[] p = pos(j, "{ \"mnemonic\": \"U\"");
        assertDiag(errors(j), p[0], 1, "encoding of U (X) overlaps T");
        // A partially fixed register field still overlaps an instruction that leaves it free.
        String narrower = "{ \"mnemonic\": \"U\", \"format\": \"X\", \"fixed\": { \"op\": 1, \"rd\": 3 }, \"syntax\": \"imm\", \"semantics\": \"\" }";
        assertTrue(errors(machine("little", tInstruction("") + ",\n" + narrower)).stream().anyMatch(d -> d.message().contains("overlaps")));
        String distinct = "{ \"mnemonic\": \"U\", \"format\": \"X\", \"fixed\": { \"op\": 2 }, \"syntax\": \"rd, imm\", \"semantics\": \"\" }";
        assertTrue(IsaLoader.parse(machine("little", tInstruction("") + ",\n" + distinct)).ok());
    }

    @Test
    void duplicateSyntaxShapeIsUnreachable() {
        String other = "{ \"mnemonic\": \"T\", \"format\": \"X\", \"fixed\": { \"op\": 2 }, \"syntax\": \"rd, imm\", \"semantics\": \"\" }";
        assertTrue(errors(machine("little", tInstruction("") + ",\n" + other)).stream().anyMatch(d -> d.message().contains("same shape")));
    }

    @Test
    void syntaxMustCoverFreeFields() {
        String j = OK.replace("\"syntax\": \"rd, imm\"", "\"syntax\": \"rd\"");
        expect(j, "\"syntax\": \"rd\"", 10, "field 'imm' is neither fixed nor in the syntax");
        String twice = OK.replace("\"syntax\": \"rd, imm\"", "\"syntax\": \"rd, imm, imm\"");
        expect(twice, "\"rd, imm, imm\"", "appears 2 times");
    }

    @Test
    void unknownNameInSemanticsPointsIntoTheString() {
        String j = machine("little", tInstruction("R[rd] = Q + 1;"));
        expect(j, "Q + 1", "unknown name 'Q'");
    }

    @Test
    void widthErrorsInSemantics() {
        String j = machine("little", tInstruction("R[rd] = cat(R[rd], R[rd]);"));
        expect(j, "R[rd] = cat", "cannot assign a 32-bit value to 16-bit");
        String cond = machine("little", tInstruction("if (R[rd]) { halt; }"));
        expect(cond, "R[rd]) {", "if condition must be 1 bit");
        String slice = machine("little", tInstruction("Z = R[rd][16];"));
        expect(slice, "[16]", "outside the 16-bit value");
        String addr = machine("little", tInstruction("R[rd] = M[cat(R[rd], R[rd])];"));
        expect(addr, "cat(R[rd], R[rd])]", "address expression is 32 bits");
        String lit = machine("little", tInstruction("Z = 2;"));
        expect(lit, "Z = 2", "cannot assign a 2-bit value to 1-bit flag Z");
    }

    @Test
    void semanticErrorsOfOtherKinds() {
        expect(machine("little", tInstruction("imm = 1;")), "imm = 1", "cannot assign to instruction field");
        expect(machine("little", tInstruction("R[rd] = R[16];")), "16];", "register index 16 out of range");
        expect(machine("little", tInstruction("R[rd] = frob(1);")), "frob", "unknown function");
        expect(machine("little", tInstruction("R[rd] = 1")), "R[rd] = 1\"", 9, "expected ';' but found end of input");
        expect(machine("little", tInstruction("let x = 1; let x = 2;")), "x = 2", "already defined");
        expect(machine("little", tInstruction("Z = 1 < 2 < 3;")), "< 3", "cannot be chained");
    }

    @Test
    void microcodeRules() {
        String both = "{ \"mnemonic\": \"T\", \"format\": \"X\", \"fixed\": { \"op\": 1 }, \"syntax\": \"rd, imm\", \"micro\": [\"R[rd] = 1;\"], \"cycles\": 3 }";
        expect(machine("little", both), "\"cycles\": 3", 10, "one cycle per micro-op");
        String empty = "{ \"mnemonic\": \"T\", \"format\": \"X\", \"fixed\": { \"op\": 1 }, \"syntax\": \"rd, imm\", \"micro\": [] }";
        expect(machine("little", empty), "[] }", "non-empty array");
        String bad = "{ \"mnemonic\": \"T\", \"format\": \"X\", \"fixed\": { \"op\": 1 }, \"syntax\": \"rd, imm\", \"micro\": [\"R[rd] = 1;\", \"R[rd] = nope;\"] }";
        expect(machine("little", bad), "nope", "unknown name 'nope'");
    }

    @Test
    void namesMustBeUniqueAndNotReserved() {
        String j = OK.replace("\"name\": \"SP\"", "\"name\": \"PC\"");
        assertTrue(errors(j).stream().anyMatch(d -> d.message().contains("'PC' is already defined")));
        String reserved = OK.replace("\"name\": \"SP\"", "\"name\": \"halt\"");
        assertTrue(errors(reserved).stream().anyMatch(d -> d.message().contains("reserved word")));
        String fieldClash = OK.replace("\"name\": \"imm\"", "\"name\": \"Z\"").replace("rd, imm", "rd, Z").replace("+ imm", "+ 1");
        assertTrue(errors(fieldClash).stream().anyMatch(d -> d.message().contains("same name as a register or flag")));
    }

    @Test
    void loadThrowsWithAllDiagnostics() {
        IsaException e = assertThrows(IsaException.class, () -> IsaLoader.load("{}"));
        assertTrue(e.diagnostics().size() >= 5, e.diagnostics().toString());
        assertTrue(e.getMessage().startsWith("1:1: error:"), e.getMessage());
    }
}
