package cn.mcpl.game;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import mekanism.api.RelativeSide;
import mekanism.common.lib.transmitter.TransmissionType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;

public record GraphDefinition(String name, List<Node> nodes, List<Link> links) {
    public static final GraphDefinition EMPTY = new GraphDefinition("",
          List.of(), List.of());
    public static final int MAX_PORTS = 6;
    public static final int MAX_NODES = 24;
    public static final int MAX_LINKS = 48;

    public enum Kind { INPUT, MACHINE, OUTPUT }

    public record Node(int id, Kind kind, String input, String output, String recipe, String face, int x, int y) {
        static final Codec<Node> CODEC = RecordCodecBuilder.create(builder -> builder.group(
              Codec.intRange(1, 65_535).fieldOf("id").forGetter(Node::id),
              Codec.STRING.xmap(Kind::valueOf, Kind::name).fieldOf("kind").forGetter(Node::kind),
              Codec.STRING.optionalFieldOf("input", "").forGetter(Node::input),
              Codec.STRING.optionalFieldOf("output", "").forGetter(Node::output),
              Codec.STRING.optionalFieldOf("recipe", "").forGetter(Node::recipe),
              Codec.STRING.optionalFieldOf("face", "").forGetter(Node::face),
              Codec.intRange(0, 4096).fieldOf("x").forGetter(Node::x),
              Codec.intRange(0, 4096).fieldOf("y").forGetter(Node::y)
        ).apply(builder, Node::new));

        public ItemStack inputItem() { return item(input); }
        public ItemStack outputItem() { return item(output); }
        boolean external() { return kind != Kind.MACHINE; }
        RelativeSide side() {
            for (RelativeSide candidate : RelativeSide.values()) if (candidate.getSerializedName().equals(face)) return candidate;
            throw new IllegalArgumentException("Invalid port side");
        }
    }

    public record Link(int from, int to) {
        static final Codec<Link> CODEC = RecordCodecBuilder.create(builder -> builder.group(
              Codec.intRange(1, 65_535).fieldOf("from").forGetter(Link::from),
              Codec.intRange(1, 65_535).fieldOf("to").forGetter(Link::to)
        ).apply(builder, Link::new));
    }

    public static final Codec<GraphDefinition> CODEC = RecordCodecBuilder.create(builder -> builder.group(
          Codec.STRING.fieldOf("name").forGetter(GraphDefinition::name),
          Node.CODEC.listOf(0, MAX_NODES).fieldOf("nodes").forGetter(GraphDefinition::nodes),
          Link.CODEC.listOf(0, MAX_LINKS).fieldOf("links").forGetter(GraphDefinition::links)
    ).apply(builder, GraphDefinition::new));

    public GraphDefinition {
        nodes = List.copyOf(nodes);
        links = List.copyOf(links);
        if (name.length() > 64 || nodes.size() > MAX_NODES || links.size() > MAX_LINKS) throw new IllegalArgumentException("Invalid graph size");
        validate(nodes, links);
    }

    private static void validate(List<Node> nodes, List<Link> links) {
        Map<Integer, Node> byId = new HashMap<>();
        var faces = new HashSet<RelativeSide>();
        for (Node node : nodes) {
            if (node.id() < 1 || node.id() > 65_535 || byId.putIfAbsent(node.id(), node) != null
                  || node.x() < 0 || node.x() > 4096 || node.y() < 0 || node.y() > 4096) throw new IllegalArgumentException("Invalid node");
            if (node.external() && !faces.add(node.side())) throw new IllegalArgumentException("Duplicate item port face");
            if (node.kind() == Kind.INPUT && (!node.input().isEmpty() || node.outputItem().isEmpty() || !node.recipe().isEmpty())
                  || node.kind() == Kind.OUTPUT && (!node.output().isEmpty() || node.inputItem().isEmpty() || !node.recipe().isEmpty())
                  || node.kind() == Kind.MACHINE && (node.inputItem().isEmpty() || node.outputItem().isEmpty()
                  || ResourceLocation.tryParse(node.recipe()) == null || !node.face().isEmpty())) {
                throw new IllegalArgumentException("Invalid node material or recipe");
            }
        }
        if (faces.size() > MAX_PORTS) throw new IllegalArgumentException("Too many external ports");
        var incoming = new HashMap<Integer, Integer>();
        byId.keySet().forEach(id -> incoming.put(id, 0));
        var seen = new HashSet<Link>();
        for (Link link : links) {
            Node from = byId.get(link.from()), to = byId.get(link.to());
            if (from == null || to == null || from == to || !seen.add(link)
                  || from.outputItem().isEmpty() || to.inputItem().isEmpty()
                  || !ItemStack.isSameItemSameComponents(from.outputItem(), to.inputItem())) {
                throw new IllegalArgumentException("Invalid graph link");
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

    void validateRecipes(Level level) {
        for (Node node : nodes) {
            if (node.kind() == Kind.MACHINE) {
                ItemStack output = EnrichmentRuntime.recipeOutput(level, ResourceLocation.parse(node.recipe()), node.inputItem());
                if (output.isEmpty() || !ItemStack.isSameItemSameComponents(output, node.outputItem())) {
                    throw new IllegalArgumentException("Unavailable recipe for node " + node.id());
                }
            }
        }
    }

    public List<LinePort> itemPorts() {
        return nodes.stream().filter(Node::external).map(node -> {
            boolean input = node.kind() == Kind.INPUT;
            return new LinePort(Integer.toString(node.id()), TransmissionType.ITEM, node.side(), input,
                  EnrichmentRuntime.BUFFER_CAPACITY, null, null, input ? node::outputItem : node::inputItem, null);
        }).toList();
    }

    private static ItemStack item(String id) {
        var key = ResourceLocation.tryParse(id);
        var item = key == null ? Items.AIR : BuiltInRegistries.ITEM.get(key);
        return item == Items.AIR ? ItemStack.EMPTY : new ItemStack(item);
    }
}
