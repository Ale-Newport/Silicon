package io.github.alenewport.silicon.debug;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/** Fixed-capacity history that overwrites its oldest entry when full. Capacity 0 records nothing. */
final class Ring<T> {
    private final Object[] items;
    private int head, size; // head = index of the oldest entry

    Ring(int capacity) {
        if (capacity < 0) throw new IllegalArgumentException("capacity must be >= 0");
        items = new Object[capacity];
    }

    int capacity() { return items.length; }

    void add(T t) {
        if (items.length == 0) return;
        if (size == items.length) {
            items[head] = t;
            head = (head + 1) % items.length;
        } else items[(head + size++) % items.length] = t;
    }

    /** Drops newest entries while they match {@code tooNew}. */
    void dropNewestWhile(Predicate<T> tooNew) {
        while (size > 0) {
            int last = (head + size - 1) % items.length;
            @SuppressWarnings("unchecked") T t = (T) items[last];
            if (!tooNew.test(t)) return;
            items[last] = null;
            size--;
        }
    }

    /** Entries oldest first. */
    List<T> list() {
        List<T> out = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            @SuppressWarnings("unchecked") T t = (T) items[(head + i) % items.length];
            out.add(t);
        }
        return out;
    }
}
