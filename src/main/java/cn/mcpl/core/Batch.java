package cn.mcpl.core;

import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;

/** The batch owns one recipe snapshot and one operation per participating device. */
public final class Batch {
    private final Process process;
    private int participants;
    private final int period;
    private final long stepCost;
    private final TreeMap<Integer, Integer> buckets;
    private int cursor;

    public record State(int participants, int period, long stepCost, Map<Integer, Integer> buckets, int cursor) {}

    private Batch(Process process, State state) {
        this.process = process;
        participants = state.participants();
        period = state.period();
        stepCost = state.stepCost();
        cursor = state.cursor();
        buckets = new TreeMap<>(state.buckets());
        if (participants <= 0 || period <= 0 || stepCost < 0 || cursor < 0 || buckets.isEmpty()
              || buckets.size() > participants || buckets.entrySet().stream().anyMatch(e -> e.getKey() < 0
              || e.getKey() == Integer.MAX_VALUE || e.getValue() <= 0)
              || buckets.values().stream().mapToLong(Integer::longValue).sum() > participants) {
            throw new IllegalArgumentException("Invalid batch state");
        }
    }

    public static Batch start(Process process, int count, int period, long stepCost) {
        if (count <= 0) return null;
        Batch batch = new Batch(process, new State(count, period, stepCost, Map.of(0, count), 0));
        return process.hold(count) ? batch : null;
    }

    public static Batch restore(Process process, State state) {
        Batch batch = new Batch(process, state);
        process.restoreReservation(batch.remaining());
        return batch;
    }

    public Process process() { return process; }
    public int participants() { return participants; }
    public int remaining() { return buckets.values().stream().mapToInt(Integer::intValue).sum(); }
    public int period() { return period; }
    public long stepCost() { return stepCost; }
    public boolean finished() { return buckets.isEmpty(); }

    public State state() {
        return new State(participants, period, stepCost, Map.copyOf(buckets), cursor);
    }

    /** The caller invokes this once per tick with a preallocated number of steps. */
    public int advance(int count, int requiredTicks) {
        if (count <= 0 || requiredTicks <= 0 || finished()) return 0;
        var keys = new ArrayList<>(buckets.keySet());
        var next = new TreeMap<Integer, Integer>();
        int index = java.util.Collections.binarySearch(keys, cursor);
        if (index < 0) index = -index - 1;
        int produced = 0;
        for (int i = 0; i < keys.size() && count > 0; i++) {
            int progress = keys.get((index + i) % keys.size());
            int original = buckets.get(progress);
            int moved = Math.min(count, original);
            if (moved == original) buckets.remove(progress);
            else buckets.put(progress, original - moved);
            if (progress >= requiredTicks - 1) produced += moved;
            else next.merge(progress + 1, moved, Integer::sum);
            count -= moved;
            cursor = progress + 1;
        }
        next.forEach((progress, size) -> buckets.merge(progress, size, Integer::sum));
        if (produced != 0) process.deliver(produced);
        return produced;
    }

    public boolean cancel() {
        if (!process.refund(remaining())) return false;
        buckets.clear();
        return true;
    }

    public void discard() {
        int count = remaining();
        process.outputs().forEach((tank, amount) -> tank.release(Math.multiplyExact(amount, count), false));
        buckets.clear();
    }

    /** Cancels unfinished operations beyond the remaining machines' capacity. The caller settles their inputs. */
    public void limitParticipants(int limit) {
        if (limit < 0) throw new IllegalArgumentException("Negative participant limit");
        if (limit >= participants) return;
        int count = unfinishedBeyond(limit);
        participants = limit;
        if (count == 0) return;
        process.outputs().forEach((tank, amount) -> tank.release(Math.multiplyExact(amount, count), false));
        int toDiscard = count;
        var iterator = buckets.entrySet().iterator();
        while (toDiscard > 0 && iterator.hasNext()) {
            var bucket = iterator.next();
            int removed = Math.min(toDiscard, bucket.getValue());
            if (removed == bucket.getValue()) iterator.remove();
            else bucket.setValue(bucket.getValue() - removed);
            toDiscard -= removed;
        }
    }

    public int unfinishedBeyond(int limit) {
        return Math.max(0, remaining() - limit);
    }
}
