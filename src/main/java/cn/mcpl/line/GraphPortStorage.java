package cn.mcpl.line;

import cn.mcpl.core.Tank;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDefinition.Kind;
import cn.mcpl.graph.LinePort;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Resolves exclusive connections to their machine tanks and sizes shared port storage. */
final class GraphPortStorage {
    private record Endpoint(int node, String port) {}
    record Direct(int link, int machine, Tank tank) {}

    private final Map<Integer, Direct> direct = new HashMap<>();
    private final Map<Integer, List<Tank>> neighbors = new HashMap<>();
    private final Map<Integer, Tank> buffers = new HashMap<>();
    private int mappedCount;

    void bind(GraphDefinition graph, Map<Integer, GraphRuntime.NodeState> nodes) {
        var uses = new HashMap<Endpoint, Integer>();
        for (var link : graph.links()) {
            if (!graph.linkEnabled(link)) continue;
            uses.merge(new Endpoint(link.from(), link.fromPort()), 1, Integer::sum);
            uses.merge(new Endpoint(link.to(), link.toPort()), 1, Integer::sum);
        }
        for (var node : nodes.values()) {
            if (node.definition().external()) {
                buffers.put(node.definition().id(), node.tanks().get(node.definition().externalPort().id()));
            }
        }
        for (int i = 0; i < graph.links().size(); i++) {
            var link = graph.links().get(i);
            var source = nodes.get(link.from());
            var target = nodes.get(link.to());
            boolean enabled = graph.linkEnabled(link);
            if (source.definition().kind() == Kind.INPUT && target.definition().kind() == Kind.MACHINE) {
                bind(i, new Endpoint(link.from(), link.fromPort()), new Endpoint(link.to(), link.toPort()), nodes, uses, enabled);
            } else if (enabled && source.definition().kind() == Kind.MACHINE && target.definition().kind() == Kind.OUTPUT) {
                bind(i, new Endpoint(link.to(), link.toPort()), new Endpoint(link.from(), link.fromPort()), nodes, uses, true);
            }
        }
        refresh();
    }

    private void bind(int link, Endpoint external, Endpoint machine, Map<Integer, GraphRuntime.NodeState> nodes,
          Map<Endpoint, Integer> uses, boolean enabled) {
        var externalPort = nodes.get(external.node()).definition().externalPort();
        var machineNode = nodes.get(machine.node());
        var machinePort = machineNode.definition().port(machine.port());
        if (machinePort == null || externalPort.material().medium() != machinePort.material().medium()) return;
        Tank tank = machineNode.tanks().get(machine.port());
        neighbors.computeIfAbsent(external.node(), ignored -> new ArrayList<>()).add(tank);
        if (enabled && uses.get(external) == 1 && uses.get(machine) == 1 && !machinePort.overflow()
              && externalPort.material().known() && externalPort.material().equals(machinePort.material())) {
            direct.put(external.node(), new Direct(link, machine.node(), tank));
        }
    }

    long capacity(int node) {
        return capacity(node, Map.of());
    }

    private long capacity(int node, Map<Tank, Long> projected) {
        return neighbors.getOrDefault(node, List.of()).stream().distinct()
              .mapToLong(tank -> projected.getOrDefault(tank, tank.capacity())).sum();
    }

    void addBufferCapacities(Map<Tank, Long> capacities, List<LinePort> ports) {
        for (var port : ports) {
            int id = Integer.parseInt(port.key());
            if (neighbors.getOrDefault(id, List.of()).stream().anyMatch(capacities::containsKey)) {
                capacities.put(buffers.get(id), Math.min(Integer.MAX_VALUE, capacity(id, capacities)));
            }
        }
    }

    Direct direct(int node) {
        var binding = direct.get(node);
        return binding != null && buffers.get(node).amount() == 0 ? binding : null;
    }

    Tank tank(int node) {
        var binding = direct(node);
        return binding == null ? buffers.get(node) : binding.tank();
    }

    boolean directOutlet(int node) {
        // Stock from a previously buffered layout remains extractable and is never replenished.
        return direct.containsKey(node);
    }

    boolean refresh() {
        int count = 0;
        for (int node : direct.keySet()) if (direct(node) != null) count++;
        boolean changed = mappedCount != count;
        mappedCount = count;
        return changed;
    }
}
