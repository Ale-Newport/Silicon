/* Linker fixture: definitions used by main.c. */
int counter = 5;
const char greeting[] = "hello";
long long big = 0x1122334455667788LL;

int add(int a, int b) {
    counter++;
    return a + b;
}

/* Strong definition: wins over the weak one in main.c. */
int hook(int x) { return x * 2; }

/* Dense switch: compiled to a jump table in .rodata. */
int classify(int x) {
    switch (x) {
    case 0: return 10;
    case 1: return 22;
    case 2: return 37;
    case 3: return 41;
    case 4: return 59;
    case 5: return 63;
    case 6: return 70;
    case 7: return 88;
    default: return -1;
    }
}
