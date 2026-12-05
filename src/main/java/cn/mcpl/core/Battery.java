package cn.mcpl.core;

public final class Battery {
    private long stored;
    private long capacity;

    public Battery(long capacity) {
        setCapacity(capacity);
    }

    public long stored() { return stored; }
    public long capacity() { return capacity; }

    /** Restores a saved balance, including any spendable energy above the recharge limit. */
    public void restore(long value) {
        if (value < 0) throw new IllegalArgumentException("Negative stored energy");
        stored = value;
    }

    public boolean setCapacity(long value) {
        if (value < stored && value < capacity) return false;
        capacity = value;
        return true;
    }

    public long add(long limit, boolean simulate) {
        long accepted = Math.min(Math.max(0, limit), Math.max(0, capacity - stored));
        if (!simulate) stored += accepted;
        return accepted;
    }

    public boolean spend(long amount) {
        if (amount < 0 || amount > stored) return false;
        stored -= amount;
        return true;
    }
}
