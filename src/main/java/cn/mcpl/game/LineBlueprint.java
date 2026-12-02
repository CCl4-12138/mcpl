package cn.mcpl.game;

import com.google.gson.JsonParser;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/** The exchange format carries layout and recipe choices only. */
public record LineBlueprint(GraphDefinition graph) {
    public static final int MAX_TEXT = 32_768;
    private static final Codec<LineBlueprint> CODEC = RecordCodecBuilder.create(builder -> builder.group(
          Codec.intRange(1, 1).fieldOf("version").forGetter(blueprint -> 1),
          GraphDefinition.CODEC.fieldOf("graph").forGetter(LineBlueprint::graph)
    ).apply(builder, (version, graph) -> new LineBlueprint(graph)));

    public String encode() { return CODEC.encodeStart(JsonOps.INSTANCE, this).getOrThrow().toString(); }

    public static LineBlueprint decode(String text) {
        if (text.length() > MAX_TEXT) throw new IllegalArgumentException("Blueprint is too long");
        return CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(text)).getOrThrow(IllegalArgumentException::new);
    }
}
