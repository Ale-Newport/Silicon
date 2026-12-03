package io.github.alenewport.silicon.cc.ir;

import io.github.alenewport.silicon.cc.ir.Ir.Block;
import io.github.alenewport.silicon.cc.ir.Ir.Function;
import io.github.alenewport.silicon.cc.ir.Ir.Imm;
import io.github.alenewport.silicon.cc.ir.Ir.Insn;
import io.github.alenewport.silicon.cc.ir.Ir.Reg;
import io.github.alenewport.silicon.cc.ir.Ir.Value;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Executes IR directly, independent of any CPU, over a simulated little-endian byte-addressable
 * memory. Execution is bounded by a step limit and every invalid access traps with a
 * {@link Trap}, so untrusted programs can never hang or crash the host.
 *
 * <p>Memory layout: addresses below {@link #DATA_BASE} are invalid (null guard); functions get
 * pseudo-addresses in that range so function pointers work but cannot be dereferenced. Globals
 * start at {@code DATA_BASE}; the stack grows down from the top of memory.
 */
public final class IrInterpreter {
    public static final int DATA_BASE = 0x10000;
    private static final int FUNC_BASE = 0x1000;
    private static final int MAX_FRAMES = 100_000;

    /** A host function callable from IR (for example {@code putchar}). */
    @FunctionalInterface
    public interface Native {
        int call(IrInterpreter vm, int[] args);
    }

    /** A runtime error in the interpreted program. */
    public static final class Trap extends RuntimeException {
        public Trap(String msg) { super(msg); }
    }

    private static final class Frame {
        final Function fn;
        final int[] regs;
        final int[] slotAddr;
        final int sp, vaAddr;
        Block block;
        int ip;
        Reg retDst;

        Frame(Function fn, int sp, int vaAddr, int[] slotAddr) {
            this.fn = fn;
            this.regs = new int[Math.max(fn.regCount(), 1)];
            this.sp = sp;
            this.vaAddr = vaAddr;
            this.slotAddr = slotAddr;
            this.block = fn.blocks.getFirst();
        }
    }

    private final byte[] mem;
    private final int dataEnd;
    private final long maxSteps;
    private final Map<String, Integer> symbols = new HashMap<>();
    private final List<Object> funcByIndex = new ArrayList<>();
    private final Map<String, Native> natives = new HashMap<>();
    private final Map<String, Function> functions = new HashMap<>();
    private long steps;

    /**
     * @param memSize  total memory in bytes (globals plus stack)
     * @param maxSteps maximum number of IR instructions to execute over the interpreter's lifetime
     */
    public IrInterpreter(Ir.Module m, int memSize, long maxSteps) {
        this.maxSteps = maxSteps;
        this.mem = new byte[memSize];
        for (Function f : m.functions) {
            functions.put(f.name, f);
            funcSymbol(f.name, f);
        }
        int addr = DATA_BASE;
        for (Ir.Global g : m.globals) {
            addr = (addr + g.align() - 1) / g.align() * g.align();
            symbols.put(g.name(), addr);
            addr += Math.max(g.size(), 1);
        }
        if (addr > memSize - 4096) throw new IllegalArgumentException("globals do not fit in " + memSize + " bytes of memory");
        dataEnd = addr;
        for (Ir.Global g : m.globals) {
            int base = symbols.get(g.name());
            if (g.init() != null) System.arraycopy(g.init(), 0, mem, base, g.init().length);
            for (Ir.Reloc r : g.relocs()) store(base + r.offset(), 4, symbol(r.sym()) + r.addend());
        }
    }

    private void funcSymbol(String name, Object target) {
        if (symbols.containsKey(name)) return;
        symbols.put(name, FUNC_BASE + 4 * funcByIndex.size());
        funcByIndex.add(target);
    }

    /** Registers a host function; IR calls to an undefined function of that name invoke it. */
    public void defineNative(String name, Native n) {
        natives.put(name, n);
        funcSymbol(name, n);
    }

    /** Address of a global, function or native symbol. */
    public int symbol(String name) {
        Integer a = symbols.get(name);
        if (a == null) {
            // undefined externals get a pseudo-address; calling them traps
            funcSymbol(name, name);
            a = symbols.get(name);
        }
        return a;
    }

    public long steps() { return steps; }

    // ---- memory ----

    private void check(int addr, int size) {
        if (Integer.compareUnsigned(addr, DATA_BASE) < 0 || Integer.compareUnsigned(addr, mem.length - size) > 0)
            throw new Trap(String.format("invalid memory access at 0x%08x (size %d)", addr, size));
    }

    public int load(int addr, int size) {
        check(addr, size);
        int v = 0;
        for (int k = size - 1; k >= 0; k--) v = v << 8 | (mem[addr + k] & 0xFF);
        return v;
    }

    public void store(int addr, int size, int v) {
        check(addr, size);
        for (int k = 0; k < size; k++) mem[addr + k] = (byte) (v >>> (8 * k));
    }

    /** Reads a NUL-terminated string (bytes as Latin-1), up to {@code max} bytes. */
    public String readString(int addr, int max) {
        StringBuilder sb = new StringBuilder();
        for (int c; sb.length() < max && (c = load(addr + sb.length(), 1)) != 0; ) sb.append((char) c);
        return sb.toString();
    }

    // ---- execution ----

    /** Calls the named IR function with word arguments and returns its result (0 for void). */
    public int call(String name, int... args) {
        Function fn = functions.get(name);
        if (fn == null) throw new Trap("no function '" + name + "'");
        Deque<Frame> stack = new ArrayDeque<>();
        stack.push(enter(fn, args, mem.length & ~15));
        int ret = 0;
        while (!stack.isEmpty()) {
            Frame fr = stack.peek();
            Insn i = fr.block.insns.get(fr.ip++);
            try {
                if (++steps > maxSteps) throw new Trap("step limit of " + maxSteps + " exceeded in " + fr.fn.name);
                switch (i.kind) {
                    case MOV -> fr.regs[i.dst.id()] = val(fr, i.a);
                    case BIN -> fr.regs[i.dst.id()] = i.op.eval(val(fr, i.a), val(fr, i.b));
                    case FRAME -> fr.regs[i.dst.id()] = fr.slotAddr[i.slot];
                    case SYM -> fr.regs[i.dst.id()] = symbol(i.sym);
                    case VASTART -> fr.regs[i.dst.id()] = fr.vaAddr;
                    case LOAD -> fr.regs[i.dst.id()] = load(val(fr, i.a) + i.offset, i.size);
                    case STORE -> store(val(fr, i.a) + i.offset, i.size, val(fr, i.b));
                    case ASM -> throw new Trap("inline asm cannot run in the IR interpreter");
                    case JUMP -> goTo(fr, i.t);
                    case BR -> goTo(fr, val(fr, i.a) != 0 ? i.t : i.f);
                    case RET -> {
                        int v = i.a == null ? 0 : val(fr, i.a);
                        stack.pop();
                        if (stack.isEmpty()) ret = v;
                        else if (fr.retDst != null) stack.peek().regs[fr.retDst.id()] = v;
                    }
                    case CALL -> {
                        int[] args2 = new int[i.args.size()];
                        for (int k = 0; k < args2.length; k++) args2[k] = val(fr, i.args.get(k));
                        Object target = i.sym != null ? resolve(i.sym) : byAddress(val(fr, i.a));
                        if (target instanceof Native n) {
                            int v = n.call(this, args2);
                            if (i.dst != null) fr.regs[i.dst.id()] = v;
                        } else if (target instanceof Function callee) {
                            if (stack.size() >= MAX_FRAMES) throw new Trap("call depth limit exceeded (runaway recursion?)");
                            Frame nf = enter(callee, args2, fr.sp);
                            nf.retDst = i.dst;
                            stack.push(nf);
                        } else throw new Trap("call to undefined function '" + target + "'");
                    }
                }
            } catch (Trap t) {
                throw i.pos == null || t.getMessage().startsWith(i.pos.toString()) ? t : new Trap(i.pos + ": " + t.getMessage());
            }
        }
        return ret;
    }

    private static void goTo(Frame fr, Block b) {
        fr.block = b;
        fr.ip = 0;
    }

    private Object resolve(String sym) {
        Function f = functions.get(sym);
        if (f != null) return f;
        Native n = natives.get(sym);
        return n != null ? n : sym;
    }

    private Object byAddress(int addr) {
        int k = (addr - FUNC_BASE) / 4;
        if (addr < FUNC_BASE || (addr - FUNC_BASE) % 4 != 0 || k >= funcByIndex.size())
            throw new Trap(String.format("call through invalid function pointer 0x%08x", addr));
        return funcByIndex.get(k);
    }

    private Frame enter(Function fn, int[] args, int sp) {
        int extra = Math.max(args.length - fn.params.size(), 0);
        sp -= 4 * extra;
        int vaAddr = sp;
        int[] slotAddr = new int[fn.slots.size()];
        for (int k = 0; k < slotAddr.length; k++) {
            Ir.Slot s = fn.slots.get(k);
            sp = (sp - s.size()) & -Math.max(s.align(), 1);
            slotAddr[k] = sp;
        }
        sp = (sp - 16) & ~15;  // every frame costs at least return address + frame pointer, as in real code
        if (sp < dataEnd + 256) throw new Trap("stack overflow in " + fn.name);
        for (int k = 0; k < extra; k++) store(vaAddr + 4 * k, 4, args[fn.params.size() + k]);
        Frame fr = new Frame(fn, sp, vaAddr, slotAddr);
        for (int k = 0; k < fn.params.size(); k++) fr.regs[fn.params.get(k).id()] = k < args.length ? args[k] : 0;
        return fr;
    }

    private static int val(Frame fr, Value v) {
        return v instanceof Imm i ? i.value() : fr.regs[((Reg) v).id()];
    }
}
