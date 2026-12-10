package cn.mcpl.line;

import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDraft;
import cn.mcpl.graph.GraphMaterial;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.world.level.Level;

/** Resolves a new material at one inlet and leaves other inlet settings in place. */
final class AutomaticMaterialLine {
    private record Feed(int inlet, GraphMaterial material) {}
    record Match(GraphDefinition graph, GraphDraft.Problem problem) {}

    private final GraphDefinition definition;
    private final List<GraphDefinition.Link> activeLinks;
    private final Map<Integer, Set<Integer>> branches = new HashMap<>();
    private final Map<Feed, Match> variants = new HashMap<>();
    private long variantTick = Long.MIN_VALUE;

    AutomaticMaterialLine(GraphDefinition definition, List<GraphDefinition.Link> activeLinks) {
        this.definition = definition;
        this.activeLinks = activeLinks;
        for (int root : definition.automaticInputs()) branches.put(root, GraphDefinition.downstream(activeLinks, Set.of(root)));
    }

    boolean hasInput(int id) { return branches.containsKey(id); }

    Set<Integer> fedInputs(GraphRuntime runtime) {
        var fed = new HashSet<Integer>();
        branches.forEach((inlet, branch) -> {
            if (branch.stream().anyMatch(id -> !idle(runtime.nodes.get(id), branch))) fed.add(inlet);
        });
        return fed;
    }

    private boolean idle(GraphRuntime.NodeState node, Set<Integer> branch) {
        for (var port : node.definition().ports()) {
            if (!node.definition().portEnabled(port.id())) continue;
            if (port.input()) {
                var links = activeLinks.stream().filter(link ->
                      link.to() == node.definition().id() && link.toPort().equals(port.id())).toList();
                if (!links.isEmpty() && links.stream().noneMatch(link -> branch.contains(link.from()))) continue;
            }
            if (GraphRuntime.hasPortStock(node, port)) return false;
        }
        if (node.towers() != null && node.towers().towers.values().stream().anyMatch(tower -> tower.batch != null)) return false;
        return node.devices() == null || node.devices().groups().stream().noneMatch(group -> group.batch != null);
    }

    Match variant(Level level, int inlet, GraphMaterial material) {
        if (variantTick != level.getGameTime() || variants.size() >= 32) {
            variants.clear();
            variantTick = level.getGameTime();
        }
        return variants.computeIfAbsent(new Feed(inlet, material), feed -> resolve(level, feed));
    }

    private Match resolve(Level level, Feed feed) {
        try {
            return new Match(GraphDraft.changeInput(level, definition, feed.inlet(), feed.material()), null);
        } catch (GraphDraft.Problem incompatible) {
            return new Match(null, incompatible);
        } catch (IllegalArgumentException incompatible) {
            return new Match(null, null);
        }
    }
}
