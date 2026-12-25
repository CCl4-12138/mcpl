package cn.mcpl.line.blueprint;

import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.core.DeviceIdentity;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.line.blueprint.BalancedBlueprint.Group;
import cn.mcpl.line.blueprint.BalancedBlueprint.Heater;
import cn.mcpl.line.blueprint.BalancedBlueprint.Tower;
import cn.mcpl.line.blueprint.BalancedBlueprint.TowerBank;
import cn.mcpl.machine.TowerAssembly;
import com.google.gson.JsonParser;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/** 格式 6 独立于普通蓝图的格式 5，旧客户端会拒绝导入，避免悄悄丢掉装机目标。 */
final class BalancedBlueprintCodec {
    private static final int VERSION = 6;
    // JsonOps 直接读取 int 会截断小数或溢出，装机数量、等级和功率都必须是完整整数。
    private static final Codec<Integer> INTEGER = Codec.of(Codec.INT,
          Codec.doubleRange(Integer.MIN_VALUE, Integer.MAX_VALUE).comapFlatMap(value -> value == Math.rint(value)
                ? DataResult.success(value.intValue()) : DataResult.error(() -> "Expected an integer"), Integer::doubleValue));

    private static final Codec<DeviceIdentity> IDENTITY = RecordCodecBuilder.create(b -> b.group(
          Codec.STRING.xmap(DeviceIdentity.Variant::fromKey, DeviceIdentity.Variant::key).fieldOf("variant").forGetter(DeviceIdentity::variant),
          INTEGER.fieldOf("factory_tier").forGetter(DeviceIdentity::factoryTier)
    ).apply(b, DeviceIdentity::new));

    // 只写实际安装的升级。显式写入设备类型，避免编辑布局后把原目标套在别的机器上。
    private static final Codec<Spec> SPEC = RecordCodecBuilder.create(b -> b.group(
          Codec.STRING.fieldOf("type").forGetter(Spec::type),
          INTEGER.optionalFieldOf("speed", 0).forGetter(Spec::speed),
          INTEGER.optionalFieldOf("energy", 0).forGetter(Spec::energy),
          Codec.BOOL.optionalFieldOf("filter", false).forGetter(Spec::filter),
          Codec.BOOL.optionalFieldOf("muffling", false).forGetter(Spec::muffling),
          IDENTITY.fieldOf("identity").forGetter(Spec::identity),
          INTEGER.optionalFieldOf("chemical", 0).forGetter(Spec::chemical),
          INTEGER.optionalFieldOf("stack", 0).forGetter(Spec::stack),
          Codec.BOOL.optionalFieldOf("membrane", false).forGetter(Spec::membrane),
          INTEGER.optionalFieldOf("empowered_speed", 0).forGetter(Spec::empoweredSpeed),
          INTEGER.optionalFieldOf("empowered_energy", 0).forGetter(Spec::empoweredEnergy)
    ).apply(b, Spec::new));

    private static final Codec<Group> GROUP = RecordCodecBuilder.create(b -> b.group(
          INTEGER.fieldOf("node").forGetter(Group::node),
          SPEC.fieldOf("spec").forGetter(Group::spec),
          INTEGER.fieldOf("count").forGetter(Group::count)
    ).apply(b, Group::new));

    private static final Codec<Heater> HEATER = RecordCodecBuilder.create(b -> b.group(
          SPEC.fieldOf("spec").forGetter(Heater::spec),
          INTEGER.fieldOf("power").forGetter(Heater::power)
    ).apply(b, Heater::new));

    private static final Codec<Tower> TOWER = RecordCodecBuilder.create(b -> b.group(
          INTEGER.fieldOf("height").forGetter(Tower::height),
          HEATER.optionalFieldOf("heater").forGetter(Tower::heater)
    ).apply(b, Tower::new));

    private static final Codec<TowerBank> BANK = RecordCodecBuilder.create(b -> b.group(
          INTEGER.fieldOf("node").forGetter(TowerBank::node),
          INTEGER.optionalFieldOf("default_power", -1).forGetter(TowerBank::defaultPower),
          TOWER.listOf(0, TowerAssembly.MAX_PER_NODE).fieldOf("units").forGetter(TowerBank::units)
    ).apply(b, TowerBank::new));

    private static final Codec<BalancedBlueprint> CODEC = RecordCodecBuilder.create(b -> b.group(
          INTEGER.validate(v -> v == VERSION ? DataResult.success(v) : DataResult.error(() -> "Unsupported balanced blueprint version"))
                .fieldOf("version").forGetter(value -> VERSION),
          GraphDefinition.CODEC.fieldOf("graph").forGetter(BalancedBlueprint::graph),
          GROUP.listOf().fieldOf("groups").forGetter(BalancedBlueprint::groups),
          BANK.listOf(0, GraphDefinition.MAX_NODES).fieldOf("towers").forGetter(BalancedBlueprint::towers)
    ).apply(b, (version, graph, groups, towers) -> new BalancedBlueprint(graph, groups, towers)));

    private BalancedBlueprintCodec() {}

    /** 内置档位只保存装机部分，复用分享蓝图的设备和蒸馏塔校验，布局始终来自普通预设。 */
    static BalancedBlueprint preset(GraphDefinition graph, com.google.gson.JsonObject data) {
        var groups = GROUP.listOf().parse(JsonOps.INSTANCE, data.get("groups")).getOrThrow(IllegalArgumentException::new);
        var towers = BANK.listOf().parse(JsonOps.INSTANCE, data.get("towers")).getOrThrow(IllegalArgumentException::new);
        return new BalancedBlueprint(graph, groups, towers);
    }

    static String encode(BalancedBlueprint blueprint) {
        String text = CODEC.encodeStart(JsonOps.INSTANCE, blueprint).getOrThrow(IllegalArgumentException::new).toString();
        checkLength(text);
        return text;
    }

    static BalancedBlueprint decode(String text) {
        checkLength(text);
        return CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(text)).getOrThrow(IllegalArgumentException::new);
    }

    private static void checkLength(String text) {
        if (text.length() > LineBlueprint.MAX_TEXT) throw new IllegalArgumentException("Balanced blueprint exceeds " + LineBlueprint.MAX_TEXT + " characters");
    }
}
