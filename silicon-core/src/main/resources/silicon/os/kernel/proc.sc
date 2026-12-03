// SiliconOS kernel: processes, the ELF program loader and the round-robin scheduler.
//
// The kernel is not preemptible and keeps no per-process kernel stack: a process is completely
// described by its trap frame. A syscall that has to wait (console read, wait for a child, input
// event) marks the process blocked and rewinds its pc to the ecall, so the call runs again from
// the start once the process is woken up.

struct proc* procs[NPROC];
struct proc* cur;
int next_pid = 1;
struct file console_file;

struct proc* proc_by_pid(int pid) {
    for (int i = 0; i < NPROC; i++) if (procs[i] != null && procs[i]->pid == pid) return procs[i];
    return null;
}

void wakeup(int reason) {
    for (int i = 0; i < NPROC; i++) {
        struct proc* p = procs[i];
        if (p != null && p->state == P_BLOCKED && p->wait == reason) p->state = P_RUNNABLE;
    }
}

void proc_free(struct proc* p) {
    for (int i = 0; i < NPROC; i++) if (procs[i] == p) procs[i] = null;
    kfree(p);
}

// ---- ELF loading ----

uint rd16(char* b) { return (uint)b[0] | (uint)b[1] << 8; }
uint rd32(char* b) { return (uint)b[0] | (uint)b[1] << 8 | (uint)b[2] << 16 | (uint)b[3] << 24; }

// Maps and fills the PT_LOAD segments of the ELF file ino into p; returns the entry point or a
// negative error. Every field comes from the disk and is checked before use.
int load_elf(struct proc* p, int ino) {
    char h[52];
    char ph[32];
    char chunk[512];
    uint fsize = dir[ino].size;
    if (fs_read(ino, 0, h, 52) != 52) return -ENOEXEC;
    if (h[0] != 0x7F || h[1] != 'E' || h[2] != 'L' || h[3] != 'F' || h[4] != 1 || h[5] != 1) return -ENOEXEC;
    if (rd16(h + 16) != 2 || rd16(h + 18) != 243 || rd16(h + 42) != 32) return -ENOEXEC;
    uint entry = rd32(h + 24), phoff = rd32(h + 28), phnum = rd16(h + 44);
    if (phnum == 0 || phnum > 16 || phoff > fsize || phnum * 32 > fsize - phoff) return -ENOEXEC;
    uint top = USER_BASE;
    bool entry_ok = false;
    for (uint k = 0; k < phnum; k++) {
        if (fs_read(ino, phoff + k * 32, ph, 32) != 32) return -EIO;
        if (rd32(ph) != 1) continue; // PT_LOAD only
        uint off = rd32(ph + 4), va = rd32(ph + 8), filesz = rd32(ph + 16), memsz = rd32(ph + 20), flags = rd32(ph + 24);
        if (memsz == 0) continue;
        if (va < USER_BASE || memsz > USER_IMAGE_END - va || va > USER_IMAGE_END || filesz > memsz) return -ENOEXEC;
        if (off > fsize || filesz > fsize - off) return -ENOEXEC;
        uint perm = PTE_R;
        if (flags & 2) perm = perm | PTE_W;
        if (flags & 1) perm = perm | PTE_X;
        for (uint a = va & ~(PAGE - 1); a < va + memsz; a += PAGE) {
            int r = vm_map_page(p, a, perm);
            if (r < 0) return r;
        }
        uint done = 0;
        while (done < filesz) {
            uint n = filesz - done;
            if (n > 512) n = 512;
            if (fs_read(ino, off + done, chunk, n) != (int)n) return -EIO;
            vm_poke(p, va + done, chunk, n);
            done += n;
        }
        if ((flags & 1) && entry >= va && entry < va + memsz) entry_ok = true;
        if (va + memsz > top) top = va + memsz;
    }
    if (!entry_ok || (entry & 3) != 0) return -ENOEXEC;
    p->heap_base = (top + PAGE - 1) & ~(PAGE - 1);
    p->brk = p->heap_base;
    return (int)entry;
}

// Maps the stack and copies argv (argc strings in args, packed NUL-terminated) onto it.
int setup_stack(struct proc* p, char* args, int argc, int bytes) {
    for (uint a = USTACK_TOP - USTACK_SIZE; a < USTACK_TOP; a += PAGE) {
        int r = vm_map_page(p, a, PTE_R | PTE_W);
        if (r < 0) return r;
    }
    uint strs = (USTACK_TOP - (uint)bytes) & ~3u;
    vm_poke(p, strs, args, (uint)bytes);
    uint ptrs[17];
    uint at = strs;
    int k = 0;
    for (int i = 0; i < argc; i++) {
        ptrs[i] = at;
        while (k < bytes && args[k] != 0) { k++; at++; }
        k++;
        at++;
    }
    ptrs[argc] = 0;
    uint argv = (strs - (uint)(argc + 1) * 4) & ~15u;
    vm_poke(p, argv, ptrs, (uint)(argc + 1) * 4);
    p->regs[2] = argv;
    p->regs[10] = (uint)argc;
    p->regs[11] = argv;
    return 0;
}

// Creates a process running the program `path` with the given arguments; returns its pid.
int proc_spawn(const char* path, char* args, int argc, int bytes, int ppid) {
    int ino = fs_lookup(path);
    if (ino < 0) return ino;
    int slot = -1;
    for (int i = 0; i < NPROC; i++) if (procs[i] == null) { slot = i; break; }
    if (slot < 0) return -EAGAIN;
    struct proc* p = kmalloc(sizeof(struct proc));
    if (p == null) return -ENOMEM;
    p->pagetable = vm_create();
    if (p->pagetable == null) { kfree(p); return -ENOMEM; }
    int entry = load_elf(p, ino);
    int r = entry < 0 ? entry : setup_stack(p, args, argc, bytes);
    if (r < 0) {
        vm_destroy(p->pagetable);
        kfree(p);
        return r;
    }
    p->pc = (uint)entry;
    p->pid = next_pid++;
    p->ppid = ppid;
    p->state = P_RUNNABLE;
    for (int i = 0; i < 3; i++) p->files[i] = &console_file;
    const char* base = path;
    for (const char* s = path; *s; s++) if (*s == '/') base = s + 1;
    strncpy(p->name, base, 15);
    procs[slot] = p;
    return p->pid;
}

void file_close(struct file* f);

void proc_exit(struct proc* p, int status) {
    for (int i = 0; i < NOFILE; i++) {
        if (p->files[i] != null) file_close(p->files[i]);
        p->files[i] = null;
    }
    if (fb_owner == p->pid) fb_release();
    if (p == cur) write_satp(satp_of(kernel_pagetable));
    vm_destroy(p->pagetable);
    p->pagetable = null;
    p->pages = 0;
    p->xstatus = status;
    p->state = P_ZOMBIE;
    if (p->pid == 1) {
        printk("[kernel] init exited with status %d, powering off\n", status);
        sbi_shutdown(status & 0xFF);
    }
    for (int i = 0; i < NPROC; i++) {
        struct proc* c = procs[i];
        if (c != null && c->ppid == p->pid) c->ppid = 1;
    }
    struct proc* parent = proc_by_pid(p->ppid);
    if (parent != null && parent->state == P_BLOCKED && parent->wait == W_CHILD) parent->state = P_RUNNABLE;
    // Orphaned zombies of init are reaped by init's wait like any other child.
}

// ---- time and scheduling ----

void timer_arm() {
    uint t[2];
    read_time64(t);
    uint lo = t[0] + TICK_CYCLES;
    uint hi = t[1];
    if (lo < t[0]) hi++;
    sbi_set_timer(lo, hi);
}

void wake_sleepers() {
    uint now = read_time();
    for (int i = 0; i < NPROC; i++) {
        struct proc* p = procs[i];
        if (p != null && p->state == P_SLEEPING && (int)(now - p->wake) >= 0) p->state = P_RUNNABLE;
    }
}

void timer_intr() {
    timer_arm();
    wake_sleepers();
}

// Handles pending interrupts while the kernel runs with interrupts disabled (idle loop).
void poll_interrupts() {
    uint sip = read_sip();
    if (sip & 0x20) timer_intr();
    if (sip & 0x200) plic_intr();
}

int last_slot;

// Picks the next runnable process round-robin, idling (wfi) while there is none; makes it
// current and switches to its address space.
struct proc* schedule() {
    while (1) {
        wake_sleepers();
        for (int k = 1; k <= NPROC; k++) {
            int i = (last_slot + k) % NPROC;
            struct proc* p = procs[i];
            if (p != null && p->state == P_RUNNABLE) {
                last_slot = i;
                p->state = P_RUNNING;
                cur = p;
                write_satp(satp_of(p->pagetable));
                return p;
            }
        }
        cpu_idle();
        poll_interrupts();
    }
}
