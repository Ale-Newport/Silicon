package io.github.alenewport.silicon.mem;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class RamTest {
    @Test
    void loadingNothingMarksNoPage() {
        Ram ram = new Ram("ram", 1 << 16);
        ram.load(0, new byte[0]);
        assertTrue(ram.takeDirtyPages().isEmpty());
    }
}
