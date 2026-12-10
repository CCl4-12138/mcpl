package cn.mcpl.core;

import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;

/** 保存同一配方的一批在制加工，并按相同进度合并尚未完成的操作。 */
public final class Batch {
    private final Process process;
    private int participants;
    private final int period;
    private final long stepCost;
    private final TreeMap<Integer, Integer> buckets;
    private int cursor;

    /** 保存批次的原始参数、各进度的未完成数量和下次轮询位置。 */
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

    /** 取走原料并预留产物空间来启动批次，无法接纳指定数量时返回 null。 */
    public static Batch start(Process process, int count, int period, long stepCost) {
        if (count <= 0) return null;
        Batch batch = new Batch(process, new State(count, period, stepCost, Map.of(0, count), 0));
        return process.hold(count) ? batch : null;
    }

    /** 存档的库存已经扣过原料，恢复时只重建未完成操作的产物预留。 */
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

    /** 使用本 tick 已分配的步数轮流推进未完成的操作，并返回已交付产物的操作次数。 */
    public int advance(int count, int requiredTicks) {
        if (count <= 0 || requiredTicks <= 0 || finished()) return 0;
        // 本轮新推进的操作稍后才并回进度表，避免同一操作在一轮内重复推进。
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

    /** 缩容时取消剩余设备容纳不下的在制操作，释放产物预留，原料由调用方结算。 */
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
