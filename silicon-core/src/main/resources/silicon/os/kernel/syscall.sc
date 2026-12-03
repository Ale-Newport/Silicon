// SiliconOS kernel: system calls. The number is in a7, arguments in a0..a2, the result in a0
// (negative values are -errno). See docs/os.md for the table.

const int SYS_EXIT = 0;
const int SYS_WRITE = 1;
const int SYS_READ = 2;
const int SYS_OPEN = 3;
const int SYS_CLOSE = 4;
const int SYS_READDIR = 5;
const int SYS_SPAWN = 6;
const int SYS_WAIT = 7;
const int SYS_GETPID = 8;
const int SYS_SBRK = 9;
const int SYS_YIELD = 10;
const int SYS_SLEEP = 11;
const int SYS_TIME = 12;
const int SYS_FBMAP = 13;
const int SYS_INPUT = 14;
const int SYS_PROCINFO = 15;
const int SYS_UNLINK = 16;
const int SYS_KILL = 17;

struct file files[NFILE];

void file_close(struct file* f) {
    if (f == &console_file) return;
    f->refs--;
    if (f->refs <= 0) f->type = 0;
}

struct file* fd_file(struct proc* p, int fd) {
    if (fd < 0 || fd >= NOFILE) return null;
    return p->files[fd];
}

bool ino_open(int ino) {
    for (int i = 0; i < NFILE; i++) if (files[i].type == F_FILE && files[i].ino == ino) return true;
    return false;
}

int sys_write(struct proc* p, int fd, uint buf, int n) {
    struct file* f = fd_file(p, fd);
    if (f == null) return -EBADF;
    if (n < 0) return -EINVAL;
    char tmp[256];
    int done = 0;
    while (done < n) {
        int chunk = n - done > 256 ? 256 : n - done;
        if (copyin(p, tmp, buf + (uint)done, (uint)chunk) < 0) return done > 0 ? done : -EFAULT;
        if (f->type == F_CONSOLE) {
            for (int i = 0; i < chunk; i++) kputc(tmp[i]);
        } else {
            if ((f->mode & O_WRITE) == 0) return -EBADF;
            if (f->mode & O_APPEND) f->off = dir[f->ino].size;
            int r = fs_write(f->ino, f->off, tmp, (uint)chunk);
            if (r < 0) return done > 0 ? done : r;
            f->off += (uint)r;
        }
        done += chunk;
    }
    return done;
}

int sys_read(struct proc* p, int fd, uint buf, int n) {
    struct file* f = fd_file(p, fd);
    if (f == null) return -EBADF;
    if (n < 0) return -EINVAL;
    if (n == 0) return 0;
    char tmp[256];
    if (n > 256) n = 256;
    int got;
    if (f->type == F_CONSOLE) {
        if (cons_count == 0) {
            p->wait = W_INPUT;
            return RESTART;
        }
        got = cons_take(tmp, n);
    } else {
        got = fs_read(f->ino, f->off, tmp, (uint)n);
        if (got < 0) return got;
        f->off += (uint)got;
    }
    if (copyout(p, buf, tmp, (uint)got) < 0) return -EFAULT;
    return got;
}

int sys_open(struct proc* p, uint upath, int mode) {
    char path[48];
    int r = copyinstr(p, path, upath, 48);
    if (r < 0) return r;
    int fd = -1;
    for (int i = 0; i < NOFILE; i++) if (p->files[i] == null) { fd = i; break; }
    if (fd < 0) return -EMFILE;
    struct file* f = null;
    for (int i = 0; i < NFILE; i++) if (files[i].type == 0) { f = &files[i]; break; }
    if (f == null) return -ENFILE;
    int ino = fs_lookup(path);
    if (ino < 0 && (mode & O_CREATE) && (mode & O_WRITE)) ino = fs_create(path);
    if (ino < 0) return ino;
    if ((mode & O_TRUNC) && (mode & O_WRITE)) {
        if (ino_open(ino)) return -EBUSY;
        if (fs_truncate(ino) != 0) return -EIO;
    }
    f->type = F_FILE;
    f->refs = 1;
    f->ino = ino;
    f->off = 0;
    f->mode = mode;
    p->files[fd] = f;
    return fd;
}

int sys_close(struct proc* p, int fd) {
    struct file* f = fd_file(p, fd);
    if (f == null) return -EBADF;
    file_close(f);
    p->files[fd] = null;
    return 0;
}

// User struct dirent: char name[48]; uint size; uint flags;
int sys_readdir(struct proc* p, int n, uint out) {
    if (n < 0) return -EINVAL;
    int ino = fs_nth(n);
    if (ino < 0) return 0;
    uint d[14];
    memcpy(d, dir[ino].name, 48);
    d[12] = dir[ino].size;
    d[13] = dir[ino].flags;
    if (copyout(p, out, d, 56) < 0) return -EFAULT;
    return 1;
}

int sys_spawn(struct proc* p, uint upath, uint uargv) {
    char path[48];
    int r = copyinstr(p, path, upath, 48);
    if (r < 0) return r;
    char* args = kmalloc((uint)MAX_ARG_BYTES);
    if (args == null) return -ENOMEM;
    int argc = 0, bytes = 0;
    while (uargv != 0) {
        uint s;
        if (copyin(p, &s, uargv + (uint)argc * 4, 4) < 0) { kfree(args); return -EFAULT; }
        if (s == 0) break;
        if (argc == MAX_ARGS) { kfree(args); return -E2BIG; }
        int len = copyinstr(p, args + bytes, s, MAX_ARG_BYTES - bytes);
        if (len < 0) { kfree(args); return len == -ENAMETOOLONG ? -E2BIG : len; }
        bytes += len + 1;
        argc++;
    }
    if (argc == 0) { // no argv: argv[0] is the path
        strcpy(args, path);
        bytes = (int)strlen(path) + 1;
        argc = 1;
    }
    int pid = proc_spawn(path, args, argc, bytes, p->pid);
    kfree(args);
    return pid;
}

const int WNOHANG = 1;

int sys_wait(struct proc* p, int pid, uint ustatus, int flags) {
    bool any = false;
    for (int i = 0; i < NPROC; i++) {
        struct proc* c = procs[i];
        if (c == null || c->ppid != p->pid || (pid > 0 && c->pid != pid)) continue;
        any = true;
        if (c->state != P_ZOMBIE) continue;
        if (ustatus != 0 && copyout(p, ustatus, &c->xstatus, 4) < 0) return -EFAULT;
        int cpid = c->pid;
        proc_free(c);
        return cpid;
    }
    if (!any) return -ECHILD;
    if (flags & WNOHANG) return 0;
    p->wait = W_CHILD;
    return RESTART;
}

int sys_sbrk(struct proc* p, int incr) {
    uint old = p->brk;
    uint want = old + (uint)incr;
    if ((incr > 0 && want < old) || (incr < 0 && want > old) || want < p->heap_base || want > HEAP_MAX) return -ENOMEM;
    uint from = (old + PAGE - 1) & ~(PAGE - 1), to = (want + PAGE - 1) & ~(PAGE - 1);
    if (to > from) {
        if ((int)((to - from) / PAGE) > pg_free || p->pages + (int)((to - from) / PAGE) > MAX_USER_PAGES) return -ENOMEM;
        for (uint a = from; a < to; a += PAGE) {
            if (vm_map_page(p, a, PTE_R | PTE_W) < 0) {
                for (uint b = from; b < a; b += PAGE) vm_unmap_page(p, b);
                return -ENOMEM;
            }
        }
    } else {
        for (uint a = to; a < from; a += PAGE) vm_unmap_page(p, a);
        sfence_vma();
    }
    p->brk = want;
    return (int)old;
}

// User struct procinfo: int pid, ppid, state, pages; char name[16].
int sys_procinfo(struct proc* p, int slot, uint out) {
    if (slot < 0 || slot >= NPROC) return -EINVAL;
    struct proc* q = procs[slot];
    if (q == null) return 0;
    uint d[8];
    d[0] = (uint)q->pid;
    d[1] = (uint)q->ppid;
    d[2] = (uint)q->state;
    d[3] = (uint)q->pages;
    memcpy(&d[4], q->name, 16);
    if (copyout(p, out, d, 32) < 0) return -EFAULT;
    return 1;
}

int sys_unlink(struct proc* p, uint upath) {
    char path[48];
    int r = copyinstr(p, path, upath, 48);
    if (r < 0) return r;
    int ino = fs_lookup(path);
    if (ino < 0) return ino;
    if (ino_open(ino)) return -EBUSY;
    return fs_unlink(ino) == 0 ? 0 : -EIO;
}

int sys_kill(struct proc* p, int pid) {
    struct proc* q = proc_by_pid(pid);
    if (q == null || q->state == P_ZOMBIE) return -ESRCH;
    if (pid == 1) return -EPERM;
    printk("[kernel] pid %d (%s) killed by pid %d\n", q->pid, q->name, p->pid);
    proc_exit(q, 137);
    return 0;
}

struct proc* syscall(struct proc* p) {
    p->pc += 4;
    int n = (int)p->regs[17];
    int a0 = (int)p->regs[10], a1 = (int)p->regs[11], a2 = (int)p->regs[12];
    int r;
    switch (n) {
    case 0: proc_exit(p, a0); return schedule();
    case 1: r = sys_write(p, a0, (uint)a1, a2); break;
    case 2: r = sys_read(p, a0, (uint)a1, a2); break;
    case 3: r = sys_open(p, (uint)a0, a1); break;
    case 4: r = sys_close(p, a0); break;
    case 5: r = sys_readdir(p, a0, (uint)a1); break;
    case 6: r = sys_spawn(p, (uint)a0, (uint)a1); break;
    case 7: r = sys_wait(p, a0, (uint)a1, a2); break;
    case 8: r = p->pid; break;
    case 9: r = sys_sbrk(p, a0); break;
    case 10: r = 0; p->state = P_RUNNABLE; break;
    case 11:
        r = 0;
        if (a0 > 0) {
            if (a0 > 100000) a0 = 100000;
            p->wake = read_time() + (uint)a0 * CYCLES_PER_MS;
            p->state = P_SLEEPING;
        }
        break;
    case 12: r = (int)rtc_seconds(); break;
    case 13: r = fb_map(p); break;
    case 14:
        if (fb_owner != p->pid) { r = -EPERM; break; }
        if (ev_count == 0) {
            if (a0 == 0) { r = 0; break; }
            p->wait = W_EVENT;
            r = RESTART;
            break;
        }
        r = (int)events[ev_head];
        ev_head = (ev_head + 1) % 64;
        ev_count--;
        break;
    case 15: r = sys_procinfo(p, a0, (uint)a1); break;
    case 16: r = sys_unlink(p, (uint)a0); break;
    case 17: r = sys_kill(p, a0); break;
    default: r = -ENOSYS; break;
    }
    if (r == RESTART) {
        p->pc -= 4;
        p->state = P_BLOCKED;
        return schedule();
    }
    p->regs[10] = (uint)r;
    if (p->state != P_RUNNING) return schedule();
    return p;
}
