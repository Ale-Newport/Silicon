// String functions from lib/string.sc and formatting from lib/fmt.sc.
// Compile with lib/string.sc and lib/fmt.sc. main returns 1 when every check passes.

extern int putchar(int c);

int check(bool ok, int code) { return ok ? 0 : code; }

int main() {
    char buf[64];
    int bad = 0;
    bad |= check(strlen("silicon") == 7, 1);
    bad |= check(strcmp("abc", "abd") < 0 && strcmp("b", "a") > 0 && strcmp("same", "same") == 0, 2);
    strcpy(buf, "hello");
    strcat(buf, ", world");
    bad |= check(strcmp(buf, "hello, world") == 0, 4);
    bad |= check(strchr(buf, 'w') == buf + 7 && strchr(buf, 'z') == null, 8);
    memset(buf, 'x', 10);
    buf[10] = 0;
    bad |= check(strcmp(buf, "xxxxxxxxxx") == 0, 16);
    memmove(buf + 2, buf, 5);
    memcpy(buf, "0123456789", 10);
    memmove(buf + 1, buf, 8);
    bad |= check(memcmp(buf, "0012345679", 10) == 0, 32);
    bad |= check(strncmp("abcdef", "abcxyz", 3) == 0 && strncmp("abcdef", "abcxyz", 4) < 0, 64);
    int n = fmt_printf(putchar, "%s=%d hex=%08x %c|%-4s|%4u|%%\n", "x", -42, 0xBEEFu, 'k', "ab", 7u);
    bad |= check(n == 33, 128);
    return bad == 0;
}
