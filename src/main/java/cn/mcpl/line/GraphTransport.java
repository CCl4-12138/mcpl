package cn.mcpl.line;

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

/** Transfers by priority and shares each tier's available stock and receiving space fairly. */
final class GraphTransport {
    private record Edge(int index, Tank source, Tank target, GraphRuntime.NodeState destination, String port, int priority) {
        boolean isOutlet() { return destination.definition().kind() == Kind.OUTPUT; }
    }
    private record Tier(List<List<Edge>> sources, List<List<Edge>> sinks, int size) {}

    private final List<Tier> tiers;
    private final Map<Integer, List<GraphDefinition.Link>> internalLinks = new HashMap<>();
    private final long[] offers;
    private final long[] rooms;
    private final long[] batchLimits;
    private final int[] rotation;
    private final Set<Tank> batchLimited;

    GraphTransport(GraphDefinition graph, Map<Integer, GraphRuntime.NodeState> nodes, GraphPortStorage portStorage) {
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
        // A source that only feeds equally ranked machines can share by available space immediately.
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

    boolean transfer(LineBlockEntity host, long[] moved, Set<Tank> waitingForBuckets) {
        if (tiers.isEmpty()) return false;
        Arrays.fill(batchLimits, Long.MAX_VALUE);
        if (!batchLimited.isEmpty()) reserveBatches(host);
        boolean transferred = false;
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
        // A round exhausts an eligible source or fills a destination. Re-propose unaccepted stock to the remaining destinations.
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

    private void reserveBatches(LineBlockEntity host) {
        var capacities = new HashMap<Integer, Map<String, GraphCapacity.PortStatus>>();
        var targets = new HashMap<Input, Long>();
        for (var tier : tiers) for (var sink : tier.sinks()) {
            var edge = sink.getFirst();
            if (batchLimited.contains(edge.target())) {
                batchLimits[edge.index()] = stockTarget(host, edge.destination(), edge.port(), capacities, targets);
            }
        }
    }

    private record Input(int node, String port) {}

    private long stockTarget(LineBlockEntity host, GraphRuntime.NodeState node, String port,
          Map<Integer, Map<String, GraphCapacity.PortStatus>> capacities, Map<Input, Long> targets) {
        int id = node.definition().id();
        var key = new Input(id, port);
        var known = targets.get(key);
        if (known != null) return known;
        var ports = capacities.computeIfAbsent(id, ignored -> GraphCapacity.estimates(host, node));
        var input = ports.get(port);
        if (input == null) return 0;

        // Work back through connected machines so, for example, a rotary can receive enough gas to supply a whole reaction.
        var productDemand = new HashMap<String, Long>();
        for (var link : internalLinks.getOrDefault(id, List.of())) {
            var downstream = host.graph.nodes.get(link.to());
            long target = stockTarget(host, downstream, link.toPort(), capacities, targets);
            long deficit = Math.max(0, target - downstream.tanks().get(link.toPort()).amount());
            productDemand.merge(link.fromPort(), deficit, Long::sum);
        }
        long stock = input.batchStock;
        for (var entry : productDemand.entrySet()) {
            var output = ports.get(entry.getKey());
            if (output == null) continue;
            Tank tank = node.tanks().get(entry.getKey());
            long needed = Math.max(0, entry.getValue() - tank.amount() - tank.reserved());
            double operations = Math.ceilDiv(needed, output.unitsPerOperation);
            stock = Math.max(stock, Math.round(Math.min(Integer.MAX_VALUE, operations * input.unitsPerOperation)));
        }
        targets.put(key, stock);
        return stock;
    }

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
                // The combined proposals from a source never exceed its stock.
                if (offers[edge.index()] == 0) count--;
                remaining--;
            }
        }
        return room < initialRoom;
    }

    private void advance(List<Edge> edges, long[] moved, int direction) {
        if (edges.size() < 2) return;
        for (var edge : edges) if (moved[edge.index()] > 0) {
            int index = rotationIndex(edges, direction);
            rotation[index] = (rotation[index] + 1) % Integer.MAX_VALUE;
            return;
        }
    }

    private static int rotationIndex(List<Edge> edges, int direction) { return edges.getFirst().index() * 2 + direction; }

    int[] saveRotation() { return rotation.clone(); }

    void loadRotation(int[] saved) {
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
