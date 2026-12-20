package cn.mcpl.graph;

import cn.mcpl.graph.GraphDefinition.Link;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.nbt.CompoundTag;

/** 从出口追溯当前受限路径，只读取菜单快照，不参与配方推断或调度。 */
public record OutletTrace(Set<Link> links, Set<Integer> stops) {
    public static final OutletTrace NONE = new OutletTrace(Set.of(), Set.of());

    public static OutletTrace find(GraphDefinition graph, CompoundTag states, int outlet) {
        var links = new HashSet<Link>();
        var stops = new HashSet<Integer>();
        var visited = new HashSet<Integer>();
        var pending = new ArrayDeque<Integer>();
        pending.add(outlet);
        while (!pending.isEmpty()) {
            int id = pending.removeFirst();
            if (!visited.add(id)) continue;
            var state = states.getCompound(Integer.toString(id));
            String reason = state.getString("reason");
            var ports = state.getCompound("ports");
            // 只沿当前缺料口回溯。正在加工时的 blocked 只影响下一批。
            // 主原因只显示一个，缺料和满仓却可能同时发生，两个方向都要核对端口。
            boolean materialBlocked = reason.equals("input") || reason.equals("output");
            if (id == outlet && reason.isEmpty() || materialBlocked) {
                for (var link : graph.links()) {
                    if (link.to() != id || !graph.linkEnabled(link)) continue;
                    if (id != outlet && !ports.getCompound(link.toPort()).getBoolean("blocked")) continue;
                    links.add(link);
                    pending.add(link.from());
                }
            }
            // 只有副产物口受阻且对应出口已满时，才指向外部抽取。
            if (materialBlocked) {
                for (var link : graph.links()) {
                    if (link.from() != id || !graph.linkEnabled(link)
                          || !ports.getCompound(link.fromPort()).getBoolean("blocked")) continue;
                    if (states.getCompound(Integer.toString(link.to())).getString("reason").equals("extraction")) {
                        links.add(link);
                        stops.add(link.to());
                    }
                }
            }
            switch (reason) {
                case "", "running", "ready", "idle", "paused" -> {}
                default -> stops.add(id);
            }
        }
        return new OutletTrace(Set.copyOf(links), Set.copyOf(stops));
    }
}
