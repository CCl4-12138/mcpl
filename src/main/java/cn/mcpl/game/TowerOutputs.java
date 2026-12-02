package cn.mcpl.game;

import cn.mcpl.core.Tank;

/** Read and extract through the node port, with each tower owning its product. */
final class TowerOutputs extends Tank {
    private final TowerBay bay;
    private int lastDrained;

    TowerOutputs(TowerBay bay) {
        this.bay = bay;
    }

    @Override public long capacity() {
        return bay.towers.values().stream().mapToLong(tower -> tower.output.capacity()).sum();
    }

    @Override public long amount() {
        return bay.towers.values().stream().mapToLong(tower -> tower.output.amount()).sum();
    }

    @Override public long reserved() {
        return bay.towers.values().stream().mapToLong(tower -> tower.output.reserved()).sum();
    }

    @Override public long space() { return 0; }
    @Override public long insert(long limit, boolean simulate) { return 0; }

    @Override public long extract(long limit, boolean simulate) {
        if (limit <= 0) return 0;
        if (simulate) return Math.min(limit, amount());
        long total = 0;
        var entry = bay.towers.higherEntry(lastDrained);
        if (entry == null) entry = bay.towers.firstEntry();
        int count = bay.towers.size();
        for (int i = 0; i < count && total < limit; i++) {
            long taken = entry.getValue().output.extract(limit - total, false);
            if (taken > 0) lastDrained = entry.getKey();
            total += taken;
            entry = bay.towers.higherEntry(entry.getKey());
            if (entry == null) entry = bay.towers.firstEntry();
        }
        return total;
    }
}
