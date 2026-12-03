# The Silicon app: user guide

Silicon is a desktop lab for building computers from logic gates up. The window has four areas:
the **palette** of parts on the left, the **editor tabs** in the middle (circuit sheets and code
files), the **inspector** on the right (properties of the selection) and the **tool tabs** at the
bottom: Diagnostics, Timing Diagram, Build, Console, CPU and Learn.

Start it with `./gradlew :silicon-app:run`. The welcome page offers a new project, recent
projects, the learning path and the example gallery; File > Welcome Screen brings it back.

"Shortcut" below means Cmd on macOS and Ctrl elsewhere. Help > Keyboard Shortcuts lists every key.

## Circuit editor

* **Place parts**: pick a part in the palette (the search box filters it), then click the sheet.
  You can also drag a part onto the sheet, or select it and press Enter to drop it in the middle
  of the view. Shift-click places several; Escape stops.
* **Wire**: drag from a pin (the dots at the ends of a part) to another pin. Wires bend once;
  hold Alt, or turn on Edit > Auto-route Wires, to route around parts. A wire end that touches the
  middle of another wire joins it; wires that only cross do not connect. Tunnels with the same
  label connect without a wire.
* **Edit**: select with a click, Shift-click or a drag rectangle; move with the mouse or the
  arrow keys; R rotates, M mirrors, Delete or Backspace removes, Shortcut+D duplicates. Undo and
  redo cover every change. The inspector edits the selected part's properties (width, label,
  delay, and so on).
* **Sheets and subcircuits**: the "+" tab adds a sheet. Give it input and output pins and it
  appears under Subcircuits in the palette. Double-click a placed subcircuit to look inside it
  while the simulation runs.
* **Simulate**: Run (Shortcut+R) starts the event-driven simulation. Click switches to toggle them
  and buttons to press them. Wire colours show values: dark green 0, bright green 1, red X
  (unknown or conflict), blue Z (not driven), grey not connected. Step to Next Event
  (Shortcut+T), Step One Clock Period (Shortcut+K) and Reset (Shortcut+Shift+R) are in the
  Simulate menu, and the speed slider sets how much simulated time passes per frame.
* **Timing diagram**: select wires or parts and choose Watch (Shortcut+Shift+W) to record them.
* **Diagnostics** lists problems such as unknown parts, width mismatches and undriven inputs;
  they are also outlined on the sheet.
* **Files**: projects are `.silicon` files (JSON). Save, Save As and Export Sheet as PNG are in
  the File menu. Work is autosaved every 30 seconds and offered back after a crash.

## Code workspace

Code files open as editor tabs next to the sheets, with syntax highlighting and line numbers.
The file extension picks the language:

| Extension | Language | Runs on |
|---|---|---|
| `.s` | RISC-V assembly (RV32IM) | a RISC-V machine with 1 MiB of RAM at `0x80000000` |
| `.sc` | SiliconC | the same machine, compiled to RISC-V |
| `.v` | Verilog | the Verilog simulator, as a testbench |
| `.asm` | ISA assembly | a bundled ISA CPU (Nibble-4, Byte-8 or Word-16), chosen in the tab's CPU box |

* **Opening and saving.** File > New Source File adds a source to the project; it is saved
  inside the `.silicon` file (the project's `sources`). File > Open Source File
  (Shortcut+Shift+O) opens a plain file from disk; Save writes it back to that file. The sheet
  "+" menu also creates, opens and lists project sources. Files larger than 4 MiB are refused.
  Example programs are under File > Open Example and on the welcome page; they open unsaved.
* **Build** (Shortcut+B) checks and compiles the code. Errors and warnings appear in the Build
  tab as `file:line:col: message`; click one, or select it and press Enter, to jump to it. Error
  lines are also marked in the editor.
* **Run** (F5) builds and runs the program on a background thread. **Debug** (F6) stops at
  `main` instead (or at the first instruction when there is no `main`), so you can step from the
  first line of your code.
* **Runtime.** For RISC-V and SiliconC, a small runtime sets up the stack, calls `main` and exits
  with its return value (shown as the exit code; codes are 16 bits). `putchar(c)` writes to the
  console and `getchar()` reads from it. An assembly program may define `_start` instead of `main`
  to take over completely. A trap (such as a load from an unmapped address) stops the program and
  shows the cause and address. ISA programs run until their halt instruction.
* **Run budget.** A run executes at most 200 million instructions, then pauses with a message;
  press Run (F8) to continue for another budget. A program waiting for console input uses none.
  Programs only see their own memory and devices; they have no access to your computer.
* **Console.** The Console tab shows program output. Type a line in the field at the bottom and
  press Enter (or Send) to give it to the program, newline included. Clear empties the output.

### Verilog

A Verilog tab has **Run Testbench** instead of Run. It simulates the chosen top module (the Top
box; a module named like `tb_x`, `x_tb` or `x_test` is picked by default), prints `$display`
output in the Console with the final time, and plots the top module's signals in the Timing
Diagram. **Open as Schematic** translates a module (and the modules it uses, as subcircuits) into
a new project with a laid-out schematic; this works for gates, `assign` with `~ & | ^`,
registers written as `always @(posedge clk) q <= d;` and tri-state buffers, but not arithmetic,
bit selects or concatenation. See [hdl.md](hdl.md) for the supported language.

## CPU view

The CPU tab debugs the program started from a code tab:

* **Registers**: name, hex and signed decimal value. RISC-V shows the 32 integer registers by
  their ABI names (zero, ra, sp, a0, ...), the pc and the number of instructions retired; ISA
  CPUs show their own registers.
* **Disassembly** around the pc, with labels and, where known, the source line
  (`; file:line`). The current instruction is marked ▶ and highlighted. Click a line, or select it
  and press Enter or Space, to toggle a breakpoint (●); a run stops before executing it.
* **Memory**: a hex dump (with ASCII for byte memories). Type a hex address and press Enter or
  Go; leave the field empty to follow the stack pointer.
* **Run** (F8) continues, **Pause** (F9) stops a running program, **Step** (F10) executes one
  instruction. While stepping, the editor highlights the source line the pc came from, which for
  SiliconC is the C line, not the generated assembly.

There is no reverse stepping, and no pipeline or cache view.

## Learning path

The Learn tab (View > Show Learning Path, Shortcut+L, or Start Learning on the welcome page) is a
series of challenges, from gates to programs:

1. NOT from NAND gates
2. XOR from basic gates
3. Half adder
4. Full adder
5. 4-bit adder
6. Multiplexer
7. D latch
8. Register with load and clear
9. 4-bit counter
10. Sum an array (RISC-V assembly)
11. Fibonacci (SiliconC)
12. Reverse a line (SiliconC)

Select a challenge to read its task, then:

* **Start** opens the starting point: for a circuit, a new project whose main sheet has the
  labelled input and output pins; for a program, a code tab with a skeleton.
* **Check** tests your work in the background and explains the first problem it finds. Circuits
  are checked by simulating the project's main circuit: every combination of the inputs, or a
  scripted sequence of inputs and clock pulses for the latch, register and counter. Some
  challenges forbid parts that would make them trivial (for example the XOR gate in the XOR
  challenge), also inside subcircuits. Programs are run several times with different inputs
  (written into their variables or typed into their console), each within a budget.
* **Show Solution** opens the reference solution; **Next** moves on.

Completed challenges get a ✓ and stay completed between sessions.

## Examples

Projects: half adder, full adder, SR latch, counter, tri-state bus, an 8-bit ALU (pick the
operation code and read the flags) and a register file (four 8-bit registers with a decoder for
writes and a multiplexer for reads). Programs: hello world and a recursive factorial in RISC-V
assembly, primes and an interactive "shout back" in SiliconC, a full adder and a counter in
Verilog, and a multiplication on the Byte-8 ISA CPU.

## Keyboard shortcuts

| Action | Keys |
|---|---|
| New project / open / save / save as | Shortcut+N / Shortcut+O / Shortcut+S / Shortcut+Shift+S |
| Open source file | Shortcut+Shift+O |
| Export sheet as PNG | Shortcut+Shift+E |
| Undo / redo | Shortcut+Z / Shortcut+Shift+Z (or Shortcut+Y) |
| Cut / copy / paste / duplicate / select all | Shortcut+X / C / V / D / A |
| Delete selection | Delete or Backspace |
| Rotate / mirror | R / M |
| Add note / add sheet | Shortcut+Shift+N / Shortcut+Shift+T |
| Zoom in / out / actual size / fit | Shortcut+= / Shortcut+- / Shortcut+0 / Shortcut+9 |
| Show Diagnostics / Timing Diagram / Build / Console / CPU | Shortcut+1 / 2 / 3 / 4 / 5 |
| Show the learning path | Shortcut+L |
| Dark theme | Shortcut+Shift+D |
| Run or pause the simulation | Shortcut+R |
| Step to next event / one clock period | Shortcut+T / Shortcut+K |
| Reset the simulation | Shortcut+Shift+R |
| Watch selection in the timing diagram | Shortcut+Shift+W |
| Build | Shortcut+B |
| Run / Debug (stop at main) | F5 / F6 |
| Continue / Pause / Step instruction | F8 / F9 / F10 |
| Getting started / keyboard shortcuts | F1 / Shortcut+/ |
| Quit | Shortcut+Q |
| Code editor: leave the editor (focus Build) | Escape |
| CPU view: toggle breakpoint on the selected line | Click, Enter or Space |
| Console: send the typed line | Enter |
| Build messages: jump to the selected message | Click or Enter |
| Canvas: cancel placement or wire, clear selection | Escape |
| Canvas: pan | Space+drag, middle drag or two-finger scroll |
| Canvas: open subcircuit / toggle selected switch | Double-click / Enter |

Single-letter keys such as R and M act on the sheet only; while typing in a text field or the
code editor they type as usual, and Undo, Cut, Copy, Paste and Select All apply to the text.

## Limitations

* The gate-level Nibble-4 CPU is built in Java (`Nibble4Circuit`), not as a `.silicon` project,
  so it cannot be opened in the editor; its ISA programs run on the ISA CPU model instead.
* Exit codes are 16 bits. `getchar()` has no end-of-file: a program waits until you send more
  input.
* The code editor has no auto-completion or search and replace.
