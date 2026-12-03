// SiliconOS firmware (M-mode). Compiled with lib/string.sc, lib/fmt.sc and lib/csr.sc.
//
// fw_main probes the RAM size, reads the SFS superblock and the kernel image from the DMA disk
// into KERNEL_BASE, and returns to fw.s, which enters the kernel in S-mode with a0 = hart id and
// a1 = RAM size in bytes.
//
// fw_handle is the M-mode trap handler. It implements a small SBI-like interface (ecall from S,
// function number in a7, legacy SBI v0.1 numbering):
//   a7 = 0  set_timer(a0 = low word, a1 = high word): arm the timer, clear the pending S timer
//   a7 = 1  console_putchar(a0)
//   a7 = 2  console_getchar() -> byte, or -1 when nothing was received
//   a7 = 8  shutdown(a0 = exit code): power off through the syscon device
// other values return -2 (not supported). A machine timer interrupt is forwarded to the kernel as
// a pending supervisor timer interrupt (mip.STIP).

const uint UART = 0x10000000;
const uint SYSCON = 0x00100000;
const uint MTIMECMP = 0x02004000;
const uint DISK = 0x10003000;
const uint RAM_BASE = 0x80000000;
const uint KERNEL_BASE = 0x80100000;
const uint SFS_MAGIC = 0x31534653;
const uint MAX_RAM = 0x40000000;

uint fw_ram_size;
int fw_probing;
int fw_faulted;
uint fw_sink;
uint fw_sector[128];

int fw_putc(int c) {
    *(volatile char*)UART = (char)c;
    return c;
}

void fw_poweroff(int code) {
    if (code == 0) *(volatile uint*)SYSCON = 0x5555;
    else *(volatile uint*)SYSCON = 0x3333 | ((uint)code << 16);
    while (1) { }
}

void fw_fail(const char* msg) {
    fmt_printf(fw_putc, "firmware: %s\n", msg);
    fw_poweroff(1);
}

// Reads count sectors starting at sector into physical memory at buf by DMA, polling STATUS.
int fw_disk_read(uint sector, uint count, uint buf) {
    volatile uint* d = (volatile uint*)DISK;
    d[1] = sector;
    d[2] = count;
    d[3] = buf;
    d[4] = 1;
    while (d[5] == 1) { }
    uint status = d[5];
    d[5] = 0;
    return status == 2 ? 0 : -(int)status;
}

// RAM is probed in 1 MiB steps: a load beyond the end of RAM raises an access fault, which
// fw_handle turns into fw_faulted = 1.
uint fw_probe_ram() {
    uint size = 0x100000;
    while (size < MAX_RAM) {
        fw_faulted = 0;
        fw_probing = 1;
        fw_sink = *(volatile uint*)(RAM_BASE + size);
        fw_probing = 0;
        if (fw_faulted) break;
        size += 0x100000;
    }
    return size;
}

int fw_main() {
    fmt_printf(fw_putc, "SiliconOS firmware\n");
    fw_ram_size = fw_probe_ram();
    if (fw_ram_size < 0x800000) fw_fail("at least 8 MiB of RAM are needed");
    if (fw_disk_read(0, 1, (uint)fw_sector) != 0) fw_fail("cannot read the disk");
    if (fw_sector[0] != SFS_MAGIC) fw_fail("the disk is not an SFS image");
    uint start = fw_sector[5], size = fw_sector[6];
    if (size == 0) fw_fail("no kernel on the disk");
    if (size > fw_ram_size / 2) fw_fail("kernel too large");
    if (fw_disk_read(start, (size + 511) / 512, KERNEL_BASE) != 0) fw_fail("cannot read the kernel");
    fmt_printf(fw_putc, "firmware: RAM %d MiB, kernel %d bytes at %x\n", fw_ram_size >> 20, size, KERNEL_BASE);
    return 0;
}

void fw_set_timer(uint lo, uint hi) {
    volatile uint* cmp = (volatile uint*)MTIMECMP;
    cmp[0] = 0xFFFFFFFF; // no transient early match while the two halves change
    cmp[1] = hi;
    cmp[0] = lo;
    csr_clear_mip(0x20); // STIP
    csr_set_mie(0x80);   // MTIE
}

int fw_getchar() {
    volatile char* u = (volatile char*)UART;
    if ((u[5] & 1) == 0) return -1;
    return u[0];
}

void fw_handle(uint* regs) {
    uint cause = csr_read_mcause();
    if (cause == 0x80000007) { // machine timer: hand it to the kernel
        csr_clear_mie(0x80);
        csr_set_mip(0x20);
        return;
    }
    if (cause == 5 && fw_probing) {
        fw_faulted = 1;
        csr_write_mepc(csr_read_mepc() + 4);
        return;
    }
    if (cause == 9) { // ecall from S-mode
        uint fn = regs[11];
        uint a0 = regs[4];
        int ret = 0;
        if (fn == 0) fw_set_timer(a0, regs[5]);
        else if (fn == 1) fw_putc((int)a0);
        else if (fn == 2) ret = fw_getchar();
        else if (fn == 8) fw_poweroff((int)a0);
        else ret = -2;
        regs[4] = (uint)ret;
        csr_write_mepc(csr_read_mepc() + 4);
        return;
    }
    fmt_printf(fw_putc, "firmware: unexpected trap mcause=%x mepc=%x mtval=%x\n", cause, csr_read_mepc(), csr_read_mtval());
    fw_poweroff(3);
}
