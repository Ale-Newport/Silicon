package io.github.alenewport.silicon.cc;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.stream.Collectors;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.StringLength;
import org.junit.jupiter.api.Test;

class FrontEndTest {
    private static List<Token> lex(String s) {
        Diagnostics d = new Diagnostics();
        List<Token> t = Lexer.lex(new Source("t.sc", s), d);
        assertFalse(d.hasErrors(), d.list().toString());
        return t;
    }

    private static List<Diagnostic> check(String src) { return SiliconC.check(List.of(new Source("t.sc", src))); }

    private static String errors(String src) {
        return check(src).stream().filter(Diagnostic::isError).map(Diagnostic::toString).collect(Collectors.joining("\n"));
    }

    private static void ok(String src) {
        List<Diagnostic> d = check(src).stream().filter(Diagnostic::isError).toList();
        assertTrue(d.isEmpty(), d.toString());
    }

    private static void err(String src, String fragment) {
        String e = errors(src);
        assertTrue(e.contains(fragment), "expected error containing '" + fragment + "' but got:\n" + e);
    }

    @Test
    void lexesLiteralsAndEscapes() {
        List<Token> t = lex("x 0x1F 0b101 42u 4000000000 'a' '\\n' '\\x41' \"a\\tb\\0\" <<= -> ...");
        assertEquals(Token.Kind.IDENT, t.get(0).kind());
        assertEquals(31, t.get(1).value());
        assertEquals(5, t.get(2).value());
        assertTrue(t.get(3).unsigned());
        assertTrue(t.get(4).unsigned());
        assertEquals(4000000000L, t.get(4).value());
        assertEquals('a', t.get(5).value());
        assertEquals('\n', t.get(6).value());
        assertEquals(0x41, t.get(7).value());
        assertEquals("a\tb\0", t.get(8).text());
        assertEquals("<<=", t.get(9).text());
        assertEquals("->", t.get(10).text());
        assertEquals("...", t.get(11).text());
        assertEquals(Token.Kind.EOF, t.get(12).kind());
    }

    @Test
    void lexerTracksPositionsAcrossComments() {
        List<Token> t = lex("/* a\n b */ x // c\n  y");
        assertEquals(new Pos("t.sc", 2, 7), t.get(0).pos());
        assertEquals(new Pos("t.sc", 3, 3), t.get(1).pos());
    }

    @Test
    void lexerReportsBadInput() {
        err("int x = 0x100000000;", "does not fit in 32 bits");
        err("int x = 1; /* open", "unterminated comment");
        err("char* s = \"abc;", "unterminated string literal");
        err("int x = 1 @ 2;", "unexpected character '@'");
        err("char c = '\\q';", "unknown escape sequence");
        err("int x = 017;", "octal constants are not supported");
        err("char c = 'ab';", "exactly one byte");
    }

    @Test
    void reportsSeveralSyntaxErrorsWithPositions() {
        String src = """
                int f() {
                    int x = ;
                    x = 3
                    return x;
                }
                int g( { }
                int h() { return 1; }
                int k() { return h() + ; }
                """;
        List<Diagnostic> d = check(src).stream().filter(Diagnostic::isError).toList();
        assertTrue(d.size() >= 3, d.toString());
        assertEquals("t.sc:2:13: error: expected an expression but found ';'", d.get(0).toString());
        assertEquals(new Pos("t.sc", 4, 5), d.get(1).pos());
        assertTrue(d.stream().anyMatch(x -> x.pos().line() == 8), d.toString());
    }

    @Test
    void deepNestingIsAnErrorNotACrash() {
        err("int f() { return " + "(".repeat(5000) + "1" + ")".repeat(5000) + "; }", "nesting too deep");
        err("int f() { " + "{".repeat(5000) + "}".repeat(5000) + " }", "nesting too deep");
        err("int f() { return " + "-".repeat(5000) + "1; }", "nesting too deep");
        err("int f() { int x = 1; return x" + "+x".repeat(5000) + "; }", "nesting too deep");
        err("int f() { int x = 1; return x" + "++".repeat(50000) + "; }", "nesting too deep");
    }

    @Property(tries = 300)
    void garbageInputNeverCrashesOrHangs(@ForAll @StringLength(max = 200) String s) {
        check(s);
        check("int f() { " + s + " }");
    }

    @Property(tries = 200)
    void tokenSoupNeverCrashes(@ForAll("soup") String s) { check(s); }

    @net.jqwik.api.Provide
    net.jqwik.api.Arbitrary<String> soup() {
        String[] toks = {"int", "char", "struct", "S", "{", "}", "(", ")", "[", "]", ";", ",", "*", "x", "1", "=", "if",
            "else", "while", "for", "return", "+", "->", ".", "case", "switch", ":", "?", "\"s\"", "typedef", "void", "..."};
        return net.jqwik.api.Arbitraries.of(toks).list().ofMaxSize(60).map(l -> String.join(" ", l));
    }

    @Test
    void resolvesDeclaratorsAndSizes() {
        ok("""
                struct P { char c; int x; };
                struct N { struct N* next; int v[3]; };
                typedef int (*handler)(int, char*);
                int (*table[4])(int, char*);
                handler one;
                int m[3][5];
                const int A = sizeof(struct P);
                const int B = sizeof(struct N);
                const int C = sizeof(table);
                const int D = sizeof(m) / sizeof(m[0]);
                int check_a[A == 8 ? 1 : -1];
                int check_b[B == 16 ? 1 : -1];
                int check_c[C == 16 ? 1 : -1];
                int check_d[D == 3 ? 1 : -1];
                int f(int a, char* b) { table[0] = f; one = table[0]; return one(a, b) + (*one)(a, b); }
                """);
        err("int a[-1];", "invalid array length");
    }

    @Test
    void reportsTypeErrors() {
        err("int f() { return y; }", "undeclared identifier 'y'");
        err("int f() { int* p = 5; return 0; }", "integer to pointer conversion in initializer requires an explicit cast");
        err("int f() { char* p; int* q = p; return 0; }", "incompatible pointer types");
        err("int f() { int x; x + 1 = 2; return 0; }", "not assignable");
        err("const int K = 3; void f() { K = 4; }", "target is const");
        err("int f(int x) { if (x) return 1; }", "without a return");
        err("void f() { break; }", "'break' outside a loop or switch");
        err("void f(int x) { switch (x) { case 1: case 1: break; } }", "duplicate case value 1");
        err("int g(int a) { return a; } int f() { return g(1, 2); }", "wrong number of arguments");
        err("struct S { int a; }; int f(struct S* s) { return s->b; }", "has no field 'b'");
        err("struct Q { int v; }; struct Q q; int* p = &q.nofield;", "has no field 'nofield'");
        err("struct S { int a; }; int f(struct S s) { return 0; }", "pass a pointer");
        err("int x; int x;", "redefinition of 'x'");
        err("int f(); char f() { return 1; }", "conflicting types");
        err("int f() { int a[2]; int b[2]; a = b; return 0; }", "arrays are not assignable");
        err("void f() { int x = 1; x(); }", "not a function");
        err("int g = 1; int h = g;", "not a constant");
        err("void f() { int* p; int* q; p = p + q; }", "invalid operands to +");
        err("void f() { void* p; *p; }", "void pointer");
        err("void f(int x) { if (x) { case 3: ; } }", "directly inside a switch");
        err("int f() { return va_start(); }", "outside a variadic function");
    }

    @Test
    void acceptsValidPrograms() {
        ok("""
                struct node { int v; struct node* next; };
                extern int putc(int c);
                char msg[] = "hi";
                char* names[] = {"a", "bc"};
                int prims[] = {2, 3, 5, 7};
                struct node n2 = {2, 0};
                struct node n1 = {1, &n2};
                int* pp = &prims[2];
                int (*fptr)(int) = putc;
                int sum(int n, ...) { uint* ap = va_start(); int s = 0; while (n--) s += (int)*ap++; return s; }
                int loop() { while (1) { } }
                int sw(int x) { switch (x) { case 1: return 1; default: return 2; } }
                int main() {
                    volatile uint* uart = (volatile uint*)0x10000000;
                    *uart = 'A';
                    for (int i = 0, j = 10; i < j; i++, j--) prims[i % 4] += j;
                    struct node* p = &n1;
                    int t = 0;
                    do { t += p->v; p = p->next; } while (p != null);
                    return t + sum(3, 1, 2, 3) + (msg[0] == 'h' ? 1 : 0) + sizeof(names) + (int)(uint)-1;
                }
                """);
    }

    @Test
    void warnsAboutUnusedVariables() {
        List<Diagnostic> d = check("int f() { int unused = 1; return 0; }");
        assertEquals(1, d.size());
        assertEquals("t.sc:1:15: warning: unused variable 'unused'", d.getFirst().toString());
    }

    @Test
    void stopsAfterTooManyErrors() {
        List<Diagnostic> d = check("void f() {" + " x;".repeat(200) + "}");
        assertEquals(Diagnostics.MAX_ERRORS + 1, d.size());
    }
}
