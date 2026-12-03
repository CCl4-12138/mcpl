package cn.mcpl.game;

import cn.mcpl.game.GraphDefinition.Link;
import cn.mcpl.game.GraphDefinition.Machine;
import cn.mcpl.game.GraphDefinition.Node;
import cn.mcpl.game.GraphDefinition.Port;
import cn.mcpl.game.GraphMaterial.Medium;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import mekanism.api.RelativeSide;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.FlowingFluid;

import static cn.mcpl.game.GraphDefinition.IN;
import static cn.mcpl.game.GraphDefinition.OUT;
import static cn.mcpl.game.GraphMaterial.Medium.CHEMICAL;
import static cn.mcpl.game.GraphMaterial.Medium.FLUID;
import static cn.mcpl.game.GraphMaterial.Medium.ITEM;
import static cn.mcpl.game.GraphRecipes.FLUID_IN;
import static cn.mcpl.game.GraphRecipes.SECONDARY;
import static cn.mcpl.game.GraphRecipes.SECOND_IN;

public final class GraphDraft {
    private GraphDraft() {}

    public record Pin(String id, boolean input, Set<Medium> media) {}

    public static final class Problem extends IllegalArgumentException {
        private final String key;
        private final int node;
        private final Link wire;

        public Problem(String key, int node) {
            this(key, node, null);
        }

        private Problem(String key, int node, Link wire) {
            super(key + ": " + node);
            this.key = key;
            this.node = node;
            this.wire = wire;
        }

        public String key() { return key; }
        public int node() { return node; }
        public Link wire() { return wire; }
        public boolean awaitingMaterial() { return key.equals("mcpl.graph.draft_need_material"); }
    }

    private record Endpoint(int node, String port) {}

    public record Preview(List<Node> nodes, int autoInput) {}

    public static List<Pin> pins(Node node) {
        if (!node.ports().isEmpty()) {
            return node.ports().stream().map(port -> new Pin(port.id(), port.input(), Set.of(port.material().medium()))).toList();
        }
        if (node.external()) {
            return node.kind() == GraphDefinition.Kind.INPUT ? List.of(pin(OUT, false, ITEM, FLUID, CHEMICAL))
                  : List.of(pin(IN, true, ITEM, FLUID, CHEMICAL));
        }
        return switch (node.machine()) {
            case ENRICHING, CRUSHING, SMELTING -> pair(ITEM, ITEM);
            case PUMP, EVAPORATING -> pair(FLUID, FLUID);
            case ACTIVATING, CENTRIFUGING -> pair(CHEMICAL, CHEMICAL);
            case OXIDIZING -> pair(ITEM, CHEMICAL);
            case CRYSTALLIZING -> pair(CHEMICAL, ITEM);
            case SEPARATING -> List.of(pin(IN, true, FLUID), pin(OUT, false, CHEMICAL), pin(SECONDARY, false, CHEMICAL));
            case ROTARY -> List.of(pin(IN, true, FLUID, CHEMICAL), pin(OUT, false, FLUID, CHEMICAL));
            case INFUSING -> pairWithReagent(CHEMICAL, CHEMICAL, CHEMICAL);
            case DISSOLVING -> pairWithReagent(ITEM, CHEMICAL, CHEMICAL);
            case PURIFYING, INJECTING -> pairWithReagent(ITEM, CHEMICAL, ITEM);
            case WASHING -> pairWithReagent(CHEMICAL, FLUID, CHEMICAL);
            case REACTING -> List.of(pin(IN, true, ITEM), pin(FLUID_IN, true, FLUID), pin(SECOND_IN, true, CHEMICAL),
                  pin(OUT, false, ITEM), pin(SECONDARY, false, CHEMICAL));
        };
    }

    private static Pin pin(String id, boolean input, Medium... media) {
        return new Pin(id, input, Set.of(media));
    }

    private static List<Pin> pair(Medium input, Medium output) {
        return List.of(pin(IN, true, input), pin(OUT, false, output));
    }

    private static List<Pin> pairWithReagent(Medium input, Medium reagent, Medium output) {
        return List.of(pin(IN, true, input), pin(SECOND_IN, true, reagent), pin(OUT, false, output));
    }

    public static List<Node> resolve(Level level, List<Node> nodes, List<Link> links) {
        return resolve(level, nodes, links, 0);
    }

    public static List<Node> resolve(Level level, List<Node> nodes, List<Link> links, int autoInput) {
        return resolve(level, nodes, links, autoInput, Set.of());
    }

    public static GraphDefinition compile(Level level, String name, List<Node> nodes, List<Link> links, Set<RelativeSide> energyFaces,
          Set<Integer> inferredPorts, Set<Integer> reconsider) {
        var inferred = new HashSet<>(inferredPorts);
        nodes.stream().filter(node -> node.external() && node.ports().isEmpty()).map(Node::id).forEach(inferred::add);
        int inlet = automaticInput(nodes, links, inferred);
        return new GraphDefinition(name, resolve(level, nodes, links, inlet, reconsider), links, energyFaces, inlet, inferred);
    }

    /** Resolve independent parts of a draft while another part still needs configuration. */
    public static Preview preview(Level level, List<Node> nodes, List<Link> links, Set<Integer> inferred, Set<Integer> reconsider) {
        var neighbors = new HashMap<Integer, List<Integer>>();
        for (var link : links) {
            neighbors.computeIfAbsent(link.from(), ignored -> new ArrayList<>()).add(link.to());
            neighbors.computeIfAbsent(link.to(), ignored -> new ArrayList<>()).add(link.from());
        }
        var resolved = new HashMap<Integer, Node>();
        for (var node : nodes) {
            boolean disconnected = !neighbors.containsKey(node.id()) && inferred.contains(node.id()) && reconsider.contains(node.id());
            resolved.put(node.id(), disconnected ? node.withPorts(List.of(), node.face()) : node);
        }
        var visited = new HashSet<Integer>();
        int autoInput = 0;
        for (var node : nodes) {
            if (!visited.add(node.id())) continue;
            var component = new HashSet<Integer>();
            var pending = new ArrayDeque<Integer>();
            pending.add(node.id());
            while (!pending.isEmpty()) {
                int id = pending.removeFirst();
                component.add(id);
                for (int neighbor : neighbors.getOrDefault(id, List.of())) {
                    if (visited.add(neighbor)) pending.add(neighbor);
                }
            }
            var part = nodes.stream().filter(candidate -> component.contains(candidate.id())).map(candidate -> resolved.get(candidate.id())).toList();
            var wires = links.stream().filter(link -> component.contains(link.from())).toList();
            var occupied = nodes.stream().filter(candidate -> candidate.external() && !component.contains(candidate.id()))
                  .map(candidate -> resolved.get(candidate.id())).filter(port -> !port.ports().isEmpty()).toList();
            try {
                int inlet = automaticInput(part, wires, inferred);
                resolve(level, part, wires, inlet, reconsider, occupied).forEach(candidate -> resolved.put(candidate.id(), candidate));
                if (autoInput == 0) autoInput = inlet;
            } catch (IllegalArgumentException unresolved) {
                // The editor shows the full draft's diagnostic and keeps this part editable.
            }
        }
        return new Preview(nodes.stream().map(node -> resolved.get(node.id())).toList(), autoInput);
    }

    public static int automaticInput(List<Node> nodes, List<Link> links, Set<Integer> inferred) {
        int inlet = 0;
        for (var node : nodes) {
            if (node.kind() != GraphDefinition.Kind.INPUT || !inferred.contains(node.id()) && !node.ports().isEmpty()) continue;
            var path = GraphDefinition.automaticItemPath(nodes, links, node.id());
            if (path.isEmpty() || !allowsItem(node, OUT) || !allowsItem(path.get(1), IN)
                  || !allowsItem(path.get(path.size() - 2), OUT) || !allowsItem(path.getLast(), IN)) continue;
            if (inlet != 0) throw new Problem("mcpl.graph.multiple_auto_items", node.id());
            inlet = node.id();
        }
        return inlet;
    }

    private static boolean allowsItem(Node node, String key) {
        return pins(node).stream().anyMatch(pin -> key.equals(pin.id()) && pin.media().contains(ITEM));
    }

    private static List<Node> resolve(Level level, List<Node> nodes, List<Link> links, int autoInput, Set<Integer> reconsider) {
        return resolve(level, nodes, links, autoInput, reconsider, List.of());
    }

    private static List<Node> resolve(Level level, List<Node> nodes, List<Link> links, int autoInput, Set<Integer> reconsider,
          List<Node> occupiedPorts) {
        var path = autoInput == 0 ? List.<Node>of() : GraphDefinition.automaticItemPath(nodes, links, autoInput);
        if (autoInput != 0 && path.isEmpty()) throw new Problem("mcpl.graph.auto_item_path", autoInput);
        var itemEndpoints = path.isEmpty() ? Set.<Integer>of() : Set.of(path.getFirst().id(), path.getLast().id());
        for (var node : path) {
            if (node.external() && !node.ports().isEmpty() && node.externalPort().material().medium() != ITEM) {
                throw new Problem("mcpl.graph.auto_item_path", node.id());
            }
        }
        var byId = new HashMap<Integer, Node>();
        var requiredPorts = new HashMap<Integer, Set<String>>();
        for (var link : links) {
            requiredPorts.computeIfAbsent(link.from(), ignored -> new HashSet<>()).add(link.fromPort());
            requiredPorts.computeIfAbsent(link.to(), ignored -> new HashSet<>()).add(link.toPort());
        }
        // Each choice is a complete material layout. Narrowing one pin must preserve correlations with the other pins.
        var domains = new HashMap<Integer, List<List<Port>>>();
        var layouts = new EnumMap<Machine, List<List<Port>>>(Machine.class);
        for (var node : nodes) {
            byId.put(node.id(), node);
            if (!needsLayout(node, reconsider)) {
                domains.put(node.id(), List.of(node.ports()));
            } else if (!node.external()) {
                var all = node.recipe().isEmpty() ? layouts.computeIfAbsent(node.machine(), machine -> GraphRecipes.choices(level, machine).stream()
                      .map(GraphRecipes.Choice::ports).distinct().toList()) : lockedLayouts(level, node);
                var required = requiredPorts.getOrDefault(node.id(), Set.of());
                var matching = all.stream().filter(ports -> required.stream().allMatch(id -> find(ports, id) != null)).toList();
                if (matching.isEmpty()) throw new Problem("mcpl.graph.draft_conflict", node.id(), relatedWire(node.id(), links));
                domains.put(node.id(), matching);
            }
        }

        propagate(domains, byId, links, itemEndpoints);
        preferSourceInputs(nodes, domains, byId, links, itemEndpoints, reconsider);
        // A running graph needs one material layout for its tanks and capabilities.
        // The automatic path uses this layout only until actual items arrive.
        for (var node : path) {
            var choices = domains.get(node.id());
            if (choices != null && choices.size() > 1) {
                var preferred = materialLayout(node);
                var seed = choices.contains(preferred) ? preferred : choices.stream().min(Comparator
                      .comparingLong(GraphDraft::flowingFluids).thenComparing(GraphDraft::layoutKey)).orElseThrow();
                domains.put(node.id(), List.of(seed));
                propagate(domains, byId, links, itemEndpoints);
            }
        }
        for (var node : nodes) {
            var choices = domains.get(node.id());
            if (node.recipe().isEmpty() || choices == null || choices.size() <= 1) continue;
            var preferred = materialLayout(node);
            if (choices.contains(preferred)) {
                domains.put(node.id(), List.of(preferred));
                propagate(domains, byId, links, itemEndpoints);
            }
        }

        var assigned = new ArrayList<>(occupiedPorts);
        nodes.stream().filter(node -> node.external() && !needsLayout(node, reconsider)).forEach(assigned::add);
        var resolved = new ArrayList<Node>(nodes.size());
        for (var node : nodes) {
            if (!needsLayout(node, reconsider)) {
                resolved.add(node);
                continue;
            }
            var domain = domains.get(node.id());
            if (domain == null || domain.size() != 1) {
                var wire = relatedWire(node.id(), links);
                String key = node.external() && wire == null ? "mcpl.graph.draft_unconnected_port" : "mcpl.graph.draft_need_material";
                throw new Problem(key, node.id(), wire);
            }
            var ports = domain.getFirst().stream().map(port -> {
                var old = node.port(port.id());
                return old != null && (old.discard() || old.overflow())
                      ? new Port(port.id(), port.input(), port.material(), old.discard(), old.overflow()) : port;
            }).toList();
            String face = node.external() ? chooseFace(node, ports.getFirst().material(), assigned) : "";
            var configured = node.withPorts(ports, face);
            if (node.external()) assigned.add(configured);
            resolved.add(configured);
        }
        return List.copyOf(resolved);
    }

    private static boolean needsLayout(Node node, Set<Integer> reconsider) {
        return node.ports().isEmpty() || reconsider.contains(node.id());
    }

    private static List<List<Port>> lockedLayouts(Level level, Node node) {
        if (node.machine() == Machine.PUMP) {
            return GraphRecipes.choices(level, Machine.PUMP).stream().filter(choice -> node.recipe().equals(choice.id()))
                  .map(GraphRecipes.Choice::ports).toList();
        }
        var holder = GraphRecipes.holder(level, node.machine(), ResourceLocation.parse(node.recipe()));
        return holder == null ? List.of() : GraphRecipes.choices(node.machine(), holder).stream().map(GraphRecipes.Choice::ports).distinct().toList();
    }

    private static List<Port> materialLayout(Node node) {
        return node.ports().stream().map(port -> new Port(port.id(), port.input(), port.material())).toList();
    }

    private static Link relatedWire(int id, List<Link> links) {
        return links.stream().filter(link -> link.to() == id).findFirst()
              .orElseGet(() -> links.stream().filter(link -> link.from() == id).findFirst().orElse(null));
    }

    private static String layoutKey(List<Port> ports) {
        return ports.stream().map(port -> port.material().id().toString()).collect(java.util.stream.Collectors.joining("|"));
    }

    private static long flowingFluids(List<Port> ports) {
        return ports.stream().filter(port -> port.material().fluid() instanceof FlowingFluid fluid && fluid != fluid.getSource()).count();
    }

    private static void preferSourceInputs(List<Node> nodes, Map<Integer, List<List<Port>>> domains, Map<Integer, Node> byId,
          List<Link> links, Set<Integer> itemEndpoints, Set<Integer> reconsider) {
        for (var node : nodes) {
            if (node.kind() != GraphDefinition.Kind.INPUT || !needsLayout(node, reconsider)) continue;
            var choices = domains.get(node.id());
            if (choices == null || choices.size() < 2) continue;
            var fluids = choices.stream().map(ports -> ports.getFirst().material().fluid()).collect(java.util.stream.Collectors.toSet());
            var preferred = choices.stream().filter(ports -> {
                var candidate = ports.getFirst().material().fluid();
                return !(candidate instanceof FlowingFluid fluid) || candidate == fluid.getSource() || !fluids.contains(fluid.getSource());
            }).toList();
            if (preferred.size() == choices.size()) continue;
            var trial = new HashMap<>(domains);
            trial.put(node.id(), preferred);
            try {
                propagate(trial, byId, links, itemEndpoints);
                domains.putAll(trial);
            } catch (Problem conflict) {
                // Keep the other representations if choosing the source would break another connection.
            }
        }
    }

    private static void propagate(Map<Integer, List<List<Port>>> domains, Map<Integer, Node> byId, List<Link> links,
          Set<Integer> itemEndpoints) {
        boolean changed;
        do {
            changed = false;
            for (var link : links) {
                var source = new Endpoint(link.from(), link.fromPort());
                var target = new Endpoint(link.to(), link.toPort());
                changed |= narrow(domains, byId, target, source, true, itemEndpoints.contains(target.node()), link);
                changed |= narrow(domains, byId, source, target, false, itemEndpoints.contains(source.node()), link);
            }
        } while (changed);
    }

    private static boolean narrow(Map<Integer, List<List<Port>>> domains, Map<Integer, Node> byId,
          Endpoint endpoint, Endpoint neighbor, boolean input, boolean itemEndpoint, Link wire) {
        var other = domains.get(neighbor.node());
        if (other == null) return false;
        var materials = new HashSet<GraphMaterial>();
        for (var ports : other) {
            var port = find(ports, neighbor.port());
            if (port != null && port.input() != input && (!itemEndpoint || port.material().medium() == ITEM)) materials.add(port.material());
        }
        var current = domains.get(endpoint.node());
        List<List<Port>> matching;
        if (current == null) {
            var node = byId.get(endpoint.node());
            if (node == null || !node.external() || (node.kind() == GraphDefinition.Kind.OUTPUT) != input) {
                throw new Problem("mcpl.graph.draft_conflict", endpoint.node(), wire);
            }
            matching = materials.stream().map(material -> List.of(new Port(endpoint.port(), input, material))).toList();
        } else {
            matching = current.stream().filter(ports -> {
                var port = find(ports, endpoint.port());
                return port != null && port.input() == input && materials.contains(port.material());
            }).toList();
        }
        if (matching.isEmpty()) throw new Problem("mcpl.graph.draft_conflict", wire.to(), wire);
        if (current != null && matching.size() == current.size()) return false;
        domains.put(endpoint.node(), matching);
        return true;
    }

    private static Port find(List<Port> ports, String id) {
        return ports.stream().filter(port -> id.equals(port.id())).findFirst().orElse(null);
    }

    private static String chooseFace(Node node, GraphMaterial material, List<Node> assigned) {
        if (!node.face().isEmpty() && faceAvailable(node, material, assigned, node.face())) return node.face();
        for (var side : RelativeSide.values()) {
            String face = side.getSerializedName();
            if (faceAvailable(node, material, assigned, face)) return face;
        }
        throw new Problem("mcpl.graph.draft_no_face", node.id());
    }

    private static boolean faceAvailable(Node node, GraphMaterial material, List<Node> assigned, String face) {
        return assigned.stream().filter(other -> face.equals(other.face()))
              .allMatch(other -> GraphDefinition.canShareFace(node.kind(), material, other));
    }
}
