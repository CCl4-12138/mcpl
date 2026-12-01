package cn.mcpl.game;

import cn.mcpl.game.LineFlow.Edge;
import java.util.Arrays;
import net.minecraft.nbt.CompoundTag;

final class FlowTelemetry {
    static final int WINDOW = 100;
    private static final Edge[] EDGES = Edge.values();
    private final long[][] history = new long[WINDOW][EDGES.length];
    private final long[] totals = new long[EDGES.length];
    private int cursor;
    private int ticks;

    void begin() {
        long[] expired = history[cursor];
        for (int i = 0; i < totals.length; i++) totals[i] -= expired[i];
        Arrays.fill(expired, 0);
    }

    long moved(Edge edge, long amount) {
        history[cursor][edge.ordinal()] += amount;
        totals[edge.ordinal()] += amount;
        return amount;
    }

    void end() {
        cursor = (cursor + 1) % WINDOW;
        ticks = Math.min(WINDOW, ticks + 1);
    }

    CompoundTag view() {
        CompoundTag data = new CompoundTag();
        long[] previous = history[(cursor + WINDOW - 1) % WINDOW];
        for (Edge edge : EDGES) {
            var sample = new CompoundTag();
            sample.putDouble("average", (double) totals[edge.ordinal()] / Math.max(1, ticks));
            sample.putLong("last", previous[edge.ordinal()]);
            data.put(edge.key(), sample);
        }
        return data;
    }
}
