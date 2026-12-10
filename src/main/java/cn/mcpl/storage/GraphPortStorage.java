package cn.mcpl.storage;

import cn.mcpl.core.Tank;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDefinition.Kind;
import cn.mcpl.graph.GraphDefinition.Node;
import cn.mcpl.graph.LinePort;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

/** Resolves exclusive connections to their machine tanks and sizes shared port storage. */
public final class GraphPortStorage {
    private record Endpoint(int node, String port) {}
    public record Direct(int link, int machine, Tank tank) {}

    private final Map<Integer, Direct> direct = new HashMap<>();
    private final Map<Integer, List<Tank>> neighbors = new HashMap<>();
    private final Map<Integer, Tank> buffers = new HashMap<>();
    private int mappedCount;

    public void bind(GraphDefinition graph, BiFunction<Integer, String, Tank> tankAt) {
        var uses = new HashMap<Endpoint, Integer>();
        for (var link : graph.links()) {
            if (!graph.linkEnabled(link)) continue;
            uses.merge(new Endpoint(link.from(), link.fromPort()), 1, Integer::sum);
            uses.merge(new Endpoint(link.to(), link.toPort()), 1, Integer::sum);
        }
        var nodes = new HashMap<Integer, Node>();
        for (var node : graph.nodes()) {
            nodes.put(node.id(), node);
            if (node.external()) buffers.put(node.id(), tankAt.apply(node.id(), node.externalPort().id()));
        }
        for (int i = 0; i < graph.links().size(); i++) {
            var link = graph.links().get(i);
            var source = nodes.get(link.from());
            var target = nodes.get(link.to());
            boolean enabled = graph.linkEnabled(link);
            if (source.kind() == Kind.INPUT && target.kind() == Kind.MACHINE) {
                bind(i, new Endpoint(link.from(), link.fromPort()), new Endpoint(link.to(), link.toPort()), nodes, uses, enabled, tankAt);
            } else if (enabled && source.kind() == Kind.MACHINE && target.kind() == Kind.OUTPUT) {
                bind(i, new Endpoint(link.to(), link.toPort()), new Endpoint(link.from(), link.fromPort()), nodes, uses, true, tankAt);
            }
        }
        refresh();
    }

    private void bind(int link, Endpoint external, Endpoint machine, Map<Integer, Node> nodes, Map<Endpoint, Integer> uses,
          boolean enabled, BiFunction<Integer, String, Tank> tankAt) {
        var externalPort = nodes.get(external.node()).externalPort();
        var machinePort = nodes.get(machine.node()).port(machine.port());
        if (machinePort == null || externalPort.material().medium() != machinePort.material().medium()) return;
        Tank tank = tankAt.apply(machine.node(), machine.port());
        neighbors.computeIfAbsent(external.node(), ignored -> new ArrayList<>()).add(tank);
        if (enabled && uses.get(external) == 1 && uses.get(machine) == 1 && !machinePort.overflow()
              && externalPort.material().known() && externalPort.material().equals(machinePort.material())) {
            direct.put(external.node(), new Direct(link, machine.node(), tank));
        }
    }

    public long capacity(int node) {
        return capacity(node, Map.of());
    }

    private long capacity(int node, Map<Tank, Long> projected) {
        return neighbors.getOrDefault(node, List.of()).stream().distinct()
              .mapToLong(tank -> projected.getOrDefault(tank, tank.capacity())).sum();
    }

    public void addBufferCapacities(Map<Tank, Long> capacities, List<LinePort> ports) {
        for (var port : ports) {
            int id = Integer.parseInt(port.key());
            if (neighbors.getOrDefault(id, List.of()).stream().anyMatch(capacities::containsKey)) {
                capacities.put(buffers.get(id), Math.min(Integer.MAX_VALUE, capacity(id, capacities)));
            }
        }
    }

    public Direct direct(int node) {
        var binding = direct.get(node);
        return binding != null && buffers.get(node).amount() == 0 ? binding : null;
    }

    public Tank tank(int node) {
        var binding = direct(node);
        return binding == null ? buffers.get(node) : binding.tank();
    }

    public boolean directOutlet(int node) {
        // Stock from a previously buffered layout remains extractable and is never replenished.
        return direct.containsKey(node);
    }

    public boolean refresh() {
        int count = 0;
        for (int node : direct.keySet()) if (direct(node) != null) count++;
        boolean changed = mappedCount != count;
        mappedCount = count;
        return changed;
    }
}
