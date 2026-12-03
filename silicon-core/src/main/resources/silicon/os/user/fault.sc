// fault MODE: deliberately misbehaves to show that the kernel isolates processes. Each mode ends
// with the kernel killing this process; the shell and the kernel keep running.
//   kernel   read kernel memory (0x8010_0000)      mmio     write the UART register directly
//   null     write through a null pointer           code     overwrite our own (read-only) code
//   stack    unbounded recursion into the guard page illegal  execute an illegal instruction

extern void fault_illegal(void);
asm(".globl fault_illegal\nfault_illegal:\n  .word 0\n  ret");

int depth(int n) {
    char pad[256];
    pad[0] = (char)n;
    return depth(n + 1) + pad[0];
}

int main(int argc, char** argv) {
    if (argc < 2) {
        printf("usage: fault kernel|null|code|stack|illegal|mmio\n");
        return 1;
    }
    char* m = argv[1];
    printf("fault: trying '%s'\n", m);
    flush();
    if (strcmp(m, "kernel") == 0) printf("read %x\n", *(volatile uint*)0x80100000);
    else if (strcmp(m, "null") == 0) *(volatile uint*)0 = 1;
    else if (strcmp(m, "code") == 0) *(volatile uint*)main = 0;
    else if (strcmp(m, "stack") == 0) depth(0);
    else if (strcmp(m, "illegal") == 0) fault_illegal();
    else if (strcmp(m, "mmio") == 0) *(volatile char*)0x10000000 = 'X';
    else {
        printf("fault: unknown mode\n");
        return 1;
    }
    printf("fault: survived?!\n");
    return 0;
}
