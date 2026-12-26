package cn.mcpl.graph;

import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.integration.mekanism.MekChemicals;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import mekanism.api.RelativeSide;
import mekanism.common.recipe.IMekanismRecipeTypeProvider;
import mekanism.common.recipe.MekanismRecipeType;
import mekanism.common.tile.machine.TileEntityChemicalCrystallizer;
import mekanism.common.tile.machine.TileEntityChemicalDissolutionChamber;
import mekanism.common.tile.machine.TileEntityChemicalOxidizer;
import mekanism.common.tile.machine.TileEntityCombiner;
import mekanism.common.tile.machine.TileEntityMetallurgicInfuser;
import mekanism.common.tile.machine.TileEntityPaintingMachine;
import mekanism.common.tile.machine.TileEntityPigmentExtractor;
import mekanism.common.tile.machine.TileEntityPrecisionSawmill;
import mekanism.common.tile.prefab.TileEntityAdvancedElectricMachine;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/** 产线的结构配置，记录节点、连线、供电面和自动选料端口，并校验图的约束。 */
public record GraphDefinition(String name, List<Node> nodes, List<Link> links, Set<RelativeSide> energyFaces,
                              Set<Integer> inferredPorts) {
    private static final Set<RelativeSide> ALL_ENERGY_FACES = Set.copyOf(EnumSet.allOf(RelativeSide.class));
    public static final GraphDefinition EMPTY = new GraphDefinition("", List.of(), List.of());
    public static final int MAX_PORTS = 8;
    public static final int MAX_NODES = 24;
    public static final int MAX_LINKS = 48;
    public static final String IN = "input";
    public static final String OUT = "output";

    /** 区分对外入口、机器节点与对外出口。 */
    public enum Kind { INPUT, MACHINE, OUTPUT }

    /** 指定回旋式转换机当前启用的一对输入与输出端口。 */
    public enum RotaryMode {
        EVAPORATING("fluid_input", Medium.FLUID, "chemical_output", Medium.CHEMICAL),
        CONDENSING("chemical_input", Medium.CHEMICAL, "fluid_output", Medium.FLUID);

        public final String input;
        public final Medium inputMedium;
        public final String output;
        public final Medium outputMedium;

        RotaryMode(String input, Medium inputMedium, String output, Medium outputMedium) {
            this.input = input;
            this.inputMedium = inputMedium;
            this.output = output;
            this.outputMedium = outputMedium;
        }

        public RotaryMode opposite() { return this == EVAPORATING ? CONDENSING : EVAPORATING; }
        public boolean owns(String port) { return input.equals(port) || output.equals(port); }
    }

    /** 结算和产能估算共用的加工方式。物品专用运行时与蒸馏塔保留独立状态。 */
    public enum ProcessingModel { ITEM, IMMEDIATE, TIMED, RECIPE_TIMED, PUMP, SOLAR, TOWER }

    /** 将产线工序对应到可安装的设备种类。 */
    public enum Machine {
        ENRICHING(Type.ENRICHER, () -> MekanismRecipeType.ENRICHING, ProcessingModel.ITEM),
        PUMP(Type.PUMP, () -> null, ProcessingModel.PUMP),
        EVAPORATING(null, () -> MekanismRecipeType.EVAPORATING, ProcessingModel.TOWER),
        SEPARATING(Type.SEPARATOR, () -> MekanismRecipeType.SEPARATING, ProcessingModel.IMMEDIATE),
        ROTARY(Type.ROTARY, () -> MekanismRecipeType.ROTARY, ProcessingModel.IMMEDIATE),
        ACTIVATING(Type.ACTIVATOR, () -> MekanismRecipeType.ACTIVATING, ProcessingModel.SOLAR),
        INFUSING(Type.INFUSER, () -> MekanismRecipeType.CHEMICAL_INFUSING, ProcessingModel.IMMEDIATE),
        OXIDIZING(Type.OXIDIZER, () -> MekanismRecipeType.OXIDIZING, ProcessingModel.TIMED, TileEntityChemicalOxidizer.BASE_TICKS_REQUIRED),
        DISSOLVING(Type.DISSOLUTION, () -> MekanismRecipeType.DISSOLUTION, ProcessingModel.TIMED, TileEntityChemicalDissolutionChamber.BASE_TICKS_REQUIRED),
        CENTRIFUGING(Type.CENTRIFUGE, () -> MekanismRecipeType.CENTRIFUGING, ProcessingModel.IMMEDIATE),
        CRUSHING(Type.CRUSHER, () -> MekanismRecipeType.CRUSHING, ProcessingModel.ITEM),
        REACTING(Type.REACTION_CHAMBER, () -> MekanismRecipeType.REACTION, ProcessingModel.RECIPE_TIMED),
        PURIFYING(Type.PURIFIER, () -> MekanismRecipeType.PURIFYING, ProcessingModel.TIMED, TileEntityAdvancedElectricMachine.BASE_TICKS_REQUIRED),
        INJECTING(Type.INJECTOR, () -> MekanismRecipeType.INJECTING, ProcessingModel.TIMED, TileEntityAdvancedElectricMachine.BASE_TICKS_REQUIRED),
        WASHING(Type.WASHER, () -> MekanismRecipeType.WASHING, ProcessingModel.IMMEDIATE),
        CRYSTALLIZING(Type.CRYSTALLIZER, () -> MekanismRecipeType.CRYSTALLIZING, ProcessingModel.TIMED, TileEntityChemicalCrystallizer.BASE_TICKS_REQUIRED),
        SMELTING(Type.SMELTER, () -> MekanismRecipeType.SMELTING, ProcessingModel.ITEM),
        COMPRESSING(Type.COMPRESSOR, () -> MekanismRecipeType.COMPRESSING, ProcessingModel.TIMED, TileEntityAdvancedElectricMachine.BASE_TICKS_REQUIRED),
        METALLURGIC_INFUSING(Type.METALLURGIC_INFUSER, () -> MekanismRecipeType.METALLURGIC_INFUSING, ProcessingModel.TIMED, TileEntityMetallurgicInfuser.BASE_TICKS_REQUIRED),
        COMBINING(Type.COMBINER, () -> MekanismRecipeType.COMBINING, ProcessingModel.TIMED, TileEntityCombiner.BASE_TICKS_REQUIRED),
        SAWING(Type.SAWMILL, () -> MekanismRecipeType.SAWING, ProcessingModel.TIMED, TileEntityPrecisionSawmill.BASE_TICKS_REQUIRED),
        PIGMENT_EXTRACTING(Type.PIGMENT_EXTRACTOR, () -> MekanismRecipeType.PIGMENT_EXTRACTING, ProcessingModel.TIMED, TileEntityPigmentExtractor.BASE_TICKS_REQUIRED),
        PIGMENT_MIXING(Type.PIGMENT_MIXER, () -> MekanismRecipeType.PIGMENT_MIXING, ProcessingModel.IMMEDIATE),
        PAINTING(Type.PAINTER, () -> MekanismRecipeType.PAINTING, ProcessingModel.TIMED, TileEntityPaintingMachine.BASE_TICKS_REQUIRED),
        NUCLEOSYNTHESIZING(Type.NUCLEOSYNTHESIZER, () -> MekanismRecipeType.NUCLEOSYNTHESIZING, ProcessingModel.RECIPE_TIMED);

        private final Type device;
        private final ProcessingModel model;
        private final Supplier<IMekanismRecipeTypeProvider<?, ?, ?>> recipes;
        private final int fixedTicks;

        Machine(Type device, Supplier<IMekanismRecipeTypeProvider<?, ?, ?>> recipes, ProcessingModel model) { this(device, recipes, model, 0); }

        Machine(Type device, Supplier<IMekanismRecipeTypeProvider<?, ?, ?>> recipes, ProcessingModel model, int fixedTicks) {
            if ((model == ProcessingModel.TIMED) != (fixedTicks > 0)) throw new IllegalArgumentException(name());
            this.device = device;
            this.model = model;
            this.recipes = recipes;
            this.fixedTicks = fixedTicks;
        }

        // 延迟访问 Mek 注册表，配方本身仍由当前世界读取。泵的转换工况没有配方注册项。
        @Nullable IMekanismRecipeTypeProvider<?, ?, ?> recipeProvider() { return recipes.get(); }
        public Type device() { return device; }
        public ProcessingModel model() { return model; }
        public boolean itemProcessor() { return model == ProcessingModel.ITEM; }

        /** 周期型设备按本次解析的配方或原机常量计时，不缓存世界中的配方实例。 */
        public int basePeriod(GraphRecipes.Operation operation) {
            return switch (model) {
                case TIMED -> fixedTicks;
                case RECIPE_TIMED -> operation.duration();
                default -> throw new IllegalStateException("No timed recipe for " + this);
            };
        }
    }

    /** 定义一个端口的方向、物料以及丢弃或溢出处理策略。 */
    public record Port(String id, boolean input, GraphMaterial material, boolean discard, boolean overflow) {
        static final Codec<Port> CODEC = RecordCodecBuilder.create(builder -> builder.group(
              Codec.STRING.fieldOf("id").forGetter(Port::id),
              Codec.BOOL.fieldOf("input").forGetter(Port::input),
              GraphMaterial.CODEC.fieldOf("type").forGetter(Port::material),
              Codec.BOOL.optionalFieldOf("discard", false).forGetter(Port::discard),
              Codec.BOOL.optionalFieldOf("overflow", false).forGetter(Port::overflow)
        ).apply(builder, Port::new));

        public Port(String id, boolean input, GraphMaterial material) { this(id, input, material, false); }
        public Port(String id, boolean input, GraphMaterial material, boolean discard) { this(id, input, material, discard, false); }

        public Port {
            if (id.isEmpty() || id.length() > 24 || !id.matches("[a-z_]+")) throw new IllegalArgumentException("Invalid port ID");
            material.validate();
            if (discard && overflow || (discard || overflow) && (input || material.medium() == Medium.CHEMICAL
                  && !MekChemicals.canDiscard(new mekanism.api.chemical.ChemicalStack(material.chemical(), 1)))) {
                throw new IllegalArgumentException("Cannot discard material at port " + id);
            }
        }
    }

    /** 记录节点的稳定 ID、画布位置和所选设备、配方或外部端口设置。 */
    public record Node(int id, Kind kind, List<Port> ports, String recipe, String face, int x, int y, @Nullable Machine machine,
                       @Nullable Medium externalMedium, @Nullable RotaryMode rotaryMode, int powerPriority) {
        public Node(int id, Kind kind, List<Port> ports, String recipe, String face, int x, int y, @Nullable Machine machine,
                    @Nullable Medium externalMedium, @Nullable RotaryMode rotaryMode) {
            this(id, kind, ports, recipe, face, x, y, machine, externalMedium, rotaryMode, 0);
        }

        public Node withPowerPriority(int value) {
            return new Node(id, kind, ports, recipe, face, x, y, machine, externalMedium, rotaryMode, value);
        }

        static final Codec<Node> CODEC = RecordCodecBuilder.create(builder -> builder.group(
              Codec.intRange(1, 65_535).fieldOf("id").forGetter(Node::id),
              Codec.STRING.xmap(Kind::valueOf, Kind::name).fieldOf("kind").forGetter(Node::kind),
              Port.CODEC.listOf(0, 8).fieldOf("ports").forGetter(Node::ports),
              Codec.STRING.optionalFieldOf("recipe", "").forGetter(Node::recipe),
              Codec.STRING.optionalFieldOf("face", "").forGetter(Node::face),
              Codec.intRange(0, 4096).fieldOf("x").forGetter(Node::x),
              Codec.intRange(0, 4096).fieldOf("y").forGetter(Node::y),
              Codec.STRING.xmap(Machine::valueOf, Machine::name).optionalFieldOf("machine").forGetter(node -> Optional.ofNullable(node.machine())),
              Codec.STRING.xmap(Medium::valueOf, Medium::name).optionalFieldOf("medium").forGetter(node -> Optional.ofNullable(node.externalMedium())),
              Codec.STRING.xmap(RotaryMode::valueOf, RotaryMode::name).optionalFieldOf("rotary_mode").forGetter(node -> Optional.ofNullable(node.rotaryMode())),
              Link.PRIORITY_CODEC.optionalFieldOf("power_priority", 0).forGetter(Node::powerPriority)
        ).apply(builder, (id, kind, ports, recipe, face, x, y, machine, medium, mode, priority) ->
              new Node(id, kind, ports, recipe, face, x, y, machine.orElse(null), medium.orElse(null), mode.orElse(null), priority)));

        public Node {
            if (powerPriority < Link.MIN_PRIORITY || powerPriority > Link.MAX_PRIORITY || kind != Kind.MACHINE && powerPriority != 0) {
                throw new IllegalArgumentException("Invalid machine power priority");
            }
            if ((kind == Kind.MACHINE) != (machine != null)) throw new IllegalArgumentException("Select a machine type only for machine nodes");
            if ((kind != Kind.MACHINE) != (externalMedium != null)) throw new IllegalArgumentException("Select a medium for external nodes");
            if ((machine == Machine.ROTARY) != (rotaryMode != null)) throw new IllegalArgumentException("Select a direction for rotary nodes");
            ports = List.copyOf(ports);
            if (externalMedium != null && ports.stream().anyMatch(port -> port.material().medium() != externalMedium)) {
                throw new IllegalArgumentException("The material must use the external port's medium");
            }
        }

        public static Node external(int id, Kind kind, Medium medium, String face, int x, int y) {
            return new Node(id, kind, List.of(), "", face, x, y, null, medium, null);
        }

        public Node(int id, Kind kind, List<Port> ports, String recipe, String face, int x, int y, @Nullable Machine machine) {
            this(id, kind, ports, recipe, face, x, y, machine,
                  kind == Kind.MACHINE ? null : ports.isEmpty() ? Medium.ITEM : ports.getFirst().material().medium(),
                  machine == Machine.ROTARY ? RotaryMode.EVAPORATING : null);
        }

        public Node(int id, Kind kind, String input, String output, String recipe, String face, int x, int y) {
            this(id, kind, itemPorts(input, output), recipe, face, x, y);
        }

        public Node(int id, Kind kind, String input, String output, String recipe, String face, int x, int y, Machine machine) {
            this(id, kind, itemPorts(input, output), recipe, face, x, y, machine);
        }

        public Node(int id, Kind kind, List<Port> ports, String recipe, String face, int x, int y) {
            this(id, kind, ports, recipe, face, x, y, null);
        }

        private static List<Port> itemPorts(String input, String output) {
            var ports = new ArrayList<Port>(2);
            if (!input.isEmpty()) ports.add(new Port(IN, true, new GraphMaterial(Medium.ITEM, ResourceLocation.parse(input))));
            if (!output.isEmpty()) ports.add(new Port(OUT, false, new GraphMaterial(Medium.ITEM, ResourceLocation.parse(output))));
            return ports;
        }

        public Port port(String key) { return ports.stream().filter(port -> port.id().equals(key)).findFirst().orElse(null); }
        public boolean waitingForMaterial() { return ports.stream().anyMatch(port -> portEnabled(port.id()) && !port.material().known()); }
        public boolean external() { return kind != Kind.MACHINE; }
        public Port externalPort() { return ports.getFirst(); }
        public ItemStack inputItem() { return item(IN); }
        public ItemStack outputItem() { return item(OUT); }

        public Node withRecipe(String id) { return new Node(this.id, kind, ports, id, face, x, y, machine, externalMedium, rotaryMode, powerPriority); }
        public Node withPorts(List<Port> ports, String face) { return new Node(id, kind, ports, recipe, face, x, y, machine, externalMedium, rotaryMode, powerPriority); }
        public Node withPosition(int x, int y) { return new Node(id, kind, ports, recipe, face, x, y, machine, externalMedium, rotaryMode, powerPriority); }
        public Node withRotaryMode(RotaryMode mode) { return new Node(id, kind, ports, recipe, face, x, y, machine, externalMedium, mode, powerPriority); }
        public boolean portEnabled(String key) { return rotaryMode == null || rotaryMode.owns(key); }
        public String processingInput() { return rotaryMode == null ? IN : rotaryMode.input; }
        public String processingOutput() { return rotaryMode == null ? OUT : rotaryMode.output; }
        public int portSelection(Port port) { return id << 4 | ports.indexOf(port); }
        private ItemStack item(String key) { Port port = port(key); return port == null ? ItemStack.EMPTY : port.material().item(); }
        public RelativeSide side() {
            return relativeSide(face);
        }
    }

    /** 表示两个端口之间的一条有向连线及其物流优先级。 */
    public record Link(int from, String fromPort, int to, String toPort, int priority) {
        public static final int MIN_PRIORITY = -999;
        public static final int MAX_PRIORITY = 999;
        private static final Codec<Integer> PRIORITY_CODEC = Codec.of(Codec.INT,
              Codec.doubleRange(MIN_PRIORITY, MAX_PRIORITY).comapFlatMap(value -> value == Math.rint(value)
                    ? DataResult.success(value.intValue()) : DataResult.error(() -> "Link priority must be an integer"), Integer::doubleValue));
        static final Codec<Link> CODEC = RecordCodecBuilder.create(builder -> builder.group(
              Codec.intRange(1, 65_535).fieldOf("from").forGetter(Link::from),
              Codec.STRING.fieldOf("from_port").forGetter(Link::fromPort),
              Codec.intRange(1, 65_535).fieldOf("to").forGetter(Link::to),
              Codec.STRING.fieldOf("to_port").forGetter(Link::toPort),
              PRIORITY_CODEC.optionalFieldOf("priority", 0).forGetter(Link::priority)
        ).apply(builder, Link::new));

        public Link {
            if (priority < MIN_PRIORITY || priority > MAX_PRIORITY) throw new IllegalArgumentException("Link priority out of range");
        }

        public Link(int from, String fromPort, int to, String toPort) { this(from, fromPort, to, toPort, 0); }
        public Link(int from, int to) { this(from, OUT, to, IN, 0); }

        public Link withPriority(int priority) { return new Link(from, fromPort, to, toPort, priority); }

        public boolean sameEndpoints(Link other) {
            return from == other.from && to == other.to && fromPort.equals(other.fromPort) && toPort.equals(other.toPort);
        }
    }

    public static final Codec<GraphDefinition> CODEC = RecordCodecBuilder.create(builder -> builder.group(
          Codec.STRING.fieldOf("name").forGetter(GraphDefinition::name),
          Node.CODEC.listOf(0, MAX_NODES).fieldOf("nodes").forGetter(GraphDefinition::nodes),
          Link.CODEC.listOf(0, MAX_LINKS).fieldOf("links").forGetter(GraphDefinition::links),
          RelativeSide.CODEC.listOf(1, RelativeSide.values().length).fieldOf("energy_faces").forGetter(GraphDefinition::orderedEnergyFaces),
          Codec.intRange(1, 65_535).listOf(0, MAX_PORTS).optionalFieldOf("inferred_ports")
                .forGetter(graph -> Optional.of(graph.inferredPorts().stream().sorted().toList()))
    ).apply(builder, (name, nodes, links, faces, inferred) ->
          new GraphDefinition(name, nodes, links, Set.copyOf(faces), inferred.map(Set::copyOf).orElseGet(Set::of))));

    public GraphDefinition(String name, List<Node> nodes, List<Link> links, Set<RelativeSide> energyFaces) {
        this(name, nodes, links, energyFaces, Set.of());
    }

    public GraphDefinition(String name, List<Node> nodes, List<Link> links) { this(name, nodes, links, ALL_ENERGY_FACES); }

    public GraphDefinition {
        nodes = List.copyOf(nodes);
        links = List.copyOf(links);
        energyFaces = Set.copyOf(energyFaces);
        inferredPorts = Set.copyOf(inferredPorts);
        if (energyFaces.isEmpty()) throw new IllegalArgumentException("Select at least one power face");
        if (name.length() > 64 || nodes.size() > MAX_NODES || links.size() > MAX_LINKS) throw new IllegalArgumentException("Invalid graph size");
        validate(nodes, links, inferredPorts);
        if (!nodes.stream().filter(Node::external).map(Node::id).collect(java.util.stream.Collectors.toSet()).containsAll(inferredPorts)) {
            throw new IllegalArgumentException("An inferred port must belong to an external node");
        }
    }

    public Set<Integer> automaticInputs() { return automaticInputs(nodes, links, inferredPorts); }

    public static Set<Integer> automaticInputs(List<Node> nodes, List<Link> links, Set<Integer> inferred) {
        var connected = new HashSet<Integer>();
        for (var link : links) connected.add(link.from());
        var roots = new HashSet<Integer>();
        for (var node : nodes) {
            if (node.kind() == Kind.INPUT && inferred.contains(node.id()) && connected.contains(node.id())
                  && node.port(OUT) != null) roots.add(node.id());
        }
        return roots;
    }

    public boolean automaticPort(int id) {
        return inferredPorts.contains(id) && downstream(links, automaticInputs()).contains(id);
    }

    public boolean linkEnabled(Link link) {
        return nodes.stream().allMatch(node -> (node.id() != link.from() || node.portEnabled(link.fromPort()))
              && (node.id() != link.to() || node.portEnabled(link.toPort())));
    }

    public static Set<Integer> downstream(List<Link> links, Set<Integer> roots) {
        var affected = new HashSet<>(roots);
        var pending = new ArrayDeque<>(roots);
        while (!pending.isEmpty()) {
            int id = pending.removeFirst();
            for (var link : links) if (link.from() == id && affected.add(link.to())) pending.addLast(link.to());
        }
        return affected;
    }

    private static void validate(List<Node> nodes, List<Link> links, Set<Integer> inferredPorts) {
        Map<Integer, Node> byId = new HashMap<>();
        var faces = new EnumMap<RelativeSide, List<Node>>(RelativeSide.class);
        int external = 0;
        for (Node node : nodes) {
            if (node.id() < 1 || node.id() > 65_535 || byId.putIfAbsent(node.id(), node) != null
                  || node.x() < 0 || node.x() > 4096 || node.y() < 0 || node.y() > 4096) throw new IllegalArgumentException("Invalid node");
            validatePorts(node);
            if (node.waitingForMaterial() && (node.external() ? !inferredPorts.contains(node.id()) : !node.recipe().isEmpty())) {
                throw new IllegalArgumentException("Unspecified material at a fixed node " + node.id());
            }
            if (node.external()) {
                external++;
                var bindings = faces.computeIfAbsent(node.side(), side -> new ArrayList<>());
                if (bindings.stream().anyMatch(other -> !canShareFace(node, inferredPorts.contains(node.id()), other, inferredPorts.contains(other.id())))) {
                    throw new IllegalArgumentException("Conflicting " + node.externalMedium() + " ports on " + node.face());
                }
                bindings.add(node);
            }
        }
        if (external > MAX_PORTS) throw new IllegalArgumentException("Too many external ports");
        var seen = new HashSet<Link>();
        for (Link link : links) {
            Node from = byId.get(link.from()), to = byId.get(link.to());
            if (from != null && to != null) requireMachineLink(from, to);
            if (from == null || to == null || from == to || !seen.add(link.withPriority(0)) || !validLink(from, to, link)) {
                throw new IllegalArgumentException("Invalid link " + link.from() + "/" + link.fromPort() + " → " + link.to() + "/" + link.toPort());
            }
        }
        topologicalOrder(nodes, links);
    }

    static void requireMachineLink(Node from, Node to) {
        if (from.external() && to.external()) throw new GraphDraft.Problem("mcpl.graph.draft_port_to_port", to.id());
    }

    private static boolean validLink(Node from, Node to, Link link) {
        Port out = from.port(link.fromPort()), in = to.port(link.toPort());
        if (out != null && in != null && !out.input() && in.input() && out.material().medium() == in.material().medium()
              && (!out.material().known() || !in.material().known() || out.material().equals(in.material()))) return true;
        if (from.portEnabled(link.fromPort()) && to.portEnabled(link.toPort())) return false;
        return GraphDraft.pins(from).stream().anyMatch(source -> !source.input() && source.id().equals(link.fromPort())
              && GraphDraft.pins(to).stream().anyMatch(target -> target.input() && target.id().equals(link.toPort())
                    && source.media().stream().anyMatch(target.media()::contains)));
    }

    /** 上游排在下游之前，逆序遍历可在处理共享节点前收齐所有下游需求。 */
    public List<Node> topologicalOrder() { return topologicalOrder(nodes, links); }

    static List<Node> topologicalOrder(List<Node> nodes, List<Link> links) {
        var byId = new HashMap<Integer, Node>();
        var incoming = new HashMap<Integer, Integer>();
        for (var node : nodes) {
            if (byId.putIfAbsent(node.id(), node) != null) throw new IllegalArgumentException("Duplicate node");
            incoming.put(node.id(), 0);
        }
        for (var link : links) {
            if (!byId.containsKey(link.from()) || !byId.containsKey(link.to())) throw new IllegalArgumentException("Missing link endpoint");
            incoming.merge(link.to(), 1, Integer::sum);
        }
        var ready = new ArrayDeque<Integer>();
        for (var node : nodes) if (incoming.get(node.id()) == 0) ready.addLast(node.id());
        var order = new ArrayList<Node>(nodes.size());
        while (!ready.isEmpty()) {
            int current = ready.removeFirst();
            order.add(byId.get(current));
            for (var link : links) if (link.from() == current && incoming.merge(link.to(), -1, Integer::sum) == 0) ready.addLast(link.to());
        }
        if (order.size() != nodes.size()) throw new IllegalArgumentException("Production graph contains a cycle");
        return order;
    }

    public static boolean canShareFace(Node node, boolean automatic, Node binding, boolean bindingAutomatic) {
        if (node.externalMedium() != binding.externalMedium() || node.kind() != binding.kind()) return true;
        if (node.kind() == Kind.INPUT && automatic && bindingAutomatic) return false;
        if (automatic || bindingAutomatic || node.ports().isEmpty() || binding.ports().isEmpty()) return true;
        var material = node.externalPort().material();
        var other = binding.externalPort().material();
        return !material.known() || !other.known() || !material.equals(other);
    }

    private static void validatePorts(Node node) {
        var ids = new HashSet<String>();
        if (node.ports().size() > 8 || node.ports().stream().anyMatch(port -> !ids.add(port.id()))) {
            throw new IllegalArgumentException("Duplicate or excessive ports at node " + node.id());
        }
        if (node.external()) {
            boolean outputNode = node.kind() == Kind.OUTPUT;
            if (node.ports().size() != 1 || node.externalPort().input() != outputNode || node.externalPort().discard() || node.externalPort().overflow()
                  || !node.externalPort().id().equals(outputNode ? IN : OUT) || !node.recipe().isEmpty()) {
                throw new IllegalArgumentException("Invalid external node " + node.id());
            }
        } else if (!validMachinePorts(node) || !node.recipe().isEmpty() && ResourceLocation.tryParse(node.recipe()) == null || !node.face().isEmpty()) {
            throw new IllegalArgumentException("Invalid machine node " + node.id());
        }
    }

    private static boolean validMachinePorts(Node node) {
        if (node.rotaryMode() != null) {
            var mode = node.rotaryMode();
            return matchesPort(node.port(mode.input), true, mode.inputMedium)
                  && matchesPort(node.port(mode.output), false, mode.outputMedium)
                  && node.ports().stream().allMatch(port -> !port.discard() && !port.overflow()
                        && java.util.Arrays.stream(RotaryMode.values()).anyMatch(direction ->
                              port.input() ? port.id().equals(direction.input) && port.material().medium() == direction.inputMedium
                                    : port.id().equals(direction.output) && port.material().medium() == direction.outputMedium));
        }
        Port input = node.port(IN), output = node.port(OUT);
        if (node.machine() == Machine.SAWING) {
            var secondary = node.port(GraphRecipes.SECONDARY);
            int outputs = (output == null ? 0 : 1) + (secondary == null ? 0 : 1);
            return matchesPort(input, true, Medium.ITEM) && outputs > 0 && node.ports().size() == 1 + outputs
                  && (output == null || matchesPort(output, false, Medium.ITEM))
                  && (secondary == null || matchesPort(secondary, false, Medium.ITEM))
                  && (outputs == 2 || node.ports().stream().noneMatch(port -> port.discard() || port.overflow()))
                  && node.ports().stream().anyMatch(port -> !port.input() && !port.discard());
        }
        if (node.machine() == Machine.REACTING) {
            var fluid = node.port(GraphRecipes.FLUID_IN);
            var chemical = node.port(GraphRecipes.SECOND_IN);
            var secondary = node.port(GraphRecipes.SECONDARY);
            int outputs = (output == null ? 0 : 1) + (secondary == null ? 0 : 1);
            return matchesPort(input, true, Medium.ITEM) && matchesPort(fluid, true, Medium.FLUID)
                  && matchesPort(chemical, true, Medium.CHEMICAL) && outputs > 0 && node.ports().size() == 3 + outputs
                  && (output == null || matchesPort(output, false, Medium.ITEM))
                  && (secondary == null || matchesPort(secondary, false, Medium.CHEMICAL))
                  && (outputs == 2 || node.ports().stream().noneMatch(port -> port.discard() || port.overflow()))
                  && node.ports().stream().anyMatch(port -> !port.input() && !port.discard());
        }
        if (input == null || output == null || !input.input() || output.input()
              || (output.discard() || output.overflow()) && node.machine() != Machine.SEPARATING) return false;
        var in = input.material().medium();
        var out = output.material().medium();
        if (node.machine() == Machine.SEPARATING) {
            var secondary = node.port(GraphRecipes.SECONDARY);
            return node.ports().size() == 3 && in == Medium.FLUID && out == Medium.CHEMICAL
                  && secondary != null && !secondary.input() && secondary.material().medium() == Medium.CHEMICAL
                  && !(output.discard() && secondary.discard());
        }
        if (node.machine() == Machine.INFUSING || node.machine() == Machine.PIGMENT_MIXING || node.machine() == Machine.DISSOLVING) {
            var second = node.port(GraphRecipes.SECOND_IN);
            Medium first = node.machine() == Machine.DISSOLVING ? Medium.ITEM : Medium.CHEMICAL;
            return node.ports().size() == 3 && in == first && out == Medium.CHEMICAL
                  && second != null && second.input() && second.material().medium() == Medium.CHEMICAL;
        }
        if (node.machine() == Machine.PURIFYING || node.machine() == Machine.INJECTING || node.machine() == Machine.WASHING
              || node.machine() == Machine.COMPRESSING || node.machine() == Machine.METALLURGIC_INFUSING || node.machine() == Machine.PAINTING
              || node.machine() == Machine.NUCLEOSYNTHESIZING) {
            var reagent = node.port(GraphRecipes.SECOND_IN);
            boolean washing = node.machine() == Machine.WASHING;
            return node.ports().size() == 3 && in == (washing ? Medium.CHEMICAL : Medium.ITEM)
                  && out == (washing ? Medium.CHEMICAL : Medium.ITEM) && matchesPort(reagent, true, washing ? Medium.FLUID : Medium.CHEMICAL);
        }
        if (node.machine() == Machine.COMBINING) {
            return node.ports().size() == 3 && in == Medium.ITEM && out == Medium.ITEM
                  && matchesPort(node.port(GraphRecipes.SECOND_IN), true, Medium.ITEM);
        }
        if (node.ports().size() != 2) return false;
        return switch (node.machine()) {
            case ENRICHING, CRUSHING, SMELTING -> in == Medium.ITEM && out == Medium.ITEM;
            case CRYSTALLIZING -> in == Medium.CHEMICAL && out == Medium.ITEM;
            case OXIDIZING, PIGMENT_EXTRACTING -> in == Medium.ITEM && out == Medium.CHEMICAL;
            case PUMP, EVAPORATING -> in == Medium.FLUID && out == Medium.FLUID;
            case ACTIVATING, CENTRIFUGING -> in == Medium.CHEMICAL && out == Medium.CHEMICAL;
            default -> false;
        };
    }

    private static boolean matchesPort(Port port, boolean input, Medium medium) {
        return port != null && port.input() == input && port.material().medium() == medium;
    }

    private static RelativeSide relativeSide(String face) {
        for (RelativeSide candidate : RelativeSide.values()) if (candidate.getSerializedName().equals(face)) return candidate;
        throw new IllegalArgumentException("Invalid port side " + face);
    }

    private List<RelativeSide> orderedEnergyFaces() {
        return Arrays.stream(RelativeSide.values()).filter(energyFaces::contains).toList();
    }

    public List<LinePort> energyPorts() {
        return orderedEnergyFaces().stream().map(face -> new LinePort(LinePort.ENERGY.key(), LinePort.ENERGY.medium(), face, true,
              null, null, null)).toList();
    }

    public List<LinePort> materialPorts() {
        return nodes.stream().filter(Node::external).map(node -> {
            var material = node.externalPort().material();
            boolean input = node.kind() == Kind.INPUT;
            return new LinePort(Integer.toString(node.id()), material.medium().transmission, node.side(), input,
                  material.medium() == Medium.FLUID ? material::fluid : null,
                  material.medium() == Medium.CHEMICAL ? material::chemical : null,
                  material.medium() == Medium.ITEM ? material::item : null);
        }).toList();
    }

}
