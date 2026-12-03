// Fibonacci numbers, iteratively and recursively. main returns fib(24) = 46368.

extern int putchar(int c);

int fib_rec(int n) { return n < 2 ? n : fib_rec(n - 1) + fib_rec(n - 2); }

int fib_iter(int n) {
    int a = 0, b = 1;
    for (int i = 0; i < n; i++) {
        int t = a + b;
        a = b;
        b = t;
    }
    return a;
}

void print_uint(uint v) {
    if (v >= 10) print_uint(v / 10);
    putchar('0' + (int)(v % 10));
}

int main() {
    for (int i = 0; i <= 10; i++) {
        print_uint((uint)fib_iter(i));
        putchar(i < 10 ? ' ' : '\n');
    }
    if (fib_rec(18) != fib_iter(18)) return -1;
    return fib_iter(24);
}
