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

    void clear() {
        head = count = 0;
        overflow = false;
    }
}
