package cn.mcpl.line.transport;

import net.minecraft.world.level.Level;
import cn.mcpl.line.processing.GraphCapacity;
import cn.mcpl.line.processing.NodeState;
import cn.mcpl.core.Tank;
import cn.mcpl.core.Work;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDefinition.Kind;
import cn.mcpl.storage.GraphPortStorage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** 按连线优先级转运物料，在同级来源和目标之间轮换分配库存与容量。 */
public final class GraphTransport {
    /** 保存一条启用连线对应的来源罐、目标罐和下游节点。 */
    private record Edge(int index, Tank source, Tank target, NodeState destination, String port, int priority) {
        boolean isOutlet() { return destination.definition().kind() == Kind.OUTPUT; }
    }
    /** 提供同一优先级按来源和目标分组的连线，供分配和接收两阶段使用。 */
    private record Tier(List<List<Edge>> sources, List<List<Edge>> sinks, int size) {}

    private final Map<Integer, NodeState> nodes;
    private final List<Tier> tiers;
    private final Map<Integer, List<GraphDefinition.Link>> internalLinks = new HashMap<>();
    private final long[] offers;
    private final long[] rooms;
    private final long[] batchLimits;
    private final int[] rotation;
    private final Set<Tank> batchLimited;

    public GraphTransport(GraphDefinition graph, Map<Integer, NodeState> nodes, GraphPortStorage portStorage) {
        this.nodes = nodes;
        var byPriority = new TreeMap<Integer, List<Edge>>(Comparator.reverseOrder());
        var firstBySource = new HashMap<Tank, Edge>();
        var firstByTarget = new HashMap<Tank, Edge>();
        var competingSources = new HashSet<Tank>();
        var limitedTargets = new HashSet<Tank>();
        for (int i = 0; i < graph.links().size(); i++) {
            var link = graph.links().get(i);
            if (!graph.linkEnabled(link)) continue;
            var source = nodes.get(link.from());
            var target = nodes.get(link.to());
            if (target.definition().kind() == Kind.OUTPUT && portStorage.directOutlet(link.to())) continue;
            if (!source.definition().port(link.fromPort()).material().known() || !target.definition().port(link.toPort()).material().known()) continue;
            var edge = new Edge(i, source.tanks().get(link.fromPort()), target.tanks().get(link.toPort()),
                  target, link.toPort(), link.priority());
            if (!edge.isOutlet()) internalLinks.computeIfAbsent(link.from(), ignored -> new ArrayList<>()).add(link);
            byPriority.computeIfAbsent(link.priority(), ignored -> new ArrayList<>()).add(edge);
            var previousFeed = firstBySource.putIfAbsent(edge.source(), edge);
            if (previousFeed != null && (previousFeed.priority() != edge.priority() || previousFeed.isOutlet() != edge.isOutlet())) {
                competingSources.add(edge.source());
            }
            var previousSink = firstByTarget.putIfAbsent(edge.target(), edge);
            if (previousSink != null && previousSink.priority() != edge.priority() && !edge.isOutlet()) limitedTargets.add(edge.target());
        }
        // 只供同优先级机器的来源可直接按接收空间分配；存在竞争时先满足加工批次需求。
        for (var edges : byPriority.values()) for (var edge : edges) {
            if (!edge.isOutlet() && competingSources.contains(edge.source())) limitedTargets.add(edge.target());
        }
        tiers = byPriority.values().stream().map(GraphTransport::group).toList();
        offers = new long[graph.links().size()];
        rooms = new long[offers.length];
        batchLimits = new long[offers.length];
        rotation = new int[2 * offers.length];
        batchLimited = Set.copyOf(limitedTargets);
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
    public boolean transfer(Level level, long[] moved, Set<Tank> waitingForBuckets) {
        if (tiers.isEmpty()) return false;
        Arrays.fill(batchLimits, Long.MAX_VALUE);
        if (!batchLimited.isEmpty()) reserveBatches(level);
        boolean transferred = false;
        // 第一遍按加工需求给受限输入供料；处理完所有优先级后，再用余料继续填充这些输入罐。
        for (var tier : tiers) transferred |= transfer(tier, moved, false, waitingForBuckets);
        if (!batchLimited.isEmpty()) for (var tier : tiers) transferred |= transfer(tier, moved, true, waitingForBuckets);
        if (transferred) for (var tier : tiers) {
            for (var edges : tier.sources()) advance(edges, moved, 0);
            for (var edges : tier.sinks()) advance(edges, moved, 1);
        }
        return transferred;
    }

    private boolean transfer(Tier tier, long[] moved, boolean fillBuffers, Set<Tank> waitingForBuckets) {
        boolean anyMoved = false;
        // 每轮会用完一个可供料来源或填满一个目标；未接收的余量再分配给其他目标。
        for (int round = 0; round < tier.size(); round++) {
            for (var sink : tier.sinks()) {
                var edge = sink.getFirst();
                var tank = edge.target();
                long limit = fillBuffers ? batchLimited.contains(tank) ? Long.MAX_VALUE : 0 : batchLimits[edge.index()];
                long room = edge.destination().acceptsInput() ? Math.min(tank.space(), Math.max(0, limit - tank.amount())) : 0;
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

    private void reserveBatches(Level level) {
        var capacities = new HashMap<Integer, Map<String, GraphCapacity.PortStatus>>();
        var targets = new HashMap<Input, Long>();
        for (var tier : tiers) for (var sink : tier.sinks()) {
            var edge = sink.getFirst();
            if (batchLimited.contains(edge.target())) {
                batchLimits[edge.index()] = stockTarget(level, edge.destination(), edge.port(), capacities, targets);
            }
        }
    }

    /** 用节点 ID 和端口 ID 标识一个需要计算备料量的入口。 */
    private record Input(int node, String port) {}

    private long stockTarget(Level level, NodeState node, String port,
          Map<Integer, Map<String, GraphCapacity.PortStatus>> capacities, Map<Input, Long> targets) {
        int id = node.definition().id();
        var key = new Input(id, port);
        var known = targets.get(key);
        if (known != null) return known;
        var ports = capacities.computeIfAbsent(id, ignored -> GraphCapacity.estimates(level, node));
        var input = ports.get(port);
        if (input == null) return 0;

        // 沿加工链按配方用量回算，使上游能备足下游完成一批所需的物料。
        var productDemand = new HashMap<String, Long>();
        for (var link : internalLinks.getOrDefault(id, List.of())) {
            var downstream = nodes.get(link.to());
            long target = stockTarget(level, downstream, link.toPort(), capacities, targets);
            long deficit = Math.max(0, target - downstream.tanks().get(link.toPort()).amount());
            productDemand.merge(link.fromPort(), deficit, Long::sum);
        }
        long stock = input.batchStock();
        for (var entry : productDemand.entrySet()) {
            var output = ports.get(entry.getKey());
            if (output == null) continue;
            Tank tank = node.tanks().get(entry.getKey());
            long needed = Math.max(0, entry.getValue() - tank.amount() - tank.reserved());
            double operations = Math.ceilDiv(needed, output.unitsPerOperation());
            stock = Math.max(stock, Math.round(Math.min(Integer.MAX_VALUE, operations * input.unitsPerOperation())));
        }
        targets.put(key, stock);
        return stock;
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
