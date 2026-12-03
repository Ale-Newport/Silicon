# Verilog in Silicon

Silicon reads a defined subset of Verilog (IEEE 1364-2005), simulates it on the same event-driven
engine as schematics, uses modules as black-box schematic parts, translates structural Verilog into
schematics and exports schematics back to Verilog. Everything lives in
`io.github.alenewport.silicon.hdl` (module `silicon-core`).

| Entry point | Purpose |
| --- | --- |
| `HdlRunner.run(source, top, limits)` | Elaborate and run a testbench; returns output lines, final values, why it stopped, the design and simulator. |
| `HdlDesign.elaborate(source, top)` | Elaborate a module for driving from Java: `inputs()` (top-level `Input` components), `outputs()`, `value(path)`, `netlist()`. |
| `HdlParts.register(lib, source, module)` | Register a module as part type `HDL:<module>` in a `PartLibrary`. |
| `HdlTranslator.translate(file, source, top)` | Verilog to a `Project` with one auto-laid-out schematic per module. |
| `VerilogExporter.export(project)` | A schematic hierarchy to structural Verilog. |

Every error in user source is an `HdlException` whose message is `file:line:column: detail`.
Run-time errors in `HdlRunner` (for example a delay out of range or an oscillating design) end the
run with `Stop.ERROR` and a located message instead of throwing.

## The language subset

Anything outside this list is rejected with a located message that names the construct.

```
source      ::= { module }                                  // `timescale lines are ignored
module      ::= "module" id [ "#" "(" param_decl {"," param_decl} ")" ]
                [ "(" ports ")" ] ";" { item } "endmodule"
ports       ::= ansi_port {"," ansi_port}  |  id {"," id}   // ANSI or non-ANSI (then declared in the body)
ansi_port   ::= ("input"|"output"|"inout") ["wire"|"reg"] ["signed"] [range] id
item        ::= port_decl | net_decl | reg_decl | "integer" id ["=" expr] {...} ";"
              | ("parameter"|"localparam") ["signed"] [range] id "=" const {"," id "=" const} ";"
              | "assign" ["#" delay] lvalue "=" expr {"," lvalue "=" expr} ";"
              | gate ["#" delay] [id] "(" expr {"," expr} ")" {"," [id] "(" ... ")"} ";"
              | id ["#" "(" overrides ")"] id "(" connections ")" {"," id "(" ... ")"} ";"
              | "always" stmt | "initial" stmt
net_decl    ::= "wire" ["signed"] [range] id ["=" expr] {"," ...} ";"
reg_decl    ::= "reg" ["signed"] [range] id ["=" const] {"," ...} ";"
gate        ::= and | or | nand | nor | xor | xnor | not | buf | bufif0 | bufif1
overrides   ::= expr {"," expr}  |  "." id "(" expr ")" {"," ...}
connections ::= expr {"," expr}  |  "." id "(" [expr] ")" {"," ...}   // not mixed
stmt        ::= "begin" [":" id] { stmt } "end"
              | lvalue "=" expr ";" | lvalue "<=" expr ";"
              | "if" "(" expr ")" stmt ["else" stmt]
              | ("case"|"casez"|"casex") "(" expr ")" { expr {"," expr} ":" stmt | "default" [":"] stmt } "endcase"
              | "for" "(" assign ";" expr ";" assign ")" stmt
              | "while" "(" expr ")" stmt | "repeat" "(" expr ")" stmt | "forever" stmt
              | "#" delay stmt_or_null | "@" event stmt_or_null | "wait" "(" expr ")" stmt_or_null
              | system_task ";" | ";"
event       ::= "*" | "(" "*" ")" | "(" ev {("or"|",") ev} ")" | id
ev          ::= ["posedge"|"negedge"] expr
lvalue      ::= id | id "[" const "]" | id "[" const ":" const "]" | "{" lvalue {"," lvalue} "}"
```

- **Vectors** are at most 64 bits wide (`[msb:lsb]` in either direction, any constant bounds);
  every expression is at most 64 bits. `integer` is a 32-bit signed variable.
- **Literals**: `12`, `'hFF`, `8'b1010_xxzz`, `4'sd7`, `'o17`, `?` as `z`; x/z fill to the left as
  IEEE requires. Unsized literals are 32 bits (64 if more digits are given); over 64 bits is an
  error. Strings appear only as `$display`-family arguments.
- **Operators**: `+ - * / %` (X on any unknown bit, X on division by zero), `& | ^ ~^ ^~ ~`,
  reductions `& ~& | ~| ^ ~^`, logical `! && ||`, shifts `<< >> <<< >>>` (arithmetic for signed),
  relational `< <= > >=`, equality `== != === !==`, `?:` (bitwise merge for an unknown condition),
  concatenation and replication, `$signed`, `$unsigned`, `$time`. A bit-select in an expression may
  use a variable index (an unknown or out-of-range index reads X); bit-selects on the left-hand
  side and all part-selects need constant bounds, and a constant select outside the declared range
  is an elaboration error.
- **Width and sign** follow IEEE 1364 §5.4/§5.5: operands are context-determined, the context is
  the maximum of the operands and the assignment target, and the result is signed only if all
  operands are.
- **Hierarchy**: instances by position or by name, `#(...)` parameter overrides by position or
  name, `localparam` cannot be overridden. Unconnected inputs read Z. Elaboration is bounded to 64
  levels of nesting and 1,000,000 nets plus components, and the source to 4 MiB, 1,000,000 tokens
  and 200 levels of syntactic nesting.

**Not supported** (each rejected with a message): `generate`/`genvar`, `function`/`task`,
memories (`reg [7:0] m [0:15]`), multi-dimensional selects, indexed part-selects (`+:`/`-:`),
variable bit-selects on the left-hand side, `**`, intra-assignment delays (`a = #2 b`), rise/fall delay lists, drive
strengths, `tri`/`wand`/`wor`/`supply*` nets, `notif0`/`notif1`, instance arrays, `fork/join`,
`disable`, `force/release`, `defparam`, `specify`, UDPs, real numbers, compiler directives other
than `` `timescale ``, escaped identifiers, implicit nets (every name must be declared).

## Semantics and deviations from IEEE 1364

Values are four-state (`0 1 x z`). Each continuous assignment, gate instance and process becomes
a component of the shared `Simulator`; hierarchy is flattened with `/` names (`dut/fa0/p`). Nets
start as Z, variables as X (or their declaration initializer), and a top module's inputs are 0.
Several drivers on one net resolve like `wire` (Z yields, conflicting bits become X).

Deliberate deviations, all consequences of reusing the schematic simulator:

1. **Scheduling.** Every write, blocking or non-blocking, reaches other processes in the next
   delta cycle; a process reads its own blocking writes immediately. Non-blocking assignments
   take the value computed at the assignment and are applied together in the next delta, so
   swaps (`a <= b; b <= a;`), shift registers and pipelines behave as in IEEE (tested). The
   difference shows only in races IEEE leaves undefined, and in designs that gate clocks through
   blocking assignments in the same time step.
2. **Level-sensitive `always`** (`@*`, `@(a or b)` as its first statement) runs once at time 0 and
   then on every change, so combinational blocks are valid from the start. Edge-triggered blocks
   and `always begin @(...) ... end` wait for the first event as IEEE says.
3. **Delays are transport delays**: `assign #5 y = a;` reproduces every pulse 5 units later;
   IEEE's inertial delay would swallow pulses shorter than 5. `#0` is a no-op rather than a move
   to the inactive region. An X or Z delay or `repeat` count counts as 0.
4. **Edges** follow the IEEE table on the least significant bit: posedge is `0→1/x/z` or
   `x/z→1`.
5. **Output ports** connected to a plain same-width net alias it; any other connection (a select,
   a concatenation, a different width) is a zero-delay continuous assignment.

## Testbenches

`initial` and `always` with `#delay`, `@(event)`, `wait`, `forever`, `repeat`, `while` and `for`.
System tasks: `$display`, `$write`, `$strobe`, `$monitor` (format specifiers `%b %o %h %x %d %t
%c %s %m %%`, with field widths and `%0`), `$finish`/`$stop` (both end the run), `$time`.
`$dumpfile`, `$dumpvars`, `$dumpon/off/all` and `$timeformat` are accepted and ignored. Output is
captured as a `List<String>`; `$strobe` and `$monitor` print at the end of a time step, which only
`HdlRunner` observes (a design driven directly through `HdlDesign` gets `$display`/`$write` only).

A run never hangs. `HdlRunner.Limits` bounds simulated time (default 1,000,000), events
(5,000,000), output lines (10,000), delta cycles per time step (10,000, catching zero-delay loops)
and statements per process activation (1,000,000, catching `forever` loops without delays); the
`Result.stop()` value says which limit, `$finish` or an idle simulator ended the run.

The examples in `silicon-core/src/main/resources/silicon/hdl/` (half and full adder, 4-bit ripple
adder, 8-bit ALU, 2:1 and 4:1 mux, 3-to-8 decoder, DFF with async reset, 4-bit counter, shift
register, traffic-light FSM, 8-bit register file) each contain a self-checking `tb_<name>` that
prints `PASS`; golden outputs are in `src/test/resources/silicon/hdl/golden/`.

## Verilog modules as schematic parts

`HdlParts.register(lib, source, "m")` elaborates `m` once to check it and adds part type `HDL:m`
with inputs on the left and outputs on the right. Each placed part runs a private copy of the
module, synchronised with circuit time (its internal delays and processes are honoured) and
saved in simulator snapshots. `inout` ports are rejected.

## Verilog to schematics (`HdlTranslator`)

The translator produces standard parts only, so it accepts exactly what those parts can express:

| Verilog | Schematic |
| --- | --- |
| module ports | `PIN_IN` / `PIN_OUT` (labelled with the port name) |
| `assign [#d] y = expr;` with `~ & \| ^ ~^`, constants and same-width names | gates (`NAND`/`NOR`/`XNOR` when an operator is complemented, chains over 8 inputs folded), `CONST`, `BUFFER`; delay `d` (0..1000) on the driving part |
| `assign y = en ? x : 'bz;` | `TRISTATE` |
| gate primitives | the matching gate, `NOT`, `BUFFER` or `TRISTATE` |
| instances | `SUB` parts; one sheet per module and parameter set (`inv#W=4`) |
| constant bit/part-selects, concatenations, replications, unsigned width changes (zero-extension, truncation); selects and concatenations on the left of `assign` and in output-port connections | zero-delay `SPLITTER` and `JOINER` parts; bits of a vector that nothing drives stay unconnected (Z) |
| `always @(posedge clk) q <= d;`, optionally `if (en)`, optionally async reset to 0 via `posedge rst` + `if (rst)` or `negedge rst_n` + `if (!rst_n)` | `DFF` (rising or falling); unused `EN`/`RST` tied to constants |

Rejected, with the construct and location: arithmetic, comparisons, shifts, `?:` other than the
tri-state form, bit-selects with a variable index, sign extension, overlapping partial drivers,
selects as register targets, other `always` shapes (`case`, `if/else` data paths, blocking
assignments, reset values other than 0, a reset that does not reset every register it loads),
`initial` blocks, `inout` ports, and variables not written by a register pattern. Sheets are
limited to 2,000 parts so translated circuits stay readable.

Layout: parts go in columns by logic depth (inputs left, outputs right, feedback edges ignored),
ordered by the barycentre of their drivers. Wiring is orthogonal: each pin has a lead to the
channel beside its column, each net owns one vertical track per channel and nets spanning
channels share a horizontal bus row below the parts. Even and odd columns use disjoint row bands
and no pin or wire end touches another net's wire, so crossings never connect. The layout is
correct and readable for small designs; it does not minimise crossings.

Equivalence: tests simulate the source and the translated (saved and reloaded) schematic side by
side, exhaustively for up to 12 input bits and with 400 seeded random vectors otherwise, pulsing
clocks, and require identical outputs wherever the Verilog output is known. Known differences:
a `DFF` powers up as 0 where a `reg` starts as X, and its output changes one time unit after the
edge where a non-blocking assignment changes in the same time step.

## Schematics to Verilog (`VerilogExporter`)

`export(project)` writes the main circuit and every subcircuit it uses, one module each, after
checking that the schematic elaborates without diagnostics.

| Part | Verilog |
| --- | --- |
| `PIN_IN` / `PIN_OUT` | ANSI ports in pin order; extra output pins on the same net become `assign` |
| `AND`…`XNOR`, `NOT` | `assign #delay y = a & b ...;` (`~(...)` for the inverting gates) |
| `BUFFER` | `assign #delay y = a \| W'b0;` (Z becomes X, as in the part) |
| `TRISTATE` | `en === 1 ? a \| W'b0 : en === 0 ? W'bz : W'bx` |
| `CONST` | `assign y = W'h...;` |
| `DFF` | a register that powers up as 0, written as the part's exact evaluation rule (clean 0→1 or 1→0 edge, asynchronous reset, X for unknown reset/enable/clock), with `assign #1 Q = r;` |
| `SUB` | an instance with named connections |
| `TUNNEL`, wires | connectivity only (net names come from ports, then tunnel labels) |
| `PROBE`, `LED` | omitted (they only observe) |

Identifiers are sanitised (illegal characters become `_`, keywords get a trailing `_`, clashes get
`_2`, `_3`...). Refused, with circuit, part and reason: `SWITCH`, `BUTTON` and `CLOCK` (use input
pins and a testbench), `HDL:` black boxes (export their source instead), unknown part types, a
`DFF` whose `EN` or `RST` is not driven, input pins shorted together, two ports with the same
name, and schematics with elaboration errors.

Tests check that exported Verilog, simulated by Silicon, matches the schematic output by output
at every time unit after each input change (so delays agree), and that Verilog translated to a
schematic and exported again behaves like the original source. Another Verilog simulator would
see the same logic, but delays there are inertial (see deviation 3), and the `DFF` emulation's
time-0 behaviour relies on the register starting at 0.

## Known gaps in shared code

- The schematic elaborator does not expose its pin-to-net mapping, so the exporter repeats it.
- The translator still ties unused `DFF` `EN`/`RST` pins to constants, and the exporter refuses
  undriven ones, although the elaborator now leaves an unwired pin unconnected so the flip-flop's
  defaults apply (always enabled, never reset).
- The simulator has no separate non-blocking-assignment region or zero-delay timers, which is
  why deviations 1 to 3 exist.
