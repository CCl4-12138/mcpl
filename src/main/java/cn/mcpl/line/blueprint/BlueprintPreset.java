package cn.mcpl.line.blueprint;

import cn.mcpl.graph.LineBlueprint;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** 内置蓝图的三个装机档位。只从当前已安装模组允许的普通蓝图中选择布局。 */
public enum BlueprintPreset {
    LAYOUT("layout"), BASIC("basic"), ADVANCED("advanced");

    private final String key;

    BlueprintPreset(String key) {
        this.key = key;
    }

    public String label() {
        return "mcpl.blueprint." + key;
    }

    /** 普通档保持格式 5；配平档组装成格式 6，再交给服务器按当前配置预览。 */
    public String encode(String id) {
        var layout = LineBlueprint.builtin(id);
        if (this == LAYOUT) return layout.encode();
        try (var stream = BlueprintPreset.class.getResourceAsStream("/data/mcpl/loadouts/" + id + ".json")) {
            if (stream == null) throw new IllegalArgumentException("Missing equipment presets for " + id);
            var data = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
            return BalancedBlueprintCodec.preset(layout.graph(), data.getAsJsonObject(key)).encode();
        } catch (IOException error) {
            throw new IllegalArgumentException("Cannot read equipment presets for " + id, error);
        }
    }
}
