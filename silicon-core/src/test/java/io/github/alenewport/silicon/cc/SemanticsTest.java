package io.github.alenewport.silicon.cc;

import static io.github.alenewport.silicon.cc.Cc.main;
import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.cc.ir.IrInterpreter;
import org.junit.jupiter.api.Test;

/** Program semantics checked with the IR interpreter. */
class SemanticsTest {
    private static int expr(String type, String e) { return main(type + " main() { return " + e + "; }"); }

    @Test
    void arithmeticFollowsRiscVSemantics() {
        assertEquals(-3, expr("int", "-7 / 2"));
        assertEquals(-1, expr("int", "-7 % 2"));
        assertEquals(0x7FFFFFFC, expr("int", "(int)(0xFFFFFFF9u / 2)"));
        assertEquals(-1, expr("int", "5 / 0"));
        assertEquals(5, expr("int", "5 % 0"));
        assertEquals(Integer.MIN_VALUE, expr("int", "(int)0x80000000 / -1"));
        assertEquals(-4, expr("int", "-16 >> 2"));
        assertEquals(0x3FFFFFFC, expr("int", "(int)((uint)-16 >> 2)"));
        assertEquals(1, expr("int", "1 << 32"));
        assertEquals(Integer.MIN_VALUE, expr("int", "0x7FFFFFFF + 1"));
        assertEquals(1, expr("int", "(uint)-1 > 1"));
        assertEquals(0, expr("int", "-1 > 1"));
        assertEquals(1, expr("int", "-1 > 1u"));
        assertEquals(44, expr("int", "(char)300"));
        assertEquals(1, expr("int", "(bool)256"));
        assertEquals(255, expr("char", "-1"));
        assertEquals(7, expr("int", "1 + 2 * 3"));
        assertEquals(1, expr("int", "1 < 2 == 1"));
        assertEquals(6, expr("int", "~-7"));
        assertEquals(1, expr("int", "!0 && !!5"));
    }

    @Test
    void runtimeArithmetic() {
        assertEquals(1, main("""
                int div(int a, int b) { return a / b; }
                uint udiv(uint a, uint b) { return a / b; }
                int shr(int a, int s) { return a >> s; }
                uint ushr(uint a, int s) { return a >> s; }
                int main() {
                    char c = 250; c += 10;
                    bool b = 7;
                    return div(-7, 2) == -3 && div(1, 0) == -1 && udiv(0xFFFFFFFE, 2) == 0x7FFFFFFF
                        && shr(-8, 1) == -4 && ushr(0x80000000, 31) == 1 && shr(1, 33) == 0
                        && c == 4 && b == 1 && (int)b + 1 == 2;
                }
                """));
    }

    @Test
    void controlFlow() {
        assertEquals(55, main("int main() { int s = 0; for (int i = 1; i <= 10; i++) s += i; return s; }"));
        assertEquals(25, main("int main() { int s = 0, i = 0; while (1) { i++; if (i > 9) break; if (i % 2 == 0) continue; s += i; } return s; }"));
        assertEquals(3, main("int main() { int i = 0; do i++; while (i < 3); return i; }"));
        assertEquals(1, main("int main() { int i = 5; do { i++; continue; } while (0); return i == 6; }"));
        assertEquals(42, main("int main() { int x = 0; for (;;) { for (int j = 0; j < 10; j++) { if (j == 2) break; x += 21; } break; } return x; }"));
    }

    @Test
    void switchWithFallthroughAndDefault() {
        String sw = """
                int f(int x) {
                    int r = 0;
                    switch (x) {
                    case 1: r += 1;
                    case 2: r += 10; break;
                    case 'a': return 97;
                    default: r = -1;
                    case 7: r += 100;
                    }
                    return r;
                }
                int main() { return f(1) == 11 && f(2) == 10 && f(97) == 97 && f(5) == 99 && f(7) == 100; }
                """;
        assertEquals(1, main(sw));
        assertEquals(3, main("int main() { int n = 0; for (int i = 0; i < 5; i++) { switch (i) { case 1: continue; case 3: break; default: n++; } } return n; }"));
    }

    @Test
    void shortCircuitAndSideEffectOrder() {
        assertEquals(1, main("""
                int calls;
                int t(int v) { calls = calls * 10 + v; return v; }
                int main() {
                    int a = t(0) && t(1);
                    int b = t(2) || t(3);
                    int c = t(0) ? t(4) : t(5);
                    return a == 0 && b == 1 && c == 5 && calls == 205;
                }
                """));
        assertEquals(12, main("int f(int a, int b) { return a * 10 + b; } int main() { int i = 1; return f(i, ++i); }"));
        assertEquals(1, main("int main() { int i = 1; int j = i++ + i; int k = (i = 7, i + 1); return j == 3 && k == 8; }"));
    }

    @Test
    void pointersAndArrays() {
        assertEquals(1, main("""
                int a[5] = {1, 2, 3};
                int main() {
                    int* p = a;
                    int* q = &a[4];
                    *(p + 3) = 9;
                    p[4] = 10;
                    int sum = 0;
                    for (int* r = a; r < a + 5; r++) sum += *r;
                    char buf[4];
                    char* c = buf;
                    *c++ = 'x'; *c++ = 'y';
                    return sum == 25 && q - p == 4 && (c - buf) == 2 && buf[1] == 'y' && 2[a] == 3 && sizeof(a) == 20;
                }
                """));
        assertEquals(1, main("""
                int m[3][4];
                int main() {
                    for (int i = 0; i < 3; i++) for (int j = 0; j < 4; j++) m[i][j] = i * 10 + j;
                    int* flat = &m[0][0];
                    return m[2][3] == 23 && flat[5] == 11 && sizeof(m[1]) == 16;
                }
                """));
        assertEquals(1, main("""
                int main() {
                    int x = 5;
                    int* p = &x;
                    int** pp = &p;
                    **pp = 6;
                    void* v = p;
                    int* back = v;
                    return x == 6 && *back == 6 && p != null && !(p == null);
                }
                """));
    }

    @Test
    void localInitializersZeroTheRest() {
        assertEquals(1, main("""
                struct S { int a; char b; int c[3]; };
                int main() {
                    int big[40] = {7};
                    char s[8] = "hi";
                    char t[] = "abc";
                    struct S st = {1, 'z'};
                    int z = 0;
                    for (int i = 1; i < 40; i++) z += big[i];
                    return big[0] == 7 && z == 0 && s[1] == 'i' && s[2] == 0 && s[7] == 0 && sizeof(t) == 4
                        && t[3] == 0 && st.b == 'z' && st.c[2] == 0;
                }
                """));
    }

    @Test
    void structs() {
        assertEquals(1, main("""
                struct Point { int x; int y; };
                struct Rect { struct Point min; struct Point max; char tag; };
                struct Rect g = {{1, 2}, {3, 4}, 'r'};
                int area(struct Rect* r) { return (r->max.x - r->min.x) * (r->max.y - r->min.y); }
                int main() {
                    struct Rect r;
                    r = g;
                    r.max.x = 11;
                    struct Point* p = &r.min;
                    p->y = 0;
                    struct Rect copy = r;
                    return area(&r) == 40 && g.max.x == 3 && copy.max.x == 11 && sizeof(struct Rect) == 20 && copy.tag == 'r';
                }
                """));
    }

    @Test
    void globalInitializersWithAddresses() {
        assertEquals(1, main("""
                int vals[] = {10, 20, 30};
                int* second = &vals[1];
                char* greeting = "hello";
                char* words[] = {"ab", "cd", 0};
                struct Pair { char* s; int* p; };
                struct Pair pair = {"xy", vals + 2};
                const int K = 3;
                int arr[K * 2];
                int main() {
                    return *second == 20 && greeting[4] == 'o' && words[1][1] == 'd' && words[2] == null
                        && pair.s[1] == 'y' && *pair.p == 30 && sizeof(arr) == 24;
                }
                """));
    }

    @Test
    void functionPointersAndRecursion() {
        assertEquals(1, main("""
                int add(int a, int b) { return a + b; }
                int mul(int a, int b) { return a * b; }
                int (*ops[2])(int, int) = {add, mul};
                typedef int (*binop)(int, int);
                int apply(binop f, int a, int b) { return f(a, b); }
                int fact(int n) { return n <= 1 ? 1 : n * fact(n - 1); }
                int main() {
                    binop f = &mul;
                    return ops[0](2, 3) == 5 && (*ops[1])(2, 3) == 6 && apply(add, 4, 5) == 9 && f(3, 3) == 9 && fact(10) == 3628800;
                }
                """));
    }

    @Test
    void variadicFunctionsAndManyArguments() {
        assertEquals(1, main("""
                int sum(int n, ...) { uint* ap = va_start(); int s = 0; for (int i = 0; i < n; i++) s += (int)ap[i]; return s; }
                int ten(int a, int b, int c, int d, int e, int f, int g, int h, int i, int j) { return a + 2*b + 3*c + 4*d + 5*e + 6*f + 7*g + 8*h + 9*i + 10*j; }
                int main() { return sum(3, 1, 2, 3) == 6 && sum(10, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1) == 10 && ten(1,1,1,1,1,1,1,1,1,1) == 55; }
                """));
    }

    @Test
    void outputThroughNative() {
        Cc.Outcome o = Cc.run(Cc.ir("""
                extern int putchar(int c);
                void puts(char* s) { while (*s) putchar(*s++); }
                int main() { puts("hi\\n"); return 0; }
                """), "main");
        assertEquals("hi\n", o.out());
    }

    @Test
    void trapsInsteadOfCrashing() {
        assertTrap("int main() { int* p = null; return *p; }", "invalid memory access");
        assertTrap("int main() { while (1) { } }", "step limit");
        assertTrap("int f(int n) { return f(n + 1) + 1; } int main() { return f(0); }", "stack overflow");
        assertTrap("int main() { int (*f)(void) = (int (*)(void))1234; return f(); }", "invalid function pointer");
        assertTrap("extern int missing(); int main() { return missing(); }", "undefined function");
        assertTrap("int main() { asm(\"nop\"); return 0; }", "inline asm");
    }

    private static void assertTrap(String src, String fragment) {
        IrInterpreter.Trap t = assertThrows(IrInterpreter.Trap.class, () -> Cc.run(Cc.ir(src), "main"));
        assertTrue(t.getMessage().contains(fragment), t.getMessage());
        assertTrue(t.getMessage().startsWith("t0.sc:"), t.getMessage());
    }
}
