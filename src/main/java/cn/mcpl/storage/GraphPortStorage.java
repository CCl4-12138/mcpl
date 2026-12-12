package cn.mcpl.storage;

import cn.mcpl.core.Tank;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDefinition.Kind;
import cn.mcpl.graph.GraphDefinition.Node;
import cn.mcpl.graph.GraphMaterial;
import cn.mcpl.graph.LinePort;
import java.util.function.LongSupplier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

/** 将独占连线映射到机器库存，并按关联储罐计算共享端口缓存容量。 */
public final class GraphPortStorage {
    /** 用节点 ID 和端口 ID 标识连线的一端。 */
    private record Endpoint(int node, String port) {}

    /** 记录对外端口直连的连线、机器节点和实际读写的库存。 */
    public record Direct(int link, int machine, Tank tank) {}

    private final Map<Integer, Direct> direct = new HashMap<>();
    private final Map<Integer, List<Tank>> neighbors = new HashMap<>();
    private final Map<Integer, Tank> buffers = new HashMap<>();
    private int mappedCount;

    /** 容量随装机变化，化学品库存另保留物料身份，供回收与辐射检查使用。 */
    public static Tank newTank(GraphMaterial material, LongSupplier capacity, long restoreLimit) {
        return material.medium() == GraphMaterial.Medium.CHEMICAL
              ? new ChemicalStore(capacity, restoreLimit, material::chemical) : new Tank(capacity, restoreLimit);
    }

    /** 从新运行图建立库存映射。只有连线两端都独占且物料明确时才允许绕开对外端口缓存。 */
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

    /** 将机器储罐的预计缩容传到相邻端口缓存，一并纳入设备取回预检。 */
    public void addBufferCapacities(Map<Tank, Long> capacities, List<LinePort> ports) {
        for (var port : ports) {
            int id = Integer.parseInt(port.key());
            if (neighbors.getOrDefault(id, List.of()).stream().anyMatch(capacities::containsKey)) {
                capacities.put(buffers.get(id), Math.min(Integer.MAX_VALUE, capacity(id, capacities)));
            }
        }
    }

    /** 缓存排空后才让管路直接访问机器库存，原缓存有余料时仍可取走。 */
    public Direct direct(int node) {
        var binding = direct.get(node);
        return binding != null && buffers.get(node).amount() == 0 ? binding : null;
    }

    public Tank tank(int node) {
        var binding = direct(node);
        return binding == null ? buffers.get(node) : binding.tank();
    }

    public boolean directOutlet(int node) {
        // 切换到直连后可继续抽取原缓存余料，后续产物留在机器库存。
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
