// errtest: calls system calls with bad arguments and checks the error each one returns, then checks
// a few successful calls (sleep, yield, time, sbrk through malloc).

int failures;
int checks;

void expect(const char* what, int got, int want) {
    checks++;
    if (got == want) {
        printf("ok   %-34s %d\n", what, got);
    } else {
        printf("FAIL %-34s got %d, want %d\n", what, got, want);
        failures++;
    }
}

int main(int argc, char** argv) {
    char buf[16];
    char longname[80];
    memset(longname, 'x', 79);
    longname[79] = 0;
    expect("write to a bad fd", write(7, "x", 1), -9);
    expect("write from kernel memory", write(1, (char*)0x80100000, 4), -14);
    expect("write from an unmapped address", write(1, (char*)0x00F00000, 4), -14);
    expect("write with a negative length", write(1, "x", -1), -22);
    expect("open a missing file", open("no-such-file", 0), -2);
    expect("open with a bad path pointer", open((char*)0x80000000, 0), -14);
    expect("open with a too long name", open(longname, 0), -36);
    expect("close a bad fd", close(42), -9);
    expect("close a closed fd", close(5), -9);
    int fd = open("readme.txt", 0);
    expect("read-only file refuses writes", write(fd, "x", 1), -9);
    expect("read into kernel memory", read(fd, (char*)0x80100000, 4), -14);
    expect("read into read-only code", read(fd, (char*)main, 4), -14);
    expect("read still works afterwards", read(fd, buf, 4), 4);
    close(fd);
    expect("spawn a missing program", spawn("no-such-program", null), -2);
    expect("spawn a text file", spawn("readme.txt", null), -8);
    expect("wait without children", wait(-1, null, 0), -10);
    expect("sbrk beyond the limit", (int)sbrk(0x10000000), -12);
    expect("sbrk below the heap start", (int)sbrk(-0x100000), -12);
    expect("unknown system call", syscall(99, 0, 0, 0), -38);
    expect("input events without the display", input_event(0), -1);
    expect("unlink a missing file", unlink("no-such-file"), -2);
    expect("readdir with a negative index", readdir(-1, null), -22);
    expect("procinfo for a bad slot", procinfo(99, null), -22);
    expect("kill a missing process", kill(999), -3);
    expect("kill init", kill(1), -1);
    // Files are contiguous: once another file follows it, a file cannot grow into a new sector.
    char block[600];
    memset(block, 'z', 600);
    int a = open("grow-a.tmp", O_WRITE | O_CREATE | O_TRUNC);
    expect("write 600 bytes to a new file", write(a, block, 600), 600);
    int b = open("grow-b.tmp", O_WRITE | O_CREATE | O_TRUNC);
    expect("write to a second file", write(b, "b", 1), 1);
    expect("append up to the end of the sector", write(a, block, 424), 424);
    expect("grow past the last sector", write(a, block, 1), -28);
    expect("open a file twice with O_TRUNC", open("grow-b.tmp", O_WRITE | O_TRUNC), -16);
    expect("unlink an open file", unlink("grow-b.tmp"), -16);
    close(a);
    close(b);
    expect("unlink a closed file", unlink("grow-a.tmp"), 0);
    expect("unlink the second file", unlink("grow-b.tmp"), 0);
    while (open("readme.txt", 0) >= 0) { }
    expect("open until the fd table is full", open("readme.txt", 0), -24);
    uint t0 = cycles();
    expect("sleep 20 ms", sleep(20), 0);
    expect("sleep lasted at least 20 ms", cycles() - t0 >= 200000, 1);
    expect("yield", yield(), 0);
    expect("time from the RTC", time() >= 0, 1);
    char* big = malloc(100000);
    expect("malloc 100000 bytes", big != null, 1);
    memset(big, 7, 100000);
    free(big);
    char* again = malloc(50000);
    expect("malloc reuses freed memory", again == big, 1);
    printf("errtest: %d checks, %d failures\n", checks, failures);
    return failures;
}
