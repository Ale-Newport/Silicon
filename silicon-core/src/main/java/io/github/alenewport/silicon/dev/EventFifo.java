package io.github.alenewport.silicon.dev;

/** Fixed-capacity queue of 32-bit input events; drops new events when full and remembers it. */
final class EventFifo {
    static final int CAPACITY = 64;

    private final int[] q = new int[CAPACITY];
    private int head, count;
    boolean overflow;

    void push(int e) {
        if (count == CAPACITY) {
            overflow = true;
            return;
        }
        q[(head + count++) % CAPACITY] = e;
    }

    /** Next event, or 0 if empty. */
    int pop() {
        if (count == 0) return 0;
        int e = q[head];
        head = (head + 1) % CAPACITY;
        count--;
        return e;
    }

    int count() { return count; }

    /** Pending events oldest first, then the overflow flag as 1 or 0. */
    int[] save() {
        int[] s = new int[count + 1];
        for (int i = 0; i < count; i++) s[i] = q[(head + i) % CAPACITY];
        s[count] = overflow ? 1 : 0;
        return s;
    }

    void restore(int[] s) {
        clear();
        for (int i = 0; i < s.length - 1; i++) push(s[i]);
        overflow = s[s.length - 1] != 0;
    }

    void clear() {
        head = count = 0;
        overflow = false;
    }
}
