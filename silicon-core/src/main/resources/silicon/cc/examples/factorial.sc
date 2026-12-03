// Recursive factorial. main returns 12! = 479001600 (the largest factorial that fits in int).

int factorial(int n) {
    if (n <= 1) return 1;
    return n * factorial(n - 1);
}

int main() {
    if (factorial(0) != 1 || factorial(5) != 120) return -1;
    return factorial(12);
}
