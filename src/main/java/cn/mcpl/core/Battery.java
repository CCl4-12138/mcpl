package cn.mcpl.core;

public final class Battery {
    private long stored;
    private long capacity;

    public Battery(long capacity) {
        setCapacity(capacity);
    }

    public long stored() { return stored; }
    public long capacity() { return capacity; }

    public boolean setCapacity(long value) {
        if (value < stored) return false;
        capacity = value;
        return true;
    }

    public long add(long limit, boolean simulate) {
        long accepted = Math.min(Math.max(0, limit), capacity - stored);
        if (!simulate) stored += accepted;
        return accepted;
    }

    public boolean spend(long amount) {
        if (amount < 0 || amount > stored) return false;
        stored -= amount;
        return true;
    }
}
