package io.github.alenewport.silicon.cc;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Generates random, always-terminating SiliconC programs free of undefined behaviour (division by
 * zero, overflow and over-wide shifts are all defined in SiliconC), for differential testing.
 */
final class ProgramGen {
    private static final String[] BIN = {"+", "-", "*", "/", "%", "&", "|", "^", "<<", ">>", "<", "<=", ">", ">=", "==", "!=", "&&", "||"};
    private static final String[] LITS = {"0", "1", "2", "3", "7", "-1", "31", "32", "255", "256", "-2147483647 - 1", "2147483647", "0x55AA", "1000", "16", "-8"};
    private static final String[] CMP_ASSIGN = {"+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "<<=", ">>="};

    private final Random r;
    private final StringBuilder sb = new StringBuilder();
    private final List<String> readable = new ArrayList<>(List.of("a", "b", "c", "d", "(int)u", "(int)v", "ch", "fl", "g[1]", "arr[3]"));
    private int loops, counter, loopDepth;

    private ProgramGen(long seed) { r = new Random(seed); }

    static String generate(long seed) { return new ProgramGen(seed).program(); }

    private String program() {
        sb.append("int g[4] = {").append(lit()).append(", ").append(lit()).append(", ").append(lit()).append("};\n");
        sb.append("char gs[] = \"silicon\";\n");
        sb.append("int h(int x, int y) { return ").append(exprOver(3, List.of("x", "y"))).append("; }\n");
        sb.append("uint hu(uint x) { return x * 2654435761u >> 7; }\n");
        sb.append("int main() {\n");
        sb.append("  int a = ").append(lit()).append(", b = ").append(lit()).append(", c = 0, d = ").append(lit()).append(";\n");
        sb.append("  uint u = ").append(lit()).append(", v = 3u;\n  char ch = 'x';\n  bool fl = true;\n  int arr[8];\n");
        sb.append("  for (int k = 0; k < 8; k++) arr[k] = k * k;\n");
        stmts(2, 6);
        sb.append("  int hash = a ^ b * 3 ^ c * 5 ^ d * 7 ^ (int)u * 11 ^ (int)v * 13 ^ ch * 17 ^ fl * 19;\n");
        sb.append("  for (int k = 0; k < 8; k++) hash = hash * 31 + arr[k];\n");
        sb.append("  for (int k = 0; k < 4; k++) hash = hash * 31 + g[k];\n");
        sb.append("  return hash;\n}\n");
        return sb.toString();
    }

    private String lit() { return LITS[r.nextInt(LITS.length)]; }

    private String expr(int depth) { return exprOver(depth, readable); }

    private String exprOver(int depth, List<String> vars) {
        int k = depth <= 0 ? r.nextInt(2) : r.nextInt(12);
        return switch (k) {
            case 0 -> lit();
            case 1 -> vars.get(r.nextInt(vars.size()));
            case 2 -> "(" + new String[]{"-", "~", "!"}[r.nextInt(3)] + " " + exprOver(depth - 1, vars) + ")";
            case 3 -> "(" + exprOver(depth - 1, vars) + " ? " + exprOver(depth - 1, vars) + " : " + exprOver(depth - 1, vars) + ")";
            case 4 -> "(int)(" + new String[]{"char", "uint", "bool"}[r.nextInt(3)] + ")(" + exprOver(depth - 1, vars) + ")";
            case 5 -> "(int)((uint)" + exprOver(depth - 1, vars) + " " + new String[]{">>", "/", "%", "<"}[r.nextInt(4)] + " (uint)" + exprOver(depth - 1, vars) + ")";
            case 6 -> vars == readable ? "h(" + exprOver(depth - 1, vars) + ", " + exprOver(depth - 1, vars) + ")" : lit();
            case 7 -> vars == readable ? "arr[(" + exprOver(depth - 1, vars) + ") & 7]" : lit();
            case 8 -> vars == readable ? "gs[(" + exprOver(depth - 1, vars) + ") & 7]" : lit();
            default -> "(" + exprOver(depth - 1, vars) + " " + BIN[r.nextInt(BIN.length)] + " " + exprOver(depth - 1, vars) + ")";
        };
    }

    private String target() {
        return switch (r.nextInt(9)) {
            case 0 -> "u";
            case 1 -> "ch";
            case 2 -> "fl";
            case 3 -> "arr[(" + expr(1) + ") & 7]";
            case 4 -> "g[(" + expr(1) + ") & 3]";
            default -> String.valueOf("abcd".charAt(r.nextInt(4)));
        };
    }

    private void stmts(int depth, int n) {
        for (int k = r.nextInt(n) + 1; k > 0; k--) stmt(depth);
    }

    private void stmt(int depth) {
        int k = depth <= 0 ? r.nextInt(4) : r.nextInt(11);
        switch (k) {
            case 0 -> sb.append(target()).append(" = ").append(expr(3)).append(";\n");
            case 1 -> sb.append(target()).append(" ").append(CMP_ASSIGN[r.nextInt(CMP_ASSIGN.length)]).append(" ").append(expr(2)).append(";\n");
            case 2 -> sb.append(new String[]{"++", "--"}[r.nextInt(2)]).append(target()).append(";\n");
            case 3 -> sb.append(target()).append(" = ").append(target()).append(r.nextBoolean() ? "++" : "--").append(" + ").append(expr(1)).append(";\n");
            case 4, 5 -> {
                sb.append("if (").append(expr(2)).append(") {\n");
                stmts(depth - 1, 3);
                if (r.nextBoolean()) {
                    sb.append("} else {\n");
                    stmts(depth - 1, 3);
                }
                sb.append("}\n");
            }
            case 6 -> {
                String i = "i" + loops++;
                sb.append("for (int ").append(i).append(" = 0; ").append(i).append(" < ").append(r.nextInt(5)).append("; ").append(i).append("++) {\n");
                loopBody(depth, i);
            }
            case 7 -> {
                String w = "w" + loops++;
                sb.append("int ").append(w).append(" = ").append(r.nextInt(5)).append(";\nwhile (").append(w).append("-- > 0) {\n");
                loopBody(depth, w);
            }
            case 8 -> {
                String w = "dw" + loops++;
                sb.append("int ").append(w).append(" = ").append(r.nextInt(4)).append(";\ndo {\n");
                loopDepth++;
                stmts(depth - 1, 3);
                loopDepth--;
                sb.append("} while (").append(w).append("-- > 0);\n");
            }
            case 9 -> {
                sb.append("switch ((").append(expr(2)).append(") & 3) {\ncase 0:\n");
                stmts(depth - 1, 2);
                sb.append("break;\ncase 1:\n");
                stmts(depth - 1, 2);
                sb.append("case 2: c += ").append(counter++).append(";\nbreak;\ndefault:\n");
                stmts(depth - 1, 2);
                sb.append("}\n");
            }
            default -> {
                if (loopDepth > 0) sb.append("if (").append(expr(1)).append(") ").append(r.nextBoolean() ? "break" : "continue").append(";\n");
                else sb.append("d ^= ").append(expr(2)).append(";\n");
            }
        }
    }

    private void loopBody(int depth, String var) {
        readable.add(var);
        loopDepth++;
        stmts(depth - 1, 4);
        loopDepth--;
        readable.remove(var);
        sb.append("}\n");
    }
}
