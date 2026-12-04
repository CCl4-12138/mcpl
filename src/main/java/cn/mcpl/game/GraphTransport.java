package cn.mcpl.game;

import cn.mcpl.core.Tank;
import cn.mcpl.core.Work;
import cn.mcpl.game.GraphDefinition.Kind;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Batch transfer with internal consumers served before external outlets. */
final class GraphTransport {
    private record Edge(int index, Tank source, Tank target) {}
    private record Sink(GraphRuntime.NodeState node, String port, boolean sharedWithOutlet, List<Edge> edges) {
        Tank tank() { return edges.getFirst().target(); }
    }

    private final List<List<Edge>> sources;
    private final List<Sink> sinks;
    private final Map<Integer, List<GraphDefinition.Link>> internalLinks = new HashMap<>();
    private final long[] offers;
    private final long[] rooms;
    private final long[] ceilings;
    private final boolean shared;

    GraphTransport(GraphDefinition graph, Map<Integer, GraphRuntime.NodeState> nodes, boolean outlets) {
        var bySource = new LinkedHashMap<Tank, List<Edge>>();
        var byTarget = new LinkedHashMap<Tank, Sink>();
        var outletSources = new java.util.HashSet<Tank>();
        if (!outlets) for (var link : graph.links()) {
            if (graph.linkEnabled(link) && nodes.get(link.to()).definition().kind() == Kind.OUTPUT) {
                outletSources.add(nodes.get(link.from()).tanks().get(link.fromPort()));
            }
        }
        for (int i = 0; i < graph.links().size(); i++) {
            var link = graph.links().get(i);
            if (!graph.linkEnabled(link)) continue;
            var target = nodes.get(link.to());
            if ((target.definition().kind() == Kind.OUTPUT) != outlets) continue;
            if (!outlets) internalLinks.computeIfAbsent(link.from(), ignored -> new ArrayList<>()).add(link);
            Tank source = nodes.get(link.from()).tanks().get(link.fromPort());
            Tank destination = target.tanks().get(link.toPort());
            var edge = new Edge(i, source, destination);
            bySource.computeIfAbsent(source, ignored -> new ArrayList<>()).add(edge);
            var sink = byTarget.computeIfAbsent(destination, ignored -> new Sink(target, link.toPort(), false, new ArrayList<>()));
            sink.edges().add(edge);
            if (outletSources.contains(source) && !sink.sharedWithOutlet()) {
                byTarget.put(destination, new Sink(target, link.toPort(), true, sink.edges()));
            }
        }
        sources = List.copyOf(bySource.values());
        sinks = List.copyOf(byTarget.values());
        offers = new long[graph.links().size()];
        rooms = new long[offers.length];
        ceilings = new long[sinks.size()];
        shared = sinks.stream().anyMatch(Sink::sharedWithOutlet);
    }

    boolean hasSharedSources() { return shared; }

    boolean transfer(LineBlockEntity host, int cursor, long[] moved, boolean reserveBatch) {
        if (sources.isEmpty()) return false;
        boolean anyMoved = false;
        java.util.Arrays.fill(ceilings, Long.MAX_VALUE);
        if (reserveBatch && shared) reserveBatches(host);
        // A round exhausts an eligible source or fills a destination. Re-propose unaccepted stock to the remaining destinations.
        for (int round = 0; round < offers.length; round++) {
            for (int i = 0; i < sinks.size(); i++) {
                var sink = sinks.get(i);
                var tank = sink.tank();
                long room = sink.node().acceptsInput() ? Math.min(tank.space(), Math.max(0, ceilings[i] - tank.amount())) : 0;
                for (var edge : sink.edges()) rooms[edge.index()] = room;
            }
            java.util.Arrays.fill(offers, 0);
            for (var edges : sources) offer(edges, cursor);
            boolean changed = false;
            for (var sink : sinks) changed |= accept(sink.edges(), cursor, moved);
            if (!changed) break;
            anyMoved = true;
        }
        return anyMoved;
    }

    private void reserveBatches(LineBlockEntity host) {
        var capacities = new HashMap<Integer, Map<String, GraphCapacity.PortStatus>>();
        var targets = new HashMap<Input, Long>();
        for (int i = 0; i < sinks.size(); i++) {
            var sink = sinks.get(i);
            if (sink.sharedWithOutlet()) ceilings[i] = stockTarget(host, sink.node(), sink.port(), capacities, targets);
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

    private void offer(List<Edge> edges, int cursor) {
        long budget = edges.getFirst().source().amount();
        if (budget == 0) return;
        int count = 0;
        for (var edge : edges) if (rooms[edge.index()] > 0) count++;
        if (count == 0) return;
        int start = activeStart(edges, cursor % count, index -> rooms[index] > 0);
        for (int i = 0; i < edges.size() && budget > 0 && count > 0; i++) {
            var edge = edges.get((start + i) % edges.size());
            if (rooms[edge.index()] == 0) continue;
            long share = Math.min(rooms[edge.index()], Math.ceilDiv(budget, count));
            offers[edge.index()] = share;
            budget -= share;
            count--;
        }
    }

    private boolean accept(List<Edge> edges, int cursor, long[] moved) {
        long room = rooms[edges.getFirst().index()];
        if (room == 0) return false;
        int count = 0;
        for (var edge : edges) if (offers[edge.index()] > 0) count++;
        if (count == 0) return false;
        long initialRoom = room;
        int start = activeStart(edges, cursor % count, index -> offers[index] > 0);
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

    private static int activeStart(List<Edge> edges, int offset, java.util.function.IntPredicate active) {
        for (int i = 0; i < edges.size(); i++) {
            if (active.test(edges.get(i).index()) && offset-- == 0) return i;
        }
        throw new IllegalStateException("No active transport edge");
    }
}
