# SiliconC language reference

SiliconC is a small, **C-inspired** systems language for the Silicon virtual computer. It is meant
for teaching compilers and for writing a small operating system kernel, a shell and user programs
for the simulated RV32IM machine.

**SiliconC is not C.** It borrows C's syntax and most of its semantics, but it has no preprocessor,
fewer types, different rules in several places (all listed below) and it defines almost all of the
behaviour C leaves undefined. Do not expect C programs to compile unchanged, and do not expect
SiliconC programs to be valid C.

The compiler lives in `io.github.alenewport.silicon.cc` (`silicon-core`). Pipeline:

```
source -> Lexer -> Parser (AST) -> Sema (types, symbols) -> Lower (IR) -> Optimizer -> RvCodegen (RV32IM assembly)
                                                                     \-> IrInterpreter (testing)
```

## 1. Using the compiler

```java
SiliconC.Result r = SiliconC.compile(
        List.of(Source.resource("lib/string.sc"), Source.resource("lib/fmt.sc"), new Source("main.sc", text)),
        SiliconC.Options.O1.withBareMetal(0x80100000, 0x00100000));   // optional _start
if (!r.ok()) r.diagnostics().forEach(System.err::println);         // file:line:col: error: ...
String asm = r.assembly();                                          // GNU-style RV32IM assembly
List<RvCodegen.SourceLine> map = r.sourceMap();                     // asm line -> source position
Ir.Module ir = r.ir();                                              // optimized IR
int exit = new IrInterpreter(ir, 1 << 20, 10_000_000).call("main"); // run without a CPU
```

* All sources passed to one `compile` call form **one program** (one translation unit). Top-level
  names are visible in every file and may be used before their declaration, so no headers are needed.
* `SiliconC.check(sources)` returns only the diagnostics.
* `Options.O0` disables all optimizations, `Options.O1` enables all of them; any subset can be
  chosen with `new SiliconC.Options(new Optimizer.Options(...), bareMetal)`.
* Diagnostics are reported as `file:line:col: error|warning: message`. The parser recovers from
  syntax errors at statement/declaration boundaries, so several errors are reported per run;
  compilation stops after 50 errors.

## 2. Lexical structure

* Source is UTF-8. Whitespace: space, tab, CR, LF, form feed. Comments: `// ...` and `/* ... */`
  (not nested; an unterminated block comment is an error).
* Identifiers: `[A-Za-z_][A-Za-z0-9_]*`.
* Keywords: `int uint char byte bool void struct const volatile extern typedef sizeof return if
  else while do for break continue switch case default true false null asm`.
  `va_start` is a built-in only when written `va_start()`.
* Integer constants: decimal `42`, hex `0x2A`, binary `0b101010`, optional `_` separators
  (`0xFFFF_0000`) and an optional `u`/`U` suffix. A constant has type `int` if it fits in
  `int` and has no suffix, otherwise `uint`. Constants above `0xFFFFFFFF` are errors. Octal
  (`017`) is rejected to avoid the classic C trap.
* Character constants `'a'` have type `char` (C uses `int`). They must denote exactly one byte.
* String literals `"..."`; adjacent literals are concatenated. Non-ASCII characters are stored as
  their UTF-8 bytes.
* Escapes (in both): `\n \t \r \0 \a \b \f \v \e \\ \' \"` and `\xH`/`\xHH`.
* Limits: 4 Mi characters per file; statement/expression/declarator nesting depth 200.

## 3. Grammar (EBNF)

`{ x }` = zero or more, `[ x ]` = optional, `|` = alternative, terminals in quotes.

```ebnf
program        = { top_decl } ;
top_decl       = ";"
               | "struct" IDENT "{" { field_decl } "}" ";"
               | "typedef" decl_spec declarator ";"
               | "asm" "(" STRING { STRING } ")" ";"
               | [ "extern" ] decl_spec declarator ( block
                                                   | [ "=" initializer ] { "," declarator [ "=" initializer ] } ";" ) ;
field_decl     = decl_spec declarator { "," declarator } ";" ;

decl_spec      = { qualifier } base_type { qualifier } ;
qualifier      = "const" | "volatile" ;
base_type      = "int" | "uint" | "char" | "byte" | "bool" | "void"
               | "struct" IDENT | TYPEDEF_NAME ;
declarator     = { "*" { qualifier } } direct_decl ;
direct_decl    = ( IDENT | "(" declarator ")" ) { suffix } ;      (* IDENT omitted in abstract declarators *)
suffix         = "[" [ const_expr ] "]" | "(" params ")" ;
params         = [ "void" | param { "," param } [ "," "..." ] ] ;
param          = decl_spec declarator ;                           (* name optional in prototypes *)
type_name      = decl_spec abstract_declarator ;

initializer    = assign_expr | "{" [ initializer { "," initializer } [ "," ] ] "}" ;

block          = "{" { statement | local_decl } "}" ;
local_decl     = decl_spec declarator [ "=" initializer ] { "," declarator [ "=" initializer ] } ";" ;
statement      = block | ";" | expr ";"
               | "if" "(" expr ")" statement [ "else" statement ]
               | "while" "(" expr ")" statement
               | "do" statement "while" "(" expr ")" ";"
               | "for" "(" [ local_decl_no_semi | expr ] ";" [ expr ] ";" [ expr ] ")" statement
               | "switch" "(" expr ")" "{" { statement | local_decl | case_label } "}"
               | "break" ";" | "continue" ";" | "return" [ expr ] ";"
               | "asm" [ "volatile" ] "(" STRING { STRING } ")" ";" ;
case_label     = "case" cond_expr ":" | "default" ":" ;           (* only directly inside a switch body *)

expr           = assign_expr { "," assign_expr } ;
assign_expr    = cond_expr [ assign_op assign_expr ] ;
assign_op      = "=" | "+=" | "-=" | "*=" | "/=" | "%=" | "&=" | "|=" | "^=" | "<<=" | ">>=" ;
cond_expr      = binary_expr [ "?" expr ":" cond_expr ] ;
binary_expr    = unary_expr { binary_op unary_expr } ;            (* precedence table below *)
unary_expr     = postfix_expr
               | ( "-" | "+" | "!" | "~" | "*" | "&" | "++" | "--" ) unary_expr
               | "(" type_name ")" unary_expr
               | "sizeof" "(" type_name ")" | "sizeof" unary_expr ;
postfix_expr   = primary { "[" expr "]" | "(" [ assign_expr { "," assign_expr } ] ")"
                         | "." IDENT | "->" IDENT | "++" | "--" } ;
primary        = INT | CHAR | STRING { STRING } | IDENT | "true" | "false" | "null"
               | "va_start" "(" ")" | "(" expr ")" ;
```

Binary operator precedence (high to low, all left-associative): `* / %`, `+ -`, `<< >>`,
`< > <= >=`, `== !=`, `&`, `^`, `|`, `&&`, `||`. Then `?:` and the assignment operators
(right-associative), then `,`. This matches C.

Body statements of `if`/`while`/`for`/`do` cannot be bare declarations (wrap them in `{ }`).

## 4. Types

| Type | Size/align | Values |
|------|-----------|--------|
| `int` | 4 | signed 32-bit two's complement |
| `uint` | 4 | unsigned 32-bit |
| `char`, `byte` (same type) | 1 | **unsigned** 8-bit, 0..255 |
| `bool` | 1 | 0 or 1 (`true`/`false`) |
| `void` | – | only as a return type or `void*` |
| `T*` | 4 | pointer (any `T`, including functions) |
| `T[N]` | N × size(T) | fixed-size array, N a positive constant expression |
| `struct S` | C layout | fields in order, each aligned to its own alignment; size rounded to the struct's alignment |
| function | – | only through names and pointers |

* There are no `short`, `long`, floating-point, `enum` or `union` types.
* `T a[]` without a length takes the length from its initializer (`char s[] = "hi"` has length 3).
* Qualifiers: `const` (writes are compile errors) and `volatile` (see §7). A `const` global scalar
  with a constant initializer is a compile-time constant usable in array lengths and `case`
  labels: `const int N = 16; int buf[N];`.
* `typedef` is allowed at top level only. Struct definitions are top level only. Struct tags may be
  used before definition behind pointers (`struct Node* next;`).
* Function pointer types use C declarator syntax: `int (*handler)(int, char*)`,
  `int (*table[8])(int)`; a `typedef` makes them readable: `typedef int (*syscall_fn)(int, int, int);`
* In a parameter list `()` means **no parameters** (not "unspecified" as in old C); `(void)` is
  also accepted. Array parameters decay to pointers (`int a[4][4]` is `int (*a)[4]`).
* Structs cannot be passed to or returned from functions by value (pass a pointer). Struct
  assignment and struct initialization from another struct of the same type do copy.

## 5. Expressions and conversions

### Integer arithmetic
* **Promotion**: `char` and `bool` operands are promoted to `int`.
* **Usual conversions**: if either operand is `uint`, the operation is done in `uint`, otherwise in
  `int`. The result has that type. Shifts take the (promoted) type of the left operand.
* **Implicit conversions** between all integer types are allowed (assignment, arguments, return,
  initialization). Converting to `char` keeps the low 8 bits; converting to `bool` yields
  `value != 0`; `int` ↔ `uint` reinterprets the bits.
* Comparison, `!`, `&&` and `||` produce `int` 0 or 1.

### Defined behaviour (where C has undefined behaviour)
SiliconC follows RV32IM so that the interpreter, the optimizer and the hardware always agree:

| Operation | Result |
|-----------|--------|
| signed overflow (`+ - *`, `-INT_MIN`) | wraps (two's complement) |
| `x / 0` | `-1` (all bits set, also for `uint`) |
| `x % 0` | `x` |
| `INT_MIN / -1`, `INT_MIN % -1` | `INT_MIN`, `0` |
| `x << n`, `x >> n` | `n` is taken modulo 32; `>>` is arithmetic for `int`, logical for `uint` |
| uninitialized local | indeterminate value (no trap) |
| evaluation order | left to right for operands, arguments and assignments (address of the left side first, then the right side) |

Still undefined (the program may misbehave): dereferencing an invalid pointer or out-of-bounds
access, writing to string literals or `const` objects through casts, returning a pointer to a
local, calling a function through a pointer of the wrong type, and stack overflow. The IR
interpreter traps on invalid memory accesses, but the optimizer may delete an unused non-volatile
load that would have trapped.

### Pointers
* `p + i`, `p - i`, `p++`, `p += i` scale `i` by the element size; `p - q` (same element type)
  gives an `int` element count. `void*` arithmetic uses size 1.
* `a[i]` is `*(a + i)` (so `i[a]` also works). Arrays decay to pointers to their first element
  and functions to function pointers, except under `sizeof` and `&`.
* Pointer comparisons are unsigned.
* Implicit pointer conversions: to/from `void*`, and adding qualifiers. Dropping `const`/`volatile`
  is a warning. Any other pointer-to-pointer or integer-to-pointer conversion needs an explicit
  cast, except the null pointer constants `0` and `null` (type `void*`). Pointers convert
  implicitly to `bool`.
* Casts may convert between any scalar types (integers and pointers) and to `void`.

### Other operators
* `sizeof(type)` and `sizeof expr` have type `uint`; the operand of `sizeof` is not evaluated.
* `cond ? a : b`: integers use the usual conversions; pointers must be compatible (or one is
  null); both `void` is allowed; struct operands are not.
* `&&`, `||` and `?:` short-circuit.
* The comma operator evaluates left then right.

## 6. Declarations and statements

* Globals: definitions (`int x;`, `int x = 1;`) and declarations (`extern int x;`) of the same
  name must agree; there must be at most one definition. Unlike C there are no tentative
  definitions: `int x; int x;` is an error.
* Global initializers must be constant: integer constant expressions, string literals, the
  address of a global or function (`&g`, `g_array`, `func`, `&arr[3]`, `&s.field`, `ptr ± const`),
  or brace lists of those. Missing elements are zero; uninitialized globals are zero (.bss).
* Local initializers may be any expression. A local array or struct with a brace list or string
  initializer is zeroed first, then the listed elements are stored.
* Functions: a prototype is a declaration without a body; `extern` is optional on prototypes.
  A function that is declared but not defined in the program is external (for example written in
  assembly). Parameters must be named in definitions. The names of RISC-V registers (`a0`, `sp`,
  `zero`, `fp`, `x5`, ...) are reserved for global symbols because they would confuse assemblers.
* Variadic functions: `int printf_like(const char* fmt, ...)`. Inside, `va_start()` (type `uint*`)
  points at the first variadic argument; every variadic argument occupies one 32-bit word
  (`char`/`bool` are widened). Read them with `*ap++` and a cast: `int v = (int)*ap++;`
  `char* s = (char*)*ap++;`.
* `switch` works on integers; `case` values are constant expressions (duplicates are errors);
  fall-through and `default` follow C. Case labels must be direct children of the switch body
  block (no Duff's device). `break` leaves the switch; `continue` refers to the enclosing loop.
  Dispatch is a chain of comparisons (linear in the number of cases).
* Semantic checks: undeclared names, type errors, lvalue/assignability (`const`, arrays, rvalues),
  argument counts and types, `break`/`continue` placement, duplicate declarations in a scope
  (inner scopes may shadow), and a **return-path check**: a non-void function whose end is
  reachable is an error (a `while (1)` / `for (;;)` without `break` counts as never ending).
  Unused local variables produce warnings.

## 7. Low-level features

* **Memory-mapped I/O** through pointer casts: `*(volatile uint*)0x10000000 = c;`.
* **`volatile`**: every read and write of a volatile lvalue is performed exactly as written, in
  order, with the declared width (`lw`/`sw` for 4-byte types, `lbu`/`sb` for `char`/`bool`). The
  optimizer never removes, merges or caches volatile accesses. Volatile locals live in memory.
  (Non-volatile loads are not cached across statements either; the optimizer performs no memory
  CSE, only removal of loads whose results are unused.)
* **Inline assembly statement** `asm("csrw mtvec, t0");`: the string is emitted verbatim (one
  instruction per `\n`-separated line, labels and directives allowed). The asm code may freely
  use `t0`-`t2`, `a0`-`a7` and `ra`, and must preserve every other register (`sp`, `s0`-`s11`,
  `t3`-`t6`, `gp`, `tp`). There are no operand bindings: to move values in or out of
  registers, write a small assembly function instead. A function containing inline asm keeps no
  values in `a0`-`a7`. The IR interpreter cannot execute inline asm and traps.
* **Top-level `asm("...")`** is copied verbatim into `.text` after the functions; together with
  `extern` prototypes this defines assembly functions in a SiliconC file:

  ```c
  asm(".globl read_mcause\nread_mcause:\n  csrr a0, mcause\n  ret");
  extern uint read_mcause(void);
  ```
* `lib/csr.s` + `lib/csr.sc` provide ready-made machine-mode CSR helpers.

## 8. Calling convention and code generation (RV32IM, ilp32)

* Arguments: the first 8 words in `a0`-`a7`, the rest on the stack at `0(sp)`, `4(sp)`, ... of
  the caller (incoming: `0(s0)`, `4(s0)`, ...). Results in `a0`. `char`/`bool` values are always
  zero-extended to 32 bits; the callee narrows its return value.
* `ra` and the frame pointer `s0` are saved in every function; `s0` equals the stack pointer at
  entry. `sp` stays 16-byte aligned at calls. Callee-saved registers `s1`-`s11` are saved when used.
* Frame layout, downwards from `s0`: [variadic functions: `a0`-`a7` save area, 32 bytes, so the
  variadic arguments are contiguous with the stack arguments] · `ra` · old `s0` · used `s1`-`s11`
  · spill slots · local objects (arrays, structs, address-taken and volatile scalars) · outgoing
  stack arguments at `0(sp)`.
* **Register allocation**: linear scan over one live interval per virtual register (computed from
  block liveness). Values live across a call get `s1`-`s11`; other values prefer `t3`-`t5`, then
  `a0`-`a7` (only for values that never meet a call, are not parameters, and only in functions
  without inline asm), then `s1`-`s11`. When registers run out, the interval ending last is
  spilled to a stack slot. `t0`-`t2` are scratch registers for immediates and spilled operands,
  `t6` is the scratch register for offsets outside the 12-bit range.
* A compare whose only use is the following branch is fused into one RISC-V branch
  (`blt`, `bgeu`, ...). Functions over ~700 instructions use the long branch form
  (inverted branch over a `j`) so conditional branches never exceed their ±4 KiB range.
* Output: GNU assembler syntax with the standard pseudo-instructions (`li la mv j call ret beqz
  bnez seqz snez`), sections `.text`, `.section .rodata` (constants and string literals, local
  labels `.LstrN`), `.data` and `.bss`, `.globl` for every function and global, `.balign` for
  alignment. Block labels are `.L<function>_<n>`; each function's single exit is `.L<function>_ret`.
  It assembles with `llvm-mc -triple=riscv32 -mattr=+m`.
* **Source map**: a `# file:line` comment precedes the code of each new source line, and
  `Result.sourceMap()` lists, for every generated instruction line (1-based), the source position
  it came from (statement granularity; prologue/epilogue map to the function).
* **Bare-metal mode** (`Options.withBareMetal(stackTop, sysconAddress)`) emits `_start`, which sets
  `sp = stackTop`, zeroes the program's `.bss` (between the local labels `.L__bss_start` and
  `.L__bss_end`), calls `main()`, powers off through the syscon at `sysconAddress` with the
  return value as exit code (SiFive test-finisher encoding: `0x5555` for 0, otherwise
  `0x3333 | code << 16`, so the code keeps its low 16 bits; `a0` still holds the full value) and
  then spins forever. `main` must be defined. The image is assumed to be loaded into RAM as is (`.data`
  is not copied from ROM).

## 9. IR, interpreter and optimizations

* The IR (`cc.ir.Ir`) is a control-flow graph of basic blocks with three-address instructions over
  unlimited 32-bit virtual registers (not SSA): `MOV BIN FRAME SYM LOAD STORE CALL VASTART ASM`
  and the terminators `JUMP BR RET`. Operands are registers or immediates. Scalar locals whose
  address is never taken live in virtual registers; everything else lives in memory.
* `IrInterpreter` executes IR on a simulated little-endian byte memory (globals from `0x10000`,
  the stack grows down from the top; addresses below `0x10000` trap, functions get
  pseudo-addresses there). It enforces a step limit, a stack limit and a call-depth limit, traps
  with a source position on invalid accesses, and lets the host define native functions (e.g.
  `putchar`).
* Optimizations (`Optimizer.Options`, each individually toggleable), run to a fixed point:
  - `constantFolding`: block-local constant propagation and folding, constant branches become jumps;
  - `algebraic`: identities such as `x+0`, `x*1`, `x*0`, `x&-1`, `x-x`, `x^x`, immediates moved right;
  - `copyPropagation`: block-local;
  - `cse`: block-local common subexpressions over pure arithmetic and address computations;
  - `deadCode`: global liveness-based removal of unused pure instructions and copies, and
    coalescing of `t = op; v = t` into `v = op`;
  - `unreachableBlocks`: unreachable block removal, jump threading, block merging;
  - `strengthReduction`: `x*2^k`, `x/2^k`, `x%2^k` (unsigned) to shifts and masks.

  Value facts are dropped at block boundaries (there is no global value numbering). Semantic
  preservation is tested differentially (`-O0` vs `-O1` and each single pass) on randomly
  generated programs and on all examples with the IR interpreter.

## 10. Runtime library (`src/main/resources/silicon/cc/lib/`)

Compile the needed files together with your program (`Source.resource("lib/string.sc")`).

* `string.sc`: `memset memcpy memmove memcmp strlen strcmp strncmp strcpy strncpy strchr strcat`
  (C semantics; `memset`/`memcpy` use word accesses when aligned).
* `fmt.sc` (needs `string.sc`): `typedef int (*fmt_putc)(int c);`
  `int fmt_utoa(uint v, uint base, char* buf)`, `int fmt_itoa(int v, char* buf)` and
  `int fmt_printf(fmt_putc out, const char* fmt, ...)` with `%d %i %u %x %X %o %b %c %s %p %%`,
  flags `-` and `0` and a width; returns the number of characters written.
  `int fmt_vprintf(fmt_putc out, const char* fmt, uint* ap)` takes the arguments as a word
  pointer, so other variadic functions can forward their `va_start()`.
* `csr.s` (assembly) with prototypes in `csr.sc`: `csr_read_*`/`csr_write_*` for `mstatus mie mip
  mtvec mepc mcause mtval mscratch` (`misa` read only), `csr_set_*`/`csr_clear_*` for `mstatus mie
  mip`, `csr_read_cycle`, `csr_read_instret`, `cpu_wfi`, `cpu_fence`. Requires Zicsr.
* `uart.sc`: console I/O through the `RiscvMachine` UART (`0x1000_0000`) for bare-metal programs:
  `int putchar(int c)`, `int puts(const char* s)` (appends a newline) and `int getchar()`, which
  busy-waits for a byte and returns -1 for the end-of-input byte EOT (`0x04`) that `silicon run`
  sends once its standard input is exhausted. Cannot run in the IR interpreter (MMIO).

Example programs (`resources/silicon/cc/examples/`): `fib`, `factorial`, `sort` (bubble sort and
quicksort), `bsearch`, `matmul`, `strings`, `sieve`, `rle`, `bfs`, `linkedlist`. Each `main`
returns a checksum documented in the file; they declare `extern int putchar(int c);` when they print.

## 11. Limitations

* No preprocessor (`#include`, `#define`), no `enum`, `union`, floating point, `short`/`long`,
  bit-fields, `static`, `goto`/labels, compound literals or designated initializers.
* No local `typedef`/`struct` definitions; no struct by-value parameters or results; no struct `?:`.
* Brace initializers must not use `{ }` around scalars.
* `va_start()` is the only variadic facility (no `va_arg`/`va_end`).
* Inline asm has no operand constraints or clobber lists (see §7 for the register contract).
* All globals are exported (`.globl`); there is no file-local linkage.
* Optimizations are mostly block-local; register allocation does not split intervals.
* Every function saves `ra`/`s0` and keeps a frame, even leaf functions.
