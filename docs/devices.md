# Platform devices

Package `io.github.alenewport.silicon.dev`. Every device implements `mem.Device` and is mapped on a
`mem.Bus` by the machine builder. Devices never touch host files, the network or the wall clock:
host input arrives through explicit Java methods, and time advances only through
`tick(guestCycles)`.

Common rules:

- **Register access.** Device registers are 32-bit and must be accessed with aligned 4-byte loads
  and stores. Any other size or alignment raises `MemoryAccessException` (the CPU reports an access
  fault). Pixel memory (framebuffer) and VRAM (GPU) accept 1, 2, 4 and 8-byte accesses at any
  offset, little-endian.
- **Unknown offsets** inside a device window read as 0 and ignore writes.
- **Interrupts** are level-triggered `IrqLine`s. A device drives its line high while its interrupt
  condition holds and it is enabled; it lowers it when the guest acknowledges. `Plic.line(n)` returns
  the wire for source `n`.
- **Reads with side effects**: keyboard `DATA`, mouse `EVENT` and PLIC claim registers consume an
  entry when read. Debuggers must not read them casually.

## Suggested platform map (RV32 machine)

The machine builder (another package) decides the final map; this is the layout the devices were
designed and tested with, close to QEMU `virt` for the PLIC.

| Device       | Base          | Size                              | PLIC source |
|--------------|---------------|-----------------------------------|-------------|
| PLIC         | `0x0C00_0000` | `0x20_0000 + 0x1000 × contexts`   | —           |
| Keyboard     | `0x1000_1000` | `0x10`                            | 2           |
| Mouse        | `0x1000_2000` | `0x20`                            | 3           |
| Block device | `0x1000_3000` | `0x20`                            | 4           |
| RTC          | `0x1000_4000` | `0x20`                            | 5           |
| Framebuffer  | `0x2000_0000` | `0x1000 + pages × 4 × W × H`      | 6 (vsync)   |
| GPU          | `0x3000_0000` | `0x1000 + VRAM` (4 MiB default)   | 7           |

Source 1 is left for the UART owned by the CPU/peripheral team (`dev.riscv`).

## PLIC — `Plic`

Simplified RISC-V Platform-Level Interrupt Controller with sources 1..31 and priorities 0..7. The
register layout follows the PLIC specification, so a standard driver works. Contexts: context
`2h` is hart *h* M-mode, `2h+1` is hart *h* S-mode; `new Plic(name)` has 2 contexts (hart 0),
`new Plic(name, n)` up to 15872.

| Offset                      | Access | Meaning |
|-----------------------------|--------|---------|
| `0x000000 + 4 × s`          | RW     | Priority of source `s` (0..7, upper bits ignored). Source 0 is hardwired to 0. Priority 0 never interrupts. |
| `0x001000`                  | RO     | Pending bits; bit `s` = source `s`. |
| `0x002000 + 0x80 × c`       | RW     | Enable bits of context `c` (bit 0 always reads 0). |
| `0x200000 + 0x1000 × c`     | RW     | Priority threshold of context `c` (0..7). |
| `0x200004 + 0x1000 × c`     | R      | **Claim**: returns the highest-priority pending source enabled for `c` with priority > threshold (ties: lowest id), or 0. The source becomes *in flight* and stops being pending. |
| `0x200004 + 0x1000 × c`     | W      | **Complete**: write the claimed id. Ids not in flight are ignored. |

All sources are level-triggered: a source is pending while its line is high and it is not in
flight. After completion it is pending again if the line is still high.

CPU integration: `boolean interruptPending(int context)` is true while context `c` has a claimable
interrupt; the CPU should reflect `interruptPending(0)` into `mip.MEIP` and `interruptPending(1)`
into `mip.SEIP` each step. Host helpers `claim`, `complete`, `pending`, `setLevel` exist for tests.
`reset()` clears priorities, enables, thresholds and claims; line levels belong to the devices.

## Framebuffer — `Framebuffer`

Linear 32-bit XRGB8888 framebuffer (byte order in memory B, G, R, X), 1..4096 × 1..4096, one or two
pages. Default `new Framebuffer(name, irq)`: 320 × 240, 2 pages, vsync every 166 666 cycles
(60 Hz at 10 MHz).

| Offset   | Access | Register      | Meaning |
|----------|--------|---------------|---------|
| `0x00`   | RO     | WIDTH         | pixels |
| `0x04`   | RO     | HEIGHT        | pixels |
| `0x08`   | RO     | STRIDE        | bytes per row (= 4 × WIDTH) |
| `0x0C`   | RO     | FORMAT        | 1 = XRGB8888 |
| `0x10`   | RO     | PAGES         | 1 or 2 |
| `0x14`   | RW     | FRONT         | displayed page. A write *requests* a flip; it takes effect at the next vsync. Values ≥ PAGES are ignored. Reads return the page currently displayed. |
| `0x18`   | RO     | VSYNC         | vsync counter (low 32 bits) |
| `0x1C`   | RW     | CTRL          | bit 0: vsync interrupt enable |
| `0x20`   | RW1C   | STATUS        | bit 0: a vsync happened since last cleared |
| `0x24`   | RO     | PAGE_BYTES    | bytes per page |
| `0x1000` | RW     | pixels        | page *p* at `0x1000 + p × PAGE_BYTES`; pixel (x, y) at `+ y × STRIDE + 4 × x` |

Interrupt: high while `CTRL.0 && STATUS.0`. A tick spanning several frames counts them all but
raises one interrupt.

Host API: `frame()` (copy of the displayed page as opaque ARGB `int[]`, ready for JavaFX
`PixelWriter`), `toPng()`, `pixels()` (live array of all pages, used by the GPU's PRESENT),
`frontPage()`, `vsyncCount()`. `Png.encode(w, h, argb)` is a dependency-free PNG encoder
(`java.util.zip` only) for headless screenshots.

## Keyboard — `Keyboard`

| Offset | Access | Register | Meaning |
|--------|--------|----------|---------|
| `0x0`  | R / W  | STATUS   | bit 0 READY (FIFO not empty), bit 1 OVERFLOW (sticky; write 1 to bit 1 to clear) |
| `0x4`  | R      | DATA     | pops one event; 0 when empty |
| `0x8`  | RW     | CTRL     | bit 0: interrupt enable |
| `0xC`  | RO     | COUNT    | queued events (0..64) |

Event word: `bit 31` VALID, `bit 8` RELEASED, `bits 7..0` key code. Key codes are ASCII for
printable keys and control characters (`0x08` backspace, `0x09` tab, `0x0A` enter, `0x1B` escape,
`0x7F` delete) plus `0x80` up, `0x81` down, `0x82` left, `0x83` right, `0x84` home, `0x85` end,
`0x86` page up, `0x87` page down, `0x88` insert, `0x89` shift, `0x8A` ctrl, `0x8B` alt, `0x8C` meta,
`0x90..0x9B` F1..F12. Shift is reported as its own key; the guest applies it (the host may also
press already-shifted ASCII such as `'A'`).

The FIFO holds 64 events; further events are dropped and OVERFLOW is set. Interrupt: high while
`CTRL.0` and the FIFO is not empty, so reading DATA until empty acknowledges it.

Host API: `press(code)`, `release(code)` (code 1..255), thread-safe.

## Mouse — `Mouse`

Absolute pointer over a `width × height` area (normally the framebuffer), buttons 0 left,
1 right, 2 middle.

| Offset | Access | Register | Meaning |
|--------|--------|----------|---------|
| `0x00` | R / W  | STATUS   | bit 0 READY, bit 1 OVERFLOW (write 1 to bit 1 to clear) |
| `0x04` | RO     | X        | current x |
| `0x08` | RO     | Y        | current y |
| `0x0C` | RO     | BUTTONS  | current button bits |
| `0x10` | R      | EVENT    | pops one event; 0 when empty |
| `0x14` | RW     | CTRL     | bit 0: interrupt enable |
| `0x18` | RO     | COUNT    | queued events |

Event word: `bit 31` VALID, `bits 26..24` buttons, `bits 23..12` y, `bits 11..0` x — a snapshot
queued on every change of position or buttons (no event when nothing changed). FIFO and interrupt
rules as for the keyboard.

Host API: `move(x, y)` (clamped to the area), `press(button)`, `release(button)`, thread-safe.

## Block device — `BlockDevice` and `DiskImage`

A virtual disk of 512-byte sectors held in a `DiskImage` (in memory). The host loads image bytes
itself (for example `Files.readAllBytes`) and passes them to `DiskImage.of(bytes)`; the device
never reads files. `DiskImage` also offers `blank(sectors)`, `readSector`, `writeSector`,
`usedSectors`, `hexdump(sector)`, `summary()` and `bytes()` (copy, for saving).

| Offset | Access | Register | Meaning |
|--------|--------|----------|---------|
| `0x00` | RO     | CAPACITY | sectors on the disk |
| `0x04` | RW     | SECTOR   | first sector (unsigned) |
| `0x08` | RW     | COUNT    | sectors to transfer (unsigned, ≥ 1) |
| `0x0C` | RW     | BUFFER   | guest physical address of the DMA buffer |
| `0x10` | W      | COMMAND  | 1 READ (disk → memory), 2 WRITE (memory → disk) |
| `0x14` | R / W  | STATUS   | 0 IDLE, 1 BUSY, 2 DONE, 3 ERR_RANGE, 4 ERR_DMA, 5 ERR_COMMAND, 6 ERR_READONLY. Writing any value while not busy acknowledges (→ IDLE). |
| `0x18` | RW     | CTRL     | bit 0: completion interrupt enable |
| `0x1C` | RO     | FLAGS    | bit 0: read-only disk |

Sequence: program SECTOR, COUNT, BUFFER; write COMMAND. The arguments are latched and checked
immediately: a bad command, `COUNT = 0`, `SECTOR + COUNT > CAPACITY` or a write to a read-only disk
complete at once with the matching error. Otherwise STATUS is BUSY for
**1000 + 100 × COUNT guest cycles**; then the transfer happens and STATUS becomes DONE, or
ERR_DMA if the whole buffer is not inside a single RAM mapping (unmapped memory, MMIO, or ROM for
READ). Memory is untouched until completion. Commands written while BUSY are ignored.
Interrupt: high while `CTRL.0` and STATUS is DONE or an error.

DMA writes go through `Ram.load`, so the debugger's dirty-page tracking sees them.

## RTC / periodic timer — `Rtc`

Cycle-driven clock for any machine (independent of the RISC-V CLINT).
`new Rtc(name, frequency, irq)`; `frequency` (cycles per second) only scales SECONDS.

| Offset | Access | Register | Meaning |
|--------|--------|----------|---------|
| `0x00` | RO     | COUNT_LO | cycle counter, low word; reading it latches the high word |
| `0x04` | RO     | COUNT_HI | high word latched by the last COUNT_LO read (tear-free 64-bit read) |
| `0x08` | RW     | PERIOD   | periodic interrupt every PERIOD cycles (0 = off); writing restarts the period |
| `0x0C` | RW1C   | STATUS   | bit 0: a period elapsed |
| `0x10` | RW     | CTRL     | bit 0: interrupt enable |
| `0x14` | RO     | SECONDS  | `epoch + COUNT / frequency` (low 32 bits) |
| `0x18` | RO     | FREQ     | cycles per second |

Periods are counted from when PERIOD was written, not from the last tick call; missed periods
coalesce into one STATUS bit. Host API: `setEpochSeconds(s)` (the host decides what "now" is,
keeping runs reproducible), `cycles()`.

## Limitations

- All registers need 32-bit accesses, so 8/16-bit machines need a width adapter on their bus.
- The PLIC is a single-level interrupt model; there is no edge-triggered gateway or per-hart
  preemption logic beyond threshold/priority.
- The mouse is absolute only (no relative motion or wheel).
- The block device runs one request at a time; there is no queueing or scatter-gather.
