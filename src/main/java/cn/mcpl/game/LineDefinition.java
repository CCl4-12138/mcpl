package cn.mcpl.game;

import cn.mcpl.game.FusionLayout.Card;
import cn.mcpl.game.FusionLayout.Link;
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
    FUSION("mcpl:fusion_fuel", "mcpl.line.fusion_fuel", FusionLayout.builtin().ports(),
          FusionLayout.builtin().cards(), FusionLayout.builtin().links(), null),
    ENRICHMENT("mcpl:enrichment", "mcpl.line.enrichment", List.of(
          itemPort("ore", RelativeSide.LEFT, true), itemPort("dust", RelativeSide.RIGHT, false), LinePort.ENERGY),
          List.of(new Card(Node.ENRICH, 132, 100)), List.of(), Node.ENRICH);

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
        return new LinePort(key, TransmissionType.ITEM, side, input, ItemMachineRuntime.BUFFER_CAPACITY,
              null, null, () -> ItemMachineRuntime.prototype(input), null);
    }
}
