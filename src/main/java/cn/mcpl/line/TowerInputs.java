package cn.mcpl.line;

import cn.mcpl.core.Tank;

/** Shares the installed towers' input capacity with the feed waiting to be distributed. */
final class TowerInputs extends Tank {
    private final TowerBay bay;
    private final Tank pending = new Tank(Integer.MAX_VALUE);

    TowerInputs(TowerBay bay) {
        this.bay = bay;
    }

    Tank pending() { return pending; }

    @Override public long capacity() {
        return bay.towers.values().stream().mapToLong(tower -> tower.input.capacity()).sum();
    }

    @Override public long amount() {
        return pending.amount() + bay.towers.values().stream().mapToLong(tower -> tower.input.amount()).sum();
    }

    @Override public long space() { return Math.min(pending.space(), Math.max(0, capacity() - amount())); }

    @Override public long insert(long limit, boolean simulate) {
        return pending.insert(Math.min(limit, space()), simulate);
    }

    @Override public long extract(long limit, boolean simulate) {
        if (limit <= 0) return 0;
        if (simulate) return Math.min(limit, amount());
        long taken = pending.extract(limit, false);
        for (var tower : bay.towers.values()) {
            if (taken == limit) break;
            taken += tower.input.extract(limit - taken, false);
        }
        return taken;
    }

    @Override public void restore(long amount) { pending.restore(amount); }
}
