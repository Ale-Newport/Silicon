package io.github.alenewport.silicon.cpu.riscv;

import io.github.alenewport.silicon.dev.riscv.Clint;
import io.github.alenewport.silicon.dev.riscv.Syscon;
import io.github.alenewport.silicon.dev.riscv.Uart;
import io.github.alenewport.silicon.mem.Bus;
import io.github.alenewport.silicon.mem.Ram;
import java.util.HashSet;
import java.util.Set;

/**
 * One hart plus RAM, CLINT, UART and syscon on a bus, with this memory map:
 *
 * <pre>
 * 0x0010_0000  syscon  (4 KiB)
 * 0x0200_0000  CLINT   (64 KiB)
 * 0x1000_0000  UART    (8 bytes)
 * 0x8000_0000  RAM     (configurable size; reset pc)
 * </pre>
 *
 * The machine advances devices by the cycles each CPU step consumed.
 */
public final class RiscvMachine {
    public static final long SYSCON_BASE = 0x0010_0000L, CLINT_BASE = 0x0200_0000L, UART_BASE = 0x1000_0000L, RAM_BASE = 0x8000_0000L;

    public enum StopReason { HALTED, BREAKPOINT, BUDGET_EXHAUSTED, WFI_IDLE }

    private final Bus bus = new Bus();
    private final RiscvCpu cpu;
    private final Ram ram;
    private final Clint clint;
    private final Uart uart = new Uart();
    private final Syscon syscon;
    private final Set<Long> breakpoints = new HashSet<>();
    private Runnable tickHook = () -> { };
    private long idleQuantum;

    public RiscvMachine(int xlen, int ramSize) {
        cpu = new RiscvCpu(xlen, bus);
        ram = new Ram("ram", ramSize);
        clint = new Clint(cpu::setMachineSoftwareInterrupt, cpu::setMachineTimerInterrupt);
        syscon = new Syscon(cpu::halt);
        bus.map(SYSCON_BASE, syscon).map(CLINT_BASE, clint).map(UART_BASE, uart).map(RAM_BASE, ram);
        cpu.setTimeSource(clint::mtime);
        cpu.reset(RAM_BASE);
    }

    public RiscvCpu cpu() { return cpu; }
    public Bus bus() { return bus; }
    public Ram ram() { return ram; }
    public Clint clint() { return clint; }
    public Uart uart() { return uart; }
    public Syscon syscon() { return syscon; }

    /** Exit code written to the syscon device (meaningful once halted). */
    public int exitCode() { return syscon.exitCode(); }

    /** Resets devices and CPU, copies a flat binary to the start of RAM and points the pc at it. */
    public void loadBinary(byte[] image) {
        bus.reset();
        ram.load(0, image);
        cpu.reset(RAM_BASE);
    }

    /** Called after every device tick, e.g. to route device interrupt lines to the hart. */
    public void setTickHook(Runnable hook) { tickHook = hook; }

    /**
     * While the hart waits for an interrupt with no timer armed, advance devices by this many
     * cycles per idle step instead of stopping with WFI_IDLE (0, the default, stops). Machines with
     * cycle-driven devices (disk, RTC, vsync) set it so those devices can still wake the hart.
     */
    public void setIdleQuantum(long cycles) { idleQuantum = cycles; }

    public void addBreakpoint(long pc) { breakpoints.add(pc); }
    public void removeBreakpoint(long pc) { breakpoints.remove(pc); }

    /** One CPU step (instruction, trap or idle WFI cycle), then devices advance by the cycles it took. */
    public void step() {
        long before = cpu.cycles();
        cpu.step();
        bus.tick(cpu.cycles() - before);
        tickHook.run();
    }

    /**
     * Runs at most {@code maxSteps} steps (each one instruction or one trap; a fast-forwarded WFI
     * wait counts as one). Stops before an instruction at a breakpoint address, except the first one
     * of the call, so calling run again resumes. WFI_IDLE means the hart waits for an interrupt that
     * nothing inside the machine can raise any more; the host may inject input and call run again.
     */
    public StopReason run(long maxSteps) {
        for (long n = 0; n < maxSteps; n++) {
            if (cpu.isHalted()) return StopReason.HALTED;
            if (n > 0 && !breakpoints.isEmpty() && breakpoints.contains(cpu.pc())) return StopReason.BREAKPOINT;
            if (cpu.isWaitingForInterrupt() && (cpu.readCsr(Csr.MIP) & cpu.readCsr(Csr.MIE)) == 0) {
                long wait = (cpu.readCsr(Csr.MIE) & Csr.MTIP) == 0 ? -1 : clint.cyclesUntilTimer();
                if (idleQuantum > 0) wait = wait < 0 ? idleQuantum : Math.min(wait, idleQuantum);
                if (wait < 0) return StopReason.WFI_IDLE;
                cpu.advanceIdle(wait);
                bus.tick(wait);
                tickHook.run();
                continue;
            }
            step();
        }
        return cpu.isHalted() ? StopReason.HALTED : StopReason.BUDGET_EXHAUSTED;
    }
}
