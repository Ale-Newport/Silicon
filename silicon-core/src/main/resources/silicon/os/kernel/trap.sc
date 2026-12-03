// SiliconOS kernel: trap handling, the PLIC, and the keyboard, mouse, RTC and framebuffer drivers.

// ---- PLIC (context 1 = hart 0 supervisor) ----

void plic_init() {
    volatile uint* plic = (volatile uint*)PLIC_BASE;
    plic[IRQ_UART] = 1;
    plic[IRQ_KBD] = 1;
    plic[IRQ_MOUSE] = 1;
    *(volatile uint*)(PLIC_BASE + 0x2080) = (1u << IRQ_UART) | (1u << IRQ_KBD) | (1u << IRQ_MOUSE);
    *(volatile uint*)(PLIC_BASE + 0x201000) = 0;
}

void plic_intr() {
    volatile uint* claim = (volatile uint*)(PLIC_BASE + 0x201004);
    uint id = *claim;
    while (id != 0) {
        if (id == (uint)IRQ_UART) uart_intr();
        else if (id == (uint)IRQ_KBD) kbd_intr();
        else if (id == (uint)IRQ_MOUSE) mouse_intr();
        *claim = id;
        id = *claim;
    }
}

// ---- keyboard, mouse and the input event queue ----
//
// While a process owns the framebuffer, key and mouse events go to a queue it reads with
// SYS_INPUT: key events are the keyboard's event word (bit 8 = released, bits 7..0 = key code),
// mouse events are the mouse's word with bit 30 set (bits 26..24 buttons, 23..12 y, 11..0 x).

uint events[64];
int ev_head;
int ev_count;
int fb_owner;     // pid owning the framebuffer, 0 if none

void kbd_init() { *(volatile uint*)(KBD_BASE + 8) = 1; }
void mouse_init() { *(volatile uint*)(MOUSE_BASE + 0x14) = 1; }

void event_push(uint ev) {
    if (ev_count == 64) return;
    events[(ev_head + ev_count) % 64] = ev;
    ev_count++;
    wakeup(W_EVENT);
}

void kbd_intr() {
    volatile uint* k = (volatile uint*)KBD_BASE;
    while (k[0] & 1) kbd_key(k[1]);
    k[0] = 2; // clear a sticky overflow
}

void mouse_intr() {
    volatile uint* m = (volatile uint*)MOUSE_BASE;
    while (m[0] & 1) {
        uint ev = m[4];
        if (fb_owner != 0) event_push((ev & 0x07FFFFFF) | 0x40000000);
    }
    m[0] = 2;
}

// ---- framebuffer ----

uint fb_width;
uint fb_height;

void fb_init() {
    volatile uint* fb = (volatile uint*)FB_BASE;
    fb_width = fb[0];
    fb_height = fb[1];
    uint* px = (uint*)(FB_BASE + 0x1000);
    for (uint i = 0; i < fb_width * fb_height; i++) px[i] = 0x00202040;
}

// Maps the framebuffer device window (registers at UFB_BASE, pixels at UFB_BASE + 0x1000) into p.
int fb_map(struct proc* p) {
    if (fb_owner != 0 && fb_owner != p->pid) return -EBUSY;
    fb_owner = p->pid;
    ev_head = 0;
    ev_count = 0;
    p->pagetable[UFB_BASE >> 22] = make_pte(FB_BASE, PTE_R | PTE_W | PTE_U);
    sfence_vma();
    return (int)UFB_BASE;
}

void fb_release() {
    fb_owner = 0;
    ev_count = 0;
}

uint rtc_seconds() { return *(volatile uint*)(RTC_BASE + 0x14); }

// ---- traps ----

const char* cause_name(uint c) {
    if (c == 0) return "misaligned instruction";
    if (c == 1) return "instruction access fault";
    if (c == 2) return "illegal instruction";
    if (c == 3) return "breakpoint";
    if (c == 4) return "misaligned load";
    if (c == 5) return "load access fault";
    if (c == 6) return "misaligned store";
    if (c == 7) return "store access fault";
    if (c == 12) return "instruction page fault";
    if (c == 13) return "load page fault";
    if (c == 15) return "store page fault";
    return "unknown exception";
}

// Called by trap_entry with the frame of the interrupted user process; returns the process to run.
struct proc* trap_handler(struct proc* p) {
    uint scause = read_scause();
    if (read_sstatus() & 0x100) {
        printk("\n[kernel] trap in kernel mode: scause=%x sepc=%x stval=%x\n", scause, read_sepc(), read_stval());
        panic("kernel fault");
    }
    if (scause & 0x80000000) {
        uint code = scause & 0xFF;
        if (code == 9) {
            plic_intr();
            if (p->state == P_RUNNING) return p;
        } else if (code == 5) {
            timer_intr();
            p->state = P_RUNNABLE; // preempt: round robin
        } else {
            printk("[kernel] unexpected interrupt %x\n", scause);
        }
        if (p->state == P_RUNNING) p->state = P_RUNNABLE;
        return schedule();
    }
    if (scause == 8) return syscall(p);
    printk("[kernel] pid %d (%s) killed: %s at pc=%x addr=%x\n", p->pid, p->name, cause_name(scause), p->pc, read_stval());
    proc_exit(p, 128 + (int)scause);
    return schedule();
}
