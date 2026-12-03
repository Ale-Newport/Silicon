package io.github.alenewport.silicon.mem.cache;

import io.github.alenewport.silicon.mem.Device;
import java.util.Objects;

/**
 * Wraps a device so every access is also timed through a cache hierarchy. Data always comes from
 * the wrapped device (the hierarchy is tag-only), so functional behaviour is unchanged. All
 * accesses are treated as data accesses because {@link Device} cannot tell fetches from loads.
 */
public final class CachedDevice implements Device {
    private final Device inner;
    private final CacheHierarchy caches;
    private final long base;
    private long cycles;

    /** @param base physical address the device is mapped at, so cache sets match bus addresses */
    public CachedDevice(Device inner, CacheHierarchy caches, long base) {
        this.inner = Objects.requireNonNull(inner, "inner");
        this.caches = Objects.requireNonNull(caches, "caches");
        this.base = base;
    }

    @Override public String name() { return inner.name(); }
    @Override public long size() { return inner.size(); }

    @Override
    public long read(long offset, int size) {
        cycles += caches.access(CacheHierarchy.Kind.READ, base + offset);
        return inner.read(offset, size);
    }

    @Override
    public void write(long offset, int size, long value) {
        inner.write(offset, size, value);
        cycles += caches.access(CacheHierarchy.Kind.WRITE, base + offset);
    }

    @Override public void tick(long c) { inner.tick(c); }

    @Override
    public void reset() {
        inner.reset();
        caches.reset();
        cycles = 0;
    }

    /** Total memory-access latency accumulated by accesses through this device. */
    public long memoryCycles() { return cycles; }
}
