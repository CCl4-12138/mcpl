package cn.mcpl.game;

import com.google.gson.JsonParser;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/** A shareable configuration. Running equipment, stock and batches are stored in the controller snapshot. */
public record LineBlueprint(Optional<GraphDefinition> items, Optional<FusionLayout> fusion) {
    public static final int MAX_TEXT = 32_768;
    private static final Codec<LineBlueprint> CODEC = RecordCodecBuilder.create(builder -> builder.group(
          Codec.intRange(1, 2).fieldOf("version").forGetter(blueprint -> blueprint.fusion().isPresent() ? 1 : 2),
          GraphDefinition.CODEC.optionalFieldOf("graph").forGetter(LineBlueprint::items),
          FusionLayout.CODEC.optionalFieldOf("fusion").forGetter(LineBlueprint::fusion)
    ).apply(builder, (version, graph, fusion) -> new LineBlueprint(graph, fusion)));

    public LineBlueprint {
        if (items.isPresent() == fusion.isPresent()) throw new IllegalArgumentException("Select one blueprint graph");
    }

    public LineBlueprint(GraphDefinition graph) { this(Optional.of(graph), Optional.empty()); }
    public LineBlueprint(FusionLayout layout) { this(Optional.empty(), Optional.of(layout)); }

    public GraphDefinition graph() { return items.orElseGet(() -> FusionMigration.definition(fusion.orElseThrow())); }

    public String encode() { return CODEC.encodeStart(JsonOps.INSTANCE, this).getOrThrow().toString(); }

    public static LineBlueprint decode(String text) {
        if (text.length() > MAX_TEXT) throw new IllegalArgumentException("Blueprint is too long");
        return CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(text)).getOrThrow(IllegalArgumentException::new);
    }

    public static LineBlueprint builtin(String id) {
        return switch (id) {
            case "fusion_fuel", "enrichment", "fissile_fuel", "ethene", "hdpe_pellets", "ore_3x", "ore_4x", "ore_5x" -> readBuiltin(id);
            default -> throw new IllegalArgumentException("Unknown builtin blueprint");
        };
    }

    static FusionLayout legacyFusion() { return readBuiltin("fusion_legacy").fusion().orElseThrow(); }

    private static LineBlueprint readBuiltin(String id) {
        try (var stream = LineBlueprint.class.getResourceAsStream("/data/mcpl/blueprints/" + id + ".json")) {
            if (stream == null) throw new IllegalStateException("Missing built-in blueprint " + id);
            return decode(new String(stream.readNBytes(MAX_TEXT + 1), StandardCharsets.UTF_8));
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }
}
