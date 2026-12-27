package cn.mcpl.line;

import cn.mcpl.McplMod;
import cn.mcpl.core.DeviceIdentity;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.line.processing.ProductionSettings;
import cn.mcpl.line.processing.ProductionSettings.Unit;
import java.math.BigDecimal;
import java.util.EnumMap;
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
        var settings = new ProductionSettings(6, "1", Unit.MB, 8, true, levels);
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
