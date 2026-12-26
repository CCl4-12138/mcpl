package cn.mcpl.line;

import static cn.mcpl.line.LineTestFixtures.draftNode;
import static cn.mcpl.line.LineTestFixtures.external;
import static cn.mcpl.line.LineTestFixtures.installMachine;
import static cn.mcpl.line.LineTestFixtures.leftItemInput;
import static cn.mcpl.line.LineTestFixtures.material;
import static cn.mcpl.line.LineTestFixtures.tickWithFullBattery;

import cn.mcpl.McplMod;
import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDefinition.Kind;
import cn.mcpl.graph.GraphDefinition.Link;
import cn.mcpl.graph.GraphDefinition.Machine;
import cn.mcpl.graph.GraphDraft;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.line.processing.ChainProductionPlan;
import cn.mcpl.line.processing.ChainProductionPlan.Blocked;
import cn.mcpl.line.processing.ChainProductionPlan.Estimate;
import cn.mcpl.line.processing.ChainProductionPlan.Reason;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 用粗铁到铁锭的真实配方验证反推、装机额度以及稳态吞吐。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ChainProductionPlanGameTests {
    private ChainProductionPlanGameTests() {}

    /** 先让当前世界解析配方，再按玩家锁定配方后的布局重建，避免硬编码熔炼配方 ID。 */
    private static LineBlockEntity iron(GameTestHelper helper, boolean lock) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var nodes = List.of(external(1, true, material(Medium.ITEM, "minecraft:raw_iron"), "left", 10, 40),
              draftNode(2, Kind.MACHINE, Machine.ENRICHING), draftNode(3, Kind.MACHINE, Machine.SMELTING),
              draftNode(4, Kind.OUTPUT, null));
        var links = List.of(new Link(1, 2), new Link(2, 3), new Link(3, 4));
        var resolved = GraphDraft.resolve(helper.getLevel(), nodes, links);
        line.replaceGraph(new GraphDefinition("Iron", resolved, links));
        if (lock) line.replaceGraph(new GraphDefinition("Iron", resolved.stream().map(node ->
              node.external() ? node : line.graph.nodes.get(node.id()).execution()).toList(), links));
        return line;
    }

    private static Map<Integer, Spec> candidates() {
        return Map.of(2, Type.ENRICHER.spec(0, 0, false, false), 3, Type.SMELTER.spec(0, 0, false, false));
    }

    private static Estimate plan(LineBlockEntity line, String target, int budget) {
        var result = ChainProductionPlan.estimate(line.getLevel(), line.graph.definition, line.graph.nodes, 4,
              new BigDecimal(target), candidates(), budget);
        if (result instanceof Estimate estimate) return estimate;
        throw new AssertionError("Unexpected rejection " + result);
    }

    @GameTest(template = "internal_test")
    public static void ironChainTarget(GameTestHelper helper) {
        verifyIron(helper, 4);
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void ironChainOneShort(GameTestHelper helper) {
        verifyIron(helper, 3);
        helper.succeed();
    }

    private static void verifyIron(GameTestHelper helper, int furnaces) {
        var line = iron(helper, true);
        var estimate = plan(line, "0.02", line.deviceSlotsRemaining());
        helper.assertTrue(estimate.inlet() == 1 && estimate.stages().size() == 2 && estimate.usedSlots() == 5
              && estimate.stages().getFirst().equipment().additional() == 1
              && estimate.stages().getLast().equipment().additional() == 4
              && estimate.inputDemand().compareTo(new BigDecimal("0.015")) == 0
              && estimate.currentCapacity().signum() == 0 && estimate.shortfall().signum() == 0,
              "Unexpected raw iron plan " + estimate);
        installMachine(helper, line, 2);
        for (int i = 0; i < furnaces; i++) installMachine(helper, line, 3);
        var actual = plan(line, "0.02", line.deviceSlotsRemaining());
        helper.assertTrue(actual.usedSlots() == 4 - furnaces && actual.projectedPower() == estimate.projectedPower()
              && actual.currentCapacity().multiply(BigDecimal.valueOf(2000)).intValueExact() == furnaces * 10,
              "Installed capacity mismatch");
        helper.assertTrue(leftItemInput(line).insertItem(0, new ItemStack(Items.RAW_IRON, 45), false).isEmpty(),
              "Could not supply iron");
        var level = helper.getLevel();
        var tank = line.graph.portTank(4);
        // 预热三个周期后清空出口。随后只统计十个完整周期，排除首批等待和历史库存。
        for (int i = 0; i < 600; i++) tickWithFullBattery(line, level);
        tank.extract(tank.amount(), false);
        long energy = 0;
        for (int i = 0; i < 2000; i++) {
            tickWithFullBattery(line, level);
            energy += line.battery.capacity() - line.battery.stored();
        }
        helper.assertTrue(tank.amount() == furnaces * 10 && energy == actual.currentPower() * 2000,
              "Wrong steady output or energy " + tank.amount() + " / " + energy + " at " + actual.currentPower());
    }

    @GameTest(template = "internal_test")
    public static void ironChainBudgetAndPrecision(GameTestHelper helper) {
        var line = iron(helper, true);
        var limited = plan(line, "0.02", 4);
        helper.assertTrue(limited.usedSlots() == 4 && limited.stages().getFirst().equipment().additional() == 0
              && limited.projectedCapacity().signum() == 0 && limited.shortfall().compareTo(new BigDecimal("0.02")) == 0,
              "Reused controller budget");
        var partial = plan(line, "0.016", 5);
        helper.assertTrue(partial.inputDemand().compareTo(new BigDecimal("0.012")) == 0
              && partial.projectedCapacity().compareTo(new BigDecimal("0.02")) == 0,
              "Propagated rounded machine count instead of material demand");
        helper.assertTrue(plan(line, "0.020000000000000001", 10).usedSlots() == 7
              && line.graph.nodes.get(2).devices().count() == 0 && line.graph.nodes.get(3).devices().count() == 0,
              "Lost boundary precision or mutated machines");
        var factory = (Estimate) ChainProductionPlan.estimate(helper.getLevel(), line.graph.definition, line.graph.nodes,
              4, new BigDecimal("0.02"), Map.of(2, candidates().get(2), 3, candidates().get(3).withTier(1)), 3);
        helper.assertTrue(factory.usedSlots() == 3 && factory.stages().getLast().equipment().additional() == 2
              && factory.projectedCapacity().compareTo(new BigDecimal("0.02")) == 0,
              "Six furnace lanes must remain limited by upstream supply");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void rejectAutomaticOrBranchingPaths(GameTestHelper helper) {
        var line = iron(helper, false);
        var level = helper.getLevel();
        var automatic = ChainProductionPlan.estimate(level, line.graph.definition, line.graph.nodes, 4,
              BigDecimal.ONE, candidates(), 64);
        helper.assertTrue(automatic.equals(new Blocked(3, Reason.UNLOCKED)), "Unexpected automatic plan " + automatic);
        line.replaceGraph(GraphDefinition.EMPTY);
        line.importBlueprint(LineBlueprint.builtin("ethene"));
        var branch = ChainProductionPlan.estimate(level, line.graph.definition, line.graph.nodes, 6,
              BigDecimal.ONE, Map.of(), 64);
        helper.assertTrue(branch.equals(new Blocked(5, Reason.BRANCH)), "Unexpected split plan " + branch);
        helper.succeed();
    }
}
