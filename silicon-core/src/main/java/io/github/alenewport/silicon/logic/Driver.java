package io.github.alenewport.silicon.logic;

/** One output pin driving a net. */
public final class Driver {
    final Component owner;
    final int index;
    final Net net;
    Value value;
    /** Last value scheduled for this driver, used to skip redundant events. */
    Value scheduled;

    Driver(Component owner, int index, Net net) {
        this.owner = owner;
        this.index = index;
        this.net = net;
        this.value = Value.allZ(net.width);
        this.scheduled = value;
    }

    public Component owner() { return owner; }
    public Net net() { return net; }
    public Value value() { return value; }
}
