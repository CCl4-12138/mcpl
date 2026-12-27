package cn.mcpl.line;

import cn.mcpl.McplMod;
import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.core.DeviceIdentity;
import cn.mcpl.graph.GraphDefinition.Kind;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.integration.mekanism.MekMachineItems;
import cn.mcpl.line.blueprint.BalancedBlueprint;
import cn.mcpl.line.blueprint.BlueprintPreset;
import cn.mcpl.line.blueprint.EquipmentChecklist;
import cn.mcpl.line.menu.LineMenu;
import cn.mcpl.line.menu.LineMenuTestAccess;
import cn.mcpl.network.LinePackets;
import cn.mcpl.network.ProductionPackets;
import cn.mcpl.line.processing.GraphProductionPlan;
import cn.mcpl.line.processing.GraphCapacity;
import cn.mcpl.line.processing.GraphProductionPlan.Estimate;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import mekanism.api.Upgrade;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 只读取蓝图的设备型号和升级，台数全部重新反推，再用真实节点结算验证输出与电量。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class VariantProductionPlanGameTests {
    private VariantProductionPlanGameTests() {}

    private static LineBlockEntity create(GameTestHelper helper, BalancedBlueprint plan) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, Blocks.AIR);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        line.replaceGraph(plan.graph());
        return line;
    }

    private static Estimate install(GameTestHelper helper, LineBlockEntity line, int outlet, String target,
                                    Map<Integer, Spec> specs) {
        var result = GraphProductionPlan.estimate(helper.getLevel(), line.graph.definition, line.graph.nodes,
              outlet, new BigDecimal(target), specs, line.deviceSlotsRemaining());
        if (!(result instanceof Estimate estimate)) throw new AssertionError("Unexpected rejection " + result);
        helper.assertTrue(estimate.shortfall().signum() == 0, "Cannot reach " + target);
        int slots = line.deviceSlotsRemaining();
        for (var stage : estimate.stages()) {
            var bay = line.graph.nodes.get(stage.node()).devices();
            var spec = stage.candidate();
            int count = stage.equipment().additional();
            var type = MekDevices.type(spec.type());
            var parts = new HashMap<Upgrade, Integer>();
            MekDevices.counts(spec).forEach((upgrade, level) -> parts.put(upgrade, level * count));
            helper.assertTrue(parts.equals(stage.equipment().missingUpgrades()), "Wrong missing upgrades " + spec);
            String status = bay.installShared(MekMachineItems.withUpgrades(spec, count), count, type);
            helper.assertTrue(status.equals("mcpl.ok.installed") && bay.applyBlueprint(Map.of(spec, count)).isEmpty(),
                  "Installation failed " + status + " " + spec);
        }
        helper.assertTrue(slots - line.deviceSlotsRemaining() == estimate.usedSlots(), "Wrong variant weight");
        var installed = GraphProductionPlan.estimate(helper.getLevel(), line.graph.definition, line.graph.nodes,
              outlet, new BigDecimal(target), specs, line.deviceSlotsRemaining());
        helper.assertTrue(installed instanceof Estimate check && check.usedSlots() == 0
              && check.currentPower() == estimate.projectedPower()
              && check.currentCapacity().equals(estimate.projectedCapacity()), "Replanning changed installed load");
        return estimate;
    }

    @GameTest(template = "internal_test")
    public static void advancedEthylene(GameTestHelper helper) {
        runFactoryLine(helper, false, false);
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void advancedPellets(GameTestHelper helper) {
        runFactoryLine(helper, true, false);
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void largeAndStackedFactories(GameTestHelper helper) {
        if (Type.SEPARATOR.available(DeviceIdentity.LARGE) && Type.CRUSHER.available(DeviceIdentity.standard(8))) {
            runFactoryLine(helper, true, true);
        }
        helper.succeed();
    }

    /** 从空布局重新发起规划，只按返回的清单逐组提供物资，禁止用预制蓝图的台数替代反推结果。 */
    private static LineBlockEntity rebuild(GameTestHelper helper, BalancedBlueprint layout, int outlet, String amount,
                                          String unit, Map<Integer, Spec> specs, Estimate reference, boolean copy) {
        var line = create(helper, layout);
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var menu = LineTestFixtures.openMenu(line, player);
        long session = LineMenuTestAccess.buildView(menu).getLong("session");
        var choices = specs.entrySet().stream().map(e -> ProductionPackets.Choice.of(e.getKey(), e.getValue())).toList();
        var request = new ProductionPackets.Request(1, session, 1, line.graphRevision(), outlet, amount, unit, choices);
        var data = LineMenuTestAccess.calculate(menu, player, request).data();
        helper.assertTrue(data.contains("blueprint") && data.getLong("power") == reference.projectedPower()
              && new BigDecimal(data.getString("projected")).compareTo(reference.projectedCapacity()) == 0
              && new BigDecimal(data.getString("average")).compareTo(reference.targetPower().orElseThrow()) == 0,
              "Unexpected report " + data.getString("error") + " target=" + data.getString("target")
                    + " average=" + data.getString("average") + " power=" + data.getLong("power"));
        var text = data.getString("blueprint");
        var plan = BalancedBlueprint.decode(text);
        if (copy) {
            menu.removed(player);
            var pos = new BlockPos(1, 1, 1);
            helper.setBlock(pos, Blocks.AIR);
            helper.setBlock(pos, McplMod.CONTROLLER.get());
            line = helper.getBlockEntity(pos);
            menu = LineTestFixtures.openMenu(line, player);
            session = LineMenuTestAccess.buildView(menu).getLong("session");
            LineMenuTestAccess.applyGraph(menu, player, new LinePackets.Edit(1, session, 1, line.graphRevision(),
                  LineMenu.REVIEW_TARGET, text, Set.of()));
        }
        LineMenuTestAccess.applyGraph(menu, player, new LinePackets.Edit(1, session, 2, line.graphRevision(),
              copy ? LineMenu.APPLY_TARGET : LineMenu.APPLY_PRODUCTION, "1", Set.of()));
        helper.assertTrue(line.equipmentTarget().equals(text) && line.deviceSlotsUsed() == 0, "Invalid target");
        int sequence = 2;
        var checklist = EquipmentChecklist.calculate(plan, LineMenuTestAccess.buildView(menu).getCompound("graph_nodes"));
        for (var part : checklist.totals()) {
            for (int left = part.required(); left > 0;) {
                var stack = new ItemStack(part.item());
                int count = Math.min(left, stack.getMaxStackSize());
                stack.setCount(count);
                helper.assertTrue(player.getInventory().add(stack) && stack.isEmpty(), "Inventory overflow");
                LineMenuTestAccess.command(menu, player, new LinePackets.Command(1, session, ++sequence,
                      LineMenu.LOAD_TARGET, 0, 0, 0, line.graphRevision()));
                left -= count;
            }
        }
        helper.assertTrue(player.getInventory().isEmpty() && line.deviceSlotsUsed() == reference.usedSlots()
              && Set.copyOf(line.exportBalancedBlueprint().groups()).equals(Set.copyOf(plan.groups())),
              "Installation mismatch " + line.exportBalancedBlueprint().groups() + " vs " + plan.groups());
        menu.removed(player);
        return line;
    }

    private static void runFactoryLine(GameTestHelper helper, boolean pellets, boolean addons) {
        var plan = BalancedBlueprint.decode(BlueprintPreset.ADVANCED.encode(pellets ? "hdpe_pellets" : "ethene"));
        var line = create(helper, plan);
        var specs = new HashMap<Integer, Spec>();
        plan.groups().forEach(group -> specs.put(group.node(), group.spec()));
        if (addons) {
            for (int id : new int[]{3, 6}) specs.put(id, specs.get(id).withIdentity(DeviceIdentity.LARGE));
            var stack = MekDevices.upgradeItems().keySet().stream().filter(MekDevices::isStackingUpgrade).findFirst().orElseThrow();
            specs.put(4, MekDevices.withUpgrade(Type.CRUSHER.spec(4, 8, false, false).withTier(8), stack, 1));
        }
        int outlet = pellets ? 8 : 6;
        var estimate = install(helper, line, outlet, pellets ? "0.45" : "45", specs);
        // 每分钟 1200 游戏刻，540 丸/分钟与每刻 0.45 丸应得到同一套设备和耗电。
        line = rebuild(helper, plan, outlet, pellets ? "540" : "900", pellets ? "ITEMS_MINUTE" : "MB_SECOND",
              specs, estimate, pellets);
        // 大型冷凝机可缓存上千万 mB，预填两侧储罐使余料口在采样前进入稳态。
        if (addons) {
            var rotary = line.graph.nodes.get(6);
            var stock = GraphCapacity.estimates(helper.getLevel(), rotary).get(rotary.definition().processingInput());
            rotary.input().insert(stock.batchStock(), false);
            rotary.output().insert(Integer.MAX_VALUE, false);
        }
        var totals = new HashMap<Integer, Long>();
        long spent = 0;
        // 持续供料并抽取所有产物，先填满沿线批次缓存，再统计整段平均值。
        for (int tick = 0; tick < 40_000; tick++) {
            for (var node : plan.graph().nodes()) {
                if (node.kind() == Kind.INPUT) {
                    // 堆叠工厂的竹子处理能力高于目标，只按目标定量投料。
                    int offer = addons && node.id() == 2 ? (tick % 20 == 0 ? 9 : 0) : 100_000;
                    line.graph.portTank(node.id()).insert(offer, false);
                }
            }
            LineTestFixtures.tickWithFullBattery(line, helper.getLevel());
            if (tick >= 20_000) spent += line.battery.capacity() - line.battery.stored();
            for (int id : estimate.exports().keySet()) {
                long extracted = line.graph.portTank(id).extract(100_000, false);
                if (tick >= 20_000) totals.merge(id, extracted, Long::sum);
            }
        }
        double expected = estimate.targetPower().orElseThrow().doubleValue();
        String summary = "MCPL D8 pellets=" + pellets + " addons=" + addons + " slots=" + estimate.usedSlots()
              + " outputs=" + totals + " J/t=" + spent / 20000.0 + " target=" + expected;
        com.mojang.logging.LogUtils.getLogger().info(summary);
        // 采样起止可能截断一批，检查所有副产物，避免靠消耗预填库存掩盖中间节点供料不足。
        for (var export : estimate.exports().entrySet()) {
            double amount = export.getValue().doubleValue() * 20_000;
            helper.assertTrue(Math.abs(totals.get(export.getKey()) - amount) <= amount * 0.003, summary);
        }
        helper.assertTrue(Math.abs(totals.get(outlet) - (pellets ? 9000 : 900000)) <= (pellets ? 12 : 500)
              && Math.abs(spent / 20000.0 - expected) <= expected * 0.003, summary);
    }

    @GameTest(template = "internal_test")
    public static void chemicalUpgradeDemand(GameTestHelper helper) {
        var plan = BalancedBlueprint.decode(BlueprintPreset.ADVANCED.encode("fissile_fuel"));
        var line = create(helper, plan);
        var specs = new HashMap<Integer, Spec>();
        plan.groups().forEach(group -> specs.put(group.node(), group.spec()));
        var machine = Type.DISSOLUTION.spec(0, 0, false, false);
        specs.put(9, machine);
        var before = GraphProductionPlan.estimate(helper.getLevel(), line.graph.definition, line.graph.nodes,
              15, BigDecimal.ONE, specs, line.deviceSlotsRemaining());
        specs.put(9, MekDevices.withUpgrade(machine, Upgrade.CHEMICAL, Upgrade.CHEMICAL.getMax()));
        var after = install(helper, line, 15, "1", specs);
        // 只降低溶解室逐刻消耗的硫酸，沿途减少煤炭投入，氟石和铀锭用量不变。
        helper.assertTrue(before instanceof Estimate original && original.inputs().get(4).compareTo(after.inputs().get(4)) > 0
              && original.inputs().get(8).equals(after.inputs().get(8)) && original.inputs().get(10).equals(after.inputs().get(10))
              && original.targetPower().orElseThrow().compareTo(after.targetPower().orElseThrow()) > 0,
              "Chemical demand before=" + before + " after=" + after.inputs());
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void upgradedEnrichment(GameTestHelper helper) {
        var type = Type.ENRICHER;
        for (int speed : new int[]{0, 8, 16, 32}) {
            if (speed > Upgrade.SPEED.getMax()) continue;
            verifyEnrichment(helper, type.spec(speed, Math.min(Upgrade.ENERGY.getMax(), Math.max(16, speed)), false, true));
        }
        if (MekDevices.empoweredSpeed() != null) {
            var line = create(helper, new BalancedBlueprint(LineTestFixtures.enrichmentFixture().graph(),
                  java.util.List.of(), java.util.List.of()));
            var invalid = type.spec(0, 0, false, false).withEmpowered(1, 0);
            var rejected = GraphProductionPlan.estimate(helper.getLevel(), line.graph.definition, line.graph.nodes,
                  3, BigDecimal.ONE, Map.of(2, invalid), line.deviceSlotsRemaining());
            helper.assertTrue(rejected instanceof GraphProductionPlan.Blocked failure
                  && failure.reason() == GraphProductionPlan.Reason.INVALID_DEVICE, "Missing ordinary speed upgrades");
            var reinforced = type.spec(Upgrade.SPEED.getMax(), Upgrade.ENERGY.getMax(), false, false)
                  .withEmpowered(MekDevices.empoweredSpeed().getMax(), MekDevices.empoweredEnergy().getMax());
            verifyEnrichment(helper, reinforced);
        }
        if (Upgrade.SPEED.getMax() >= 32) verifyEnrichment(helper, type.spec(32, 32, false, false).withTier(1));
        helper.succeed();
    }

    private static void verifyEnrichment(GameTestHelper helper, Spec spec) {
        var plan = new BalancedBlueprint(LineTestFixtures.enrichmentFixture().graph(), java.util.List.of(), java.util.List.of());
        var line = create(helper, plan);
        var estimate = install(helper, line, 3, "0.02", Map.of(2, spec));
        line = rebuild(helper, plan, 3, "0.02", "ITEMS", Map.of(2, spec), estimate, false);
        long output = 0, energy = 0;
        for (int i = 0; i < 400; i++) {
            line.graph.portTank(1).insert(100_000, false);
            LineTestFixtures.tickWithFullBattery(line, helper.getLevel());
            output += line.graph.portTank(3).extract(100_000, false);
            energy += line.battery.capacity() - line.battery.stored();
        }
        com.mojang.logging.LogUtils.getLogger().info("MCPL D8 enrichment {} items={} J={} ticks=400", spec, output, energy);
        helper.assertTrue(output == estimate.projectedCapacity().multiply(BigDecimal.valueOf(400)).longValueExact()
              && energy == estimate.projectedPower() * 400,
              "Full-load mismatch " + spec + " actual=" + output + "/" + energy + " predicted="
                    + estimate.projectedCapacity() + "/" + estimate.projectedPower());
    }
}
