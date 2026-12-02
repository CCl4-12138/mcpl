package cn.mcpl.game;

import cn.mcpl.game.LineFlow.Edge;
import cn.mcpl.game.LineFlow.Node;
import java.util.List;
import mekanism.api.RelativeSide;
import mekanism.common.lib.transmitter.TransmissionType;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

/** Built-in definitions used until the editable graph and blueprint codec are available. */
public enum LineDefinition {
    EMPTY("mcpl:empty", "block.mcpl.production_line", List.of(LinePort.ENERGY), List.of(), List.of(), null),
    FUSION("mcpl:fusion_fuel", "mcpl.line.fusion_fuel", FusionPort.ALL,
          List.of(new Card(Node.WATER, 8, 111), new Card(Node.PUMP, 72, 65), new Card(Node.SEPARATE, 136, 65),
                new Card(Node.OXYGEN, 200, 65), new Card(Node.FUEL, 256, 65), new Card(Node.INFUSE, 256, 111),
                new Card(Node.BRINE, 8, 174), new Card(Node.DISTILL, 72, 174), new Card(Node.ROTARY, 136, 174),
                new Card(Node.ACTIVATE, 200, 174)),
          List.of(new Link(Edge.WATER_PUMP, 64, 94, 35, 111, 35, 77, 72, 77),
                new Link(Edge.PUMP_SEPARATION, 131, 51, 126, 77, 136, 77),
                new Link(Edge.SEPARATION_OXYGEN, 195, 51, 190, 77, 200, 77),
                new Link(Edge.SEPARATION_INFUSION, 211, 108, 163, 90, 163, 123, 256, 123),
                new Link(Edge.WATER_BRINE, 60, 147, 35, 136, 35, 174),
                new Link(Edge.BRINE_DISTILL, 67, 161, 62, 186, 72, 186),
                new Link(Edge.DISTILL_ROTARY, 131, 161, 126, 186, 136, 186),
                new Link(Edge.ROTARY_ACTIVATION, 195, 161, 190, 186, 200, 186),
                new Link(Edge.ACTIVATION_INFUSION, 252, 137, 227, 174, 227, 151, 283, 151, 283, 136),
                new Link(Edge.INFUSION_FUEL, 278, 94, 283, 111, 283, 90)), null),
    ENRICHMENT("mcpl:enrichment", "mcpl.line.enrichment", List.of(
          itemPort("ore", RelativeSide.LEFT, true), itemPort("dust", RelativeSide.RIGHT, false), LinePort.ENERGY),
          List.of(new Card(Node.ENRICH, 132, 100)), List.of(), Node.ENRICH);

    public record Card(Node node, int x, int y) {}
    public record Link(Edge edge, int labelX, int labelY, int... points) {
        public Link { points = points.clone(); }
        @Override public int[] points() { return points.clone(); }
    }

    private final String id;
    private final String title;
    private final List<LinePort> ports;
    private final List<Card> cards;
    private final List<Link> links;
    private final @Nullable Node entryNode;

    LineDefinition(String id, String title, List<LinePort> ports, List<Card> cards, List<Link> links, @Nullable Node entryNode) {
        this.id = id;
        this.title = title;
        this.ports = ports;
        this.cards = cards;
        this.links = links;
        this.entryNode = entryNode;
    }

    public String id() { return id; }
    public Component title() { return Component.translatable(title); }
    public List<LinePort> ports() { return ports; }
    public List<Card> cards() { return cards; }
    public List<Link> links() { return links; }
    public @Nullable Node entryNode() { return entryNode; }

    public @Nullable LinePort portOn(TransmissionType medium, RelativeSide side) {
        return ports.stream().filter(port -> port.face() == side && port.medium() == medium).findFirst().orElse(null);
    }

    @Nullable LinePort portOn(TransmissionType medium, Direction front, @Nullable Direction side) {
        return ports.stream().filter(port -> port.medium() == medium && port.isOn(front, side)).findFirst().orElse(null);
    }

    public static LineDefinition byId(String id) {
        for (LineDefinition definition : values()) if (definition.id.equals(id)) return definition;
        throw new IllegalArgumentException("Unknown line definition " + id);
    }

    private static LinePort itemPort(String key, RelativeSide side, boolean input) {
        return new LinePort(key, TransmissionType.ITEM, side, input, EnrichmentRuntime.BUFFER_CAPACITY,
              null, null, () -> EnrichmentRuntime.prototype(input), null);
    }
}
