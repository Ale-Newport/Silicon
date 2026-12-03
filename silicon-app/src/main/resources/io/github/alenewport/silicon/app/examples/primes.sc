// Prime numbers below 100, by trial division.
extern int putchar(int c);

void print_int(int n) {
    if (n >= 10) print_int(n / 10);
    putchar('0' + n % 10);
}

bool is_prime(int n) {
    if (n < 2) return false;
    for (int d = 2; d * d <= n; d++)
        if (n % d == 0) return false;
    return true;
}

int main() {
    int count = 0;
    for (int n = 2; n < 100; n++) {
        if (is_prime(n)) {
            print_int(n);
            putchar(' ');
            count++;
        }
    }
    putchar('\n');
    return count;   // the exit code: 25 primes
}
