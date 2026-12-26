package cn.mcpl.line;

import cn.mcpl.McplMod;
import cn.mcpl.core.DeviceIdentity;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.line.processing.NodeProductionPlan;
import cn.mcpl.line.processing.NodeProductionPlan.Estimate;
import java.math.BigDecimal;
import mekanism.api.Upgrade;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 对照实际产线的投入、产出和电池扣款，验证常速单节点反推。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class NodeProductionPlanGameTests {
    private NodeProductionPlanGameTests() {}

    /** 按氧气目标反推电解器，用实机一次结算同时校验氢气、水和电量。 */
    @GameTest(template = "internal_test")
    public static void compareSeparatorVariants(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        var type = Type.SEPARATOR;
        for (var identity : java.util.List.of(DeviceIdentity.BASE, DeviceIdentity.LARGE)) {
            if (!type.available(identity)) continue;
            helper.setBlock(pos, net.minecraft.world.level.block.Blocks.AIR);
            helper.setBlock(pos, McplMod.CONTROLLER.get());
            LineBlockEntity line = helper.getBlockEntity(pos);
            line.importBlueprint(LineBlueprint.builtin("ethene"));
            var separator = line.graph.nodes.get(3);
            var spec = type.spec(0, 0, false, false).withIdentity(identity);
            var plan = (Estimate) NodeProductionPlan.estimate(helper.getLevel(), separator, GraphRecipes.SECONDARY,
                  BigDecimal.ONE, spec);
            helper.assertTrue(plan.additional() == 1 && plan.required().intValueExact() == 1, "Unexpected separator count");
            var bay = separator.devices();
            helper.assertTrue(bay.installShared(new ItemStack(type.item(identity)), 1, type).equals("mcpl.ok.installed"),
                  "Could not install separator");
            var load = plan.projected();
            separator.input().insert(100, false);
            LineTestFixtures.tickWithFullBattery(line, helper.getLevel());
            helper.assertTrue(separator.input().amount() == 100 - load.inputs().get(GraphDefinition.IN).longValueExact()
                  && separator.output().amount() == load.outputs().get(GraphDefinition.OUT).longValueExact()
                  && line.graph.portTank(8).amount() == load.outputs().get(GraphRecipes.SECONDARY).longValueExact()
                  && line.battery.capacity() - line.battery.stored() == load.power(), "Electrolysis mismatch: " + identity);
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void compareCrusherTargetToProduction(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        line.importBlueprint(LineBlueprint.builtin("ethene"));
        var crusher = line.graph.nodes.get(4);
        var level = helper.getLevel();
        var spec = Type.CRUSHER.spec(0, 0, false, false);
        var out = GraphDefinition.OUT;
        LineTestFixtures.installMachine(helper, line, 4);
        LineTestFixtures.installMachine(helper, line, 4);
        var plan = (Estimate) NodeProductionPlan.estimate(level, crusher, out, new BigDecimal("0.025"), spec);
        helper.assertTrue(plan.additional() == 1 && plan.required().intValueExact() == 1 && plan.shortfall().signum() == 0
              && plan.projected().outputs().get(out).compareTo(new BigDecimal("0.03")) == 0
              && plan.projected().inputs().get(GraphDefinition.IN).compareTo(new BigDecimal("0.015")) == 0
              && crusher.devices().count() == 2, "Wrong crusher recommendation or preview modified the bay");
        for (int count = 2; count <= 3; count++) {
            if (count == 3) LineTestFixtures.installMachine(helper, line, 4);
            var load = count == 2 ? plan.current() : plan.projected();
            // 下游没有装机，粉碎机的产物留在本节点。每轮完整运行十批，不靠预存产物达标。
            line.battery.add(line.battery.capacity(), false);
            long before = line.battery.stored();
            crusher.input().insert(10 * count, false);
            for (int i = 0; i < 2_000; i++) line.graph.tick(line, level);
            helper.assertTrue(crusher.output().extract(1000, false) == count * 20 && crusher.input().amount() == 0
                  && before - line.battery.stored() == load.power() * 2_000, "Production or power mismatch: " + count);
        }
        var exact = (Estimate) NodeProductionPlan.estimate(level, crusher, out, new BigDecimal("0.03"), spec);
        var above = (Estimate) NodeProductionPlan.estimate(level, crusher, out, new BigDecimal("0.030000000000000001"), spec);
        helper.assertTrue(exact.additional() == 0 && above.additional() == 1, "Rounded before computing count");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void previewMixedFactoryAndReaction(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        line.importBlueprint(LineBlueprint.builtin("ethene"));
        var level = helper.getLevel();
        var crusher = line.graph.nodes.get(4);
        var type = Type.CRUSHER;
        LineTestFixtures.installMachine(helper, line, 4);
        crusher.devices().installShared(new ItemStack(type.item(1)), 1, type);
        var spec = type.spec(0, 0, false, false).withTier(1);
        var mixed = (Estimate) NodeProductionPlan.estimate(level, crusher, GraphDefinition.OUT, new BigDecimal("0.10"), spec);
        helper.assertTrue(mixed.current().outputs().get(GraphDefinition.OUT).compareTo(new BigDecimal("0.04")) == 0
              && mixed.additional() == 2, "Factory channel count mismatch");
        var limited = (Estimate) NodeProductionPlan.estimate(level, crusher, GraphDefinition.OUT,
              new BigDecimal("1e25"), type.spec(1, 0, false, false));
        helper.assertTrue(limited.additional() == crusher.devices().deviceSlotsRemaining(spec.identity())
              && limited.missingUpgrades().get(Upgrade.SPEED) == limited.additional()
              && limited.shortfall().signum() > 0, "Limits must not imply target reached");
        var reaction = line.graph.nodes.get(5);
        var chamber = Type.REACTION_CHAMBER.spec(0, 0, false, false);
        var gas = (Estimate) NodeProductionPlan.estimate(level, reaction, GraphRecipes.SECONDARY, new BigDecimal("2"), chamber);
        helper.assertTrue(gas.additional() == 2 && gas.projected().inputs().size() == 3
              && gas.projected().outputs().get(GraphDefinition.OUT).compareTo(new BigDecimal("0.02")) == 0
              && gas.projected().outputs().get(GraphRecipes.SECONDARY).compareTo(new BigDecimal("2")) == 0
              && reaction.devices().count() == 0, "Secondary target did not preserve co-products");
        helper.assertTrue(NodeProductionPlan.estimate(level, reaction, GraphDefinition.IN, BigDecimal.ONE, chamber)
              == NodeProductionPlan.Unavailable.INVALID_OUTPUT, "Input selected as output");
        helper.succeed();
    }
}
