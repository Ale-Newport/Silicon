# Digital logic

Package `io.github.alenewport.silicon.logic` and its subpackages: a four-state, discrete-event
logic simulator (`Simulator`), a component library (`parts`), hierarchical designs (`hier`), a
compiled cycle-based engine (`compiled`) and static/dynamic analysis (`analysis`).

## Four-state values

`Value` is an immutable vector of 1..64 bits; each bit is `0`, `1`, `X` (unknown or conflicting)
or `Z` (not driven).

- Gates read `Z` as `X`. AND/OR are optimistic where the answer is forced (`0 & X = 0`,
  `1 | X = 1`); XOR with any unknown bit is `X`.
- A net's value is the wired resolution of all its drivers: `Z` yields to anything, equal values
  agree, different driven values give `X`. There are no drive strengths.
- Arithmetic parts (adder, subtractor, multiplier, divider, negator, ALU arithmetic and
  comparisons) are *pessimistic*: any unknown input bit makes the arithmetic result all `X`.
  Gate-level and wiring parts (gates, half/full adder, mux, shifter with a known amount,
  splitter/joiner, bitwise ALU ops) keep every bit that is still determined.
- Parts that choose between alternatives on an unknown control (mux select, latch enable,
  counter `up`, an uncertain clock edge, ...) output the bits on which all alternatives agree and
  `X` elsewhere.

## Timing and edges (event simulator)

- Each component has a transport delay (`withDelay`, default 1; sources default 0). Outputs are
  scheduled `delay` time units after the input change; delay 0 means the next delta cycle at the
  same time. Events are ordered by (time, insertion order), so runs are deterministic.
- Glitches are real: unequal path delays produce short pulses (see the hazard example below).
- Edge rules (shared by `DFlipFlop` and every clocked part here): an active edge is a clean
  `0 -> 1` (or `1 -> 0` for a falling-edge `DFlipFlop`). If the clock moves to `X`/`Z` and differs
  from before, an edge *may* have happened: `DFlipFlop` sets `Q = X`, the parts in this library
  keep only the bits on which "edge" and "no edge" agree. `X -> 1` and `Z -> 1` are not edges.
  The first clock value after reset is compared against `Z`, so a clock that starts at 0 or 1
  never produces a spurious edge.
- Sequential parts start at 0 when the simulator resets. RAM contents survive resets.

## Components

Pins are listed in `Netlist.add` order: inputs, then outputs. "unconnected = d" means a `null` pin
takes default `d` instead of reading `Z`.

| Part | Pins | Notes |
|---|---|---|
| `Gate(op, n, w)`, `Not`, `Buffer`, `TriState` | existing | AND/OR/XOR/NAND/NOR/XNOR |
| `Constant(v)` | → out | also POWER (`Value.ONE`) and GROUND (`Value.ZERO`) |
| `Input(w)` | → out | BUTTON / SWITCH: drive it with `set` |
| `Probe(w)`, `Led()` | in | LED is lit only for a known 1 |
| `Mux(n, w)` | d0..d(2^n-1), sel → y | n = 1..8 |
| `Demux(n, w)` | d, sel → y0..y(2^n-1) | unselected outputs are 0 |
| `Decoder(n)` | sel, en → y0..y(2^n-1) | en unconnected = 1 |
| `PriorityEncoder(n)` | i0..i(2^n-1) → index, valid | highest set input wins; unconnected inputs = 0 |
| `Comparator(w, signed)` | a, b → eq, lt, gt | |
| `HalfAdder`, `FullAdder` | a, b(, cin) → sum, carry | gate-level X precision |
| `Adder(w)` | a, b, cin → sum, cout | cin unconnected = 0 |
| `Subtractor(w)` | a, b, bin → diff, bout | bout = unsigned borrow |
| `Multiplier(w, signed)` | a, b → lo, hi | full 2w-bit product |
| `Divider(w, signed)` | a, b → q, r, divByZero | /0: q = all ones, r = a; signed MIN/-1 = MIN, r 0 (RISC-V rules) |
| `Shifter(w, kind)` | in, amount → out | SHL/SHR/SRA/ROL/ROR; amount has `amountBits(w)` bits; amounts ≥ w shift everything out |
| `Negator(w)` | a → -a | |
| `BitExtender(in, out, signed)` | in → out | zero/sign extend, or truncate |
| `Splitter(f...)` / `Joiner(f...)` | bus ↔ fields | LSB field first; pass Z through like wires; one-way |
| `Alu(w)` | a, b, op(4) → result, zero, negative, carry, overflow | see below |
| `SrLatch` | s, r → q, qn | s=r=1 drives both low; releasing both together leaves q = X |
| `DLatch(w)` | d, en → q, qn | transparent while en = 1 |
| `JkFlipFlop`, `TFlipFlop` | j, k, clk / t, clk → q, qn | rising edge |
| `DFlipFlop(w)` (REGISTER) | d, clk, en, rst → q | existing class: n-bit register with enable and async reset |
| `Counter(w)` | clk, en, up, load, d, rst → q, carry | defaults en=1, up=1, load=0, rst=0; load beats count; rst is async; carry = en & (up ? q==max : q==0) |
| `ShiftRegister(w)` | clk, en, sin, load, d → q | shifts towards the MSB, sin enters bit 0 |
| `Ram(a, d)` | addr, din, we, clk → dout | write on rising edge, asynchronous read; a ≤ 20; `load`, `read`, `clear` |
| `Rom(a, d, words...)` | addr → data | |
| `Nmos`, `Pmos` | gate, source → drain | switch-level, see below |
| `PullResistor(w, up)` | net → net | wire the same net to both pins |
| `SevenSegmentDecoder` | digit(4) → segments(7) | hex 0-F, bit 0 = segment a |
| `SevenSegmentDisplay` | segments(7) | `lit(i)`, `render()` ASCII |

**ALU ops** (`op` = `Alu.Op` ordinal): ADD, SUB, AND, OR, XOR, NOR, NOT (of a), SLT, SLTU, SHL, SHR,
SRA, PASS (a). Codes 13..15 and unknown ops give X everywhere. `carry` is the carry out for ADD
and the unsigned borrow (`a < b`) for SUB, `overflow` is signed overflow for ADD/SUB; both are 0
for other ops. Shifts use the low `Shifter.amountBits(w)` bits of `b`. `zero` and `negative` come
from the result (a known 1 bit makes `zero` 0 even if other bits are X).

**Transistors.** `Nmos` conducts when gate = 1 (drain = source, Z included), is open (Z) when 0,
and with an unknown gate drives X unless the source is Z; `Pmos` is the complement. They are
one-way switches (source → drain) with no strengths, charge storage or analog behaviour, so
series stacks must be drawn with the source towards the rail. CMOS NOT, NAND and NOR built from
them match the gate models exactly for 0/1 inputs. With X/Z inputs they are sound but can be
more pessimistic: e.g. NAND(0, X) is 1 as a gate but X from transistors, because a transistor
that might conduct cannot express "1 or Z". The tests list every such case.

**Pull resistors.** Resolution has no strengths, so a resistor that simply drove 1 would conflict
with real drivers. `PullResistor` watches its net and drives the pulled value only on bits all
other drivers leave at Z. When a driver takes a bit over, the net reads X for one delta cycle
before the resistor lets go. It reports `isSequential()` so it does not count as a combinational
loop. The compiled engine applies the same rule during net resolution.

**Shared behaviour.** Library parts implement `parts.CycleModel` (`compute`, `observe`,
`resetState`) through the `Part` base class, so the event simulator and the compiled engine run
the same code. Sequential parts snapshot their state for `Simulator.snapshot/restore`.

## Hierarchy (`logic.hier`)

`CircuitDef` declares ports (`input`/`output`), internal `wire`s and instances: `part(name,
factory, pins...)` for leaf components (the factory makes fresh objects per elaboration) and
`sub(name, def, pins...)` for nested definitions (pins in the sub-definition's port order).
`def.elaborate()` returns an `Elaboration`:

- a flat `Netlist` with names like `top/alu0/add3/x`; a port inside an instance *is* the parent's
  net and can also be looked up by its own path (`net("top/alu0/a")`);
- `instances()` maps every instance path to its definition (`definitionAt`, `componentsUnder`) for
  drill-down;
- an `Input` per top-level input port (`input("a")`), and `port("sum")` for any port's net.

Recursive instantiation is rejected with the chain (`A -> B -> A`); designs above
`maxComponents` (default 1,000,000 components or instances) are rejected.

`Equivalence` compares two definitions with identical ports on either engine: `exhaustive`
(≤ 24 input bits), seeded `random` vectors, and `sequential` lock-step from reset over N clock
periods with random other inputs. Outputs must match exactly, X included, after every settle; the
result is the first `Mismatch` (output, inputs, both values, cycle). Inputs are two-valued.

## Compiled engine (`logic.compiled`)

`CompiledSimulator(netlist[, clockNet])` is a zero-delay, cycle-based engine for synchronous
designs. Net values are `long[] val/unk` planes; combinational parts are levelized once
(combinational cycles are rejected with the components involved) and evaluated in topological
order with no event queue, skipping parts whose inputs did not change. `settle()` lets sequential
parts observe their inputs (so a clock edge samples pre-edge data) and runs combinational passes
until no sequential output changes (bounded; latches and asynchronous RAM reads converge this
way). `cycle()` drives the designated clock 1 then 0.

Supported: `Input`, `Clock` (only on the designated clock net), `Constant`, gates, `Not`,
`Buffer`, `TriState`, `DFlipFlop`, `Probe`, `PullResistor`, and every `CycleModel` part; anything
else is rejected. Read values with `get(net)`; `Net.value()` is not updated. Parts with internal
state (RAM, counters, ...) share it with any event simulator on the same netlist, so use one
engine per netlist at a time.

Precision: identical settled values to the event simulator for synchronous designs (property
tested on random circuits with gates, muxes, adders, ALUs, splitters, tri-state buses with
pull-ups, comparators, counters and flip-flops with enable/reset, including X inputs). It has no
notion of delay, so glitches, races and gated-clock timing are not modelled.

Measured on one laptop (simple `System.nanoTime` loop, JIT warm, not JMH): 32-bit gate-level
ripple adder with random vectors ≈ 2.6 µs vs 13–15 µs per vector (≈ 5x); a 16-bit flip-flop
counter, where few nets change per cycle, ≈ 1.0 µs vs 1.1 µs per cycle (≈ 1.1x). The event
engine already wins when activity is low.

## Abstraction levels

| Level | Built from | Timing | X precision |
|---|---|---|---|
| Switch | `Nmos`/`Pmos`, rails | unit delays per transistor | sound, sometimes pessimistic |
| Gate | gates, flip-flops | per-gate transport delays, glitches | bit-exact per gate |
| RTL | adders, ALU, counters, RAM | one delay per block | pessimistic arithmetic |
| Compiled | any supported mix | none (cycle-based) | same values as the event engine after settling |

## Analysis (`logic.analysis`)

- `TimingAnalysis.analyze(netlist)`: longest paths using each component's delay as a pin-to-pin
  delay. Starts: inputs/constants/clocks (their delay), sequential outputs (their delay =
  clock-to-Q), undriven nets (0). Ends: nets read by sequential or output-less parts and nets
  nobody reads. One `Path` per end point, longest first, with the driver and arrival of every net.
  No setup/hold, wire delay or false-path removal; the result is the minimum clock period under
  this model. Combinational loops are rejected.
- `NetReport.fanout` (pins per net) and `NetReport.diagnostics`: `Netlist.diagnostics()` plus nets
  with several drivers that cannot all release the net, unconnected nets and combinational loops.
- `SignalRecorder(sim)`: per-net bounded ring buffers of `(time, value)` for every resolved change,
  delta glitches included; `watch`, `history`, `dropped`, `close`.

Example: `y = a·b + a'·c` with a 2-unit inverter and `b = c = 1` records `y` falling 2 units after
`a` falls and recovering 2 units later; adding the consensus term `b·c` removes the glitch.

## Verified and not verified

Verified by tests: truth tables and X/Z cases for every part; adder, subtractor, multiplier,
divider, negator, comparator, shifter and ALU against Java/`BigInteger` on random widths 1..64
(ALU also exhaustively at 1 and 4 bits); CMOS gates exhaustively over {0,1,X,Z}; ripple adder ≡
`Adder` exhaustively for widths 1..8 and on 5,000 random 32-bit vectors; flip-flop counter ≡
`Counter`; compiled ≡ event engine on random circuits; timing numbers on hand-computed examples.

Not modelled or not verified: drive strengths and bidirectional switches; multiple clock domains
in the compiled engine; timing beyond transport delays; performance beyond the rough figures
above.
