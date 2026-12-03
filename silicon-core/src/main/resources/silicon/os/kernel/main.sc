// SiliconOS kernel: initialization. Entered from entry.s in S-mode with paging off.

void kmain(uint hartid, uint ram_size, uint kernel_end) {
    printk("SiliconOS kernel (hart %d)\n", hartid);
    mem_init(kernel_end, ram_size);
    vm_init();
    printk("mem: %d KiB RAM, kernel %d KiB, %d free pages, heap %d KiB\n",
        ram_size >> 10, (kernel_end - KERNEL_BASE) >> 10, pg_free, KHEAP_SIZE >> 10);
    console_file.type = F_CONSOLE;
    console_file.refs = 1;
    write_stvec((uint)trap_entry);
    write_scounteren(7); // user mode may read cycle, time and instret
    uart_init();
    kbd_init();
    mouse_init();
    fb_init();
    plic_init();
    fs_init();
    printk("fs: %d sectors, %d directory entries, framebuffer %dx%d\n", sb_total, dir_entries, fb_width, fb_height);
    write_sie(0x220); // supervisor external and timer interrupts
    timer_arm();
    char init[] = "shell";
    int pid = proc_spawn("shell", init, 1, 6, 0);
    if (pid < 0) {
        printk("[kernel] cannot start the shell: error %d\n", pid);
        panic("no init");
    }
    trap_return(schedule());
}
