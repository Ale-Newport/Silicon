// SiliconOS kernel: physical pages, kernel heap and Sv32 address spaces.
//
// Physical memory after the kernel image: [kernel end, +KHEAP_SIZE) is the kernel heap, the rest
// up to the end of RAM is handed out in 4 KiB pages (a bump pointer for never-used pages plus a
// free list of returned ones). Pages are zeroed when allocated.
//
// Every address space shares the kernel mappings: RAM identity-mapped with 4 MiB megapages
// (supervisor RWX) and the device windows (PLIC, 0x1000_0000 I/O, framebuffer; supervisor RW).
// These are leaf entries in the root table; user mappings always go through second-level tables,
// which is how the kernel tells them apart.

uint pg_next;
uint pg_end;
uint pg_free_list;
int pg_free;          // pages available (bump region + free list)
struct heap kheap;
uint* kernel_pagetable;
uint ram_end;

void mem_init(uint kernel_end, uint ram_size) {
    ram_end = RAM_BASE + ram_size;
    uint heap_start = (kernel_end + 15) & ~15u;
    heap_init(&kheap, heap_start, KHEAP_SIZE, null);
    pg_next = (heap_start + KHEAP_SIZE + PAGE - 1) & ~(PAGE - 1);
    pg_end = ram_end;
    pg_free_list = 0;
    pg_free = (int)((pg_end - pg_next) / PAGE);
}

void* kmalloc(uint n) {
    void* p = heap_alloc(&kheap, n);
    if (p != null) memset(p, 0, n);
    return p;
}

void kfree(void* p) { heap_free(&kheap, p); }

// A zeroed physical page, or 0 when memory is exhausted.
uint page_alloc() {
    uint pa = 0;
    if (pg_free_list != 0) {
        pa = pg_free_list;
        pg_free_list = *(uint*)pa;
    } else if (pg_next < pg_end) {
        pa = pg_next;
        pg_next += PAGE;
    } else {
        return 0;
    }
    pg_free--;
    memset((void*)pa, 0, PAGE);
    return pa;
}

void page_free(uint pa) {
    if ((pa & (PAGE - 1)) != 0 || pa < RAM_BASE || pa >= ram_end) panic("page_free: bad page");
    *(uint*)pa = pg_free_list;
    pg_free_list = pa;
    pg_free++;
}

uint pte_pa(uint pte) { return (pte >> 10) << 12; }
uint make_pte(uint pa, uint flags) { return ((pa >> 12) << 10) | flags | PTE_V | PTE_A | PTE_D; }
bool pte_leaf(uint pte) { return (pte & (PTE_R | PTE_W | PTE_X)) != 0; }

void vm_init() {
    kernel_pagetable = (uint*)page_alloc();
    if (kernel_pagetable == null) panic("vm_init: out of memory");
    for (uint a = RAM_BASE; a < ram_end && a >= RAM_BASE; a += 0x400000)
        kernel_pagetable[a >> 22] = make_pte(a, PTE_R | PTE_W | PTE_X | PTE_G);
    kernel_pagetable[PLIC_BASE >> 22] = make_pte(PLIC_BASE, PTE_R | PTE_W | PTE_G);
    kernel_pagetable[UART_BASE >> 22] = make_pte(UART_BASE, PTE_R | PTE_W | PTE_G);
    kernel_pagetable[FB_BASE >> 22] = make_pte(FB_BASE, PTE_R | PTE_W | PTE_G);
    write_satp(satp_of(kernel_pagetable));
}

uint satp_of(uint* root) { return 0x80000000 | ((uint)root >> 12); }

// A new root table holding the kernel mappings, or null.
uint* vm_create() {
    uint* root = (uint*)page_alloc();
    if (root == null) return null;
    for (int i = 0; i < 1024; i++) root[i] = kernel_pagetable[i];
    return root;
}

// The leaf PTE slot for a user address, allocating the second-level table if asked.
uint* vm_walk(uint* root, uint va, bool alloc) {
    uint* e = &root[va >> 22];
    if ((*e & PTE_V) == 0) {
        if (!alloc) return null;
        uint t = page_alloc();
        if (t == 0) return null;
        *e = ((t >> 12) << 10) | PTE_V;
    } else if (pte_leaf(*e)) {
        return null; // a kernel/device megapage: never user memory
    }
    uint* table = (uint*)pte_pa(*e);
    return &table[(va >> 12) & 1023];
}

// Maps one fresh zeroed user page at va (or adds permissions to an existing one).
// Returns 0 or -ENOMEM.
int vm_map_page(struct proc* p, uint va, uint flags) {
    uint* pte = vm_walk(p->pagetable, va, true);
    if (pte == null) return -ENOMEM;
    if (*pte & PTE_V) {
        *pte = *pte | flags;
        return 0;
    }
    if (p->pages >= MAX_USER_PAGES) return -ENOMEM;
    uint pa = page_alloc();
    if (pa == 0) return -ENOMEM;
    *pte = make_pte(pa, flags | PTE_U);
    p->pages++;
    return 0;
}

void vm_unmap_page(struct proc* p, uint va) {
    uint* pte = vm_walk(p->pagetable, va, false);
    if (pte == null || (*pte & PTE_V) == 0) return;
    page_free(pte_pa(*pte));
    *pte = 0;
    p->pages--;
}

// Frees every user page, every second-level table and the root.
void vm_destroy(uint* root) {
    for (int i = 0; i < 1024; i++) {
        uint e = root[i];
        if ((e & PTE_V) == 0 || pte_leaf(e)) continue;
        uint* table = (uint*)pte_pa(e);
        for (int j = 0; j < 1024; j++) if (table[j] & PTE_V) page_free(pte_pa(table[j]));
        page_free((uint)table);
    }
    page_free((uint)root);
}

// Physical address of user address va if it is mapped user-accessible with the needed rights
// (need = PTE_R or PTE_W), else 0. Megapages (kernel, devices, framebuffer) never qualify.
uint vm_user_pa(uint* root, uint va, uint need) {
    uint* pte = vm_walk(root, va, false);
    if (pte == null) return 0;
    uint e = *pte;
    if ((e & PTE_V) == 0 || (e & PTE_U) == 0 || (e & need) != need) return 0;
    return pte_pa(e) | (va & (PAGE - 1));
}

// Copies between kernel memory and the user space of p, page by page; -EFAULT on a bad address.
int copyout(struct proc* p, uint uva, void* src, uint n) {
    char* s = src;
    while (n > 0) {
        uint pa = vm_user_pa(p->pagetable, uva, PTE_W);
        if (pa == 0) return -EFAULT;
        uint chunk = PAGE - (uva & (PAGE - 1));
        if (chunk > n) chunk = n;
        memcpy((void*)pa, s, chunk);
        s += chunk;
        uva += chunk;
        n -= chunk;
    }
    return 0;
}

int copyin(struct proc* p, void* dst, uint uva, uint n) {
    char* d = dst;
    while (n > 0) {
        uint pa = vm_user_pa(p->pagetable, uva, PTE_R);
        if (pa == 0) return -EFAULT;
        uint chunk = PAGE - (uva & (PAGE - 1));
        if (chunk > n) chunk = n;
        memcpy(d, (void*)pa, chunk);
        d += chunk;
        uva += chunk;
        n -= chunk;
    }
    return 0;
}

// Copies a NUL-terminated user string of at most max - 1 bytes; returns its length,
// -EFAULT or -ENAMETOOLONG.
int copyinstr(struct proc* p, char* dst, uint uva, int max) {
    for (int i = 0; i < max; i++) {
        uint pa = vm_user_pa(p->pagetable, uva + (uint)i, PTE_R);
        if (pa == 0) return -EFAULT;
        dst[i] = *(char*)pa;
        if (dst[i] == 0) return i;
    }
    return -ENAMETOOLONG;
}

// Writes into a page of p's space ignoring the W permission (used by the program loader).
void vm_poke(struct proc* p, uint uva, void* src, uint n) {
    char* s = src;
    while (n > 0) {
        uint pa = vm_user_pa(p->pagetable, uva, PTE_R);
        if (pa == 0) panic("vm_poke: unmapped");
        uint chunk = PAGE - (uva & (PAGE - 1));
        if (chunk > n) chunk = n;
        memcpy((void*)pa, s, chunk);
        s += chunk;
        uva += chunk;
        n -= chunk;
    }
}
