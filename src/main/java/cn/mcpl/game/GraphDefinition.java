package cn.mcpl.game;

import cn.mcpl.game.GraphMaterial.Medium;
import cn.mcpl.integration.MekDevices.Type;
import com.mojang.serialization.Codec;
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
import mekanism.api.RelativeSide;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

public record GraphDefinition(String name, List<Node> nodes, List<Link> links, Set<RelativeSide> energyFaces, int autoOreInput,
                              Set<Integer> inferredPorts) {
    private static final Set<RelativeSide> ALL_ENERGY_FACES = Set.copyOf(EnumSet.allOf(RelativeSide.class));
    public static final GraphDefinition EMPTY = new GraphDefinition("", List.of(), List.of());
    public static final int MAX_PORTS = 6;
    public static final int MAX_NODES = 24;
    public static final int MAX_LINKS = 48;
    public static final String IN = "input";
    public static final String OUT = "output";

    public enum Kind { INPUT, MACHINE, OUTPUT }

    public enum Machine {
        ENRICHING(Type.ENRICHER), PUMP(Type.PUMP), EVAPORATING(null), SEPARATING(Type.SEPARATOR),
        ROTARY(Type.ROTARY), ACTIVATING(Type.ACTIVATOR), INFUSING(Type.INFUSER),
        OXIDIZING(Type.OXIDIZER), DISSOLVING(Type.DISSOLUTION), CENTRIFUGING(Type.CENTRIFUGE),
        CRUSHING(Type.CRUSHER), REACTING(Type.REACTION_CHAMBER), PURIFYING(Type.PURIFIER),
        INJECTING(Type.INJECTOR), WASHING(Type.WASHER), CRYSTALLIZING(Type.CRYSTALLIZER), SMELTING(Type.SMELTER);

        private final Type device;
        Machine(Type device) { this.device = device; }
        public Type device() { return device; }
        boolean itemProcessor() { return this == ENRICHING || this == CRUSHING || this == SMELTING; }
    }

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
                  && !ChemicalDisposal.canDiscard(new mekanism.api.chemical.ChemicalStack(material.chemical(), 1)))) {
                throw new IllegalArgumentException("Cannot discard material at port " + id);
            }
        }
    }

    public record Node(int id, Kind kind, List<Port> ports, String recipe, String face, int x, int y, Machine machine) {
        static final Codec<Node> CODEC = RecordCodecBuilder.create(builder -> builder.group(
              Codec.intRange(1, 65_535).fieldOf("id").forGetter(Node::id),
              Codec.STRING.xmap(Kind::valueOf, Kind::name).fieldOf("kind").forGetter(Node::kind),
              Port.CODEC.listOf(0, 8).optionalFieldOf("ports", List.of()).forGetter(Node::ports),
              Codec.STRING.optionalFieldOf("input", "").forGetter(node -> ""),
              Codec.STRING.optionalFieldOf("output", "").forGetter(node -> ""),
              Codec.STRING.optionalFieldOf("recipe", "").forGetter(Node::recipe),
              Codec.STRING.optionalFieldOf("face", "").forGetter(Node::face),
              Codec.intRange(0, 4096).fieldOf("x").forGetter(Node::x),
              Codec.intRange(0, 4096).fieldOf("y").forGetter(Node::y),
              Codec.STRING.xmap(Machine::valueOf, Machine::name).optionalFieldOf("machine", Machine.ENRICHING).forGetter(Node::machine)
        ).apply(builder, (id, kind, ports, legacyIn, legacyOut, recipe, face, x, y, machine) ->
              new Node(id, kind, ports.isEmpty() ? legacyPorts(legacyIn, legacyOut) : ports, recipe, face, x, y, machine)));

        public Node {
            ports = List.copyOf(ports);
        }

        public Node(int id, Kind kind, String input, String output, String recipe, String face, int x, int y) {
            this(id, kind, legacyPorts(input, output), recipe, face, x, y);
        }

        public Node(int id, Kind kind, List<Port> ports, String recipe, String face, int x, int y) {
            this(id, kind, ports, recipe, face, x, y, Machine.ENRICHING);
        }

        private static List<Port> legacyPorts(String input, String output) {
            var ports = new ArrayList<Port>(2);
            if (!input.isEmpty()) ports.add(new Port(IN, true, new GraphMaterial(Medium.ITEM, ResourceLocation.parse(input))));
            if (!output.isEmpty()) ports.add(new Port(OUT, false, new GraphMaterial(Medium.ITEM, ResourceLocation.parse(output))));
            return ports;
        }

        public Port port(String key) { return ports.stream().filter(port -> port.id().equals(key)).findFirst().orElse(null); }
        public boolean external() { return kind != Kind.MACHINE; }
        public Port externalPort() { return ports.getFirst(); }
        public ItemStack inputItem() { return item(IN); }
        public ItemStack outputItem() { return item(OUT); }

        public Node withRecipe(String id) { return new Node(this.id, kind, ports, id, face, x, y, machine); }
        public Node withPorts(List<Port> ports, String face) { return new Node(id, kind, ports, recipe, face, x, y, machine); }
        private ItemStack item(String key) { Port port = port(key); return port == null ? ItemStack.EMPTY : port.material().item(); }
        RelativeSide side() {
            return relativeSide(face);
        }
    }

    public record Link(int from, String fromPort, int to, String toPort) {
        static final Codec<Link> CODEC = RecordCodecBuilder.create(builder -> builder.group(
              Codec.intRange(1, 65_535).fieldOf("from").forGetter(Link::from),
              Codec.STRING.optionalFieldOf("from_port", OUT).forGetter(Link::fromPort),
              Codec.intRange(1, 65_535).fieldOf("to").forGetter(Link::to),
              Codec.STRING.optionalFieldOf("to_port", IN).forGetter(Link::toPort)
        ).apply(builder, Link::new));

        public Link(int from, int to) { this(from, OUT, to, IN); }
    }

    public static final Codec<GraphDefinition> CODEC = RecordCodecBuilder.create(builder -> builder.group(
          Codec.STRING.fieldOf("name").forGetter(GraphDefinition::name),
          Node.CODEC.listOf(0, MAX_NODES).fieldOf("nodes").forGetter(GraphDefinition::nodes),
          Link.CODEC.listOf(0, MAX_LINKS).fieldOf("links").forGetter(GraphDefinition::links),
          RelativeSide.CODEC.listOf(1, RelativeSide.values().length).optionalFieldOf("energy_faces")
                .forGetter(graph -> Optional.of(graph.orderedEnergyFaces())),
          RelativeSide.CODEC.optionalFieldOf("energy_face", RelativeSide.BACK).forGetter(graph -> RelativeSide.BACK),
          Codec.intRange(0, 65_535).optionalFieldOf("auto_ore_input", 0).forGetter(GraphDefinition::autoOreInput),
          Codec.intRange(1, 65_535).listOf(0, MAX_PORTS).optionalFieldOf("inferred_ports")
                .forGetter(graph -> Optional.of(graph.inferredPorts().stream().sorted().toList()))
    ).apply(builder, (name, nodes, links, faces, legacy, ore, inferred) ->
          new GraphDefinition(name, nodes, links, faces.map(Set::copyOf).orElseGet(() -> Set.of(legacy)), ore,
                inferred.map(Set::copyOf).orElseGet(() -> defaultInferredPorts(nodes, links, ore)))));

    public GraphDefinition(String name, List<Node> nodes, List<Link> links, Set<RelativeSide> energyFaces, int autoOreInput) {
        this(name, nodes, links, energyFaces, autoOreInput, defaultInferredPorts(nodes, links, autoOreInput));
    }

    public GraphDefinition(String name, List<Node> nodes, List<Link> links, Set<RelativeSide> energyFaces) {
        this(name, nodes, links, energyFaces, 0);
    }

    public GraphDefinition(String name, List<Node> nodes, List<Link> links) { this(name, nodes, links, ALL_ENERGY_FACES); }

    public GraphDefinition(String name, List<Node> nodes, List<Link> links, String legacyEnergyFace) {
        this(name, nodes, links, Set.of(relativeSide(legacyEnergyFace)));
    }

    public GraphDefinition {
        nodes = List.copyOf(nodes);
        links = List.copyOf(links);
        energyFaces = Set.copyOf(energyFaces);
        inferredPorts = Set.copyOf(inferredPorts);
        if (energyFaces.isEmpty()) throw new IllegalArgumentException("Select at least one power face");
        if (name.length() > 64 || nodes.size() > MAX_NODES || links.size() > MAX_LINKS) throw new IllegalArgumentException("Invalid graph size");
        validate(nodes, links);
        if (!nodes.stream().filter(Node::external).map(Node::id).collect(java.util.stream.Collectors.toSet()).containsAll(inferredPorts)) {
            throw new IllegalArgumentException("An inferred port must belong to an external node");
        }
        if (autoOreInput != 0) {
            var path = automaticItemPath(nodes, links, autoOreInput);
            if (!inferredPorts.contains(autoOreInput) || path.isEmpty() || path.getFirst().externalPort().material().medium() != Medium.ITEM
                  || path.getLast().externalPort().material().medium() != Medium.ITEM) {
                autoOreInput = 0;
            }
        }
    }

    public int automaticItemOutput() {
        return autoOreInput == 0 ? 0 : automaticItemPath().getLast().id();
    }

    public List<Node> automaticItemPath() {
        return autoOreInput == 0 ? List.of() : automaticItemPath(nodes, links, autoOreInput);
    }

    public boolean automaticItemPort(int id) {
        return inferredPorts.contains(id) && (id == autoOreInput || id == automaticItemOutput());
    }

    private static Set<Integer> defaultInferredPorts(List<Node> nodes, List<Link> links, int inlet) {
        if (inlet == 0) return Set.of();
        var path = automaticItemPath(nodes, links, inlet);
        return path.isEmpty() ? Set.of() : Set.of(inlet, path.getLast().id());
    }

    /** Follow the primary material pins. Reagents may enter through separate pins. */
    public static List<Node> automaticItemPath(List<Node> nodes, List<Link> links, int inlet) {
        var byId = new HashMap<Integer, Node>();
        nodes.forEach(node -> byId.put(node.id(), node));
        Node current = byId.get(inlet);
        if (current == null || current.kind() != Kind.INPUT) return List.of();
        var path = new ArrayList<Node>();
        var seen = new HashSet<Integer>();
        while (current != null && seen.add(current.id())) {
            path.add(current);
            if (current.kind() == Kind.OUTPUT) return path.size() >= 3 ? List.copyOf(path) : List.of();
            int id = current.id();
            var outgoing = links.stream().filter(link -> link.from() == id && OUT.equals(link.fromPort())).toList();
            if (outgoing.size() != 1 || !IN.equals(outgoing.getFirst().toPort())) return List.of();
            var edge = outgoing.getFirst();
            if (links.stream().filter(link -> link.to() == edge.to() && IN.equals(link.toPort())).count() != 1) return List.of();
            current = byId.get(edge.to());
        }
        return List.of();
    }

    private static void validate(List<Node> nodes, List<Link> links) {
        Map<Integer, Node> byId = new HashMap<>();
        var faces = new EnumMap<RelativeSide, List<Node>>(RelativeSide.class);
        int external = 0;
        for (Node node : nodes) {
            if (node.id() < 1 || node.id() > 65_535 || byId.putIfAbsent(node.id(), node) != null
                  || node.x() < 0 || node.x() > 4096 || node.y() < 0 || node.y() > 4096) throw new IllegalArgumentException("Invalid node");
            validatePorts(node);
            if (node.external()) {
                external++;
                var bindings = faces.computeIfAbsent(node.side(), side -> new ArrayList<>());
                var material = node.externalPort().material();
                if (bindings.stream().anyMatch(other -> !canShareFace(node.kind(), material, other))) {
                    throw new IllegalArgumentException("Conflicting " + material.medium() + " ports on " + node.face());
                }
                bindings.add(node);
            }
        }
        if (external > MAX_PORTS) throw new IllegalArgumentException("Too many external ports");
        var incoming = new HashMap<Integer, Integer>();
        byId.keySet().forEach(id -> incoming.put(id, 0));
        var seen = new HashSet<Link>();
        for (Link link : links) {
            Node from = byId.get(link.from()), to = byId.get(link.to());
            Port out = from == null ? null : from.port(link.fromPort());
            Port in = to == null ? null : to.port(link.toPort());
            if (from == to || !seen.add(link) || out == null || in == null || out.input() || !in.input()
                  || !out.material().equals(in.material())) {
                throw new IllegalArgumentException("Invalid link " + link.from() + "/" + link.fromPort() + " → " + link.to() + "/" + link.toPort());
            }
            incoming.merge(to.id(), 1, Integer::sum);
        }
        var ready = new ArrayDeque<Integer>();
        incoming.forEach((id, count) -> { if (count == 0) ready.add(id); });
        int visited = 0;
        while (!ready.isEmpty()) {
            int current = ready.removeFirst();
            visited++;
            for (Link link : links) if (link.from() == current && incoming.merge(link.to(), -1, Integer::sum) == 0) ready.add(link.to());
        }
        if (visited != nodes.size()) throw new IllegalArgumentException("Production graph contains a cycle");
    }

    public static boolean canShareFace(Kind kind, GraphMaterial material, Node binding) {
        var other = binding.externalPort().material();
        return material.medium() != other.medium()
              || (material.medium() == Medium.ITEM && kind == binding.kind() && !material.equals(other));
    }

    private static void validatePorts(Node node) {
        var ids = new HashSet<String>();
        if (node.ports().size() > 8 || node.ports().stream().anyMatch(port -> !ids.add(port.id()))) {
            throw new IllegalArgumentException("Duplicate or excessive ports at node " + node.id());
        }
        if (node.external()) {
            boolean outputNode = node.kind() == Kind.OUTPUT;
            if (node.ports().size() != 1 || node.externalPort().input() != outputNode || node.externalPort().discard() || node.externalPort().overflow()
                  || !node.externalPort().id().equals(outputNode ? IN : OUT) || !node.recipe().isEmpty() || node.machine() != Machine.ENRICHING) {
                throw new IllegalArgumentException("Invalid external node " + node.id());
            }
        } else if (!validMachinePorts(node) || !node.recipe().isEmpty() && ResourceLocation.tryParse(node.recipe()) == null || !node.face().isEmpty()) {
            throw new IllegalArgumentException("Invalid machine node " + node.id());
        }
    }

    private static boolean validMachinePorts(Node node) {
        Port input = node.port(IN), output = node.port(OUT);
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
        if (node.machine() == Machine.INFUSING || node.machine() == Machine.DISSOLVING) {
            var second = node.port(GraphRecipes.SECOND_IN);
            Medium first = node.machine() == Machine.INFUSING ? Medium.CHEMICAL : Medium.ITEM;
            return node.ports().size() == 3 && in == first && out == Medium.CHEMICAL
                  && second != null && second.input() && second.material().medium() == Medium.CHEMICAL;
        }
        if (node.machine() == Machine.PURIFYING || node.machine() == Machine.INJECTING || node.machine() == Machine.WASHING) {
            var reagent = node.port(GraphRecipes.SECOND_IN);
            boolean washing = node.machine() == Machine.WASHING;
            return node.ports().size() == 3 && in == (washing ? Medium.CHEMICAL : Medium.ITEM)
                  && out == (washing ? Medium.CHEMICAL : Medium.ITEM) && matchesPort(reagent, true, washing ? Medium.FLUID : Medium.CHEMICAL);
        }
        if (node.ports().size() != 2) return false;
        return switch (node.machine()) {
            case ENRICHING, CRUSHING, SMELTING -> in == Medium.ITEM && out == Medium.ITEM;
            case CRYSTALLIZING -> in == Medium.CHEMICAL && out == Medium.ITEM;
            case OXIDIZING -> in == Medium.ITEM && out == Medium.CHEMICAL;
            case PUMP, EVAPORATING -> in == Medium.FLUID && out == Medium.FLUID;
            case ACTIVATING, CENTRIFUGING -> in == Medium.CHEMICAL && out == Medium.CHEMICAL;
            case ROTARY -> in != Medium.ITEM && out != Medium.ITEM && in != out;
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
              LinePort.ENERGY.initialCapacity(), null, null, null, null)).toList();
    }

    public List<LinePort> materialPorts() {
        return nodes.stream().filter(Node::external).map(node -> {
            var material = node.externalPort().material();
            boolean input = node.kind() == Kind.INPUT;
            return new LinePort(Integer.toString(node.id()), material.medium().transmission, node.side(), input,
                  bufferCapacity(material), material.medium() == Medium.FLUID ? material::fluid : null,
                  material.medium() == Medium.CHEMICAL ? material::chemical : null,
                  material.medium() == Medium.ITEM ? material::item : null, null);
        }).toList();
    }

    static long bufferCapacity(GraphMaterial material) {
        return material.medium() == Medium.ITEM ? ItemMachineRuntime.BUFFER_CAPACITY : 1_000_000;
    }
}
