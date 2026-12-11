package cn.mcpl.core;

import java.util.ArrayList;
import java.util.List;

/** 在仍有空间的目标罐之间均分物料，并轮换优先接收零头的目标。 */
public final class TankDistributor {
    private int cursor;

    public int cursor() { return cursor; }
    public void restore(int cursor) {
        if (cursor < 0) throw new IllegalArgumentException("Invalid routing cursor");
        this.cursor = cursor;
    }

    public long distribute(Tank source, List<Tank> targets, long budget) {
        if (targets.isEmpty() || budget <= 0) return 0;
        int size = targets.size();
        int start = cursor % size;
        var pending = new ArrayList<Integer>(size);
        for (int i = 0; i < size; i++) {
            int index = (start + i) % size;
            if (targets.get(index).space() > 0) pending.add(index);
        }
        long moved = 0;
        long remaining = Math.min(source.amount(), budget);
        if (remaining == 0 || pending.isEmpty()) return 0;
        int next = start;
        while (remaining > 0 && !pending.isEmpty()) {
            long share = Math.max(1, remaining / pending.size());
            for (int index : pending) {
                long amount = Work.move(source, targets.get(index), Math.min(share, remaining));
                if (amount > 0) next = (index + 1) % size;
                moved += amount;
                remaining -= amount;
                if (remaining == 0) break;
            }
            pending.removeIf(index -> targets.get(index).space() == 0);
        }
        // 下轮从最后接到物料的目标之后开始，流量不足均分时也能轮到每个目标。
        cursor = next;
        return moved;
    }
}
