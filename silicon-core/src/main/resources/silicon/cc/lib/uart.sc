// SiliconC runtime library: console I/O through the UART of the RISC-V machine (16550 subset at
// 0x1000_0000, see docs/riscv.md). For bare-metal programs; `silicon cc` and `silicon run` link it.

const uint UART_BASE = 0x10000000u;
const int UART_LSR_DR = 0x01;    // a received byte is waiting
const int UART_LSR_THRE = 0x20;  // the transmitter can take a byte
const int UART_EOT = 4;          // end-of-input marker the host sends after its input ends

// Writes one byte; returns it (as an unsigned char value).
int putchar(int c) {
    volatile byte* uart = (volatile byte*)UART_BASE;
    while ((uart[5] & UART_LSR_THRE) == 0) { }
    uart[0] = (byte)c;
    return c & 0xFF;
}

// Writes s and a newline; returns the number of bytes written.
int puts(const char* s) {
    int n = 0;
    while (s[n] != 0) putchar(s[n++]);
    putchar('\n');
    return n + 1;
}

// Waits for one input byte; returns it, or -1 once the input has ended (EOT byte 0x04).
int getchar() {
    volatile byte* uart = (volatile byte*)UART_BASE;
    while ((uart[5] & UART_LSR_DR) == 0) { }
    int c = uart[0];
    return c == UART_EOT ? -1 : c;
}
