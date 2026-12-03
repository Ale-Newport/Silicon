package io.github.alenewport.silicon.cpu.riscv.multicore;

import io.github.alenewport.silicon.cpu.riscv.Csr;
import io.github.alenewport.silicon.cpu.riscv.RiscvCpu;
import io.github.alenewport.silicon.cpu.riscv.RiscvMachine;
import io.github.alenewport.silicon.dev.IrqLine;
import io.github.alenewport.silicon.dev.riscv.Clint;
import io.github.alenewport.silicon.dev.riscv.Syscon;
import io.github.alenewport.silicon.dev.riscv.Uart;
import io.github.alenewport.silicon.machine.ExecutionListener;
import io.github.alenewport.silicon.mem.Bus;
import io.github.alenewport.silicon.mem.Ram;
import io.github.alenewport.silicon.mem.coherence.SnoopingSystem;
import java.util.Objects;

/**
 * 1 to 8 harts sharing one bus, RAM, CLINT (per-hart msip and mtimecmp), UART and syscon, with the
 * {@link RiscvMachine} memory map. Every hart resets to the start of RAM; {@code mhartid} tells them
 * apart. Harts are interleaved deterministically in round-robin order, each executing up to
 * {@code quantum} steps per turn (1 = instruction-by-instruction). Every instruction executes
 * atomically, so execution is sequentially consistent and AMOs are atomic. A store by one hart
 * invalidates other harts' LR reservations on the same 8-byte granule.
 *
 * <p>Each hart's RAM data accesses also drive a MESI (or MSI) snooping-cache model, which only
 * collects statistics. See {@code docs/multicore.md}.
 */
public final class RiscvMulticore {
    public static final int MAX_HARTS = 8;

    public enum StopReason { HALTED, BUDGET_EXHAUSTED, WFI_IDLE }

    /** Geometry of the private L1 data caches in the coherence model. */
    public record CoherenceConfig(SnoopingSystem.Protocol protocol, int sets, int ways, int lineBytes) {
        /** MESI, 16 KiB per hart: 64 sets x 4 ways x 64-byte lines. */
        public static final CoherenceConfig DEFAULT = new CoherenceConfig(SnoopingSystem.Protocol.MESI, 64, 4, 64);

        public CoherenceConfig {
            Objects.requireNonNull(protocol, "protocol");
        }
    }

    private final Bus bus = new Bus();
    private final RiscvCpu[] harts;
    private final Ram ram;
    private final Clint clint;
    private final Uart uart = new Uart();
    private final Syscon syscon;
    private final SnoopingSystem coherence;
    private final int quantum;
    private final long[] lastAccess; // physical address of each hart's latest data access
    private final long[] used;       // cycles each hart consumed in the current round

    public RiscvMulticore(int xlen, int ramSize, int harts, int quantum) { this(xlen, ramSize, harts, quantum, CoherenceConfig.DEFAULT); }

    public RiscvMulticore(int xlen, int ramSize, int harts, int quantum, CoherenceConfig cc) {
        if (harts < 1 || harts > MAX_HARTS) throw new IllegalArgumentException("harts must be 1.." + MAX_HARTS);
        if (quantum < 1) throw new IllegalArgumentException("quantum must be >= 1");
        this.quantum = quantum;
        this.harts = new RiscvCpu[harts];
        lastAccess = new long[harts];
        used = new long[harts];
        IrqLine[] soft = new IrqLine[harts], timer = new IrqLine[harts];
        for (int h = 0; h < harts; h++) {
            RiscvCpu c = new RiscvCpu(xlen, bus);
            c.setHartId(h);
            soft[h] = c::setMachineSoftwareInterrupt;
            timer[h] = c::setMachineTimerInterrupt;
            this.harts[h] = c;
        }
        ram = new Ram("ram", ramSize);
        clint = new Clint(soft, timer);
        syscon = new Syscon(() -> { for (RiscvCpu c : this.harts) c.halt(); });
        coherence = new SnoopingSystem(cc.protocol(), harts, cc.sets(), cc.ways(), cc.lineBytes());
        bus.map(RiscvMachine.SYSCON_BASE, syscon).map(RiscvMachine.CLINT_BASE, clint).map(RiscvMachine.UART_BASE, uart)
                .map(RiscvMachine.RAM_BASE, ram);
        for (int h = 0; h < harts; h++) {
            int id = h;
            RiscvCpu c = this.harts[h];
            c.setTimeSource(clint::mtime);
            c.setMemoryObserver((pa, size, write) -> observe(id, pa, size, write));
            c.addListener(r -> retired(id, r));
            c.reset(RiscvMachine.RAM_BASE);
        }
    }

    public int hartCount() { return harts.length; }
    public RiscvCpu hart(int h) { return harts[h]; }
    public Bus bus() { return bus; }
    public Ram ram() { return ram; }
    public Clint clint() { return clint; }
    public Uart uart() { return uart; }
    public Syscon syscon() { return syscon; }
    public int quantum() { return quantum; }
    public int exitCode() { return syscon.exitCode(); }

    /** The coherence model fed by the harts' RAM data accesses. */
    public SnoopingSystem coherence() { return coherence; }

    /** Resets devices, harts and the coherence model, copies a flat binary to the start of RAM and points every hart at it. */
    public void loadBinary(byte[] image) {
        bus.reset();
        ram.load(0, image);
        for (RiscvCpu c : harts) c.reset(RiscvMachine.RAM_BASE);
        coherence.reset();
    }

    /**
     * Runs rounds until every hart has halted, the budget of {@code maxSteps} hart steps (instructions
     * or traps, summed over harts) is used, or every running hart waits in WFI for an interrupt that
     * nothing can raise (WFI_IDLE). In a round each running hart takes up to {@code quantum} steps,
     * stopping early when it halts or starts waiting; then devices advance by the most cycles any
     * hart used. Harts asleep in WFI take no steps and their cycle counters advance with that time.
     * When all running harts sleep, time jumps to the earliest armed timer.
     */
    public StopReason run(long maxSteps) {
        long steps = 0;
        while (steps < maxSteps) {
            long round = 0;
            boolean anyRunning = false, anyAwake = false;
            for (int h = 0; h < harts.length; h++) {
                RiscvCpu c = harts[h];
                used[h] = 0;
                if (c.isHalted()) continue;
                anyRunning = true;
                if (asleep(c)) continue;
                anyAwake = true;
                long before = c.cycles();
                for (int k = 0; k < quantum && steps < maxSteps && !c.isHalted() && !asleep(c); k++, steps++) c.step();
                used[h] = c.cycles() - before;
                round = Math.max(round, used[h]);
            }
            if (!anyRunning) return StopReason.HALTED;
            if (!anyAwake) {
                round = nextTimer();
                if (round < 0) return StopReason.WFI_IDLE;
                steps++; // a fast-forward counts as one step, so the budget bounds the loop
            }
            for (int h = 0; h < harts.length; h++)
                if (!harts[h].isHalted() && asleep(harts[h]) && round > used[h]) harts[h].advanceIdle(round - used[h]);
            bus.tick(round);
        }
        for (RiscvCpu c : harts) if (!c.isHalted()) return StopReason.BUDGET_EXHAUSTED;
        return StopReason.HALTED;
    }

    private static boolean asleep(RiscvCpu c) {
        return c.isWaitingForInterrupt() && (c.readCsr(Csr.MIP) & c.readCsr(Csr.MIE)) == 0;
    }

    /** Cycles until the earliest timer interrupt some sleeping hart has enabled, or -1 if none. */
    private long nextTimer() {
        long wait = -1;
        for (int h = 0; h < harts.length; h++) {
            if (harts[h].isHalted() || (harts[h].readCsr(Csr.MIE) & Csr.MTIP) == 0) continue;
            long w = clint.cyclesUntilTimer(h);
            if (w >= 0 && (wait < 0 || w < wait)) wait = w;
        }
        return wait < 0 ? -1 : Math.max(1, wait);
    }

    /** Every data access: stores drop other harts' reservations on the same granule. */
    private void observe(int hart, long pa, int size, boolean write) {
        lastAccess[hart] = pa;
        if (write) for (int g = 0; g < harts.length; g++) if (g != hart) harts[g].snoopStore(pa, size);
    }

    /**
     * Retired instructions feed the coherence model, one access each: loads and LR read, stores, AMOs
     * and successful SCs write (an AMO is a single read-for-ownership). Only RAM is cached.
     */
    private void retired(int hart, ExecutionListener.Retired r) {
        if (r.memSize() == 0) return;
        long pa = lastAccess[hart], off = (pa & ~7L) - RiscvMachine.RAM_BASE;
        if (off < 0 || off + 8 > ram.size()) return;
        if (r.memWrite()) coherence.write(hart, pa & ~7L, ram.read(off, 8));
        else coherence.read(hart, pa & ~7L);
    }
}
