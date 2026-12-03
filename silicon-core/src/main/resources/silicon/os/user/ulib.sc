// SiliconOS user library: system call wrappers, stdio-style output, malloc and small helpers.
// Every user program is compiled together with this file, lib/string.sc, lib/fmt.sc and
// os/lib/heap.sc, and linked with crt0.s.

extern int syscall(int n, int a, int b, int c);
extern uint cycles(void);

const int O_WRITE = 1;
const int O_CREATE = 2;
const int O_TRUNC = 4;
const int O_APPEND = 8;
const int WNOHANG = 1;

struct dirent {
    char name[48];
    uint size;
    uint flags;
};

struct procinfo {
    int pid;
    int ppid;
    int state;
    int pages;
    char name[16];
};

void exit(int code) {
    flush();
    syscall(0, code, 0, 0);
    while (1) { }
}
int write(int fd, const void* buf, int n) { return syscall(1, fd, (int)buf, n); }
int read(int fd, void* buf, int n) {
    flush();
    return syscall(2, fd, (int)buf, n);
}
int open(const char* path, int flags) { return syscall(3, (int)path, flags, 0); }
int close(int fd) { return syscall(4, fd, 0, 0); }
int readdir(int n, struct dirent* d) { return syscall(5, n, (int)d, 0); }
int spawn(const char* path, char** argv) {
    flush();
    return syscall(6, (int)path, (int)argv, 0);
}
int wait(int pid, int* status, int flags) {
    flush();
    return syscall(7, pid, (int)status, flags);
}
int getpid() { return syscall(8, 0, 0, 0); }
void* sbrk(int incr) { return (void*)syscall(9, incr, 0, 0); }
int yield() { return syscall(10, 0, 0, 0); }
int sleep(int ms) {
    flush();
    return syscall(11, ms, 0, 0);
}
int time() { return syscall(12, 0, 0, 0); }
uint* fb_map() { return (uint*)syscall(13, 0, 0, 0); }
int input_event(int block) {
    flush();
    return syscall(14, block, 0, 0);
}
int procinfo(int slot, struct procinfo* out) { return syscall(15, slot, (int)out, 0); }
int unlink(const char* path) { return syscall(16, (int)path, 0, 0); }
int kill(int pid) { return syscall(17, pid, 0, 0); }

// ---- output: printf and friends buffer stdout; the buffer is flushed at '\n', when full and
// before any call that may block or end the process ----

char out_buf[256];
int out_len;

void flush() {
    if (out_len > 0) write(1, out_buf, out_len);
    out_len = 0;
}

int putchar(int c) {
    out_buf[out_len++] = (char)c;
    if (c == '\n' || out_len == 256) flush();
    return c;
}

int puts(const char* s) {
    while (*s) putchar(*s++);
    putchar('\n');
    return 0;
}

int printf(const char* fmt, ...) { return fmt_vprintf(putchar, fmt, va_start()); }

// ---- memory ----

struct heap uheap;
bool uheap_ready;

uint uheap_grow(uint bytes) {
    int old = (int)sbrk((int)bytes);
    return old < 0 ? 0 : (uint)old;
}

void* malloc(uint n) {
    if (!uheap_ready) {
        uint start = (uint)sbrk(0);
        heap_init(&uheap, start, 0, uheap_grow);
        uheap_ready = true;
    }
    return heap_alloc(&uheap, n);
}

void free(void* p) { heap_free(&uheap, p); }

// ---- misc ----

int atoi(const char* s) {
    int sign = 1, v = 0;
    if (*s == '-') { sign = -1; s++; }
    while (*s >= '0' && *s <= '9') v = v * 10 + (*s++ - '0');
    return sign * v;
}

const char* strerror(int e) {
    if (e < 0) e = -e;
    if (e == 1) return "operation not permitted";
    if (e == 2) return "no such file";
    if (e == 3) return "no such process";
    if (e == 5) return "I/O error";
    if (e == 7) return "argument list too long";
    if (e == 8) return "not an executable";
    if (e == 9) return "bad file descriptor";
    if (e == 10) return "no child processes";
    if (e == 11) return "too many processes";
    if (e == 12) return "out of memory";
    if (e == 14) return "bad address";
    if (e == 16) return "busy";
    if (e == 22) return "invalid argument";
    if (e == 23) return "file table full";
    if (e == 24) return "too many open files";
    if (e == 28) return "no space left on disk";
    if (e == 36) return "name too long";
    if (e == 38) return "no such system call";
    return "unknown error";
}

// A small deterministic pseudo-random generator (32-bit LCG) for demos and benchmarks.
uint rand_state = 12345;
uint rand_next() {
    rand_state = rand_state * 1103515245u + 12345u;
    return rand_state >> 8;
}
