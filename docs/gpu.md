# Silicon virtual GPU

Package `io.github.alenewport.silicon.gpu`. An educational GPU: a command processor reading a ring
buffer in its own VRAM, a 2D engine, a fixed-point 3D pipeline with an edge-function rasterizer
and depth buffer, and programmable "compute units" running a tiny shader bytecode for fragments
and general compute. It is deliberately simple and fully deterministic.

```
guest CPU ──MMIO──► registers ─► command processor ─► 2D engine ───────┐
          ──MMIO──► VRAM window      │                3D pipeline ─► fragments ─► compute units ─► VRAM target
                                     │                DISPATCH ─────────────────► compute units ─► VRAM
                                     └─ FENCE / error ─► IRQ             PRESENT ─► Framebuffer page
```

Construction: `new Gpu(name, framebuffer, irq)` (4 MiB VRAM, 4 compute units × 16 lanes) or
`new Gpu(name, vramBytes, computeUnits, lanes, framebuffer, irq)`. Host API: `setParallel(boolean)`,
`stats()`, `vram()`, `isBusy()`, `errorCode()`.

## Registers

All registers are 32-bit, aligned word access only. VRAM is mapped at offset `0x1000` and accepts
any access size.

| Offset | Access | Register     | Meaning |
|--------|--------|--------------|---------|
| `0x00` | RO     | ID           | `0x55504753` ("SGPU") |
| `0x04` | RO     | VRAM_SIZE    | bytes |
| `0x08` | RO     | STATUS       | bit 0 BUSY (commands pending or the last one's cost not yet elapsed), bit 1 ERROR |
| `0x0C` | W      | CTRL         | bit 0 RESET: clear ERROR, discard pending commands (HEAD := TAIL) |
| `0x10` | RW     | IRQ_ENABLE   | bit 0 fence, bit 1 error |
| `0x14` | RW1C   | IRQ_STATUS   | bit 0 fence executed, bit 1 error |
| `0x18` | RW     | RING_BASE    | VRAM byte address of the ring (multiple of 4). Writing resets HEAD and TAIL to 0. |
| `0x1C` | RW     | RING_SIZE    | ring size in bytes (multiple of 4, ≥ 8, inside VRAM). Writing resets HEAD and TAIL. |
| `0x20` | RO     | RING_HEAD    | byte offset of the next command the GPU will read |
| `0x24` | RW     | RING_TAIL    | byte offset just past the last published word (guest-owned) |
| `0x28` | RO     | FENCE        | argument of the last FENCE executed |
| `0x2C` | RO     | ERROR        | 0 none, 1 RING, 2 COMMAND, 3 ADDRESS, 4 ARGUMENT, 5 SHADER |
| `0x30` | RO     | ERROR_AT     | ring offset of the failing command |
| `0x34` | RO     | COMPUTE_UNITS| number of compute units |
| `0x38` | RO     | LANES        | lanes per unit (wave width) |
| `0x40` | RO     | CYCLES_LO    | modelled GPU cycles (low word) |
| `0x44` | RO     | CYCLES_HI    | high word |
| `0x48` | RO     | COMMANDS     | commands executed |
| `0x4C` | RO     | PIXELS       | pixels written to render targets |
| `0x50` | RO     | TRIANGLES    | triangles rasterized (after culling and dropping) |
| `0x54` | RO     | INVOCATIONS  | shader invocations (fragments shaded + compute items) |
| `0x58` | RO     | INSTRUCTIONS | shader instructions executed |
| `0x5C` | RO     | FAULTS       | contained shader faults (see Shaders) |

Interrupt line: high while `IRQ_STATUS & IRQ_ENABLE` is non-zero.

## Command ring

The ring is a circular buffer of 32-bit words in VRAM at `[RING_BASE, RING_BASE + RING_SIZE)`.
A command is a header word `opcode | argc << 16` followed by `argc` argument words; it may wrap
around the end of the ring. The guest writes words at TAIL, then stores the new TAIL; the GPU
consumes from HEAD. The ring is empty when HEAD = TAIL, so keep one word free (full when
`TAIL + 4 ≡ HEAD`). If TAIL points into the middle of a command the GPU waits for the rest.

On an error the GPU stops at the failing command (it is not consumed), sets ERROR/ERROR_AT and
raises the error interrupt. Recovery: write `CTRL = 1`, clear `IRQ_STATUS`. Errors: **RING** bad
ring registers; **COMMAND** unknown opcode or wrong argc; **ADDRESS** a surface, vertex buffer or
shader outside VRAM or misaligned; **ARGUMENT** no render target, sizes out of 1..4096,
coordinates outside ±32768 for LINE/TRIANGLE/VIEWPORT, bad page/slot/index, grid too large;
**SHADER** invalid program.

Surfaces (render target, depth buffer, texture) are `width × height` 32-bit words, row-major, at a
word-aligned VRAM byte address, 1..4096 in each dimension. Colours are ARGB8888 (alpha used only
by BLIT transparency and shaders).

## Commands

| Op   | Name          | Args | Arguments and effect |
|------|---------------|------|----------------------|
| 0x00 | NOP           | 0 | — |
| 0x01 | FENCE         | 1 | value → FENCE register, sets IRQ_STATUS.0 |
| 0x02 | SET_TARGET    | 3 | addr, width, height. Also resets the viewport to the full target. |
| 0x03 | SET_DEPTH     | 1 | addr of a depth surface the size of the target (checked when used) |
| 0x04 | CLEAR         | 1 | colour → whole target |
| 0x05 | CLEAR_DEPTH   | 1 | value → whole depth buffer (e.g. `0x7FFFFFFF`, or 1.0 = `0x10000`) |
| 0x06 | PIXEL         | 3 | x, y, colour (clipped) |
| 0x07 | LINE          | 5 | x0, y0, x1, y1, colour — Bresenham, both endpoints drawn, clipped per pixel |
| 0x08 | RECT          | 5 | x, y, w, h, colour — 1-pixel outline |
| 0x09 | FILL_RECT     | 5 | x, y, w, h, colour (clipped; w or h ≤ 0 draws nothing) |
| 0x0A | SET_TEXTURE   | 3 | addr, width, height — source for BLIT and shader TEX |
| 0x0B | BLIT          | 7 | sx, sy, w, h, dx, dy, flags — copies a texture block to the target, clipped against both; flags bit 0 TRANSPARENT skips texels whose alpha is 0 (sprites) |
| 0x0C | PRESENT       | 1 | framebuffer page — copies the target (clipped to the display) into that page |
| 0x0D | TRIANGLE      | 9 | x0, y0, c0, x1, y1, c1, x2, y2, c2 — 2D triangle in integer pixel coordinates, either winding, per-vertex colours interpolated (or flat), no depth test; runs the fragment shader if one is set |
| 0x0E | SET_STATE     | 1 | flags: bit 0 DEPTH (test `z < stored`, then write), bit 1 CULL_BACK, bit 2 FLAT (colour of the first vertex) |
| 0x0F | SET_MATRIX    | 17 | slot (0 PROJECTION, 1 MODELVIEW), then 16 entries row-major, 16.16 fixed point |
| 0x10 | SET_VIEWPORT  | 4 | x, y, w, h in pixels |
| 0x11 | DRAW          | 2 | vertex buffer addr, vertex count (multiple of 3) — triangle list |
| 0x12 | SET_SHADER    | 2 | fragment shader addr, length in words (length 0 = no shader) |
| 0x13 | SET_CONST     | 2 | index 0..15, value → shader constant c[index] |
| 0x14 | DISPATCH      | 4 | shader addr, length in words, gridX, gridY — runs a compute shader once per cell |

### 3D pipeline (DRAW)

Vertex format, 6 words: `x, y, z` (16.16 object space), `colour` (ARGB), `u, v` (16.16).

1. **Transform**: `clip = P × MV × (x, y, z, 1)` in 16.16 (the composite matrix saturates to the
   int range).
2. **Drop** (no clipping): a triangle is discarded if any vertex has `w < 1/256`, a clip
   coordinate outside the int range, `|z/w| > 1` (outside near/far), or `|x/w|` or `|y/w| > 16`
   (guard band). Triangles partly off-screen inside the guard band are clipped by the rasterizer's
   bounding box.
3. **Perspective divide and viewport**: `sx = vx + (x/w + 1) · vw/2`, `sy = vy + (1 − y/w) · vh/2`
   in 28.4 fixed point (y grows downwards on screen).
4. **Culling**: front faces are counter-clockwise as seen on the display (OpenGL convention); with
   CULL_BACK, clockwise triangles are skipped.
5. **Rasterization**: edge functions evaluated at pixel centres; pixels exactly on an edge belong
   to the triangle only for top and left edges (top-left rule), so meshes have no gaps or double
   pixels. Attributes (colour per channel, z, u, v) are interpolated linearly in screen space
   (no perspective correction).
6. **Per band of 64 rows**: early depth test against the depth buffer, fragment shader on the
   compute units, then depth and colour writes in raster order.

### Shaders

A program is up to 1024 words. Instruction word:
`op | d << 8 | a << 12 | b << 16 | imm12 << 20` (imm12 signed, -2048..2047). Registers r0..r15
are 32-bit integers; "fx" means 16.16 fixed point.

| Op | Name | Effect |
|----|------|--------|
| 0  | END  | stop |
| 1  | MOV  | rd = ra |
| 2  | LDI  | rd = next word (two-word instruction) |
| 3  | LDC  | rd = c[imm & 15] |
| 4  | ADD  | rd = ra + rb |
| 5  | SUB  | rd = ra − rb |
| 6  | MUL  | rd = (ra × rb) >> 16 (fx) |
| 7  | IMUL | rd = ra × rb (integer, low 32 bits) |
| 8  | DIV  | rd = (ra << 16) / rb (fx, saturating; 0 if rb = 0) |
| 9..11 | AND, OR, XOR | bitwise |
| 12..14 | SHL, SHR, SAR | shift ra by rb & 31 (SHR logical, SAR arithmetic) |
| 15, 16 | MIN, MAX | signed |
| 17 | ADDI | rd = ra + imm |
| 18 | SLT  | rd = ra < rb (signed) ? 1 : 0 |
| 19 | LD   | rd = VRAM word at byte address ra + 4 × imm |
| 20 | ST   | VRAM word at ra + 4 × imm = rd (compute shaders only) |
| 21 | TEX  | rd = texel of the bound texture at (u = ra, v = rb) fx, nearest, wrapping |
| 22 | CMUL | per-channel colour multiply, `(x·y + 127) / 255` |
| 23 | CADD | per-channel saturating add |
| 24 | KILL | discard the fragment and stop |
| 25 | BZ   | if ra = 0: pc += imm (relative to the next instruction) |
| 26 | BNZ  | if ra ≠ 0: pc += imm |

Inputs/outputs. **Fragment**: r0 = x, r1 = y, r2 = interpolated colour, r3 = u, r4 = v, r5 = z;
the final r2 is written (unless KILL). **Compute**: r0 = x, r1 = y, r2 = y × gridX + x; results
leave through ST. All other registers start at 0. Constants c0..c15 are shared by all shaders.

Robustness: unknown opcodes are rejected at SET_SHADER/DISPATCH (ERROR 5). At run time an
out-of-range or misaligned LD returns 0, an out-of-range ST (or any ST in a fragment shader) is
dropped, TEX without a texture returns 0, a branch outside the program ends it, and an invocation
stops after 1024 executed instructions; each of these increments FAULTS. A guest cannot crash or
hang the host; the worst case is one DISPATCH of 2^20 invocations × 1024 instructions.

Memory semantics (deterministic by construction): invocations are grouped in waves of LANES and
processed in batches of 64 waves. Within a batch every load sees VRAM as before the batch; stores
are buffered and applied after the batch in invocation order (the highest index wins a race).
Fragment shaders see VRAM as before their 64-row band. Race-free programs should not depend on
seeing their own or neighbours' stores during a DISPATCH.

### Execution modes

`gpu.setParallel(true)` runs the compute units of each batch on Java worker threads
(`ForkJoinPool` common pool). The partition into waves, batches and units is fixed, so memory,
counters and modelled cycles are bit-identical to sequential mode; every example program is
tested in both modes.

## Cost model

Commands run as guest time passes: each `tick(c)` gives the GPU `c` cycles of credit; a command
starts when credit is positive and costs the cycles below, which may push credit negative (the
GPU is BUSY until it is paid back). Unused credit is not banked while idle or stalled. Effects on
VRAM appear when a command starts; HEAD, STATUS and FENCE only advance once earlier costs are
paid, so guests must synchronise with FENCE or STATUS, never by polling VRAM. TRIANGLE and DRAW
are the exception: they run a triangle setup or a 64-row band at a time while credit is not
negative (so one huge draw cannot stall the host), and HEAD passes them once their last piece has
run. Their total cost, and when they are paid off, are the same as if they ran whole at the start;
the guest must not change a vertex buffer while a DRAW reading it is in flight.

| Item | Cycles |
|------|--------|
| Every command (fetch/decode) | 2 + argc |
| PIXEL, LINE | 1 per point visited |
| CLEAR, FILL_RECT, RECT | 1 per pixel written |
| CLEAR_DEPTH, PRESENT | 1 per pixel |
| BLIT | 1 per texel inside both rectangles |
| TRIANGLE | 16 setup + 1 per covered pixel (before depth test) + shader |
| DRAW | per triangle 3 × 20 (vertices) + 16 setup + 1 per covered pixel + shader |
| DISPATCH | 16 + shader |
| Shader work | wave cost = most instructions executed by any of its lanes (lockstep); wave *w* runs on unit *w mod units*; cost = busiest unit's total |

Example: 64 work items of a 13-instruction shader on 4 × 16 lanes are 4 waves, one per unit, so the
dispatch costs (2 + 4) + 16 + 13 = 35 cycles; 20 000 items are 1250 waves, the busiest unit runs
313 of them, so 6 + 16 + 313 × 13 cycles (both checked by tests).

## Guest programming

Guest code drives the GPU only through memory accesses; the test helper
`src/test/.../gpu/GpuDriver.java` does exactly this from Java, and `GpuProgramsTest` contains the
example programs (2D drawing, sprites, double-buffered animation, triangle, rotating cube with
depth buffer and shader, compute vector add and 3×3 blur) checked against golden PNGs in
`src/test/resources/.../gpu/golden/` (regenerate with `SILICON_UPDATE_GOLDEN=1`).

Initialisation and one command in RV32 assembly (GPU at `0x3000_0000`, ring at VRAM 0, 64 KiB):

```asm
    li   s0, 0x30000000          # GPU registers
    li   s1, 0x30001000          # VRAM window
    sw   zero, 0x18(s0)          # RING_BASE = 0
    li   t0, 0x10000
    sw   t0,   0x1C(s0)          # RING_SIZE = 64 KiB (HEAD = TAIL = 0)
    li   t0, 3                   # IRQ_ENABLE = fence | error
    sw   t0,   0x10(s0)
    # FILL_RECT 10, 10, 50, 20, red   (header = 0x09 | 5 << 16)
    li   t1, 0x00050009
    sw   t1,  0(s1)
    li   t1, 10
    sw   t1,  4(s1)
    sw   t1,  8(s1)
    li   t1, 50
    sw   t1, 12(s1)
    li   t1, 20
    sw   t1, 16(s1)
    li   t1, 0x00FF0000
    sw   t1, 20(s1)
    li   t0, 24
    sw   t0, 0x24(s0)            # publish: RING_TAIL = 24
```

A frame then follows the pattern used by `GpuDriver.showFrame`: draw into the target, `PRESENT`
to the framebuffer's back page, `FENCE n`, wait for the fence interrupt (or poll STATUS), write the
framebuffer's FRONT register, and wait for its vsync interrupt before reusing the back page.
Wrap-around: when the next word would pass RING_SIZE, continue at offset 0; before writing, check
that `(HEAD − TAIL − 4) mod RING_SIZE` leaves room for the whole command.

## Limitations (honest list)

- No clipping against the near plane or guard band: such triangles are dropped whole.
- Affine (screen-space) attribute interpolation; textures in perspective will swim.
- Nearest-neighbour texturing only, no mipmaps or blending (alpha is only a sprite mask).
- One render target, one depth buffer and one texture bound at a time; two matrix slots.
- The cost model is a teaching model, not a timing-accurate GPU; commands other than TRIANGLE
  and DRAW execute atomically when they start rather than over their modelled duration (a large
  DISPATCH can still take a while on the host inside one tick).
- Parallel mode speeds up shader work only; rasterization and 2D commands run on the simulation
  thread.
- Fragment buffers grow to 64 rows × target width (at most 64 × 4096 fragments).
