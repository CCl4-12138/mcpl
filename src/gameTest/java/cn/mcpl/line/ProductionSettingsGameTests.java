package cn.mcpl.line;

import cn.mcpl.McplMod;
import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.core.DeviceIdentity;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.line.processing.ProductionSettings;
import cn.mcpl.line.processing.ProductionSettings.Unit;
import java.math.BigDecimal;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import mekanism.api.Upgrade;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 用真实蓝图和当前模组注册表检查规划设置，不依赖客户端或调试权限。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ProductionSettingsGameTests {
    private ProductionSettingsGameTests() {}

    @GameTest(template = "internal_test")
    public static void productionUnits(GameTestHelper helper) {
        String[] values = {"1200", "60", "1", "1200", "60", "60000", "1000"};
        for (var unit : Unit.values()) {
            helper.assertTrue(unit.perTick("1200").compareTo(new BigDecimal(values[unit.ordinal()])) == 0, unit.key());
        }
        helper.assertTrue(Unit.ITEMS_MINUTE.perTick("60").equals(new BigDecimal("0.05"))
              && Unit.BUCKET_SECOND.perTick(".5").compareTo(BigDecimal.valueOf(25)) == 0, "Decimal rates");
        for (String text : new String[]{"", ".", "0", "-5", "1..2", "1e8", "1234567890123456789"}) {
            helper.assertTrue(Unit.MB.perTick(text) == null, "Invalid rate accepted " + text);
        }
        helper.assertTrue(Unit.choices(Medium.FLUID).equals(Unit.choices(Medium.CHEMICAL))
              && !Unit.choices(Medium.ITEM).contains(Unit.MB), "Mixed units");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void independentStages(GameTestHelper helper) {
        var reactors = LineBlueprint.builtin("hdpe_pellets").graph().nodes().stream()
              .filter(n -> n.machine() == GraphDefinition.Machine.REACTING).toList();
        var first = reactors.getFirst();
        var second = reactors.getLast();
        var edits = new HashMap<Integer, Spec>();
        var custom = ProductionSettings.configure(first, DeviceIdentity.BASE, Map.of(Upgrade.ENERGY, 2));
        edits.put(first.id(), custom);
        var global = Map.of(Upgrade.SPEED, 4, Upgrade.ENERGY, 3);
        var settings = new ProductionSettings(8, "1", Unit.ITEMS, 4, false, global, edits);
        edits.clear();
        helper.assertTrue(first.id() != second.id() && settings.candidate(first).equals(custom)
              && settings.candidate(second).speed() == 4 && settings.candidate(second).energy() == 3, "Shared stage override");
        var reset = new ProductionSettings(8, "1", Unit.ITEMS, 4, false, global, edits);
        helper.assertTrue(reset.candidate(first).equals(settings.candidate(second)), "Reset did not inherit global settings");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void stageModels(GameTestHelper helper) {
        // 实际注册的每个等级、附属机型都要能从满配切回普通机，不能遗留不支持的升级。
        for (String name : new String[]{"hdpe_pellets", "fissile_fuel", "ore_5x"}) {
            for (var node : LineBlueprint.builtin(name).graph().nodes()) {
                if (node.external() || node.machine().device() == null) continue;
                var type = node.machine().device();
                var levels = new EnumMap<Upgrade, Integer>(Upgrade.class);
                for (var upgrade : ProductionSettings.upgrades()) ProductionSettings.adjust(levels, upgrade, 999);
                for (var model : ProductionSettings.models(node)) {
                    var spec = ProductionSettings.configure(node, model, levels);
                    helper.assertTrue(type.valid(spec) && spec.identity().equals(model), "Invalid model " + spec);
                    for (var upgrade : ProductionSettings.upgrades()) {
                        int expected = type.supports(model, upgrade) ? MekDevices.upgradeLimit(upgrade) : 0;
                        helper.assertTrue(MekDevices.counts(spec).getOrDefault(upgrade, 0) == expected,
                              "Incorrect upgrade " + upgrade + " on " + spec);
                    }
                    var base = ProductionSettings.configure(node, DeviceIdentity.BASE, MekDevices.counts(spec));
                    helper.assertTrue(type.valid(base) && base.stack() == 0, "Stale upgrade " + base);
                }
            }
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void productionPreferences(GameTestHelper helper) {
        var graph = LineBlueprint.builtin("ethene").graph();
        var outlets = ProductionSettings.outlets(graph);
        helper.assertTrue(outlets.size() == 3 && outlets.stream().allMatch(n -> n.kind() == GraphDefinition.Kind.OUTPUT),
              "Expected three outlets");
        var levels = new EnumMap<Upgrade, Integer>(Upgrade.class);
        for (var upgrade : MekDevices.upgradeItems().keySet()) {
            if (upgrade != Upgrade.FILTER && upgrade != Upgrade.MUFFLING && !MekDevices.isMembraneUpgrade(upgrade)) {
                ProductionSettings.adjust(levels, upgrade, 999);
            }
        }
        var settings = new ProductionSettings(6, "1", Unit.MB, 8, true, levels, Map.of());
        ProductionSettings.adjust(levels, Upgrade.SPEED, 0);
        helper.assertTrue(settings.levels().get(Upgrade.SPEED) == Upgrade.SPEED.getMax()
              && (MekDevices.empoweredSpeed() == null || !levels.containsKey(MekDevices.empoweredSpeed())), "Upgrade prerequisites");
        for (var node : graph.nodes()) {
            if (node.external()) continue;
            var type = node.machine().device();
            var spec = settings.candidate(node);
            var expected = type.available(DeviceIdentity.LARGE) ? DeviceIdentity.LARGE : DeviceIdentity.standard(type.tierCount() - 1);
            helper.assertTrue(spec.identity().equals(expected) && type.valid(spec), "Invalid candidate " + spec);
        }
        helper.succeed();
    }
}
