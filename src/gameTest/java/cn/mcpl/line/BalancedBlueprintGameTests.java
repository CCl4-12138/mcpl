package cn.mcpl.line;

import static cn.mcpl.line.LineTestFixtures.enrichmentFixture;
import static cn.mcpl.line.LineTestFixtures.placeGraph;

import cn.mcpl.McplMod;
import cn.mcpl.config.McplConfig;
import cn.mcpl.core.DeviceIdentity;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.line.blueprint.BalancedBlueprint;
import cn.mcpl.line.blueprint.BalancedBlueprint.Group;
import java.util.List;
import mekanism.api.Upgrade;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 在真实注册表中对照普通布局、装机目标及运行中控制器，验证蓝图不搬运资产。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class BalancedBlueprintGameTests {
    private BalancedBlueprintGameTests() {}

    @GameTest(template = "internal_test")
    public static void layoutsAndTargetsStaySeparate(GameTestHelper helper) {
        for (var example : LineBlueprint.examples()) {
            var layout = LineBlueprint.builtin(example.id());
            var text = layout.encode();
            helper.assertTrue(text.contains("\"version\":5") && LineBlueprint.decode(text).equals(layout), "Layout changed: " + example.id());
            var plan = new BalancedBlueprint(layout.graph(), List.of(), List.of());
            roundTrip(helper, plan);
            rejects(helper, () -> LineBlueprint.decode(plan.encode()));
            rejects(helper, () -> BalancedBlueprint.decode(text));
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void deviceTargetsRespectCoverageAndVariants(GameTestHelper helper) {
        var layout = enrichmentFixture().graph();
        var factory = Type.ENRICHER.spec(8, 8, false, false).withTier(3);
        var base = Type.ENRICHER.spec(0, 0, false, false);
        var plan = new BalancedBlueprint(layout, List.of(new Group(2, factory, 2), new Group(2, base, 1),
              new Group(2, factory, 4), new Group(2, base.withTier(3), 1)), List.of());
        helper.assertTrue(plan.groups().size() == 3 && plan.groups().getFirst().count() == 6, "Lost partial upgrade coverage");
        roundTrip(helper, plan);
        if (MekDevices.empoweredSpeed() != null) {
            rejects(helper, () -> new BalancedBlueprint(layout, List.of(new Group(2, base.withEmpowered(1, 0), 1)), List.of()));
            var boosted = Type.ENRICHER.spec(Upgrade.SPEED.getMax(), Upgrade.ENERGY.getMax(), false, false).withEmpowered(4, 3);
            roundTrip(helper, new BalancedBlueprint(layout, List.of(new Group(2, boosted, 1)), List.of()));
        }
        if (Type.ENRICHER.available(DeviceIdentity.standard(8))) {
            roundTrip(helper, new BalancedBlueprint(layout, List.of(new Group(2, factory.withTier(8), 1)), List.of()));
        }
        var large = new Group(3, Type.SEPARATOR.spec(0, 0, false, false).withIdentity(DeviceIdentity.LARGE), 1);
        var fusion = LineBlueprint.builtin("fusion_fuel").graph();
        if (Type.SEPARATOR.available(DeviceIdentity.LARGE)) {
            roundTrip(helper, new BalancedBlueprint(fusion, List.of(large), List.of()));
        } else {
            rejects(helper, () -> new BalancedBlueprint(fusion, List.of(large), List.of()));
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void exportCapturesOnlyInstalledEquipment(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        placeGraph(helper, pos, "fusion_fuel");
        LineBlockEntity line = helper.getBlockEntity(pos);
        var bay = line.graph.nodes.get(3).devices();
        LineTestFixtures.installMachine(helper, line, 3);
        var towers = line.graph.nodes.get(5).towers();
        towers.assemble(3, 1, null);
        towers.assemble(18, 1, null);
        towers.attach(1, new ItemStack(Type.HEATER.item()));
        towers.powerAll(500, true);
        towers.power(1, 250);
        var captured = line.exportBalancedBlueprint();
        var bank = captured.towers().stream().filter(b -> b.node() == 5).findFirst().orElseThrow();
        var first = bank.units().getFirst();
        var last = bank.units().getLast();
        helper.assertTrue(bank.defaultPower() == 500 && first.height() == 3 && first.heater().orElseThrow().power() == 250
              && last.height() == 18 && last.heater().isEmpty(), "Lost individual tower settings");
        helper.assertTrue(captured.groups().size() == 1 && captured.groups().getFirst().node() == 3, "Missing separator");
        roundTrip(helper, captured);
        rejects(helper, () -> BalancedBlueprint.decode(captured.encode().replace("\"height\":18", "\"height\":19")));
        rejects(helper, () -> BalancedBlueprint.decode(captured.encode().replace("\"power\":250", "\"power\":-1")));
        rejects(helper, () -> new BalancedBlueprint(captured.graph(), captured.groups(), List.of(bank, bank)));
        line.battery.add(line.battery.capacity(), false);
        helper.assertTrue(towers.tank(1, true).insert(100, false) == 100, "Could not fill tower");
        helper.assertTrue(captured.equals(line.exportBalancedBlueprint()), "Stock or energy leaked into blueprint");
        bay.planNodeAllocation(Type.SEPARATOR, 1, Upgrade.SPEED, 1);
        helper.assertTrue(bay.upgradeMaintenancePending(), "Expected pending allocation");
        try {
            line.exportBalancedBlueprint();
            helper.fail("Pending maintenance must block export");
        } catch (IllegalStateException expected) {
            helper.assertTrue(bay.upgradeMaintenancePending() && bay.count() == 1, "Failed export mutated the node");
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void rejectInvalidTargets(GameTestHelper helper) {
        var graph = enrichmentFixture().graph();
        var spec = Type.ENRICHER.spec(0, 0, false, false);
        var group = new Group(2, spec, 1);
        var text = new BalancedBlueprint(graph, List.of(group), List.of()).encode();
        for (var bad : List.of("0", "-1", "1.5", "4294967297", "99999")) {
            rejects(helper, () -> BalancedBlueprint.decode(text.replace("\"count\":1", "\"count\":" + bad)));
        }
        rejects(helper, () -> BalancedBlueprint.decode(text + " ".repeat(LineBlueprint.MAX_TEXT)));
        rejects(helper, () -> BalancedBlueprint.decode(text.replace("standard", "unknown")));
        rejects(helper, () -> new BalancedBlueprint(graph, List.of(new Group(1, spec, 1)), List.of()));
        rejects(helper, () -> new BalancedBlueprint(graph, List.of(group, new Group(2, spec, McplConfig.nodeDeviceLimit())), List.of()));
        rejects(helper, () -> new BalancedBlueprint(graph, List.of(), List.of(new BalancedBlueprint.TowerBank(2, -1, List.of()))));
        helper.succeed();
    }

    private static void roundTrip(GameTestHelper helper, BalancedBlueprint plan) {
        helper.assertTrue(BalancedBlueprint.decode(plan.encode()).equals(plan), "Balanced blueprint did not round-trip");
    }

    private static void rejects(GameTestHelper helper, Runnable action) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        helper.fail("Invalid blueprint was accepted");
    }
}
