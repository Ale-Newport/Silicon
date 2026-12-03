// shell: the SiliconOS command interpreter (process 1). Reads a line with echo and backspace
// editing, runs a built-in or a program from the disk, and waits for it unless the line ends
// with '&'. `exit` ends the shell, which powers the machine off.

const int LINE_MAX = 128;
const int ARGS_MAX = 16;

int readline(char* line, int max) {
    int len = 0;
    while (1) {
        char c;
        int n = read(0, &c, 1);
        if (n <= 0) return -1;
        if (c == '\n') {
            putchar('\n');
            line[len] = 0;
            return len;
        }
        if (c == 8 || c == 127) {
            if (len > 0) {
                len--;
                printf("\b \b");
                flush();
            }
        } else if (c >= 32 && c < 127 && len < max - 1) {
            line[len++] = c;
            putchar(c);
            flush();
        }
    }
}

// Splits line in place at spaces; returns the number of words.
int split(char* line, char** argv) {
    int argc = 0;
    char* s = line;
    while (*s) {
        while (*s == ' ') *s++ = 0;
        if (*s == 0) break;
        if (argc == ARGS_MAX) return -1;
        argv[argc++] = s;
        while (*s && *s != ' ') s++;
    }
    argv[argc] = null;
    return argc;
}

void cmd_help() {
    printf("built-ins: help ls cat echo ps rm clear exit\n");
    printf("  echo TEXT [> FILE | >> FILE]   cat FILE...   rm FILE   exit [CODE]\n");
    printf("programs on the disk (run by name, add & to run in the background):\n ");
    struct dirent d;
    for (int i = 0; readdir(i, &d) > 0; i++) if (d.flags & 1) printf(" %s", d.name);
    printf("\n");
}

void cmd_ls() {
    struct dirent d;
    int n = 0;
    uint total = 0;
    for (int i = 0; readdir(i, &d) > 0; i++) {
        printf("%-16s %8u%s\n", d.name, d.size, (d.flags & 1) ? "  *" : "");
        n++;
        total += d.size;
    }
    printf("%d files, %u bytes\n", n, total);
}

void cmd_cat(int argc, char** argv) {
    char buf[128];
    for (int i = 1; i < argc; i++) {
        int fd = open(argv[i], 0);
        if (fd < 0) {
            printf("cat: %s: %s\n", argv[i], strerror(fd));
            continue;
        }
        int n;
        while ((n = read(fd, buf, 128)) > 0) write(1, buf, n);
        close(fd);
    }
}

void cmd_echo(int argc, char** argv) {
    int last = argc;
    int mode = 0;
    if (argc >= 3 && (strcmp(argv[argc - 2], ">") == 0 || strcmp(argv[argc - 2], ">>") == 0)) {
        last = argc - 2;
        mode = strcmp(argv[argc - 2], ">") == 0 ? O_WRITE | O_CREATE | O_TRUNC : O_WRITE | O_CREATE | O_APPEND;
    }
    char text[LINE_MAX + 2];
    int len = 0;
    for (int i = 1; i < last; i++) {
        if (i > 1) text[len++] = ' ';
        int k = (int)strlen(argv[i]);
        memcpy(text + len, argv[i], (uint)k);
        len += k;
    }
    text[len++] = '\n';
    if (mode == 0) {
        flush();
        write(1, text, len);
        return;
    }
    int fd = open(argv[argc - 1], mode);
    if (fd < 0) {
        printf("echo: %s: %s\n", argv[argc - 1], strerror(fd));
        return;
    }
    int r = write(fd, text, len);
    if (r < 0) printf("echo: %s: %s\n", argv[argc - 1], strerror(r));
    close(fd);
}

void cmd_ps() {
    const char* states[6];
    states[0] = "unused";
    states[1] = "ready";
    states[2] = "running";
    states[3] = "blocked";
    states[4] = "sleeping";
    states[5] = "zombie";
    struct procinfo pi;
    printf("  PID  PPID STATE     PAGES NAME\n");
    int r;
    for (int i = 0; (r = procinfo(i, &pi)) >= 0; i++) {
        if (r == 0) continue;
        printf("%5d %5d %-9s %5d %s\n", pi.pid, pi.ppid, states[pi.state], pi.pages, pi.name);
    }
}

void report(int pid, int status) {
    if (status != 0) printf("[%d] exit status %d\n", pid, status);
}

void run(int argc, char** argv, bool background) {
    int pid = spawn(argv[0], argv);
    if (pid < 0) {
        printf("sh: %s: %s\n", argv[0], strerror(pid));
        return;
    }
    if (background) {
        printf("[%d] started\n", pid);
        return;
    }
    int status = 0;
    int r = wait(pid, &status, 0);
    if (r == pid) report(pid, status);
}

int main(int argc, char** argv) {
    char line[LINE_MAX];
    char* args[ARGS_MAX + 1];
    printf("\nSiliconOS shell. Type 'help' for commands.\n");
    while (1) {
        int status;
        int done;
        while ((done = wait(-1, &status, WNOHANG)) > 0) printf("[%d] done, status %d\n", done, status);
        printf("$ ");
        if (readline(line, LINE_MAX) < 0) continue;
        int n = split(line, args);
        if (n < 0) {
            printf("sh: too many arguments\n");
            continue;
        }
        if (n == 0) continue;
        bool bg = false;
        if (strcmp(args[n - 1], "&") == 0) {
            bg = true;
            args[--n] = null;
            if (n == 0) continue;
        }
        char* c = args[0];
        if (strcmp(c, "help") == 0) cmd_help();
        else if (strcmp(c, "ls") == 0) cmd_ls();
        else if (strcmp(c, "cat") == 0) cmd_cat(n, args);
        else if (strcmp(c, "echo") == 0) cmd_echo(n, args);
        else if (strcmp(c, "ps") == 0) cmd_ps();
        else if (strcmp(c, "clear") == 0) printf("\x1b[2J\x1b[H");
        else if (strcmp(c, "rm") == 0) {
            for (int i = 1; i < n; i++) {
                int r = unlink(args[i]);
                if (r < 0) printf("rm: %s: %s\n", args[i], strerror(r));
            }
        } else if (strcmp(c, "exit") == 0) {
            int code = n > 1 ? atoi(args[1]) : 0;
            printf("bye\n");
            exit(code);
        } else run(n, args, bg);
    }
}
