package io.github.alenewport.silicon.dev;

import io.github.alenewport.silicon.machine.PageSnapshot;
import io.github.alenewport.silicon.mem.Bus;
import io.github.alenewport.silicon.machine.Stateful;
import io.github.alenewport.silicon.mem.Device;
import io.github.alenewport.silicon.mem.Ram;

/**
 * A DMA block device backed by a {@link DiskImage}. The guest programs SECTOR, COUNT and BUFFER,
 * then writes COMMAND. Arguments are latched and checked at once; the transfer happens
 * {@link #BASE_LATENCY} + {@link #SECTOR_LATENCY} x COUNT guest cycles later, after which STATUS
 * reads DONE (or an error) and the interrupt line rises if enabled. Writing STATUS acknowledges.
 * DMA only targets one RAM mapping on the bus and must lie entirely inside it. See
 * {@code docs/devices.md}.
 */
public final class BlockDevice implements Device, Stateful {
    public static final int CAPACITY = 0x00, SECTOR = 0x04, COUNT = 0x08, BUFFER = 0x0C, COMMAND = 0x10,
            STATUS = 0x14, CTRL = 0x18, FLAGS = 0x1C;
    public static final int CMD_READ = 1, CMD_WRITE = 2;
    public static final int ST_IDLE = 0, ST_BUSY = 1, ST_DONE = 2, ST_ERR_RANGE = 3, ST_ERR_DMA = 4, ST_ERR_COMMAND = 5,
            ST_ERR_READONLY = 6;
    public static final int FLAG_READONLY = 1;
    public static final long BASE_LATENCY = 1000, SECTOR_LATENCY = 100;

    private final String name;
    private final Bus bus;
    private final DiskImage disk;
    private final boolean readOnly;
    private final IrqLine irq;
    private int sector, count, buffer, ctrl, status;
    private int opCommand, opSector, opCount, opBuffer;
    private long remaining;
    private final byte[] sectorBuf = new byte[DiskImage.SECTOR_SIZE];

    public BlockDevice(String name, Bus bus, DiskImage disk, boolean readOnly, IrqLine irq) {
        this.name = name;
        this.bus = bus;
        this.disk = disk;
        this.readOnly = readOnly;
        this.irq = irq;
    }

    @Override public String name() { return name; }
    @Override public long size() { return 0x20; }
    public DiskImage disk() { return disk; }

    @Override
    public long read(long offset, int size) {
        return switch (Mmio.reg(this, offset, size, false)) {
            case CAPACITY -> disk.sectors();
            case SECTOR -> sector & 0xFFFFFFFFL;
            case COUNT -> count & 0xFFFFFFFFL;
            case BUFFER -> buffer & 0xFFFFFFFFL;
            case STATUS -> status;
            case CTRL -> ctrl;
            case FLAGS -> readOnly ? FLAG_READONLY : 0;
            default -> 0;
        };
    }

    @Override
    public void write(long offset, int size, long value) {
        int v = (int) value;
        switch (Mmio.reg(this, offset, size, true)) {
            case SECTOR -> sector = v;
            case COUNT -> count = v;
            case BUFFER -> buffer = v;
            case COMMAND -> start(v);
            case STATUS -> { if (status != ST_BUSY) status = ST_IDLE; }
            case CTRL -> ctrl = v & 1;
            default -> { }
        }
        updateIrq();
    }

    private void start(int cmd) {
        if (status == ST_BUSY) return; // ignored, see docs
        long first = sector & 0xFFFFFFFFL, n = count & 0xFFFFFFFFL;
        if (cmd != CMD_READ && cmd != CMD_WRITE) status = ST_ERR_COMMAND;
        else if (n == 0 || first + n > disk.sectors()) status = ST_ERR_RANGE;
        else if (cmd == CMD_WRITE && readOnly) status = ST_ERR_READONLY;
        else {
            opCommand = cmd;
            opSector = (int) first;
            opCount = (int) n;
            opBuffer = buffer;
            remaining = BASE_LATENCY + SECTOR_LATENCY * n;
            status = ST_BUSY;
        }
    }

    @Override
    public void tick(long cycles) {
        if (status != ST_BUSY) return;
        remaining -= cycles;
        if (remaining > 0) return;
        status = transfer() ? ST_DONE : ST_ERR_DMA;
        updateIrq();
    }

    private boolean transfer() {
        long addr = opBuffer & 0xFFFFFFFFL, len = (long) opCount * DiskImage.SECTOR_SIZE;
        Bus.Mapping m = bus.find(addr);
        if (m == null || !(m.device() instanceof Ram ram) || !m.contains(addr + len - 1)) return false;
        // len fits in an int: the whole transfer lies inside one RAM device.
        int off = (int) (addr - m.base()), at = opSector * DiskImage.SECTOR_SIZE, n = (int) len;
        byte[] img = disk.raw();
        if (opCommand == CMD_WRITE) {
            System.arraycopy(ram.data(), off, img, at, n);
            disk.written();
            return true;
        }
        if (ram.isReadOnly()) return false;
        for (int i = 0; i < n; i += DiskImage.SECTOR_SIZE) {
            System.arraycopy(img, at + i, sectorBuf, 0, DiskImage.SECTOR_SIZE);
            ram.load(off + i, sectorBuf); // marks pages dirty for the debugger
        }
        return true;
    }

    /** Aborts any transfer and clears the registers; the disk contents are kept. */
    @Override
    public void reset() {
        sector = count = buffer = ctrl = 0;
        status = ST_IDLE;
        remaining = 0;
        updateIrq();
    }

    private record DiskState(int[] regs, long remaining, long version, PageSnapshot contents) implements Stateful.State {
        @Override public long bytesExcluding(State a, State b) { return 80 + contents.bytesExcluding(contentsOf(a), contentsOf(b)); }
    }

    private static PageSnapshot contentsOf(State s) { return s instanceof DiskState d ? d.contents : null; }

    /** Registers, the in-flight command and the disk contents (pages unchanged since {@code previous} are shared). */
    @Override
    public State saveState(State previous) {
        PageSnapshot prev = contentsOf(previous);
        byte[] img = disk.raw();
        boolean unchanged = previous instanceof DiskState d && d.version == disk.version;
        return new DiskState(new int[] {sector, count, buffer, ctrl, status, opCommand, opSector, opCount, opBuffer}, remaining,
                disk.version, unchanged ? prev : PageSnapshot.of(img, img.length, prev, null));
    }

    @Override
    public void restoreState(State state) {
        DiskState s = Stateful.cast(state, DiskState.class);
        if (s.contents.length() != disk.raw().length) throw new IllegalArgumentException("state is for a disk of another size");
        int[] r = s.regs;
        sector = r[0]; count = r[1]; buffer = r[2]; ctrl = r[3]; status = r[4];
        opCommand = r[5]; opSector = r[6]; opCount = r[7]; opBuffer = r[8];
        remaining = s.remaining;
        s.contents.restoreInto(disk.raw());
        disk.version = s.version;
        updateIrq();
    }

    private void updateIrq() { irq.set((ctrl & 1) != 0 && status >= ST_DONE); }
}
