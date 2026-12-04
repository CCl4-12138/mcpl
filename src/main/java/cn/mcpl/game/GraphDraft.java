package cn.mcpl.game;

import cn.mcpl.game.GraphDefinition.Kind;
import cn.mcpl.game.GraphDefinition.Link;
import cn.mcpl.game.GraphDefinition.Machine;
import cn.mcpl.game.GraphDefinition.Node;
import cn.mcpl.game.GraphDefinition.Port;
import cn.mcpl.game.GraphMaterial.Medium;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import mekanism.api.RelativeSide;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;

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

    public record Preview(List<Node> nodes, Set<Integer> automaticInputs) {}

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
        var inferred = new HashSet<Integer>();
        for (var node : nodes) if (node.external() && node.ports().isEmpty()) inferred.add(node.id());
        return new Forward(level, nodes, links, inferred, Set.of(), false).solve(false).requireComplete();
    }

    public static GraphDefinition compile(Level level, String name, List<Node> nodes, List<Link> links, Set<RelativeSide> energyFaces,
          Set<Integer> inferredPorts, Set<Integer> reconsider) {
        var inferred = new HashSet<>(inferredPorts);
        nodes.stream().filter(node -> node.external() && node.ports().isEmpty()).map(Node::id).forEach(inferred::add);
        var resolved = new Forward(level, nodes, links, inferred, reconsider, false).solve(true).requireComplete();
        return new GraphDefinition(name, resolved, links, energyFaces, inferred);
    }

    public static Preview preview(Level level, List<Node> nodes, List<Link> links, Set<Integer> inferred, Set<Integer> reconsider) {
        var result = new Forward(level, nodes, links, inferred, reconsider, false).solve(true);
        return new Preview(result.nodes(), GraphDefinition.automaticInputs(result.nodes(), links, inferred));
    }

    static GraphDefinition changeInput(Level level, GraphDefinition graph, int id, GraphMaterial material) {
        var nodes = graph.nodes().stream().map(node -> node.id() == id
              ? node.withPorts(List.of(new Port(OUT, false, material)), node.face()) : node).toList();
        var changed = GraphDefinition.downstream(graph.links(), Set.of(id));
        var resolved = new Forward(level, nodes, graph.links(), graph.inferredPorts(), changed, true).solve(false).requireComplete();
        return new GraphDefinition(graph.name(), resolved, graph.links(), graph.energyFaces(), graph.inferredPorts());
    }

    private record Result(List<Node> nodes, List<Problem> problems) {
        List<Node> requireComplete() {
            if (!problems.isEmpty()) throw problems.getFirst();
            return nodes;
        }
    }

    private record RecipeLayout(List<Port> ports, Object operation) {}

    private static final class Forward {
        private final Level level;
        private final List<Node> nodes;
        private final List<Node> order;
        private final List<Link> links;
        private final Set<Integer> inferred;
        private final Set<Integer> reconsider;
        private final boolean runtime;
        private final Map<Integer, List<Link>> incoming = new HashMap<>();
        private final Map<Integer, List<Link>> outgoing = new HashMap<>();
        private final Map<Integer, Node> definitions = new HashMap<>();
        private final Map<Machine, List<GraphRecipes.Choice>> recipes = new EnumMap<>(Machine.class);

        Forward(Level level, List<Node> nodes, List<Link> links, Set<Integer> inferred, Set<Integer> reconsider, boolean runtime) {
            this.level = level;
            this.nodes = nodes;
            this.links = links;
            this.inferred = inferred;
            this.reconsider = reconsider;
            this.runtime = runtime;
            order = GraphDefinition.topologicalOrder(nodes, links);
            nodes.forEach(node -> definitions.put(node.id(), node));
            for (var link : links) {
                incoming.computeIfAbsent(link.to(), ignored -> new ArrayList<>()).add(link);
                outgoing.computeIfAbsent(link.from(), ignored -> new ArrayList<>()).add(link);
            }
        }

        Result solve(boolean seedAutomaticInputs) {
            var seeds = new HashMap<Integer, GraphMaterial>();
            if (!seedAutomaticInputs) return resolve(seeds, true);
            // Capabilities for an empty automatic inlet need a representative layout before the first delivery.
            // Try each candidate forward. Fixed outlet materials are deliberately excluded when comparing placeholders.
            Result best = null;
            for (var node : nodes) {
                if (node.kind() != Kind.INPUT || !inferred.contains(node.id()) || !node.ports().isEmpty()) continue;
                var candidates = materialSeeds(node);
                if (candidates.isEmpty()) continue;
                if (best == null) best = resolve(seeds, false);
                GraphMaterial accepted = null;
                for (var material : candidates) {
                    seeds.put(node.id(), material);
                    var trial = resolve(seeds, false);
                    if (trial.problems().size() < best.problems().size()) {
                        accepted = material;
                        best = trial;
                        if (best.problems().isEmpty()) break;
                    }
                }
                if (accepted == null) seeds.remove(node.id());
                else seeds.put(node.id(), accepted);
            }
            return resolve(seeds, true);
        }

        private List<GraphMaterial> materialSeeds(Node root) {
            var wires = outgoing.getOrDefault(root.id(), List.of());
            if (wires.isEmpty()) return List.of();
            var first = wires.stream().filter(wire -> !definitions.get(wire.to()).external()).findFirst().orElse(null);
            if (first == null) return List.of();
            var target = definitions.get(first.to());
            var media = java.util.EnumSet.allOf(Medium.class);
            for (var wire : wires) {
                if (definitions.get(wire.to()).external()) continue;
                var accepted = pins(definitions.get(wire.to())).stream()
                      .filter(pin -> pin.input() && pin.id().equals(wire.toPort())).findFirst();
                if (accepted.isEmpty()) return List.of();
                media.retainAll(accepted.get().media());
            }
            return choices(target).stream().flatMap(choice -> choice.ports().stream())
                  .filter(port -> port.id().equals(first.toPort()) && port.input() && media.contains(port.material().medium()))
                  .map(Port::material).distinct().sorted(java.util.Comparator.comparing(GraphMaterial::medium).thenComparing(GraphMaterial::id))
                  .limit(64).toList();
        }

        private Result resolve(Map<Integer, GraphMaterial> seeds, boolean validateFixedOutputs) {
            var resolved = new HashMap<Integer, Node>();
            var display = new HashMap<>(definitions);
            var problems = new ArrayList<Problem>();
            var assigned = new ArrayList<Node>();
            for (var node : nodes) {
                if (node.external() && !node.ports().isEmpty() && !adjustable(node)) assigned.add(node);
            }
            // Resolve in source order. The downstream node can check a supplied material but cannot change its source.
            for (var node : order) {
                try {
                    Node current = resolveNode(node, resolved, seeds, validateFixedOutputs);
                    if (current.external() && adjustable(node)) {
                        GraphMaterial material = current.externalPort().material();
                        String face = runtime ? current.face() : chooseFace(current, material, assigned);
                        current = current.withPorts(current.ports(), face);
                        assigned.add(current);
                    }
                    resolved.put(node.id(), current);
                    display.put(node.id(), current);
                } catch (Problem issue) {
                    problems.add(issue);
                    if (adjustable(node) && node.recipe().isEmpty()
                          && node.kind() != Kind.INPUT) display.put(node.id(), node.withPorts(List.of(), node.face()));
                }
            }
            return new Result(nodes.stream().map(node -> display.get(node.id())).toList(), problems);
        }

        private boolean adjustable(Node node) {
            return node.ports().isEmpty() || reconsider.contains(node.id()) && (!node.external() || inferred.contains(node.id()));
        }

        private Node resolveNode(Node node, Map<Integer, Node> resolved, Map<Integer, GraphMaterial> seeds,
              boolean validateFixedOutputs) {
            var inputLinks = incoming.getOrDefault(node.id(), List.of());
            if (node.kind() == Kind.INPUT) {
                if (!node.ports().isEmpty()) return node;
                var material = seeds.get(node.id());
                if (material == null) throw unresolved(node);
                return node.withPorts(List.of(new Port(OUT, false, material)), node.face());
            }
            if (!validateFixedOutputs && node.kind() == Kind.OUTPUT && !adjustable(node)) return node;
            var materials = new HashMap<String, GraphMaterial>();
            for (var link : inputLinks) {
                var source = resolved.get(link.from());
                if (source == null) throw new Problem("mcpl.graph.draft_need_material", node.id(), link);
                var port = source.port(link.fromPort());
                if (port == null || port.input()) throw conflict(node, link);
                var existing = materials.putIfAbsent(link.toPort(), port.material());
                if (existing != null && !existing.equals(port.material())) throw conflict(node, link);
                if (!adjustable(node) && !matches(node.port(link.toPort()), port.material())) throw conflict(node, link);
            }
            if (!adjustable(node)) return node;
            if (node.kind() == Kind.OUTPUT) {
                var material = materials.get(IN);
                if (material == null) throw unresolved(node);
                if (runtime && node.externalPort().material().medium() != material.medium()) throw conflict(node, relatedWire(node.id(), links));
                return node.withPorts(List.of(new Port(IN, true, material)), node.face());
            }
            return machine(node, materials, inputLinks);
        }

        private Node machine(Node node, Map<String, GraphMaterial> materials, List<Link> inputLinks) {
            var matching = choices(node);
            for (var link : inputLinks) {
                matching = matching.stream().filter(choice -> matches(find(choice.ports(), link.toPort()), materials.get(link.toPort()))).toList();
                if (matching.isEmpty()) throw conflict(node, link);
            }
            var complete = matching.stream().filter(choice -> choice.ports().stream().filter(Port::input).allMatch(port ->
                  materials.containsKey(port.id()) || !node.recipe().isEmpty() && matches(node.port(port.id()), port.material()))).toList();
            if (complete.isEmpty()) throw unresolved(node);
            var layouts = new HashSet<RecipeLayout>();
            List<Port> selected = null;
            for (var choice : complete) {
                var candidate = node.withPorts(choice.ports(), "").withRecipe(choice.id());
                Object operation = GraphRecipes.operationIdentity(level, candidate);
                if (operation == null) continue;
                layouts.add(new RecipeLayout(choice.ports(), operation));
                selected = choice.ports();
                if (layouts.size() > 1) throw new Problem("mcpl.graph.draft_ambiguous_recipe", node.id(), relatedWire(node.id(), links));
            }
            if (selected == null) throw conflict(node, relatedWire(node.id(), links));
            return node.withPorts(selected.stream().map(port -> preservePolicy(node, port)).toList(), "");
        }

        private List<GraphRecipes.Choice> choices(Node node) {
            if (node.recipe().isEmpty() || node.machine() == Machine.PUMP) {
                var options = recipes.computeIfAbsent(node.machine(), machine -> GraphRecipes.choices(level, machine));
                return node.recipe().isEmpty() ? options : options.stream().filter(option -> option.id().equals(node.recipe())).toList();
            }
            var holder = GraphRecipes.holder(level, node.machine(), ResourceLocation.parse(node.recipe()));
            return holder == null ? List.of() : GraphRecipes.choices(node.machine(), holder);
        }

        private Problem unresolved(Node node) {
            var wire = relatedWire(node.id(), links);
            String key = node.external() && wire == null ? "mcpl.graph.draft_unconnected_port" : "mcpl.graph.draft_need_material";
            return new Problem(key, node.id(), wire);
        }
    }

    private static boolean matches(Port port, GraphMaterial material) {
        return port != null && port.input() && port.material().equals(material);
    }

    private static Port preservePolicy(Node node, Port port) {
        var old = node.port(port.id());
        return old != null && old.input() == port.input() && (old.discard() || old.overflow())
              ? new Port(port.id(), port.input(), port.material(), old.discard(), old.overflow()) : port;
    }

    private static Problem conflict(Node node, Link link) { return new Problem("mcpl.graph.draft_conflict", node.id(), link); }

    private static Link relatedWire(int id, List<Link> links) {
        return links.stream().filter(link -> link.to() == id).findFirst()
              .orElseGet(() -> links.stream().filter(link -> link.from() == id).findFirst().orElse(null));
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
