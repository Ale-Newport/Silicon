# SiliconOS

SiliconOS is a small teaching operating system that boots on the simulated RISC-V reference
computer (`RiscvComputer`: RV32IMA, 64 MiB RAM, 10 MHz). Firmware, kernel and user programs are
written in SiliconC with a few short RISC-V assembly files, compiled, assembled and linked by
Silicon's own toolchain, and stored on an SFS disk image. Nothing in the guest can reach host files
or the network: its only I/O is the simulated devices.

Sources: `silicon-core/src/main/resources/silicon/os/` (`firmware/`, `kernel/`, `user/`, `lib/`,
`files/`); host side: `io.github.alenewport.silicon.os.SiliconOs` and `SfsImage`.

## Building and booting from Java

```java
byte[] disk = SiliconOs.buildDisk();             // SFS image: kernel + programs + files (deterministic)
RiscvComputer pc = SiliconOs.newComputer();      // that disk, firmware loaded at 0x8000_0000
pc.machine().uart().setTransmitListener(b -> System.out.print((char) b));
pc.run(3_000_000);                               // boots to the "$ " prompt (~1.5 M steps)
for (char c : "ls\n".toCharArray()) pc.machine().uart().receive(c);   // FIFO holds 16 bytes
pc.run(1_000_000);
```

`SiliconOs.firmware()`, `kernel()` and `program(name)` expose the individual images
(`program` returns an ELF executable). `newComputer(byte[] disk)` boots another image, e.g. one
saved from `pc.disk().disk().bytes()` after the guest wrote files. Building takes a fraction of a
second; images are cached and building twice gives identical bytes (tested).

## Boot sequence

1. The host loads the firmware (flat binary, ~6 KiB) at `0x8000_0000`; the hart starts there in M-mode.
2. **Firmware** (`firmware/fw.s`, `fw.sc`): zeroes its `.bss`, installs its trap vector, probes the
   RAM size in 1 MiB steps (a load past the end raises an access fault that the handler absorbs),
   reads the SFS superblock and the kernel (one DMA request, polled) to `0x8010_0000`, delegates
   exceptions 0-8, 12, 13, 15 and the supervisor interrupts to S-mode, enables the counters for
   S-mode, and `mret`s to the kernel in S-mode with `a0` = hart id, `a1` = RAM size.
3. **Kernel** (`kernel/entry.s`, `main.sc`): zeroes `.bss`, sets up the page allocator and kernel
   heap, builds the kernel page table and turns on Sv32, installs `stvec`, initialises the UART,
   keyboard, mouse, framebuffer (clears the screen), PLIC and file system, arms the timer, starts
   `shell` as process 1 and enters it.

## SBI-like firmware interface

`ecall` from S-mode, function in `a7` (legacy SBI v0.1 numbers), result in `a0`:

| a7 | Function | Notes |
|---|---|---|
| 0 | `set_timer(lo, hi)` | writes `mtimecmp`, clears the pending S timer, enables MTIE |
| 1 | `console_putchar(c)` | UART |
| 2 | `console_getchar()` | byte or -1 |
| 8 | `shutdown(code)` | syscon power-off with `code` (0 = success) |
| other | | returns -2 |

The machine timer interrupt is forwarded as `mip.STIP` (and MTIE is disabled until the next
`set_timer`). Any other trap reaching M-mode is reported and powers off with code 3.

## Memory layout

Physical: firmware and its stacks at `0x8000_0000` (< 1 MiB); kernel image at `0x8010_0000`
(~25 KiB plus a 16 KiB kernel stack in `.bss`); the 256 KiB kernel heap right after it; every
remaining page up to the end of RAM is handed out by the page allocator (a bump pointer plus a free
list; pages are zeroed on allocation).

Every address space contains the kernel mappings as 4 MiB megapages without the U bit: RAM mapped
1:1 (RWX), the PLIC (`0x0C00_0000`), the I/O window `0x1000_0000` (UART, keyboard, mouse, disk,
RTC) and the framebuffer (`0x2000_0000`). The kernel therefore runs in any process's address space
and needs no trampoline. User memory always goes through second-level tables:

| User virtual address | Contents |
|---|---|
| `0x0000_0000` - `0x0000_FFFF` | unmapped (null pointers fault) |
| `0x0001_0000` | program text + read-only data (R-X) |
| next 4 KiB page | data + bss (RW-; `crt0.s` page-aligns `.data`, so code is not writable) |
| up to `0x0800_0000` | heap, grown with `sbrk` (RW-) |
| `0x0BEE_F000` | unmapped guard page |
| `0x0BEF_0000` - `0x0BF0_0000` | 64 KiB stack (RW-), argv strings at the top |
| `0x5000_0000` | framebuffer window after `SYS_FBMAP` (registers, pixels at +0x1000) |

Limits per process: 4096 user pages (16 MiB), 8 file descriptors, 16 arguments / 1 KiB of argument
strings. System limits: 16 processes, 32 open files, 64 directory entries.

## Kernel structure

| File | Contents |
|---|---|
| `entry.s` | `_start`, trap entry/exit, `sbi_call`, CSR helpers |
| `defs.sc` | constants, `struct proc`, `struct file`, on-disk directory entry |
| `mem.sc` | page allocator, `kmalloc`/`kfree` (on `lib/heap.sc`), Sv32 page tables, `copyin`/`copyout` |
| `console.sc` | UART output, `printk`, console input ring buffer, keyboard to console translation |
| `fs.sc` | DMA disk driver, SFS |
| `proc.sc` | process table, ELF loader, exit, timer, round-robin scheduler |
| `trap.sc` | `trap_handler`, PLIC, keyboard/mouse/event queue, framebuffer, RTC |
| `syscall.sc` | system calls |
| `main.sc` | `kmain` |

**Traps.** The kernel always runs with `sstatus.SIE = 0` on a single kernel stack, so it is never
interrupted and needs no locks. `sscratch` points to the current process's trap frame (the first
field of `struct proc`); `trap_entry` saves all 31 registers and `sepc` there, calls
`trap_handler`, and `trap_return` resumes whichever process it returns (setting `SPP = U`,
`SPIE = 1`). A trap taken in S-mode is a kernel bug: it is reported and the machine powers off.

**Blocking without kernel threads.** A process is fully described by its trap frame. A system call
that must wait (console read, `wait`, input event) marks the process blocked and rewinds its `pc`
to the `ecall`; when the event happens the process becomes runnable and simply executes the call
again. `sleep` stores a wake-up time instead.

**Scheduler.** Round robin over the process table. The timer (via SBI) fires every 100 000 cycles
(10 ms); a timer interrupt in user mode re-arms it, wakes sleepers and switches to the next
runnable process (`yield` does the same). With nothing runnable the kernel executes `wfi` and
polls `sip` for the timer and the PLIC. Switching writes `satp`, which also flushes the TLB.

**Isolation.** A user exception (page/access fault, illegal instruction, misaligned access,
breakpoint) kills the process with the message
`[kernel] pid N (name) killed: <cause> at pc=... addr=...` and exit status `128 + scause`; its
memory, files and display ownership are released and the kernel keeps running. The kernel never
dereferences user pointers directly: `copyin`/`copyout` walk the process's page table in software
and require U plus R (or W) on every page, so pointers into the kernel, unmapped memory, read-only
code or the framebuffer window fail with `EFAULT`.

**Processes.** `spawn` loads an ELF32 RISC-V executable from the disk: header, program headers
and every `PT_LOAD` segment are validated (user range, sizes, file bounds, entry inside an
executable segment) before pages are mapped with the segment's permissions (pages shared by two
segments get the union). File descriptors 0-2 are the console. Children of an exiting process are
handed to process 1; when process 1 exits the machine powers off with its exit status.

## System calls

`ecall` with the number in `a7`, arguments in `a0`-`a2`, result in `a0`; negative results are
`-errno` (EPERM 1, ENOENT 2, ESRCH 3, EIO 5, E2BIG 7, ENOEXEC 8, EBADF 9, ECHILD 10, EAGAIN 11,
ENOMEM 12, EFAULT 14, EBUSY 16, EINVAL 22, ENFILE 23, EMFILE 24, ENOSPC 28, ENAMETOOLONG 36,
ENOSYS 38).

| # | Call | Result / behaviour |
|---|---|---|
| 0 | `exit(status)` | does not return |
| 1 | `write(fd, buf, n)` | bytes written (console or file; files opened without `O_WRITE` give EBADF) |
| 2 | `read(fd, buf, n)` | up to 256 bytes; console blocks until at least one byte is available; 0 at end of file |
| 3 | `open(path, flags)` | fd. Flags: `O_WRITE` 1, `O_CREATE` 2, `O_TRUNC` 4, `O_APPEND` 8 (reading is always allowed) |
| 4 | `close(fd)` | 0 |
| 5 | `readdir(n, dirent*)` | 1 and `{char name[48]; uint size; uint flags}` for the n-th file, 0 past the end |
| 6 | `spawn(path, argv)` | pid of a new process running `path` (argv may be null) |
| 7 | `wait(pid, status*, flags)` | pid of a reaped child (`pid` -1 = any); `flags` 1 = WNOHANG (returns 0); ECHILD |
| 8 | `getpid()` | pid |
| 9 | `sbrk(increment)` | previous break; ENOMEM beyond `0x0800_0000`, free memory or the page limit |
| 10 | `yield()` | 0 |
| 11 | `sleep(ms)` | 0 after at least `ms` milliseconds (at most 100 s) |
| 12 | `time()` | RTC seconds (`Rtc.setEpochSeconds` on the host decides the epoch) |
| 13 | `fb_map()` | `0x5000_0000`: maps the framebuffer registers and pixels into the caller; EBUSY if another process owns it |
| 14 | `input_event(block)` | next key/mouse event of the framebuffer owner, 0 if none and `block` = 0; EPERM for others |
| 15 | `procinfo(slot, out*)` | 1 and `{pid, ppid, state, pages, char name[16]}`, 0 for an empty slot, EINVAL past the table |
| 16 | `unlink(path)` | 0; EBUSY while the file is open |
| 17 | `kill(pid)` | 0; the process exits with status 137; EPERM for process 1 |

User programs can also read `cycle`, `time` and `instret` directly (`scounteren = 7`).

## File system (SFS)

The disk format is defined by `SfsImage` (superblock, a directory of 64-byte entries, contiguous
files, the kernel stored first). `SiliconOs.buildDisk()` makes an 8192-sector (4 MiB) image with an
8-sector directory (64 entries); programs carry the executable flag.

The kernel caches the superblock fields and the whole directory (entries pointing outside the disk
are ignored) and writes every change through. Reads and writes go sector by sector through a
bounce buffer. Because files are contiguous: a new or truncated file is placed at the end of the
used area; a file can grow into a new sector only while it is the last file on the disk (otherwise
the write stops with ENOSPC, possibly after a partial write); freed space is never reused. A file
cannot be truncated or unlinked while open. There are no directories.

## Drivers

| Device | Driver |
|---|---|
| UART | output by writing THR; input by the receive interrupt (PLIC source 1) into a 256-byte console buffer (`\r` becomes `\n`) |
| Keyboard | interrupt-driven (source 2). Key presses become console bytes (letters honour shift) unless a process owns the framebuffer; then key events go to its event queue |
| Mouse | interrupt-driven (source 3); events go to the framebuffer owner's queue (64 entries, extra events dropped) |
| Disk | DMA, one request at a time, status polled (the completion interrupt is not used) |
| RTC | `SECONDS` register for `time()` (the periodic interrupt is not used) |
| Framebuffer | cleared at boot; mapped into the GUI process on request. The GPU is not used |

Event words: keys are the keyboard's word (bit 8 released, bits 7-0 key code); mouse events are
the mouse's word with bit 30 set (bits 26-24 buttons, 23-12 y, 11-0 x).

## User space

`user/crt0.s` (`_start` calls `main(argc, argv)` then `exit`; `syscall`; `cycles`) and
`user/ulib.sc`: system call wrappers, buffered `printf`/`putchar`/`puts` (flushed at newline and
before any call that can block or exit) on top of `fmt_vprintf`, `malloc`/`free` on `sbrk` (shared
allocator `lib/heap.sc`, also used for the kernel heap), `atoi`, `strerror`, a small LCG.

### Shell (process 1)

Prompt `$ `, line editing with backspace/delete, words separated by spaces, `&` at the end runs a
program in the background (finished background jobs are reported before the next prompt). Built-ins:

| Command | Effect |
|---|---|
| `help` | built-ins and the programs on the disk |
| `ls` | files with sizes (`*` = executable) |
| `cat FILE...` | print files |
| `echo TEXT [> FILE \| >> FILE]` | print, or write/append to a file |
| `ps` | process table |
| `rm FILE...` | delete files |
| `clear` | ANSI clear screen |
| `exit [CODE]` | end the shell, which powers the machine off with CODE |

Any other word runs the program of that name and waits for it; a non-zero exit status is reported.

### Programs

| Program | What it does |
|---|---|
| `hello [ARGS]` | greets, prints its arguments |
| `spin CHAR [N]` | prints CHAR N times with busy loops in between (never yields): `spin a &` then `spin b` shows preemption |
| `fault MODE` | `kernel`, `null`, `code`, `stack`, `illegal`, `mmio`: each gets killed by the kernel |
| `errtest` | 40 checks of system call error paths and a few successful calls |
| `gui` | the desktop (below) |
| `bench`, `bench_*` | the benchmarks (below) |

### GUI

`gui` maps the framebuffer (320x240 XRGB, page 0) and draws a desktop, a task bar and a window with
a title bar, close box and text in an original 5x7 font (`user/font.sc`). A mouse cursor with a
save-under buffer follows mouse events; dragging the title bar moves the window (full redraw);
typed keys appear in the window; the status line shows the mouse position, left button and event
count. ESC or the close box quits and clears the screen; the console gets the keyboard back.

## Benchmarks

`bench` runs each benchmark as its own process and prints a summary line. Each one checks its
result without trusting the code under test and prints the cycles it took (from `rdcycle`, so the
kernel and other processes running meanwhile are included):

| Program | Work | Self-check |
|---|---|---|
| `bench_arith` | Collatz steps 1..1500, 400 gcds, integer square roots | step total 95708; gcd·lcm = a·b; r² ≤ n < (r+1)² |
| `bench_sort` | quicksort 3000 ints, 1000 binary searches | ordered, sum and xor preserved, present keys found, absent keys not |
| `bench_matmul` | 32x32 integer matrix product | Freivalds: (AB)v = A(Bv) |
| `bench_recurse` | fib(20), Hanoi(14), Ackermann(2,3), recursive sum depth 1000 | closed forms |
| `bench_compress` | LZ77 (64-byte window) on 2 KiB of text, RLE on 2 KiB | exact round trips, output smaller |
| `bench_image` | 3x3 box blur of a 64x64 image, direct and separable | both equal, constant image unchanged, histogram total |
| `bench_graph` | BFS on a 48x48 grid, open and with walls | Manhattan distances; BFS certificate on the walled grid |
| `bench_parallel` | primes below 100000 with 4 worker processes (segmented sieve) | total 9592 |

A full `bench` run takes about 24 million guest cycles. With one hart `bench_parallel` measures
process overhead, not speed-up.

## Tests

`silicon-core/src/test/java/io/github/alenewport/silicon/os/` (all run the real guest code on the
simulated computer; the `Guest` helper types into the UART and waits for output with step budgets):

* `FirmwareTest`: kernel loading and every SBI call with a hand-written S-mode test kernel
  (delegated illegal instruction, timer forwarding, counters), and refusal of a non-SFS disk.
* `SiliconOsTest`: disk contents and deterministic builds, boot to the prompt within 3 M steps,
  `ls`/`cat`/`help`, running programs with arguments, unknown commands, backspace editing,
  `echo >`/`>>` writing files that reach the disk image, `rm`, keyboard input to the console,
  `exit` powering off with the exit code.
* `ProcessesTest`: two never-yielding processes interleave under the timer; each `fault` mode is
  killed with the right cause while the shell keeps working and `ps` shows no leftovers; `errtest`.
* `GuiTest`: framebuffer pixels for the desktop, window, title text and cursor; the cursor follows
  the mouse and restores the background; typing changes the window; dragging moves the window;
  ESC returns the keyboard to the console; a second `gui` gets EBUSY.
* `BenchTest`: all eight benchmarks pass their self-checks.

## Limitations

* One hart; no SMP, no kernel preemption, no kernel threads.
* No PMP: the firmware is not protected from the kernel (S-mode can write all of RAM).
* No `fork`/`exec`, signals, pipes, redirection other than `echo > file`, current directory or
  subdirectories; no `stdin` redirection for spawned programs (they share the console).
* No demand paging, copy-on-write or swapping; all pages are allocated eagerly.
* The disk driver polls; there is no buffer cache, so every file access does DMA.
* SFS limitations above (contiguous files, space never reclaimed).
* The console has no line discipline in the kernel; the shell does its own editing. Keyboard
  translation covers ASCII, shift for letters only.
* The GUI is a single program drawing directly on page 0; there is no window system or double
  buffering, and the GPU is unused.
* Exit status of a killed process is `128 + scause` (or 137 for `kill`), a convention of this OS.
