package io.github.alenewport.silicon.mem.cache;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Single-channel memory controller queue model over a {@link Dram}. Requests are serviced one at a
 * time (no bank-level overlap); the queue is unbounded. FCFS serves the oldest request; FR-FCFS
 * serves the oldest request that hits an open row, else the oldest. FR-FCFS has no starvation cap.
 */
public final class MemoryController {
    public enum Policy { FCFS, FR_FCFS }

    public record Request(long address, boolean write, long arrival) {
        public Request {
            if (arrival < 0) throw new IllegalArgumentException("arrival must be >= 0");
        }
    }

    public record Completion(Request request, long start, long finish, Dram.RowOutcome outcome) {
        /** Queueing delay plus service time. */
        public long latency() { return finish - request.arrival(); }
    }

    private final Dram dram;
    private final Policy policy;

    public MemoryController(Dram dram, Policy policy) {
        this.dram = Objects.requireNonNull(dram, "dram");
        this.policy = Objects.requireNonNull(policy, "policy");
    }

    /** Services every request, continuing from the DRAM's current row-buffer state; returns completions in service order. */
    public List<Completion> run(List<Request> requests) {
        List<Request> pending = new ArrayList<>(requests);
        pending.sort(Comparator.comparingLong(Request::arrival)); // stable: ties keep submission order
        List<Request> queue = new ArrayList<>();
        List<Completion> done = new ArrayList<>(pending.size());
        long now = 0;
        int next = 0;
        while (next < pending.size() || !queue.isEmpty()) {
            while (next < pending.size() && pending.get(next).arrival() <= now) queue.add(pending.get(next++));
            if (queue.isEmpty()) {
                now = pending.get(next).arrival();
                continue;
            }
            int pick = 0;
            if (policy == Policy.FR_FCFS)
                for (int i = 0; i < queue.size(); i++)
                    if (dram.classify(queue.get(i).address()) == Dram.RowOutcome.HIT) { pick = i; break; }
            Request r = queue.remove(pick);
            Dram.RowOutcome o = dram.classify(r.address());
            long finish = now + dram.access(r.address(), r.write());
            done.add(new Completion(r, now, finish, o));
            now = finish;
        }
        return done;
    }

    public static double averageLatency(List<Completion> done) {
        return done.stream().mapToLong(Completion::latency).average().orElse(0);
    }
}
