package cn.mcpl.line.diagnostics;

import cn.mcpl.core.Tank;
import cn.mcpl.line.processing.NodeState;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.nbt.CompoundTag;

/** 只在运料结束到加工结算结束之间采样。预扣算消耗，交付算产出，管道和容器存取不参与。 */
public final class ProductionMeter {
    /** 各端口分别计量，避免混合物品和不同介质。 */
    private static final class Counter {
        final String key;
        final boolean input;
        final Tank tank;
        final FlowWindow rate = new FlowWindow();
        long before;

        Counter(String key, boolean input, Tank tank) {
            this.key = key;
            this.input = input;
            this.tank = tank;
        }
    }

    private final int id;
    private final List<Counter> counters = new ArrayList<>();

    public ProductionMeter(NodeState node) {
        id = node.definition().id();
        for (var port : node.definition().ports()) {
            Tank tank = node.tanks().get(port.id());
            if (tank != null) counters.add(new Counter(port.id(), port.input(), tank));
        }
    }

    public int id() { return id; }

    public void begin() {
        for (var c : counters) c.before = c.tank.amount();
    }

    public void finish(long elapsed) {
        for (var c : counters) {
            long delta = c.tank.amount() - c.before;
            c.rate.sample(Math.max(0, c.input ? -delta : delta), elapsed);
        }
    }

    public void write(CompoundTag diagnostics) {
        var ports = diagnostics.getCompound("ports");
        for (var c : counters) ports.getCompound(c.key).putLong("actual", c.rate.rate());
    }
}
