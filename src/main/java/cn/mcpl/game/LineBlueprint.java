package cn.mcpl.game;

import com.google.gson.JsonParser;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import net.neoforged.fml.ModList;

/** A shareable configuration. Running equipment, stock and batches are stored in the controller snapshot. */
public record LineBlueprint(GraphDefinition graph) {
    public static final int MAX_TEXT = 32_768;
    private static final int VERSION = 5;
    private static final Codec<LineBlueprint> CODEC = RecordCodecBuilder.create(builder -> builder.group(
          Codec.intRange(VERSION, VERSION).fieldOf("version").forGetter(blueprint -> VERSION),
          GraphDefinition.CODEC.fieldOf("graph").forGetter(LineBlueprint::graph)
    ).apply(builder, (version, graph) -> new LineBlueprint(graph)));

    public String encode() { return CODEC.encodeStart(JsonOps.INSTANCE, this).getOrThrow().toString(); }

    public static LineBlueprint decode(String text) {
        if (text.length() > MAX_TEXT) throw new IllegalArgumentException("Blueprint is too long");
        return CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(text)).getOrThrow(IllegalArgumentException::new);
    }

    public record Example(String id, String labelKey, String addon) {
        Example(String id, String labelKey) { this(id, labelKey, ""); }
        boolean available() { return addon.isEmpty() || ModList.get().isLoaded(addon); }
    }

    private static final List<Example> EXAMPLES = List.of(
          new Example("enrichment", "mcpl.blueprint.iron"),
          new Example("fusion_fuel", "mcpl.blueprint.fusion"),
          new Example("fissile_fuel", "mcpl.blueprint.fissile"),
          new Example("ethene", "mcpl.blueprint.ethene"),
          new Example("hdpe_pellets", "mcpl.blueprint.hdpe"),
          new Example("ore_3x", "mcpl.blueprint.ore_3x"),
          new Example("ore_4x", "mcpl.blueprint.ore_4x"),
          new Example("ore_5x", "mcpl.blueprint.ore_5x"),
          new Example("naquadah_precursor", "mcpl.blueprint.naquadah_precursor", "mekanism_extras"),
          new Example("naquadah_fuel", "mcpl.blueprint.naquadah_fuel", "mekanism_extras"));

    public static List<Example> examples() { return EXAMPLES.stream().filter(Example::available).toList(); }

    public static LineBlueprint builtin(String id) {
        if (examples().stream().noneMatch(example -> example.id().equals(id))) throw new IllegalArgumentException("Unavailable builtin blueprint");
        return readBuiltin(id);
    }

    private static LineBlueprint readBuiltin(String id) {
        try (var stream = LineBlueprint.class.getResourceAsStream("/data/mcpl/blueprints/" + id + ".json")) {
            if (stream == null) throw new IllegalStateException("Missing built-in blueprint " + id);
            return decode(new String(stream.readNBytes(MAX_TEXT + 1), StandardCharsets.UTF_8));
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }
}
