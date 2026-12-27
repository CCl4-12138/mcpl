package cn.mcpl.line.transport;

import cn.mcpl.line.processing.NodeState;
import cn.mcpl.core.Tank;
import cn.mcpl.core.Work;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDefinition.Kind;
import cn.mcpl.storage.GraphPortStorage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** 按连线优先级转运物料，在同级来源和目标之间轮换分配库存与容量。 */
public final class GraphTransport {
    /** 保存一条启用连线对应的来源罐、目标罐和下游节点。 */
    private record Edge(int index, Tank source, Tank target, NodeState destination) {}
    /** 提供同一优先级按来源和目标分组的连线，供分配和接收两阶段使用。 */
    private record Tier(List<List<Edge>> sources, List<List<Edge>> sinks, int size) {}

    private final List<Tier> tiers;
    private final long[] offers;
    private final long[] rooms;
    private final int[] rotation;

    public GraphTransport(GraphDefinition graph, Map<Integer, NodeState> nodes, GraphPortStorage portStorage) {
        var byPriority = new TreeMap<Integer, List<Edge>>(Comparator.reverseOrder());
        for (int i = 0; i < graph.links().size(); i++) {
            var link = graph.links().get(i);
            if (!graph.linkEnabled(link)) continue;
            var source = nodes.get(link.from());
            var target = nodes.get(link.to());
            if (target.definition().kind() == Kind.OUTPUT && portStorage.directOutlet(link.to())) continue;
            if (!source.definition().port(link.fromPort()).material().known() || !target.definition().port(link.toPort()).material().known()) continue;
            var edge = new Edge(i, source.tanks().get(link.fromPort()), target.tanks().get(link.toPort()),
                  target);
            byPriority.computeIfAbsent(link.priority(), ignored -> new ArrayList<>()).add(edge);
        }
        tiers = byPriority.values().stream().map(GraphTransport::group).toList();
        offers = new long[graph.links().size()];
        rooms = new long[offers.length];
        rotation = new int[2 * offers.length];
    }

    private static Tier group(List<Edge> edges) {
        var bySource = new LinkedHashMap<Tank, List<Edge>>();
        var byTarget = new LinkedHashMap<Tank, List<Edge>>();
        for (var edge : edges) {
            bySource.computeIfAbsent(edge.source(), ignored -> new ArrayList<>()).add(edge);
            byTarget.computeIfAbsent(edge.target(), ignored -> new ArrayList<>()).add(edge);
        }
        return new Tier(List.copyOf(bySource.values()), List.copyOf(byTarget.values()), edges.size());
    }

    /** 推进一轮物流，将各连线的实际转运量累计到 moved。已为容器留料的来源暂缓转运。 */
    public boolean transfer(long[] moved, Set<Tank> waitingForBuckets) {
        if (tiers.isEmpty()) return false;
        boolean transferred = false;
        // 高优先级按实际空间接收完毕后，低优先级才能使用余量。出口和内部工序共用同一规则。
        for (var tier : tiers) transferred |= transfer(tier, moved, waitingForBuckets);
        if (transferred) for (var tier : tiers) {
            for (var edges : tier.sources()) advance(edges, moved, 0);
            for (var edges : tier.sinks()) advance(edges, moved, 1);
        }
        return transferred;
    }

    private boolean transfer(Tier tier, long[] moved, Set<Tank> waitingForBuckets) {
        boolean anyMoved = false;
        // 每轮会用完一个可供料来源或填满一个目标；未接收的余量再分配给其他目标。
        for (int round = 0; round < tier.size(); round++) {
            for (var sink : tier.sinks()) {
                var edge = sink.getFirst();
                var tank = edge.target();
                long room = edge.destination().acceptsInput() ? tank.space() : 0;
                for (var incoming : sink) rooms[incoming.index()] = room;
            }
            Arrays.fill(offers, 0);
            for (var edges : tier.sources()) {
                if (!waitingForBuckets.contains(edges.getFirst().source())) offer(edges);
            }
            boolean changed = false;
            for (var sink : tier.sinks()) changed |= accept(sink, moved);
            if (!changed) break;
            anyMoved = true;
        }
        return anyMoved;
    }

    /** 按来源库存和各目标可接收量分配供料额度，实际移动由目标侧结算。 */
    private void offer(List<Edge> edges) {
        long budget = edges.getFirst().source().amount();
        if (budget == 0) return;
        int count = 0;
        for (var edge : edges) if (rooms[edge.index()] > 0) count++;
        if (count == 0) return;
        int start = activeStart(edges, rotation[rotationIndex(edges, 0)] % count, index -> rooms[index] > 0);
        for (int i = 0; i < edges.size() && budget > 0 && count > 0; i++) {
            var edge = edges.get((start + i) % edges.size());
            if (rooms[edge.index()] == 0) continue;
            long share = Math.min(rooms[edge.index()], Math.ceilDiv(budget, count));
            offers[edge.index()] = share;
            budget -= share;
            count--;
        }
    }

    /** 多个来源争用同一个目标罐时分配其剩余空间，并累计实际搬运量。 */
    private boolean accept(List<Edge> edges, long[] moved) {
        long room = rooms[edges.getFirst().index()];
        if (room == 0) return false;
        int count = 0;
        for (var edge : edges) if (offers[edge.index()] > 0) count++;
        if (count == 0) return false;
        long initialRoom = room;
        int start = activeStart(edges, rotation[rotationIndex(edges, 1)] % count, index -> offers[index] > 0);
        while (room > 0 && count > 0) {
            int remaining = count;
            for (int i = 0; i < edges.size() && room > 0 && remaining > 0; i++) {
                var edge = edges.get((start + i) % edges.size());
                long offered = offers[edge.index()];
                if (offered == 0) continue;
                long amount = Work.move(edge.source(), edge.target(), Math.min(offered, Math.ceilDiv(room, remaining)));
                moved[edge.index()] += amount;
                offers[edge.index()] -= amount;
                room -= amount;
                // 同一来源对所有目标的提议总量已限制在其现有库存内。
                if (offers[edge.index()] == 0) count--;
                remaining--;
            }
        }
        return room < initialRoom;
    }

    private void advance(List<Edge> edges, long[] moved, int direction) {
        if (edges.size() < 2) return;
        // 有实际搬运才轮换起点，下轮把零头优先分给其他仍可供料或接收的端口。
        for (var edge : edges) if (moved[edge.index()] > 0) {
            int index = rotationIndex(edges, direction);
            rotation[index] = (rotation[index] + 1) % Integer.MAX_VALUE;
            return;
        }
    }

    private static int rotationIndex(List<Edge> edges, int direction) { return edges.getFirst().index() * 2 + direction; }

    public int[] saveRotation() { return rotation.clone(); }

    public void loadRotation(int[] saved) {
        if (saved.length == rotation.length) {
            for (int i = 0; i < rotation.length; i++) rotation[i] = Math.max(0, saved[i]) % Integer.MAX_VALUE;
        }
    }

    private static int activeStart(List<Edge> edges, int offset, java.util.function.IntPredicate active) {
        for (int i = 0; i < edges.size(); i++) {
            if (active.test(edges.get(i).index()) && offset-- == 0) return i;
        }
        throw new IllegalStateException("No active transport edge");
    }
}
