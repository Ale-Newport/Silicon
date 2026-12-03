package io.github.alenewport.silicon.dev.riscv;

import io.github.alenewport.silicon.machine.PageSnapshot;
import io.github.alenewport.silicon.machine.Stateful;
import io.github.alenewport.silicon.mem.Device;
import io.github.alenewport.silicon.mem.MemoryAccessException;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.function.IntConsumer;

/**
 * A 16550-compatible register subset, byte-wide registers at offsets 0-7. Transmission is
 * instantaneous (THR is always empty); received bytes come from the host via {@link #receive}.
 * Transmitted bytes go to an optional listener and to a bounded output buffer that keeps the newest
 * bytes. No host I/O. The output buffer is machine state: snapshots save and restore it, the listener
 * is not.
 *
 * <pre>
 * 0 RBR (read) / THR (write) / DLL when LCR.DLAB=1
 * 1 IER (bit0 rx-data, bit1 THR-empty)  / DLM when LCR.DLAB=1
 * 2 IIR (read) / FCR (write; bit1 clears the rx FIFO)
 * 3 LCR   4 MCR (bit4 loopback)   5 LSR (bit0 DR, bit5 THRE, bit6 TEMT)   6 MSR   7 SCR
 * </pre>
 */
public final class Uart implements Device, Stateful {
    public static final long SIZE = 8;
    public static final int RX_FIFO_SIZE = 16;
    public static final int DEFAULT_OUTPUT_LIMIT = 1 << 20;

    private static final int LCR_DLAB = 0x80, MCR_LOOP = 0x10;
    private static final int LSR_DR = 0x01, LSR_OE = 0x02, LSR_THRE = 0x20, LSR_TEMT = 0x40;

    private final ArrayDeque<Integer> rx = new ArrayDeque<>();
    private byte[] out = new byte[256];
    private int outLen;
    private final int outputLimit;
    private IntConsumer transmitListener;
    private long droppedOutput;
    private int ier, fcr, lcr, mcr, scr, dll, dlm;
    private boolean overrun;

    public Uart() { this(DEFAULT_OUTPUT_LIMIT); }

    /** @param outputLimit maximum bytes kept in the output buffer; when it is full the oldest half is dropped (and counted). */
    public Uart(int outputLimit) { this.outputLimit = outputLimit; }

    @Override public String name() { return "uart"; }
    @Override public long size() { return SIZE; }

    /** Host side: queues a byte for the guest. Returns false (byte not taken) if the rx FIFO is full. */
    public boolean receive(int b) {
        if (rx.size() >= RX_FIFO_SIZE) return false;
        rx.add(b & 0xFF);
        return true;
    }

    public int rxFree() { return RX_FIFO_SIZE - rx.size(); }

    public void setTransmitListener(IntConsumer l) { transmitListener = l; }

    /** Returns and clears what the guest transmitted (the newest bytes, up to the output limit). */
    public byte[] takeOutput() {
        byte[] b = output();
        outLen = 0;
        return b;
    }

    /** A copy of the output buffer, leaving it in place. */
    public byte[] output() { return Arrays.copyOf(out, outLen); }

    public long droppedOutput() { return droppedOutput; }

    /** Level of the UART interrupt output, for a future PLIC. */
    public boolean interruptPending() { return (ier & 1) != 0 && !rx.isEmpty() || (ier & 2) != 0; }

    @Override
    public long read(long offset, int size) {
        check(offset, size, false);
        return switch ((int) offset) {
            case 0 -> (lcr & LCR_DLAB) != 0 ? dll : rx.isEmpty() ? 0 : rx.poll();
            case 1 -> (lcr & LCR_DLAB) != 0 ? dlm : ier;
            case 2 -> ((fcr & 1) != 0 ? 0xC0 : 0) | ((ier & 1) != 0 && !rx.isEmpty() ? 0x04 : (ier & 2) != 0 ? 0x02 : 0x01);
            case 3 -> lcr;
            case 4 -> mcr;
            case 5 -> {
                int lsr = LSR_THRE | LSR_TEMT | (rx.isEmpty() ? 0 : LSR_DR) | (overrun ? LSR_OE : 0);
                overrun = false; // OE clears on read
                yield lsr;
            }
            case 6 -> 0;
            default -> scr;
        };
    }

    @Override
    public void write(long offset, int size, long value) {
        check(offset, size, true);
        int v = (int) value & 0xFF;
        switch ((int) offset) {
            case 0 -> {
                if ((lcr & LCR_DLAB) != 0) dll = v;
                else if ((mcr & MCR_LOOP) != 0) {
                    if (!receive(v)) overrun = true;
                } else transmit(v);
            }
            case 1 -> { if ((lcr & LCR_DLAB) != 0) dlm = v; else ier = v & 0x0F; }
            case 2 -> {
                fcr = v & 0xC9;
                if ((v & 2) != 0) rx.clear();
            }
            case 3 -> lcr = v;
            case 4 -> mcr = v & 0x1F;
            case 5, 6 -> { } // LSR and MSR are read-only
            default -> scr = v;
        }
    }

    private void transmit(int b) {
        if (transmitListener != null) transmitListener.accept(b);
        if (outLen >= outputLimit) {
            int drop = outLen - outputLimit / 2;
            System.arraycopy(out, drop, out, 0, outLen - drop);
            outLen -= drop;
            droppedOutput += drop;
        }
        if (outLen == out.length) out = Arrays.copyOf(out, (int) Math.min(outputLimit, 2L * out.length));
        out[outLen++] = (byte) b;
    }

    private record UartState(int[] rx, PageSnapshot out, long droppedOutput, int[] regs, boolean overrun) implements Stateful.State {
        @Override public long bytesExcluding(State a, State b) {
            return 96 + 4L * rx.length + out.bytesExcluding(outOf(a), outOf(b));
        }
    }

    private static PageSnapshot outOf(State s) { return s instanceof UartState u ? u.out : null; }

    @Override
    public State saveState(State previous) {
        int[] q = rx.stream().mapToInt(Integer::intValue).toArray();
        return new UartState(q, PageSnapshot.of(out, outLen, outOf(previous), null), droppedOutput,
                new int[] {ier, fcr, lcr, mcr, scr, dll, dlm}, overrun);
    }

    @Override
    public void restoreState(State state) {
        UartState s = Stateful.cast(state, UartState.class);
        rx.clear();
        for (int b : s.rx) rx.add(b);
        if (out.length < s.out.length()) out = new byte[s.out.length()];
        s.out.restoreInto(out);
        outLen = s.out.length();
        droppedOutput = s.droppedOutput;
        int[] r = s.regs;
        ier = r[0]; fcr = r[1]; lcr = r[2]; mcr = r[3]; scr = r[4]; dll = r[5]; dlm = r[6];
        overrun = s.overrun;
    }

    private static void check(long offset, int size, boolean write) {
        if (size != 1) throw new MemoryAccessException(offset, write, "UART registers are byte-wide");
    }

    @Override
    public void reset() {
        rx.clear();
        outLen = 0;
        droppedOutput = 0;
        ier = fcr = lcr = mcr = scr = dll = dlm = 0;
        overrun = false;
    }
}
