// SiliconC runtime library: number formatting and a small printf.
// Output goes through a caller-supplied character function, so the same code works with a UART,
// a console buffer or a test harness. Depends on lib/string.sc (strlen).

typedef int (*fmt_putc)(int c);

// Writes the digits of v in the given base (2..16) to buf, NUL-terminated; returns the length.
// buf must hold at least 33 bytes.
int fmt_utoa(uint v, uint base, char* buf) {
    char tmp[32];
    int n = 0;
    if (base < 2 || base > 16) base = 10;
    do {
        tmp[n++] = "0123456789abcdef"[v % base];
        v /= base;
    } while (v != 0);
    for (int i = 0; i < n; i++) buf[i] = tmp[n - 1 - i];
    buf[n] = 0;
    return n;
}

// Signed decimal conversion; buf must hold at least 12 bytes. Returns the length.
int fmt_itoa(int v, char* buf) {
    if (v < 0) {
        buf[0] = '-';
        return 1 + fmt_utoa((uint)0 - (uint)v, 10, buf + 1);
    }
    return fmt_utoa((uint)v, 10, buf);
}

int fmt_pad(fmt_putc out, int n, char c) {
    for (int i = 0; i < n; i++) out(c);
    return n > 0 ? n : 0;
}

// printf-lite. Conversions: %d %i %u %x %X %o %b %c %s %p %%, with optional '-' (left align),
// '0' (zero pad) and a decimal width, e.g. "%08x", "%-6s", "%5d". Every variadic argument is one
// 32-bit word. Returns the number of characters written.
int fmt_printf(fmt_putc out, const char* fmt, ...) {
    return fmt_vprintf(out, fmt, va_start());
}

// Like fmt_printf, with the arguments given as a pointer to consecutive 32-bit words (for
// example the va_start() of the caller), so other variadic functions can forward to it.
int fmt_vprintf(fmt_putc out, const char* fmt, uint* ap) {
    int count = 0;
    char buf[34];
    for (; *fmt; fmt++) {
        if (*fmt != '%') { out(*fmt); count++; continue; }
        fmt++;
        bool left = false;
        char padc = ' ';
        for (;; fmt++) {
            if (*fmt == '-') left = true;
            else if (*fmt == '0') padc = '0';
            else break;
        }
        int width = 0;
        while (*fmt >= '0' && *fmt <= '9') { width = width * 10 + (*fmt - '0'); fmt++; }
        char* s = buf;
        int len = 0;
        switch (*fmt) {
        case 'd': case 'i': len = fmt_itoa((int)*ap++, buf); break;
        case 'u': len = fmt_utoa(*ap++, 10, buf); break;
        case 'x': case 'p': len = fmt_utoa(*ap++, 16, buf); break;
        case 'X':
            len = fmt_utoa(*ap++, 16, buf);
            for (int i = 0; i < len; i++) if (buf[i] >= 'a') buf[i] -= 32;
            break;
        case 'o': len = fmt_utoa(*ap++, 8, buf); break;
        case 'b': len = fmt_utoa(*ap++, 2, buf); break;
        case 'c': buf[0] = (char)*ap++; buf[1] = 0; len = 1; break;
        case 's':
            s = (char*)*ap++;
            if (s == null) s = "(null)";
            len = (int)strlen(s);
            break;
        case '%': buf[0] = '%'; len = 1; break;
        case 0: return count;  // stray '%' at the end
        default: buf[0] = '%'; buf[1] = *fmt; len = 2; break;
        }
        bool negZero = padc == '0' && !left && s == buf && buf[0] == '-';
        if (negZero) { out('-'); count++; s++; len--; width--; }
        if (!left) count += fmt_pad(out, width - len, padc);
        for (int i = 0; i < len; i++) out(s[i]);
        count += len;
        if (left) count += fmt_pad(out, width - len, ' ');
    }
    return count;
}
