package io.github.alenewport.silicon.debug;

import static io.github.alenewport.silicon.cpu.riscv.Asm.*;
import static io.github.alenewport.silicon.debug.TimeTravelDebugger.Reason.*;
import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.cpu.riscv.Cause;
import io.github.alenewport.silicon.cpu.riscv.Prog;
import io.github.alenewport.silicon.cpu.riscv.RiscvComputer;
import io.github.alenewport.silicon.cpu.riscv.RiscvMachine;
import io.github.alenewport.silicon.debug.TimeTravelDebugger.Access;
import io.github.alenewport.silicon.debug.TimeTravelDebugger.Config;
import io.github.alenewport.silicon.debug.TimeTravelDebugger.Stop;
import io.github.alenewport.silicon.dev.Mouse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

class TimeTravelDebuggerTest {
    private static final Config SMALL = Config.DEFAULT.withCheckpoints(2_000, 256L << 20);

    /** Steps one instruction at a time with host input at fixed points; returns instret -> state hash. */
    private static Map<Long, Long> record(TimeTravelDebugger d, RiscvComputer c, int instructions) {
        Map<Long, Long> hashes = new TreeMap<>();
        for (int k = 0; k < instructions; k++) {
            if (k % 7919 == 100) d.pressKey('a' + k % 26);
            if (k % 7919 == 900) d.releaseKey('a' + k % 26);
            if (k % 6007 == 300) d.moveMouse(k % 320, k % 240);
            if (k % 10007 == 50) d.pressMouseButton(Mouse.RIGHT);
            assertEquals(STEPPED, d.stepInstruction().reason());
            if (k % 997 == 0) hashes.put(d.instret(), StateHash.of(c));
        }
        return hashes;
    }

    @Test
    void rewindAndReplayReproducesEveryRecordedState() {
        RiscvComputer c = Workload.computer();
        TimeTravelDebugger d = new TimeTravelDebugger(c, SMALL);
        Map<Long, Long> hashes = record(d, c, 60_000);
        long end = d.instret(), endHash = StateHash.of(c);
        byte[] out = c.machine().uart().output();
        assertTrue(new String(out).chars().anyMatch(Character::isLetter), "typed keys were echoed");
        assertTrue(d.checkpointInstrets().size() > 10);
        assertEquals(8 + 8 + 10 + 6, d.inputLog().size(), "every input was logged");

        List<Long> points = new ArrayList<>(hashes.keySet());
        Random rnd = new Random(42);
        for (int t = 0; t < 30; t++) {
            long target = points.get(rnd.nextInt(points.size()));
            assertEquals(STEPPED, d.goTo(target).reason());
            assertEquals(target, d.instret());
            assertEquals(hashes.get(target), StateHash.of(c), "state at instret " + target);
        }
        assertEquals(STEPPED, d.goTo(end).reason());
        assertEquals(endHash, StateHash.of(c));
        assertArrayEquals(out, c.machine().uart().output(), "UART output rewinds and replays with the machine");
        long back = points.get(points.size() / 2);
        assertEquals(STEPPED, d.reverseStep(end - back).reason());
        assertEquals(hashes.get(back), StateHash.of(c));
    }

    @Test
    void plainMachineReplaysUartInputAcrossWfiAndInterrupts() {
        RiscvMachine m = Workload.machine();
        TimeTravelDebugger d = new TimeTravelDebugger(m, Config.DEFAULT.withCheckpoints(500, 64L << 20));
        Map<Long, Long> hashes = new TreeMap<>();
        Stop s;
        int k = 0;
        do {
            if (++k % 150 == 0) assertTrue(d.uartReceive('A' + k % 26));
            s = d.stepInstruction();
            if (k % 40 == 0) hashes.put(d.instret(), StateHash.of(m));
        } while (s.reason() == STEPPED);
        assertEquals(HALTED, s.reason());
        long end = d.instret(), endHash = StateHash.of(m);
        String out = new String(m.uart().output());
        assertTrue(out.contains("7") && out.chars().anyMatch(Character::isUpperCase), out);
        for (long target : hashes.keySet()) {
            d.goTo(target);
            assertEquals(hashes.get(target), StateHash.of(m), "at " + target);
        }
        assertEquals(STEPPED, d.goTo(end).reason());
        assertEquals(endHash, StateHash.of(m));
        assertEquals(out, new String(m.uart().output()));
        assertEquals(HALTED, d.resume(1000).reason());
    }

    @Test
    void reverseContinueReturnsToThePreviousWatchpointHit() {
        RiscvComputer c = Workload.computer();
        TimeTravelDebugger d = new TimeTravelDebugger(c, Config.DEFAULT.withCheckpoints(500, 256L << 20));
        d.addWatchpoint(0x1000_0000L, 1, Access.WRITE); // UART THR: the program prints a dot every 64 iterations
        List<Stop> hits = new ArrayList<>();
        List<Long> hashes = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Stop s = d.resume(1_000_000);
            assertEquals(WATCHPOINT, s.reason());
            assertEquals(0x1000_0000L, s.hit().address());
            assertTrue(s.hit().write());
            hits.add(s);
            hashes.add(StateHash.of(c));
        }
        assertTrue(hits.get(3).instret() - hits.get(2).instret() > 500, "hits lie in different checkpoint segments");
        for (int i = 2; i >= 0; i--) {
            Stop s = d.reverseContinue();
            assertEquals(WATCHPOINT, s.reason());
            assertEquals(hits.get(i).instret(), s.instret());
            assertEquals(hits.get(i).hit(), s.hit());
            assertEquals(hashes.get(i), StateHash.of(c));
        }
        assertEquals(START_OF_HISTORY, d.reverseContinue().reason());
        assertEquals(0, d.instret());
        assertEquals(hits.get(0).instret(), d.resume(1_000_000).instret(), "forward again from the start");
    }

    @Test
    void reverseContinueReturnsToThePreviousBreakpoint() {
        RiscvMachine m = Workload.machine();
        TimeTravelDebugger d = new TimeTravelDebugger(m, Config.DEFAULT.withCheckpoints(300, 64L << 20));
        d.resume(2_000); // let the program install its trap handler
        long handler = m.cpu().readCsr(0x305);
        d.addBreakpoint(handler);
        List<Long> at = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            Stop s = d.resume(1_000_000);
            assertEquals(BREAKPOINT, s.reason());
            assertEquals(handler, s.pc());
            at.add(s.cycles());
        }
        assertEquals(at.get(1), d.reverseContinue().cycles());
        assertEquals(at.get(0), d.reverseContinue().cycles());
        assertEquals(handler, d.pc());
        assertEquals(at.get(1), d.resume(1_000_000).cycles());
    }

    @Test
    void memoryBudgetThinsCheckpointsAndKeepsReplayExact() {
        RiscvComputer c = Workload.computer();
        long full = c.snapshot().bytes();
        long budget = full + (2L << 20);
        TimeTravelDebugger d = new TimeTravelDebugger(c, Config.DEFAULT.withCheckpoints(500, budget));
        Map<Long, Long> hashes = new TreeMap<>();
        for (int i = 0; i < 400; i++) {
            d.resume(500); // no traps in this program: every step retires one instruction
            hashes.put(d.instret(), StateHash.of(c));
            assertTrue(d.bytesUsed() <= budget, "used " + d.bytesUsed() + " of " + budget);
        }
        List<Long> cps = d.checkpointInstrets();
        assertTrue(cps.size() > 3 && cps.size() < 400, "thinned to " + cps.size());
        long oldGap = cps.get(1) - cps.get(0), newGap = cps.getLast() - cps.get(cps.size() - 2);
        assertTrue(oldGap > newGap, "older checkpoints are sparser: " + cps);
        for (long target : List.of(cps.getFirst() + 1, cps.get(cps.size() / 2) + 777, d.instret() - 3)) {
            long recorded = hashes.keySet().stream().filter(x -> x >= target).findFirst().orElseThrow();
            d.goTo(recorded);
            assertEquals(hashes.get(recorded), StateHash.of(c));
        }
        if (cps.getFirst() > 0) assertEquals(START_OF_HISTORY, d.goTo(0).reason());
    }

    @Test
    void stepOverAndStepOutFollowCalls() {
        int A0 = 10, SP = 2, RA = 1;
        Prog p = new Prog().li(SP, 0x8008_0000).emit(addi(A0, 0, 1)).label("call").to("f", o -> jal(RA, o))
                .label("after").emit(addi(A0, A0, 100)).li(5, 0x10_0000).li(6, 0x5555).emit(sw(6, 5, 0))
                .label("f").emit(addi(SP, SP, -16), sw(RA, SP, 0)).label("callg").to("g", o -> jal(RA, o))
                .label("back").emit(lw(RA, SP, 0), addi(SP, SP, 16), addi(A0, A0, 10), jalr(0, RA, 0))
                .label("g").emit(addi(A0, A0, 1), jalr(0, RA, 0));
        RiscvMachine m = new RiscvMachine(32, 1 << 20);
        m.loadBinary(p.bytes());
        long base = RiscvMachine.RAM_BASE;
        TimeTravelDebugger d = new TimeTravelDebugger(m, Config.DEFAULT);
        d.goTo(3);
        assertEquals(base + p.offset("call"), d.pc());
        assertEquals(STEPPED, d.stepOver().reason());
        assertEquals(base + p.offset("after"), d.pc());
        assertEquals(12, m.cpu().reg(A0));

        d.goTo(3);
        d.stepInstruction();
        assertEquals(base + p.offset("f"), d.pc());
        d.stepInstruction();
        d.stepInstruction();
        d.stepInstruction(); // now in g
        assertEquals(base + p.offset("g"), d.pc());
        assertEquals(STEPPED, d.stepOut().reason());
        assertEquals(base + p.offset("back"), d.pc());
        assertEquals(STEPPED, d.stepOut().reason());
        assertEquals(base + p.offset("after"), d.pc());

        d.goTo(3);
        d.addBreakpoint(base + p.offset("g"));
        assertEquals(BREAKPOINT, d.stepOver().reason(), "breakpoints inside the callee still stop");
        assertEquals(HALTED, d.resume(100).reason());
    }

    @Test
    void newInputInThePastDiscardsTheRecordedFuture() {
        RiscvComputer c = Workload.computer();
        TimeTravelDebugger d = new TimeTravelDebugger(c, SMALL);
        record(d, c, 20_000);
        d.goTo(5_000);
        long now = d.cycles();
        d.pressKey('z');
        assertTrue(d.inputLog().stream().allMatch(e -> e.cycles() <= now));
        assertEquals('z', d.inputLog().getLast().a());
        assertTrue(d.checkpointInstrets().stream().allMatch(i -> i <= 5_000));
        d.resume(2_000);
        assertTrue(new String(c.machine().uart().output()).contains("z"));
        long h = StateHash.of(c), at = d.instret();
        d.goTo(4_000);
        d.goTo(at);
        assertEquals(h, StateHash.of(c), "the new timeline replays exactly");
    }

    @Test
    void editsAreCheckpointedSoReplayKeepsThem() {
        RiscvComputer c = Workload.computer();
        TimeTravelDebugger d = new TimeTravelDebugger(c, SMALL);
        d.resume(10_000);
        d.goTo(6_000);
        d.edit(() -> c.cpu().setReg(Workload.S4, 1_000_000)); // jump the loop counter
        d.resume(3_000);
        long h = StateHash.of(c), at = d.instret();
        d.goTo(6_000 - 100);
        assertTrue(c.cpu().reg(Workload.S4) < 1_000_000, "before the edit");
        d.goTo(at);
        assertEquals(h, StateHash.of(c));
    }

    @Test
    void tracesFollowTheCurrentPoint() {
        RiscvMachine m = Workload.machine();
        TimeTravelDebugger d = new TimeTravelDebugger(m, new Config(1_000, 64L << 20, 64, 16, 1_000_000));
        d.resume(3_000);
        for (int i = 0; i < 30; i++) {
            d.stepInstruction();
            TimeTravelDebugger.TraceEntry last = d.trace().getLast();
            assertEquals(d.instret(), last.instret());
            if (last.rd() != 0) assertEquals(m.cpu().reg(last.rd()), last.rdValue());
        }
        List<TimeTravelDebugger.TraceEntry> trace = d.trace();
        assertEquals(64, trace.size());
        assertTrue(trace.stream().anyMatch(e -> e.memSize() > 0 && e.memWrite()));
        List<TimeTravelDebugger.TrapEntry> traps = d.trapTrace();
        assertFalse(traps.isEmpty());
        assertTrue(traps.stream().anyMatch(t -> t.event().interrupt() && t.event().cause() == Cause.MACHINE_TIMER));
        assertTrue(traps.stream().anyMatch(t -> t.event().cause() == -1), "mret is traced");
        long back = d.instret() - 200;
        d.goTo(back);
        assertTrue(d.trace().stream().allMatch(e -> e.instret() <= back));
        assertTrue(d.trapTrace().stream().allMatch(t -> t.cycles() <= d.cycles()));
    }
}
