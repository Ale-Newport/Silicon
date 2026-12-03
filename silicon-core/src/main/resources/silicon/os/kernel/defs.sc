// SiliconOS kernel: shared constants, structures and the assembly helpers of entry.s.
// The kernel is one SiliconC program: kernel/*.sc + lib/string.sc + lib/fmt.sc + os/lib/heap.sc.

// ---- platform (see RiscvComputer) ----
const uint RAM_BASE = 0x80000000;
const uint KERNEL_BASE = 0x80100000;
const uint UART_BASE = 0x10000000;
const uint KBD_BASE = 0x10001000;
const uint MOUSE_BASE = 0x10002000;
const uint DISK_BASE = 0x10003000;
const uint RTC_BASE = 0x10004000;
const uint FB_BASE = 0x20000000;
const uint PLIC_BASE = 0x0C000000;
const int IRQ_UART = 1;
const int IRQ_KBD = 2;
const int IRQ_MOUSE = 3;
const uint TICK_CYCLES = 100000;        // scheduler tick: 10 ms at 10 MHz
const uint CYCLES_PER_MS = 10000;

// ---- memory ----
const uint PAGE = 4096;
const uint KHEAP_SIZE = 0x40000;         // 256 KiB kernel heap after the kernel image
const uint PTE_V = 1;
const uint PTE_R = 2;
const uint PTE_W = 4;
const uint PTE_X = 8;
const uint PTE_U = 16;
const uint PTE_G = 32;
const uint PTE_A = 64;
const uint PTE_D = 128;

// ---- user address space ----
const uint USER_BASE = 0x00010000;       // programs are linked here
const uint USER_IMAGE_END = 0x01000000;  // ELF segments must end below 16 MiB
const uint HEAP_MAX = 0x08000000;        // sbrk limit
const uint USTACK_TOP = 0x0BF00000;
const uint USTACK_SIZE = 0x10000;        // 64 KiB, with an unmapped guard page below
const uint UFB_BASE = 0x50000000;        // where SYS_FBMAP maps the framebuffer
const int MAX_USER_PAGES = 4096;         // 16 MiB per process
const int MAX_ARGS = 16;
const int MAX_ARG_BYTES = 1024;

// ---- processes ----
const int NPROC = 16;
const int NOFILE = 8;
const int NFILE = 32;
const int P_UNUSED = 0;
const int P_RUNNABLE = 1;
const int P_RUNNING = 2;
const int P_BLOCKED = 3;
const int P_SLEEPING = 4;
const int P_ZOMBIE = 5;
const int W_INPUT = 1;     // console input
const int W_EVENT = 2;     // keyboard/mouse event for the framebuffer owner
const int W_CHILD = 3;     // a child exiting

// ---- errors (negative syscall results) ----
const int EPERM = 1;
const int ENOENT = 2;
const int ESRCH = 3;
const int EIO = 5;
const int E2BIG = 7;
const int ENOEXEC = 8;
const int EBADF = 9;
const int ECHILD = 10;
const int EAGAIN = 11;
const int ENOMEM = 12;
const int EFAULT = 14;
const int EBUSY = 16;
const int EINVAL = 22;
const int EMFILE = 24;
const int ENFILE = 23;
const int ENOSPC = 28;
const int ENAMETOOLONG = 36;
const int ENOSYS = 38;
const int RESTART = -1000;  // internal: block and re-execute the ecall when woken

// ---- file system ----
const int NAME_MAX = 47;
const int O_WRITE = 1;
const int O_CREATE = 2;
const int O_TRUNC = 4;
const int O_APPEND = 8;
const int F_CONSOLE = 1;
const int F_FILE = 2;

// On-disk SFS directory entry (64 bytes).
struct dirent_disk {
    char name[48];
    uint start;
    uint size;
    uint flags;
    uint reserved;
};

struct file {
    int type;    // 0 = free, F_CONSOLE, F_FILE
    int refs;
    int ino;     // directory index
    uint off;
    int mode;    // O_* flags given to open
};

// The trap frame comes first: regs[i] is x<i>, pc is sepc (offsets used by entry.s).
struct proc {
    uint regs[32];
    uint pc;
    int pid;
    int ppid;
    int state;
    int wait;           // W_* while P_BLOCKED
    int xstatus;
    uint wake;          // low word of the time CSR to wake at while P_SLEEPING
    uint* pagetable;
    uint heap_base;
    uint brk;
    int pages;          // user pages owned
    struct file* files[NOFILE];
    char name[16];
};

// ---- entry.s ----
extern void trap_entry(void);
extern void trap_return(struct proc* p);
extern int sbi_call(int fn, uint a0, uint a1);
extern uint read_sstatus(void);
extern uint read_scause(void);
extern uint read_sepc(void);
extern uint read_stval(void);
extern uint read_sip(void);
extern void write_sie(uint v);
extern void write_stvec(uint v);
extern void write_scounteren(uint v);
extern void write_satp(uint v);
extern void sfence_vma(void);
extern void cpu_idle(void);
extern void read_time64(uint* out);
extern uint read_time(void);

// ---- SBI ----
void sbi_set_timer(uint lo, uint hi) { sbi_call(0, lo, hi); }
void sbi_shutdown(int code) {
    sbi_call(8, (uint)code, 0);
    while (1) { }
}
