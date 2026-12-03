package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.asm.AsmException;
import io.github.alenewport.silicon.asm.LineEntry;
import io.github.alenewport.silicon.asm.ObjectFile;
import io.github.alenewport.silicon.asm.Symbol;
import io.github.alenewport.silicon.asm.riscv.Assembler;
import io.github.alenewport.silicon.cc.Pos;
import io.github.alenewport.silicon.cc.SiliconC;
import io.github.alenewport.silicon.cc.Source;
import io.github.alenewport.silicon.cc.rv32.RvCodegen;
import io.github.alenewport.silicon.cpu.riscv.RiscvMachine;
import io.github.alenewport.silicon.elf.LinkException;
import io.github.alenewport.silicon.elf.LinkedImage;
import io.github.alenewport.silicon.elf.Linker;
import io.github.alenewport.silicon.hdl.HdlDesign;
import io.github.alenewport.silicon.hdl.HdlException;
import io.github.alenewport.silicon.hdl.HdlRunner;
import io.github.alenewport.silicon.isa.IsaLoader;
import io.github.alenewport.silicon.isa.IsaSpec;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Builds workspace sources into runnable programs. Pure functions of their inputs, safe on any
 * thread; the app calls them on the {@link ProgramEngine} worker.
 *
 * <p>RISC-V programs (assembly or SiliconC) are linked with a small runtime at the start of RAM of
 * a {@link RiscvMachine}: {@code __silicon_start} sets the stack and a trap vector, calls
 * {@code main} and passes its result to {@code exit}; weak {@code putchar}, {@code getchar} and
 * {@code exit} talk to the UART and the power-off device. An assembly program that defines
 * {@code _start} starts there instead. SiliconC programs are compiled with the same library
 * {@code silicon cc} and {@code silicon run} use ({@code lib/*.sc} and {@code lib/csr.s}).
 */
final class Toolchain {
    static final int RAM_SIZE = 1 << 20;
    static final long STACK_TOP = RiscvMachine.RAM_BASE + RAM_SIZE;

    /** A message located in a source file; line and column are 1-based, 0 when unknown. */
    record Diag(String file, int line, int column, boolean error, String message) {
        @Override
        public String toString() {
            return file + (line > 0 ? ":" + line + (column > 0 ? ":" + column : "") : "") + ": " + (error ? "error" : "warning") + ": " + message;
        }
    }

    /** What to build: a file name, its language, its text and the CPU (ISA assembly) or top module (Verilog). */
    record SourceFile(String name, SourceLang lang, String text, String target) { }

    /** A build: diagnostics plus a program when there were no errors. */
    record Build(List<Diag> diagnostics, Program program) {
        boolean ok() { return program != null; }
    }

    /** Something that can be loaded into a fresh {@link Target}. */
    sealed interface Program permits RiscvProgram, IsaProgram, VerilogProgram { }

    /**
     * A linked RISC-V image; {@code sourceLines} maps the address of every instruction that came
     * from the user's file to a {@code file:line} (SiliconC lines go through the compiler's source map).
     */
    record RiscvProgram(LinkedImage image, Map<Long, Pos> sourceLines, long trapHandler) implements Program { }

    record IsaProgram(String file, io.github.alenewport.silicon.isa.Program program) implements Program { }

    /** A checked Verilog source; {@code top} is the module to run. */
    record VerilogProgram(String file, String text, String top) implements Program { }

    static final String RUNTIME_FILE = "<runtime>";
    private static final String START = "__silicon_start", TRAP = "__silicon_trap";

    static final String RUNTIME = """
            # Silicon runtime for programs run in the app (RV32IM, machine mode).
            \t.text
            \t.globl __silicon_start
            __silicon_start:
            \tli sp, %d
            \tla t0, __silicon_trap
            \tcsrw mtvec, t0
            \tcall main
            \tcall exit
            # Any trap ends up here; the app reports mcause and mepc.
            \t.globl __silicon_trap
            \t.balign 4
            __silicon_trap:
            \tj __silicon_trap
            # exit(code): power off through the syscon device (code 0..65535).
            \t.weak exit
            exit:
            \tli t0, 0x100000
            \tbnez a0, 1f
            \tli t1, 0x5555
            \tsw t1, 0(t0)
            \tj 2f
            1:\tslli a0, a0, 16
            \tli t1, 0x3333
            \tor a0, a0, t1
            \tsw a0, 0(t0)
            2:\tj 2b
            # putchar(c): write one byte to the UART.
            \t.weak putchar
            putchar:
            \tli t0, 0x10000000
            \tsb a0, 0(t0)
            \tandi a0, a0, 255
            \tret
            # getchar(): wait for a byte from the UART. Waiting uses WFI on the UART interrupt
            # (mstatus.MIE stays 0, so the interrupt only wakes the hart; it never traps).
            \t.weak getchar
            getchar:
            \tli t0, 0x10000000
            \tli t1, 1
            \tsb t1, 1(t0)
            \tli t1, 0x800
            \tcsrs mie, t1
            1:\tlbu t1, 5(t0)
            \tandi t1, t1, 1
            \tbnez t1, 2f
            \twfi
            \tj 1b
            2:\tlbu a0, 0(t0)
            \tret
            """.formatted(STACK_TOP);

    /**
     * The SiliconC library silicon-cli compiles with every program, except that uart.sc's getchar,
     * which polls the UART, is renamed: the runtime's getchar waits with WFI, which is how the app
     * notices that a program is waiting for console input.
     */
    private static final List<Source> LIBRARY = Stream.of("lib/string.sc", "lib/fmt.sc", "lib/uart.sc", "lib/csr.sc").map(Source::resource).map(s -> {
        if (!s.name().equals("lib/uart.sc")) return s;
        String text = s.text().replace("int getchar() {", "int __silicon_uart_getchar() {");
        if (text.equals(s.text())) throw new IllegalStateException("lib/uart.sc no longer defines getchar() as expected");
        return new Source(s.name(), text);
    }).toList();
    private static final String CSR_ASM = Source.resource("lib/csr.s").text();

    private Toolchain() { }

    static Build build(SourceFile src) {
        return switch (src.lang()) {
            case RISCV_ASM -> buildAsm(src);
            case SILICONC -> buildSiliconC(src);
            case ISA_ASM -> buildIsa(src);
            case VERILOG -> buildVerilog(src);
        };
    }

    // ---- RISC-V ---------------------------------------------------------------------------------

    private static Build buildAsm(SourceFile src) {
        ObjectFile obj;
        try {
            obj = Assembler.assemble(src.name(), src.text(), 32);
        } catch (AsmException e) {
            return new Build(e.diagnostics().stream().map(d -> new Diag(d.file(), d.line(), d.column(), true, d.message())).toList(), null);
        }
        Symbol start = obj.symbol("_start");
        boolean ownStart = start != null && start.isDefined();
        if (!ownStart && (obj.symbol("main") == null || !obj.symbol("main").isDefined()))
            return new Build(List.of(new Diag(src.name(), 1, 1, true, "define a global 'main' (called by the runtime) or '_start'")), null);
        LinkedImage image;
        try {
            image = link(ownStart ? "_start" : START, obj);
        } catch (LinkException e) {
            return new Build(e.problems().stream().map(p -> new Diag(src.name(), 0, 0, true, p)).toList(), null);
        }
        Map<Long, Pos> lines = new HashMap<>();
        for (LineEntry e : image.lines())
            if (src.name().equals(e.file())) for (long a = e.offset(); a < e.offset() + e.size(); a += 4) lines.put(a, new Pos(e.file(), e.line(), 1));
        return new Build(List.of(), new RiscvProgram(image, lines, image.symbol(TRAP)));
    }

    private static Build buildSiliconC(SourceFile src) {
        List<Source> sources = new ArrayList<>(List.of(new Source(src.name(), src.text())));
        sources.addAll(LIBRARY);
        SiliconC.Result r = SiliconC.compile(sources, SiliconC.Options.O1);
        List<Diag> diags = new ArrayList<>();
        for (var d : r.diagnostics()) diags.add(new Diag(d.pos().file(), d.pos().line(), d.pos().col(), d.isError(), d.message()));
        if (!r.ok()) return new Build(diags, null);
        if (r.ir().function("main") == null) {
            diags.add(new Diag(src.name(), 1, 1, true, "define 'int main()': the runtime calls it and exits with its result"));
            return new Build(diags, null);
        }
        Map<Integer, Pos> byAsmLine = new HashMap<>();
        for (RvCodegen.SourceLine sl : r.sourceMap()) byAsmLine.put(sl.asmLine(), sl.pos());
        String asmName = src.name() + ".s";
        ObjectFile obj;
        try {
            obj = Assembler.assemble(asmName, r.assembly(), 32);
        } catch (AsmException e) {
            // Only inline asm can fail here: report it at the statement it came from.
            for (var d : e.diagnostics()) {
                Pos p = byAsmLine.get(d.line());
                diags.add(p == null ? new Diag(src.name(), 0, 0, true, "assembler: " + d.message())
                        : new Diag(p.file(), p.line(), p.col(), true, "in inline assembly: " + d.message()));
            }
            return new Build(diags, null);
        }
        LinkedImage image;
        try {
            image = link(START, obj, Assembler.assemble("lib/csr.s", CSR_ASM, 32));
        } catch (LinkException e) {
            for (String p : e.problems()) diags.add(new Diag(src.name(), 0, 0, true, p));
            return new Build(diags, null);
        }
        Map<Long, Pos> lines = new HashMap<>();
        for (LineEntry e : image.lines()) {
            Pos p = asmName.equals(e.file()) ? byAsmLine.get(e.line()) : null;
            if (p != null) for (long a = e.offset(); a < e.offset() + e.size(); a += 4) lines.put(a, p);
        }
        return new Build(diags, new RiscvProgram(image, lines, image.symbol(TRAP)));
    }

    private static LinkedImage link(String entry, ObjectFile... objects) {
        List<ObjectFile> all = new ArrayList<>(List.of(Assembler.assemble(RUNTIME_FILE, RUNTIME, 32)));
        all.addAll(List.of(objects));
        LinkedImage image = Linker.link(all, RiscvMachine.RAM_BASE, entry);
        if (image.memSize() > RAM_SIZE - 64 * 1024)
            throw new LinkException(List.of("the program needs " + image.memSize() + " bytes; at most " + (RAM_SIZE - 64 * 1024) + " fit beside the stack"));
        return image;
    }

    // ---- ISA designer CPUs ----------------------------------------------------------------------

    private static Build buildIsa(SourceFile src) {
        IsaSpec spec = IsaLoader.bundled(src.target());
        var r = io.github.alenewport.silicon.isa.Assembler.assemble(spec, src.text());
        List<Diag> diags = r.diagnostics().stream().map(d -> new Diag(src.name(), d.line(), d.column(), d.isError(), d.message())).toList();
        return new Build(diags, r.ok() ? new IsaProgram(src.name(), r.program()) : null);
    }

    // ---- Verilog --------------------------------------------------------------------------------

    private static final Pattern MODULE = Pattern.compile("(?m)^\\s*module\\s+([A-Za-z_][A-Za-z0-9_$]*)");

    /** Module names in declaration order (a light scan; the parser does the real checking). */
    static List<String> modules(String verilog) {
        List<String> out = new ArrayList<>();
        Matcher m = MODULE.matcher(verilog.replaceAll("//[^\n]*|/\\*(?s:.*?)(?:\\*/|\\z)", ""));
        while (m.find()) out.add(m.group(1));
        return out;
    }

    static boolean isTestbench(String module) {
        String m = module.toLowerCase();
        return m.startsWith("tb") || m.endsWith("_tb") || m.endsWith("test") || m.endsWith("testbench");
    }

    /** The module to run by default: the first testbench, else the last module. */
    static String defaultTop(String verilog) {
        List<String> ms = modules(verilog);
        for (String m : ms) if (isTestbench(m)) return m;
        return ms.isEmpty() ? null : ms.getLast();
    }

    private static Build buildVerilog(SourceFile src) {
        String top = src.target() != null && !src.target().isBlank() ? src.target() : defaultTop(src.text());
        if (top == null) return new Build(List.of(new Diag(src.name(), 1, 1, true, "no module found")), null);
        try {
            HdlDesign.elaborate(src.name(), src.text(), top, HdlRunner.Limits.DEFAULT);
        } catch (HdlException e) {
            return new Build(List.of(diag(e)), null);
        }
        return new Build(List.of(), new VerilogProgram(src.name(), src.text(), top));
    }

    static Diag diag(HdlException e) {
        return new Diag(e.file(), e.line(), e.column(), true, e.detail());
    }
}
