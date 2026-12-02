package cn.mcpl.core;

import java.util.function.LongSupplier;

public class Tank {
    private final LongSupplier capacity;
    private final long restoreLimit;
    private long amount;
    private long reserved;

    protected Tank() {
        capacity = () -> 0;
        restoreLimit = 0;
    }

    public Tank(long capacity) {
        this(() -> capacity, capacity);
    }

    public Tank(LongSupplier capacity, long restoreLimit) {
        if (restoreLimit <= 0) throw new IllegalArgumentException("Tank capacity");
        this.capacity = capacity;
        this.restoreLimit = restoreLimit;
    }

    public long capacity() { return Math.clamp(capacity.getAsLong(), 0, restoreLimit); }
    public long amount() { return amount; }
    public long reserved() { return reserved; }
    public long space() { return Math.max(0, capacity() - amount - reserved); }

    public long insert(long limit, boolean simulate) {
        long inserted = Math.min(Math.max(0, limit), space());
        if (!simulate) amount += inserted;
        return inserted;
    }

    public long extract(long limit, boolean simulate) {
        long extracted = Math.min(Math.max(0, limit), amount);
        if (!simulate) amount -= extracted;
        return extracted;
    }

    public void restore(long value) {
        if (value < 0 || value > restoreLimit || reserved != 0) throw new IllegalArgumentException("Invalid tank balance");
        amount = value;
    }

    // A machine removed since a batch began may have lowered the current insertion capacity.
    long restoreSpace() { return restoreLimit - amount - reserved; }

    void reserve(long value) {
        if (value < 0 || value > restoreSpace()) throw new IllegalArgumentException("Invalid reservation");
        reserved += value;
    }

    void release(long value, boolean deliver) {
        if (value < 0 || value > reserved) throw new IllegalArgumentException("Invalid release");
        reserved -= value;
        if (deliver) amount += value;
    }
}
