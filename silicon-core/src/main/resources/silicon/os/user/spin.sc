// spin CHAR [COUNT]: prints CHAR COUNT times (default 5), busy-computing between prints without
// ever yielding, so only the timer interrupt lets other processes run. Run two in parallel
// ("spin a &" then "spin b") to watch the round-robin scheduler interleave them.

uint spin_sink;

int main(int argc, char** argv) {
    char c = argc > 1 ? argv[1][0] : '.';
    int count = argc > 2 ? atoi(argv[2]) : 5;
    for (int i = 0; i < count; i++) {
        uint x = (uint)i;
        for (int k = 0; k < 20000; k++) x = x * 1664525u + 1013904223u;
        spin_sink = x;
        putchar(c);
        flush();
    }
    return 0;
}
