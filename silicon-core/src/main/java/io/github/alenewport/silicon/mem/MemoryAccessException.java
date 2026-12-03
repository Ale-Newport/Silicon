package io.github.alenewport.silicon.mem;

/** A guest access that hit no device, was misaligned where not allowed, or was refused by a device. */
public final class MemoryAccessException extends RuntimeException {
    private final long address;
    private final boolean write;

    public MemoryAccessException(long address, boolean write, String reason) {
        super((write ? "store to 0x" : "load from 0x") + Long.toHexString(address) + ": " + reason);
        this.address = address;
        this.write = write;
    }

    public long address() { return address; }
    public boolean isWrite() { return write; }
}
