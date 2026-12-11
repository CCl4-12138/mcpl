package cn.mcpl.core;

/** 保存控制器的电量余额和充电上限，供设备加工和对外供电接口共用。 */
public final class Battery {
    private long stored;
    private long capacity;

    public Battery(long capacity) {
        setCapacity(capacity);
    }

    public long stored() { return stored; }
    public long capacity() { return capacity; }

    /** 恢复存档余额。超过充电上限的历史余电仍可消耗。 */
    public void restore(long value) {
        if (value < 0) throw new IllegalArgumentException("Negative stored energy");
        stored = value;
    }

    /** 缩容后装不下当前余额时返回 false，由调用方先处理超额电量。 */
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
