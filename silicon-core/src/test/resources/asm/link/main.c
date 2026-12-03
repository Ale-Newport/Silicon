/* Linker fixture: a freestanding program that checks its own relocations at run time.
 * main() returns 0 when every check passes, otherwise a bit mask of the failed checks. */
extern int counter;
extern const char greeting[];
extern long long big;
extern int weak_missing __attribute__((weak));
int add(int a, int b);
int classify(int x);
int aligned_fn(void);
extern const int aligned_span;

/* Overridden by the strong definition in lib.c. */
int __attribute__((weak)) hook(int x) { return x + 1; }

int (*const ops[])(int, int) = {add, 0};
const char *msg = greeting;
static int scratch[16];
int tentative __attribute__((common)); /* a common symbol */

int main(void) {
    volatile int three = 3, nine = 9;
    int fails = 0;
    if (add(2, 3) != 5) fails |= 1;
    if (counter != 6) fails |= 2;
    if (greeting[0] != 'h' || msg[4] != 'o') fails |= 4;
    if (hook(10) != 20) fails |= 8;
    if (classify(three) != 41 || classify(nine) != -1) fails |= 16;
    for (int i = 0; i < 16; i++) scratch[i] = i * i;
    if (scratch[15] != 225 || tentative != 0) fails |= 32;
    if (big != 0x1122334455667788LL) fails |= 64;
    if (ops[0](7, 8) != 15 || ops[1] != 0) fails |= 128;
    if (&weak_missing != 0) fails |= 256;
    if (aligned_fn() != 42 || aligned_span != 32) fails |= 512;
    return fails;
}
