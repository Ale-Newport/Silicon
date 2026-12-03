// Shout back: type a line in the Console and press Enter; an empty line ends the program.
// getchar waits (without using the run budget) until you send input.
extern int putchar(int c);
extern int getchar();

void print(char* s) {
    while (*s) putchar(*s++);
}

int main() {
    int lines = 0;
    print("Type something:\n");
    while (1) {
        int c = getchar();
        if (c == '\n') break;          // empty line: stop
        while (c != '\n') {
            if (c >= 'a' && c <= 'z') c = c - 'a' + 'A';
            putchar(c);
            c = getchar();
        }
        putchar('!');
        putchar('\n');
        lines++;
    }
    print("Bye.\n");
    return lines;
}
