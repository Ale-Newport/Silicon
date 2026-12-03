// SiliconC runtime library: memory and string functions.
// Compile this file together with your program (it has no other dependencies).

void* memset(void* dst, int c, uint n) {
    char* d = dst;
    char b = (char)c;
    // byte-fill up to a word boundary, then whole words, then the tail
    while (n > 0 && ((uint)d & 3) != 0) { *d++ = b; n--; }
    uint w = (uint)b * 0x01010101u;
    while (n >= 4) { *(uint*)d = w; d += 4; n -= 4; }
    while (n > 0) { *d++ = b; n--; }
    return dst;
}

void* memcpy(void* dst, const void* src, uint n) {
    char* d = dst;
    const char* s = src;
    if ((((uint)d | (uint)s) & 3) == 0) {
        while (n >= 4) { *(uint*)d = *(const uint*)s; d += 4; s += 4; n -= 4; }
    }
    while (n > 0) { *d++ = *s++; n--; }
    return dst;
}

void* memmove(void* dst, const void* src, uint n) {
    char* d = dst;
    const char* s = src;
    if (d == s || n == 0) return dst;
    if (d < s || d >= s + n) return memcpy(dst, src, n);
    while (n > 0) { n--; d[n] = s[n]; }
    return dst;
}

int memcmp(const void* a, const void* b, uint n) {
    const char* p = a;
    const char* q = b;
    for (uint i = 0; i < n; i++) {
        if (p[i] != q[i]) return p[i] < q[i] ? -1 : 1;
    }
    return 0;
}

uint strlen(const char* s) {
    const char* p = s;
    while (*p) p++;
    return (uint)(p - s);
}

int strcmp(const char* a, const char* b) {
    while (*a && *a == *b) { a++; b++; }
    return (int)*a - (int)*b;
}

int strncmp(const char* a, const char* b, uint n) {
    for (; n > 0; n--, a++, b++) {
        if (*a != *b || *a == 0) return (int)*a - (int)*b;
    }
    return 0;
}

char* strcpy(char* dst, const char* src) {
    char* d = dst;
    while ((*d++ = *src++) != 0) { }
    return dst;
}

char* strncpy(char* dst, const char* src, uint n) {
    uint i = 0;
    for (; i < n && src[i]; i++) dst[i] = src[i];
    for (; i < n; i++) dst[i] = 0;
    return dst;
}

char* strchr(const char* s, int c) {
    for (;; s++) {
        if (*s == (char)c) return (char*)s;
        if (*s == 0) return null;
    }
}

char* strcat(char* dst, const char* src) {
    strcpy(dst + strlen(dst), src);
    return dst;
}
