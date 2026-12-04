package cn.mcpl.game;

import cn.mcpl.game.GraphDefinition.Kind;
import cn.mcpl.game.GraphDefinition.Node;
import cn.mcpl.game.GraphDefinition.Port;
import cn.mcpl.game.GraphMaterial.Medium;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

/** Resolves new input items along the primary processing path, keeping separately bound reagents. */
final class AutomaticItemLine {
    private final GraphDefinition definition;
    private final List<Node> path;
    private final Map<Item, Optional<GraphDefinition>> variants = new HashMap<>();

    AutomaticItemLine(GraphDefinition definition) {
        this.definition = definition;
        path = definition.automaticItemPath();
    }

    boolean idle(GraphRuntime runtime) {
        if (path.isEmpty()) return false;
        for (var node : path) {
            var state = runtime.nodes.get(node.id());
            for (String key : List.of(GraphDefinition.IN, GraphDefinition.OUT)) {
                var tank = state.tanks().get(key);
                if (tank != null && (tank.amount() != 0 || tank.reserved() != 0)) return false;
            }
            if (state.devices() != null && state.devices().groups().stream().anyMatch(group -> group.batch != null)) return false;
        }
        return true;
    }

    GraphDefinition variant(Level level, ItemStack stack) {
        if (stack.isEmpty() || !stack.getComponentsPatch().isEmpty()) return null;
        if (variants.size() >= 32) variants.clear();
        return variants.computeIfAbsent(stack.getItem(), item -> Optional.ofNullable(build(level,
              new GraphMaterial(Medium.ITEM, BuiltInRegistries.ITEM.getKey(item))))).orElse(null);
    }

    private GraphDefinition build(Level level, GraphMaterial input) {
        var replaced = new HashMap<Integer, Node>();
        var inlet = path.getFirst();
        replaced.put(inlet.id(), material(inlet, GraphDefinition.OUT, input));
        if (!walk(level, 1, input, replaced)) return null;
        try {
            return new GraphDefinition(definition.name(), definition.nodes().stream().map(node -> replaced.getOrDefault(node.id(), node)).toList(),
                  definition.links(), definition.energyFaces(), definition.automaticItemInput(), definition.inferredPorts());
        } catch (IllegalArgumentException invalidLayout) {
            return null;
        }
    }

    private boolean walk(Level level, int index, GraphMaterial input, Map<Integer, Node> replaced) {
        Node node = path.get(index);
        if (node.kind() == Kind.OUTPUT) {
            if (input.medium() != Medium.ITEM) return false;
            if (!definition.inferredPorts().contains(node.id())) return input.equals(node.externalPort().material());
            replaced.put(node.id(), material(node, GraphDefinition.IN, input));
            return true;
        }
        var tested = new HashSet<GraphMaterial>();
        for (var choice : GraphRecipes.matching(level, node, input, false)) {
            var output = choice.ports().stream().filter(port -> GraphDefinition.OUT.equals(port.id())).findFirst().orElse(null);
            if (output == null || !tested.add(output.material())) continue;
            replaced.put(node.id(), material(material(node, GraphDefinition.IN, input), GraphDefinition.OUT, output.material()));
            if (walk(level, index + 1, output.material(), replaced)) return true;
        }
        return false;
    }

    private static Node material(Node node, String key, GraphMaterial material) {
        var ports = node.ports().stream().map(port -> !key.equals(port.id()) ? port
              : new Port(key, port.input(), material, port.discard(), port.overflow())).toList();
        return new Node(node.id(), node.kind(), ports, node.recipe(), node.face(), node.x(), node.y(), node.machine());
    }

}
