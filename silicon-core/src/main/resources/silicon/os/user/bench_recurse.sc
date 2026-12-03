// bench_recurse: deep and wide recursion. Self-checks against closed forms: fib(20) = 6765,
// Towers of Hanoi with 14 discs = 2^14 - 1 moves, Ackermann(2, 3) = 2*3 + 3 = 9, and a recursive
// sum 1..1000 (depth 1000) = 500500.

int fib(int n) { return n < 2 ? n : fib(n - 1) + fib(n - 2); }

int hanoi(int n, int from, int to, int via) {
    if (n == 0) return 0;
    return hanoi(n - 1, from, via, to) + 1 + hanoi(n - 1, via, to, from);
}

int ack(int m, int n) {
    if (m == 0) return n + 1;
    if (n == 0) return ack(m - 1, 1);
    return ack(m - 1, ack(m, n - 1));
}

int sum_to(int n) { return n == 0 ? 0 : n + sum_to(n - 1); }

int main() {
    uint start = cycles();
    int f = fib(20), h = hanoi(14, 1, 3, 2), a = ack(2, 3), s = sum_to(1000);
    uint elapsed = cycles() - start;
    bool ok = f == 6765 && h == 16383 && a == 9 && s == 500500;
    printf("bench recurse:  %s %8u cycles (fib %d, hanoi %d, ack %d)\n", ok ? "ok    " : "FAILED", elapsed, f, h, a);
    return ok ? 0 : 1;
}
