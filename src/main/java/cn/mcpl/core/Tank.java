package cn.mcpl.core;

public class Tank {
    private final long capacity;
    private long amount;
    private long reserved;

    protected Tank() {
        capacity = 0;
    }

    public Tank(long capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("Tank capacity");
        this.capacity = capacity;
    }

    public long capacity() { return capacity; }
    public long amount() { return amount; }
    public long reserved() { return reserved; }
    public long space() { return capacity - amount - reserved; }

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
        if (value < 0 || value > capacity || reserved != 0) throw new IllegalArgumentException("Invalid tank balance");
        amount = value;
    }

    void reserve(long value) {
        if (value < 0 || value > space()) throw new IllegalArgumentException("Invalid reservation");
        reserved += value;
    }

    void release(long value, boolean deliver) {
        if (value < 0 || value > reserved) throw new IllegalArgumentException("Invalid release");
        reserved -= value;
        if (deliver) amount += value;
    }
}
