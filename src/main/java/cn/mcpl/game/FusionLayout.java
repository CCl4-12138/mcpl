package cn.mcpl.game;

import cn.mcpl.game.LineFlow.Edge;
import cn.mcpl.game.LineFlow.Node;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import mekanism.api.RelativeSide;

public record FusionLayout(String name, List<Card> cards, List<Link> links, List<Binding> bindings, boolean discardOxygen) {
    public record Card(Node node, int x, int y) {
        static final Codec<Card> CODEC = RecordCodecBuilder.create(instance -> instance.group(
              Codec.STRING.xmap(Node::valueOf, Node::name).fieldOf("node").forGetter(Card::node),
              Codec.intRange(0, 256).fieldOf("x").forGetter(Card::x),
              Codec.intRange(36, 177).fieldOf("y").forGetter(Card::y)
        ).apply(instance, Card::new));
    }

    public record Link(Edge edge, int labelX, int labelY, List<Integer> points) {
        static final Codec<Link> CODEC = RecordCodecBuilder.create(instance -> instance.group(
              Codec.STRING.xmap(Edge::valueOf, Edge::name).fieldOf("edge").forGetter(Link::edge),
              Codec.intRange(0, 317).fieldOf("label_x").forGetter(Link::labelX),
              Codec.intRange(35, 211).fieldOf("label_y").forGetter(Link::labelY),
              Codec.intRange(0, 317).listOf(4, 16).fieldOf("points").forGetter(Link::points)
        ).apply(instance, Link::new));
        public Link {
            points = List.copyOf(points);
            if (points.size() % 2 != 0) throw new IllegalArgumentException("Unpaired D-T path coordinates");
        }
    }

    public record Binding(String port, String side) {
        static final Codec<Binding> CODEC = RecordCodecBuilder.create(instance -> instance.group(
              Codec.STRING.fieldOf("port").forGetter(Binding::port),
              Codec.STRING.fieldOf("side").forGetter(Binding::side)
        ).apply(instance, Binding::new));

        RelativeSide face() {
            for (var candidate : RelativeSide.values()) if (candidate.getSerializedName().equals(side)) return candidate;
            throw new IllegalArgumentException("Unknown port face " + side);
        }
    }

    public static final Codec<FusionLayout> CODEC = RecordCodecBuilder.create(instance -> instance.group(
          Codec.STRING.optionalFieldOf("name", "").forGetter(FusionLayout::name),
          Card.CODEC.listOf(10, 10).fieldOf("nodes").forGetter(FusionLayout::cards),
          Link.CODEC.listOf(10, 10).fieldOf("links").forGetter(FusionLayout::links),
          Binding.CODEC.listOf(4, 4).fieldOf("ports").forGetter(FusionLayout::bindings),
          Codec.BOOL.optionalFieldOf("discard_oxygen", false).forGetter(FusionLayout::discardOxygen)
    ).apply(instance, FusionLayout::new));

    public FusionLayout {
        cards = List.copyOf(cards);
        links = List.copyOf(links);
        bindings = List.copyOf(bindings);
        var kinds = EnumSet.allOf(Node.class);
        kinds.remove(Node.ENRICH);
        var edges = EnumSet.allOf(Edge.class);
        cards.forEach(card -> {
            if (!kinds.remove(card.node())) throw new IllegalArgumentException("Invalid D-T node");
        });
        links.forEach(link -> {
            if (!edges.remove(link.edge())) throw new IllegalArgumentException("Invalid D-T edge");
        });
        if (!kinds.isEmpty() || !edges.isEmpty() || bindings.size() != FusionPort.ALL.size() || name.length() > 64) {
            throw new IllegalArgumentException("Incomplete D-T layout");
        }
        var ids = new HashSet<String>();
        var sides = new HashSet<String>();
        for (var binding : bindings) {
            var port = sourcePort(binding.port());
            if (!ids.add(binding.port()) || !sides.add(port.medium().name() + "/" + binding.face().name())) {
                throw new IllegalArgumentException("Duplicate D-T port or face");
            }
        }
    }

    private static LinePort sourcePort(String key) {
        return FusionPort.ALL.stream().filter(port -> port.key().equals(key)).findFirst()
              .orElseThrow(() -> new IllegalArgumentException("Unknown D-T port " + key));
    }

    public List<LinePort> ports() {
        return bindings.stream().map(binding -> {
            var port = sourcePort(binding.port());
            return new LinePort(port.key(), port.medium(), binding.face(), port.input(), port.initialCapacity(),
                  port.fluidType(), port.chemicalType(), port.itemType(), port.rateKey());
        }).toList();
    }

    public static FusionLayout builtin() { return Defaults.LAYOUT; }

    private static final class Defaults {
        static final FusionLayout LAYOUT = LineBlueprint.builtin("fusion_fuel").fusion().orElseThrow();
    }
}
