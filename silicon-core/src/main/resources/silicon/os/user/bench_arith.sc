// bench_arith: integer arithmetic (add, shift, multiply, divide). Self-checks: the total number of
// Collatz steps for 1..1500 (95708), gcd(a,b) * lcm(a,b) == a * b, and integer square roots.

uint gcd(uint a, uint b) {
    while (b != 0) {
        uint t = a % b;
        a = b;
        b = t;
    }
    return a;
}

uint isqrt(uint n) {
    if (n < 2) return n;
    uint x = n / 2 + 1, y = (x + n / x) / 2;
    while (y < x) {
        x = y;
        y = (x + n / x) / 2;
    }
    return x;
}

int main() {
    uint start = cycles();
    bool ok = true;
    uint steps = 0;
    for (uint n = 1; n <= 1500; n++) {
        uint x = n;
        while (x != 1) {
            x = (x & 1) ? 3 * x + 1 : x >> 1;
            steps++;
        }
    }
    if (steps != 95708) ok = false;
    for (uint i = 0; i < 400; i++) {
        uint a = rand_next() % 40000 + 1, b = rand_next() % 40000 + 1;
        uint g = gcd(a, b);
        if (a % g != 0 || b % g != 0 || g * (a / g * b) != a * b || gcd(a / g, b / g) != 1) ok = false;
    }
    for (uint n = 0; n < 3000; n += 7) {
        uint r = isqrt(n * 1000);
        if (r * r > n * 1000 || (r + 1) * (r + 1) <= n * 1000) ok = false;
    }
    uint elapsed = cycles() - start;
    printf("bench arith:    %s %8u cycles (collatz steps %u)\n", ok ? "ok    " : "FAILED", elapsed, steps);
    return ok ? 0 : 1;
}
