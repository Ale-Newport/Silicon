// SiliconOS kernel: console. Output goes to the UART transmit register; input comes from the
// UART receive interrupt and from keyboard key presses (while no process owns the framebuffer)
// into a ring buffer that console reads drain. The console is raw: no echo, no line editing.

const int CONS_BUF = 256;
char cons_buf[256];
int cons_head;     // next byte to read
int cons_count;
bool kbd_shift;

int kputc(int c) {
    *(volatile char*)UART_BASE = (char)c;
    return c;
}

int printk(const char* fmt, ...) {
    return fmt_vprintf(kputc, fmt, va_start());
}

void panic(const char* msg) {
    printk("\n[kernel] panic: %s\n", msg);
    sbi_shutdown(255);
}

void uart_init() {
    volatile char* u = (volatile char*)UART_BASE;
    u[2] = 2;   // FCR: clear the receive FIFO
    u[1] = 1;   // IER: interrupt when data is received
}

void cons_push(int c) {
    if (c == '\r') c = '\n';
    if (cons_count == CONS_BUF) return; // full: drop
    cons_buf[(cons_head + cons_count) % CONS_BUF] = (char)c;
    cons_count++;
    wakeup(W_INPUT);
}

// Removes up to n buffered bytes into dst; returns how many.
int cons_take(char* dst, int n) {
    int k = 0;
    while (k < n && cons_count > 0) {
        dst[k++] = cons_buf[cons_head];
        cons_head = (cons_head + 1) % CONS_BUF;
        cons_count--;
    }
    return k;
}

void uart_intr() {
    volatile char* u = (volatile char*)UART_BASE;
    while (u[5] & 1) cons_push(u[0]);
}

// Turns a key press into a console byte (letters honour shift); returns -1 for keys without one.
int kbd_to_char(uint code) {
    if (code == 0x0A || code == 0x08 || code == 0x09 || code == 0x1B || code == 0x7F) return (int)code;
    if (code < 0x20 || code > 0x7E) return -1;
    if (kbd_shift && code >= 'a' && code <= 'z') return (int)code - 32;
    return (int)code;
}

void kbd_key(uint ev) {
    uint code = ev & 0xFF;
    bool released = (ev & 0x100) != 0;
    if (code == 0x89) { kbd_shift = !released; }
    if (fb_owner != 0) { event_push(ev & 0x1FF); return; }
    if (released) return;
    int c = kbd_to_char(code);
    if (c >= 0) cons_push(c);
}
