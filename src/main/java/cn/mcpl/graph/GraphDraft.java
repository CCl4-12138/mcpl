package cn.mcpl.graph;

import cn.mcpl.graph.GraphDefinition.Kind;
import cn.mcpl.graph.GraphDefinition.Link;
import cn.mcpl.graph.GraphDefinition.Machine;
import cn.mcpl.graph.GraphDefinition.Node;
import cn.mcpl.graph.GraphDefinition.Port;
import cn.mcpl.graph.GraphDefinition.RotaryMode;
import cn.mcpl.graph.GraphMaterial.Medium;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import mekanism.api.RelativeSide;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;

import static cn.mcpl.graph.GraphDefinition.IN;
import static cn.mcpl.graph.GraphDefinition.OUT;
import static cn.mcpl.graph.GraphMaterial.Medium.CHEMICAL;
import static cn.mcpl.graph.GraphMaterial.Medium.FLUID;
import static cn.mcpl.graph.GraphMaterial.Medium.ITEM;
import static cn.mcpl.graph.GraphRecipes.FLUID_IN;
import static cn.mcpl.graph.GraphRecipes.SECONDARY;
import static cn.mcpl.graph.GraphRecipes.SECOND_IN;

/** 沿连线从入口推断物料与配方，生成编辑预览或可应用的产线配置。 */
public final class GraphDraft {
    private GraphDraft() {}

    /** 描述编辑画布上的连接点及其支持的物料介质。 */
    public record Pin(String id, boolean input, Set<Medium> media) {}

    /** 记录配方推断或图校验的失败原因，以及相关节点、端口或连线。 */
    public static final class Problem extends IllegalArgumentException {
        private final String key;
        private final int node;
        private final String port;
        private final Link wire;
        private final GraphMaterial material;
        private final int upstream;

        public Problem(String key, int node) {
            this(key, node, null, null, null, 0);
        }

        private Problem(String key, int node, String port, Link wire, GraphMaterial material, int upstream) {
            super(key + ": " + node);
            this.key = key;
            this.node = node;
            this.port = port;
            this.wire = wire;
            this.material = material;
            this.upstream = upstream;
        }

        public String key() { return key; }
        public int node() { return node; }
        public String port() { return port; }
        public Link wire() { return wire; }
        public GraphMaterial material() { return material; }
        public int upstream() { return upstream; }
        public boolean waitingOnUpstream() { return upstream != 0; }

        private static Problem waiting(Node node, Link link, List<Problem> failures) {
            var cause = failures.stream().filter(problem -> !problem.waitingOnUpstream()).findFirst().orElse(failures.getFirst());
            return new Problem("mcpl.graph.draft_waiting_upstream", node.id(), link.toPort(), link, null,
                  cause.waitingOnUpstream() ? cause.upstream() : cause.node());
        }
    }

    /** 汇总可展示的节点、自动入口和诊断，允许草稿暂时存在未解决的问题。 */
    public record Preview(List<Node> nodes, Set<Integer> automaticInputs, List<Problem> problems) {}

    public static List<Pin> pins(Node node) {
        if (node.external()) return node.kind() == Kind.INPUT ? List.of(pin(OUT, false, node.externalMedium()))
              : List.of(pin(IN, true, node.externalMedium()));
        if (node.rotaryMode() != null) return List.of(
              pin(RotaryMode.EVAPORATING.input, true, FLUID), pin(RotaryMode.CONDENSING.input, true, CHEMICAL),
              pin(RotaryMode.CONDENSING.output, false, FLUID), pin(RotaryMode.EVAPORATING.output, false, CHEMICAL));
        if (!node.ports().isEmpty()) {
            return node.ports().stream().map(port -> new Pin(port.id(), port.input(), Set.of(port.material().medium()))).toList();
        }
        return switch (node.machine()) {
            case ENRICHING, CRUSHING, SMELTING -> pair(ITEM, ITEM);
            case PUMP, EVAPORATING -> pair(FLUID, FLUID);
            case ACTIVATING, CENTRIFUGING -> pair(CHEMICAL, CHEMICAL);
            case OXIDIZING, PIGMENT_EXTRACTING -> pair(ITEM, CHEMICAL);
            case CRYSTALLIZING -> pair(CHEMICAL, ITEM);
            case SEPARATING -> List.of(pin(IN, true, FLUID), pin(OUT, false, CHEMICAL), pin(SECONDARY, false, CHEMICAL));
            case ROTARY -> throw new IllegalStateException("Missing rotary mode");
            case INFUSING, PIGMENT_MIXING -> pairWithReagent(CHEMICAL, CHEMICAL, CHEMICAL);
            case DISSOLVING -> pairWithReagent(ITEM, CHEMICAL, CHEMICAL);
            case PURIFYING, INJECTING, COMPRESSING, METALLURGIC_INFUSING, PAINTING, NUCLEOSYNTHESIZING
                  -> pairWithReagent(ITEM, CHEMICAL, ITEM);
            case COMBINING -> pairWithReagent(ITEM, ITEM, ITEM);
            case SAWING -> List.of(pin(IN, true, ITEM), pin(OUT, false, ITEM), pin(SECONDARY, false, ITEM));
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
        return new Forward(level, nodes, links, inferred, Set.of(), false).solve().requireComplete();
    }

    public static GraphDefinition compile(Level level, String name, List<Node> nodes, List<Link> links, Set<RelativeSide> energyFaces,
          Set<Integer> inferredPorts, Set<Integer> reconsider) {
        var inferred = new HashSet<>(inferredPorts);
        nodes.stream().filter(node -> node.external() && node.ports().isEmpty()).map(Node::id).forEach(inferred::add);
        var resolved = new Forward(level, nodes, links, inferred, reconsider, false).solve().requireComplete();
        return new GraphDefinition(name, resolved, links, energyFaces, inferred);
    }

    public static Preview preview(Level level, List<Node> nodes, List<Link> links, Set<Integer> inferred, Set<Integer> reconsider) {
        var result = new Forward(level, nodes, links, inferred, reconsider, false).solve();
        return new Preview(result.nodes(), GraphDefinition.automaticInputs(result.nodes(), links, inferred),
              result.problems().values().stream().flatMap(List::stream).toList());
    }

    /** 标记由固定选择或已知上游物料确定的端口物料。 */
    public static Map<Integer, Map<String, GraphMaterial>> knownMaterials(List<Node> nodes, List<Link> links, Set<Integer> inferred) {
        return new MaterialTopology(nodes, links).knownMaterials(inferred, (node, port) -> false);
    }

    /** 一张图的物料传播顺序。只保存结构，进料和库存由每次查询时的观察结果决定。 */
    public static final class MaterialTopology {
        private final List<Node> order;
        private final Map<Integer, List<Link>> incoming;

        public MaterialTopology(List<Node> nodes, List<Link> links) {
            order = GraphDefinition.topologicalOrder(nodes, links);
            incoming = new HashMap<>();
            for (var link : links) incoming.computeIfAbsent(link.to(), ignored -> new ArrayList<>()).add(link);
            incoming.replaceAll((id, inputs) -> List.copyOf(inputs));
        }

        public List<Link> incoming(int id) {
            return incoming.getOrDefault(id, List.of());
        }

        public Map<Integer, Map<String, GraphMaterial>> knownMaterials(Set<Integer> inferred, BiPredicate<Node, Port> observed) {
            var known = HashMap.<Integer, Map<String, GraphMaterial>>newHashMap(order.size());
            for (var node : order) {
                var materials = HashMap.<String, GraphMaterial>newHashMap(node.ports().size());
                known.put(node.id(), materials);
                for (var link : incoming(node.id())) {
                    var supplied = known.get(link.from()).get(link.fromPort());
                    if (supplied != null && matches(node.port(link.toPort()), supplied)) materials.put(link.toPort(), supplied);
                }
                for (var port : node.ports()) {
                    boolean fixed = node.external() ? !inferred.contains(node.id()) : !node.recipe().isEmpty() && node.portEnabled(port.id());
                    if (port.material().known() && (fixed || observed.test(node, port))) {
                        materials.put(port.id(), port.material());
                    }
                }
                for (var port : node.ports()) {
                    if (port.material().known() && !node.external() && !port.input() && hasKnownInputs(node, port, materials)) {
                        materials.put(port.id(), port.material());
                    }
                }
            }
            return known;
        }
    }

    private static boolean hasKnownInputs(Node node, Port output, Map<String, GraphMaterial> known) {
        var mode = node.rotaryMode();
        if (mode != null) return known.containsKey((mode.owns(output.id()) ? mode : mode.opposite()).input);
        // 已有实际输出口时，直接检查同一张节点卡片上的输入口，无需再构造编辑器引脚。
        for (var port : node.ports()) if (port.input() && !known.containsKey(port.id())) return false;
        return true;
    }

    public static GraphDefinition changeInput(Level level, GraphDefinition graph, int id, GraphMaterial material) {
        var nodes = graph.nodes().stream().map(node -> node.id() == id
              ? node.withPorts(List.of(new Port(OUT, false, material)), node.face()) : node).toList();
        var changed = GraphDefinition.downstream(graph.links(), Set.of(id));
        var resolved = new Forward(level, nodes, graph.links(), graph.inferredPorts(), changed, true).solve().requireComplete();
        return new GraphDefinition(graph.name(), resolved, graph.links(), graph.energyFaces(), graph.inferredPorts());
    }

    public static GraphDefinition changeRotaryMode(Level level, GraphDefinition graph, int id, RotaryMode mode) {
        var nodes = graph.nodes().stream().map(node -> node.id() == id ? node.withRotaryMode(mode) : node).toList();
        var changed = GraphDefinition.downstream(graph.links(), Set.of(id));
        var resolved = new Forward(level, nodes, graph.links(), graph.inferredPorts(), changed, true).solve().requireComplete();
        return new GraphDefinition(graph.name(), resolved, graph.links(), graph.energyFaces(), graph.inferredPorts());
    }

    /** 保存一次推断的节点结果和按节点分组的问题，供预览与应用共用。 */
    private record Result(List<Node> nodes, Map<Integer, List<Problem>> problems) {
        List<Node> requireComplete() {
            if (!problems.isEmpty()) throw problems.values().iterator().next().getFirst();
            return nodes;
        }
    }

    /** 用端口布局和实际加工参数区分看起来相同的配方。 */
    private record RecipeLayout(List<Port> ports, Object operation) {}

    /** 按拓扑顺序处理每个节点，并在本次推断内复用配方查询。 */
    private static final class Forward {
        private final Level level;
        private final List<Node> nodes;
        private final List<Node> order;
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
            this.inferred = inferred;
            this.reconsider = reconsider;
            this.runtime = runtime;
            order = GraphDefinition.topologicalOrder(nodes, links);
            nodes.forEach(node -> definitions.put(node.id(), node));
            for (var link : links) {
                GraphDefinition.requireMachineLink(definitions.get(link.from()), definitions.get(link.to()));
                incoming.computeIfAbsent(link.to(), ignored -> new ArrayList<>()).add(link);
                outgoing.computeIfAbsent(link.from(), ignored -> new ArrayList<>()).add(link);
            }
        }

        Result solve() {
            var resolved = new HashMap<Integer, Node>();
            var display = new HashMap<>(definitions);
            var problems = new LinkedHashMap<Integer, List<Problem>>();
            var assigned = new ArrayList<Node>();
            for (var node : nodes) {
                if (node.external() && !node.ports().isEmpty() && !adjustable(node)) assigned.add(node);
            }
            // 按物料流向推断；下游发现不匹配时，只记录问题，不回改上游选择。
            for (var node : order) {
                var issues = new ArrayList<Problem>();
                try {
                    Node current = resolveNode(node, resolved, problems, issues);
                    if (issues.isEmpty()) {
                        if (current.external() && adjustable(node)) {
                            String face = runtime ? current.face() : chooseFace(current, assigned, inferred);
                            current = current.withPorts(current.ports(), face);
                            assigned.add(current);
                        }
                        resolved.put(node.id(), current);
                        display.put(node.id(), current);
                        continue;
                    }
                } catch (Problem issue) {
                    issues.add(issue);
                }
                problems.put(node.id(), issues);
                if (adjustable(node) && node.recipe().isEmpty()
                      && node.kind() != Kind.INPUT) display.put(node.id(), node.withPorts(List.of(), node.face()));
            }
            return new Result(nodes.stream().map(node -> display.get(node.id())).toList(), problems);
        }

        private boolean adjustable(Node node) {
            return node.ports().isEmpty() || node.waitingForMaterial()
                  || reconsider.contains(node.id()) && (!node.external() || inferred.contains(node.id()));
        }

        private Node resolveNode(Node node, Map<Integer, Node> resolved, Map<Integer, List<Problem>> problems, List<Problem> issues) {
            var inputLinks = incoming.getOrDefault(node.id(), List.of());
            if (node.kind() == Kind.INPUT) {
                if (!node.ports().isEmpty()) return node;
                if (outgoing.getOrDefault(node.id(), List.of()).isEmpty()) throw unresolved(node, OUT, List.of());
                return node.withPorts(List.of(pending(pins(node).getFirst())), node.face());
            }
            var materials = new HashMap<String, GraphMaterial>();
            var suppliedLinks = new ArrayList<Link>();
            var enabledInputs = new HashSet<String>();
            var pendingInputs = new HashSet<String>();
            for (var link : inputLinks) if (linkEnabled(link)) enabledInputs.add(link.toPort());
            for (var link : inputLinks) {
                boolean enabled = linkEnabled(link);
                if (!enabled && enabledInputs.contains(link.toPort())) continue;
                var source = resolved.get(link.from());
                if (source == null) {
                    if (enabled) issues.add(Problem.waiting(node, link, problems.get(link.from())));
                    continue;
                }
                var port = source.port(link.fromPort());
                if (!enabled && (port == null || !adjustable(node))) continue;
                if (port == null || port.input()) {
                    issues.add(conflict(node, link, null));
                    continue;
                }
                var target = pins(node).stream().filter(pin -> pin.input() && pin.id().equals(link.toPort())).findFirst().orElse(null);
                if (target == null || !target.media().contains(port.material().medium())) {
                    if (enabled) issues.add(conflict(node, link, port.material().known() ? port.material() : null));
                    continue;
                }
                if (!port.material().known()) {
                    pendingInputs.add(link.toPort());
                    continue;
                }
                var existing = materials.putIfAbsent(link.toPort(), port.material());
                if (existing != null && !existing.equals(port.material())) {
                    if (enabled) issues.add(conflict(node, link, port.material()));
                    continue;
                }
                suppliedLinks.add(link);
                if (!adjustable(node) && !matches(node.port(link.toPort()), port.material())) issues.add(conflict(node, link, port.material()));
            }
            if (!adjustable(node)) return node;
            if (node.kind() == Kind.OUTPUT) {
                if (!issues.isEmpty()) return node;
                var material = materials.get(IN);
                if (pendingInputs.contains(IN)) return node.withPorts(List.of(pending(pins(node).getFirst())), node.face());
                if (material == null) throw unresolved(node, IN, inputLinks);
                if (node.externalMedium() != material.medium()) throw conflict(node, suppliedLinks.getFirst(), material);
                return node.withPorts(List.of(new Port(IN, true, material)), node.face());
            }
            if (node.rotaryMode() != null) return issues.isEmpty() ? rotary(node, materials, inputLinks, suppliedLinks, pendingInputs, issues) : node;
            if (node.recipe().isEmpty()) {
                for (var pin : pins(node)) {
                    if (pin.input() && !materials.containsKey(pin.id()) && !enabledInputs.contains(pin.id())) {
                        var wires = inputLinks.stream().filter(link -> link.toPort().equals(pin.id())).toList();
                        issues.add(unresolved(node, pin.id(), wires));
                    }
                }
            }
            if (materials.isEmpty() && !issues.isEmpty()) return node;
            if (node.recipe().isEmpty() && !pendingInputs.isEmpty()) {
                if (!materials.isEmpty()) matchingPorts(node, choices(node), materials, suppliedLinks, issues, true);
                return node.withPorts(pins(node.withPorts(List.of(), "")).stream()
                      .map(pin -> {
                          var material = pin.input() && !pendingInputs.contains(pin.id()) ? materials.get(pin.id()) : null;
                          return preservePolicy(node, material == null ? pending(pin) : new Port(pin.id(), true, material));
                      }).toList(), "");
            }
            return node.withPorts(matchingPorts(node, choices(node), materials, suppliedLinks, issues, false), "");
        }

        private boolean linkEnabled(Link link) {
            return definitions.get(link.from()).portEnabled(link.fromPort()) && definitions.get(link.to()).portEnabled(link.toPort());
        }

        private Node rotary(Node node, Map<String, GraphMaterial> materials, List<Link> inputLinks, List<Link> suppliedLinks,
              Set<String> pendingInputs, List<Problem> issues) {
            var active = node.rotaryMode();
            var ports = new ArrayList<>(rotaryPorts(node, active, materials, suppliedLinks, pendingInputs, issues));
            var inactive = active.opposite();
            if (inputLinks.stream().anyMatch(link -> inactive.owns(link.toPort()))
                  || outgoing.getOrDefault(node.id(), List.of()).stream().anyMatch(link -> inactive.owns(link.fromPort()))) {
                ports.addAll(rotaryPorts(node.withRecipe(""), inactive, materials, suppliedLinks, pendingInputs, issues));
            }
            return node.withPorts(ports, "");
        }

        private List<Port> rotaryPorts(Node original, RotaryMode mode, Map<String, GraphMaterial> materials, List<Link> suppliedLinks,
              Set<String> pendingInputs, List<Problem> issues) {
            var node = original.withRotaryMode(mode);
            if (node.recipe().isEmpty() && (pendingInputs.contains(mode.input) || !materials.containsKey(mode.input))) {
                return pins(node).stream().filter(pin -> mode.owns(pin.id())).map(GraphDraft::pending).toList();
            }
            var options = choices(node).stream().filter(choice -> choice.ports().getFirst().id().equals(mode.input)).toList();
            var wires = suppliedLinks.stream().filter(link -> mode.owns(link.toPort())).toList();
            if (materials.containsKey(mode.input)) return matchingPorts(node, options, materials, wires, issues, false);
            // 未连线的方向仍保留储罐布局，图内连线无法向该方向供料。
            var known = node.port(mode.input);
            var previousOutput = node.port(mode.opposite().output);
            var preferred = known == null ? previousOutput : known;
            return options.stream().filter(choice -> preferred != null && matches(choice.ports().getFirst(), preferred.material())).findFirst()
                  .or(() -> options.stream().findFirst()).orElseThrow(() -> unresolved(node, mode.input, wires)).ports();
        }

        private List<Port> matchingPorts(Node node, List<GraphRecipes.Choice> options, Map<String, GraphMaterial> materials,
              List<Link> suppliedLinks, List<Problem> issues, boolean awaitInputs) {
            boolean incompatible = false;
            for (var link : suppliedLinks) {
                var material = materials.get(link.toPort());
                if (options.stream().noneMatch(choice -> matches(find(choice.ports(), link.toPort()), material))) {
                    issues.add(conflict(node, link, material));
                    incompatible = true;
                }
            }
            if (incompatible) return List.of();
            // 逐口诊断之后再求候选配方的交集，确保机器的所有已知输入能用于同一配方。
            var matching = options;
            for (var link : suppliedLinks) {
                matching = matching.stream().filter(choice -> matches(find(choice.ports(), link.toPort()), materials.get(link.toPort()))).toList();
                if (matching.isEmpty()) throw new Problem("mcpl.graph.draft_recipe_combination", node.id());
            }
            if (awaitInputs || !issues.isEmpty()) return List.of();
            var complete = matching.stream().filter(choice -> choice.ports().stream().filter(Port::input).allMatch(port ->
                  materials.containsKey(port.id()) || !node.recipe().isEmpty() && matches(node.port(port.id()), port.material()))).toList();
            if (complete.isEmpty()) throw new Problem("mcpl.graph.draft_need_material", node.id());
            var layouts = new HashSet<RecipeLayout>();
            List<Port> selected = null;
            for (var choice : complete) {
                var candidate = node.withPorts(choice.ports(), "").withRecipe(choice.id());
                Object operation = GraphRecipes.operationIdentity(level, candidate);
                if (operation == null) continue;
                layouts.add(new RecipeLayout(choice.ports(), operation));
                selected = choice.ports();
                if (layouts.size() > 1) throw new Problem("mcpl.graph.draft_ambiguous_recipe", node.id());
            }
            if (selected == null) throw new Problem("mcpl.graph.draft_conflict", node.id());
            return selected.stream().map(port -> preservePolicy(node, port)).toList();
        }

        private List<GraphRecipes.Choice> choices(Node node) {
            if (node.recipe().isEmpty()) return recipes.computeIfAbsent(node.machine(), machine -> GraphRecipes.choices(level, machine));
            if (node.machine() == Machine.PUMP) {
                return recipes.computeIfAbsent(node.machine(), machine -> GraphRecipes.choices(level, machine)).stream()
                      .filter(option -> option.id().equals(node.recipe())).toList();
            }
            var holder = GraphRecipes.holder(level, node.machine(), ResourceLocation.parse(node.recipe()));
            return holder == null ? List.of() : GraphRecipes.choices(node.machine(), holder);
        }

        private Problem unresolved(Node node, String port, List<Link> wires) {
            var wire = wires.isEmpty() ? null : wires.getFirst();
            String key = wire != null ? "mcpl.graph.draft_need_material"
                  : node.external() ? "mcpl.graph.draft_unconnected_port" : "mcpl.graph.draft_missing_input";
            return new Problem(key, node.id(), port, wire, null, 0);
        }
    }

    private static Port pending(Pin pin) {
        return new Port(pin.id(), pin.input(), new GraphMaterial(pin.media().iterator().next(), null));
    }

    private static boolean matches(Port port, GraphMaterial material) {
        return port != null && port.input() && port.material().equals(material);
    }

    private static Port preservePolicy(Node node, Port port) {
        var old = node.port(port.id());
        return old != null && old.input() == port.input() && (old.discard() || old.overflow())
              ? new Port(port.id(), port.input(), port.material(), old.discard(), old.overflow()) : port;
    }

    private static Problem conflict(Node node, Link link, GraphMaterial material) {
        return new Problem("mcpl.graph.draft_conflict", node.id(), link.toPort(), link, material, 0);
    }

    private static Port find(List<Port> ports, String id) {
        return ports.stream().filter(port -> id.equals(port.id())).findFirst().orElse(null);
    }

    private static String chooseFace(Node node, List<Node> assigned, Set<Integer> inferred) {
        if (!node.face().isEmpty() && faceAvailable(node, assigned, inferred, node.face())) return node.face();
        String sharedFace = "";
        for (var side : RelativeSide.values()) {
            String face = side.getSerializedName();
            if (!faceAvailable(node, assigned, inferred, face)) continue;
            if (assigned.stream().noneMatch(other -> face.equals(other.face()) && other.externalMedium() == node.externalMedium())) return face;
            if (sharedFace.isEmpty()) sharedFace = face;
        }
        if (!sharedFace.isEmpty()) return sharedFace;
        throw new Problem("mcpl.graph.draft_no_face", node.id());
    }

    private static boolean faceAvailable(Node node, List<Node> assigned, Set<Integer> inferred, String face) {
        return assigned.stream().filter(other -> face.equals(other.face()))
              .allMatch(other -> GraphDefinition.canShareFace(node, inferred.contains(node.id()), other, inferred.contains(other.id())));
    }
}
