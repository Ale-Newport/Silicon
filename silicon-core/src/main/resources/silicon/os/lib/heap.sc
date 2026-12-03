// SiliconOS heap allocator, shared by the kernel heap (fixed region) and the user malloc (grown
// with sbrk). First fit over a list of adjacent blocks; every block starts with an 8-byte header
// {size including the header, used flag}. Adjacent free blocks are merged while searching.

struct heap {
    uint start;
    uint end;                    // end of the managed region
    uint (*grow)(uint bytes);    // extends the region at 'end'; returns the old end or 0 (may be null)
};

void heap_init(struct heap* h, uint start, uint size, uint (*grow)(uint bytes)) {
    h->start = start;
    h->end = start + size;
    h->grow = grow;
    if (size >= 16) {
        uint* b = (uint*)start;
        b[0] = size;
        b[1] = 0;
    }
}

void* heap_alloc(struct heap* h, uint n) {
    if (n == 0 || n > 0x01000000) return null;
    uint need = (n + 15) & ~7u;
    for (int attempt = 0; attempt < 2; attempt++) {
        uint at = h->start;
        while (at < h->end) {
            uint* b = (uint*)at;
            if (b[0] < 8 || b[0] > h->end - at) return null; // corrupted header
            if (b[1] == 0) {
                while (at + b[0] < h->end && ((uint*)(at + b[0]))[1] == 0) b[0] += ((uint*)(at + b[0]))[0];
                if (b[0] >= need) {
                    if (b[0] - need >= 16) {
                        uint* rest = (uint*)(at + need);
                        rest[0] = b[0] - need;
                        rest[1] = 0;
                        b[0] = need;
                    }
                    b[1] = 1;
                    return (void*)(at + 8);
                }
            }
            at += b[0];
        }
        if (h->grow == null) return null;
        uint more = need < 4096 ? 4096 : need;
        if (h->grow(more) != h->end) return null;
        uint* fresh = (uint*)h->end;
        fresh[0] = more;
        fresh[1] = 0;
        h->end += more;
    }
    return null;
}

void heap_free(struct heap* h, void* p) {
    if (p == null) return;
    uint a = (uint)p - 8;
    if (a < h->start || a >= h->end) return;
    ((uint*)a)[1] = 0;
}

// Bytes in free blocks (for statistics).
uint heap_free_bytes(struct heap* h) {
    uint total = 0;
    uint at = h->start;
    while (at < h->end) {
        uint* b = (uint*)at;
        if (b[0] < 8) break;
        if (b[1] == 0) total += b[0];
        at += b[0];
    }
    return total;
}
