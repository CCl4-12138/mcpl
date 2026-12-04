package cn.mcpl.game;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.world.level.Level;

/** Resolves a new material at one inlet and leaves other inlet settings in place. */
final class AutomaticMaterialLine {
    private record Feed(int inlet, GraphMaterial material) {}

    private final GraphDefinition definition;
    private final Map<Integer, Set<Integer>> branches = new HashMap<>();
    private final Map<Feed, Optional<GraphDefinition>> variants = new HashMap<>();
    private long variantTick = Long.MIN_VALUE;

    AutomaticMaterialLine(GraphDefinition definition) {
        this.definition = definition;
        for (int root : definition.automaticInputs()) branches.put(root, GraphDefinition.downstream(definition.links(), Set.of(root)));
    }

    boolean hasInput(int id) { return branches.containsKey(id); }

    int[] idleNodes(GraphRuntime runtime) {
        var idle = new HashSet<Integer>();
        var busy = new HashSet<Integer>();
        for (var branch : branches.values()) {
            if (branch.stream().allMatch(id -> idle(runtime.nodes.get(id), branch))) idle.addAll(branch);
            else busy.addAll(branch);
        }
        idle.removeAll(busy);
        return idle.stream().mapToInt(Integer::intValue).sorted().toArray();
    }

    private boolean idle(GraphRuntime.NodeState node, Set<Integer> branch) {
        for (var port : node.definition().ports()) {
            if (port.input()) {
                var links = definition.links().stream().filter(link ->
                      link.to() == node.definition().id() && link.toPort().equals(port.id())).toList();
                if (!links.isEmpty() && links.stream().noneMatch(link -> branch.contains(link.from()))) continue;
            }
            var tank = node.tanks().get(port.id());
            if (tank.amount() != 0 || tank.reserved() != 0) return false;
        }
        if (node.towers() != null && node.towers().towers.values().stream().anyMatch(tower -> tower.batch != null)) return false;
        return node.devices() == null || node.devices().groups().stream().noneMatch(group -> group.batch != null);
    }

    GraphDefinition variant(Level level, int inlet, GraphMaterial material) {
        if (variantTick != level.getGameTime() || variants.size() >= 32) {
            variants.clear();
            variantTick = level.getGameTime();
        }
        return variants.computeIfAbsent(new Feed(inlet, material), feed -> resolve(level, feed)).orElse(null);
    }

    private Optional<GraphDefinition> resolve(Level level, Feed feed) {
        try {
            return Optional.of(GraphDraft.changeInput(level, definition, feed.inlet(), feed.material()));
        } catch (IllegalArgumentException incompatible) {
            return Optional.empty();
        }
    }
}
