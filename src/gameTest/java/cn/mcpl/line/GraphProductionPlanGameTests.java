package cn.mcpl.line;

import cn.mcpl.McplMod;
import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDefinition.Link;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.line.processing.GraphProductionPlan;
import cn.mcpl.line.processing.GraphProductionPlan.Blocked;
import cn.mcpl.line.processing.GraphProductionPlan.Estimate;
import cn.mcpl.line.processing.GraphProductionPlan.Reason;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 以反推结果实际装机，核对共用水入口、联产余料和分流汇流的守恒。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class GraphProductionPlanGameTests {
    private GraphProductionPlanGameTests() {}

    private static LineBlockEntity create(GameTestHelper helper, GraphDefinition graph) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        line.replaceGraph(graph);
        return line;
    }

    private static GraphProductionPlan.Result plan(LineBlockEntity line, int outlet, String target, int budget) {
        Map<Integer, Spec> specs = new HashMap<>();
        for (var node : line.graph.definition.nodes()) {
            if (!node.external()) specs.put(node.id(), node.machine().device().spec(0, 0, false, false));
        }
        return GraphProductionPlan.estimate(line.getLevel(), line.graph.definition, line.graph.nodes, outlet,
              new BigDecimal(target), specs, budget);
    }

    private static Estimate estimate(GraphProductionPlan.Result result) {
        if (result instanceof Estimate estimate) return estimate;
        throw new AssertionError("Unexpected refusal " + result);
    }

    @GameTest(template = "internal_test")
    public static void etheneProduction(GameTestHelper helper) {
        checkProduction(helper, LineBlueprint.builtin("ethene").graph(), false);
    }

    @GameTest(template = "internal_test")
    public static void hdpeProduction(GameTestHelper helper) {
        checkProduction(helper, LineBlueprint.builtin("hdpe_pellets").graph(), true);
    }

    @GameTest(template = "internal_test")
    public static void splitAndMergeBiomass(GameTestHelper helper) {
        var graph = LineBlueprint.builtin("ethene").graph();
        var nodes = new ArrayList<>(graph.nodes());
        var crusher = nodes.stream().filter(n -> n.id() == 4).findFirst().orElseThrow();
        nodes.add(new GraphDefinition.Node(11, crusher.kind(), crusher.ports(), crusher.recipe(), "", 100, 220, crusher.machine()));
        var links = new ArrayList<>(graph.links());
        links.add(new Link(2, 11));
        links.add(new Link(11, 5));
        checkProduction(helper, new GraphDefinition("Parallel", nodes, links), false);
    }

    private static void checkProduction(GameTestHelper helper, GraphDefinition graph, boolean hdpe) {
        var line = create(helper, graph);
        int outlet = hdpe ? 8 : 6;
        String target = hdpe ? "0.01" : "1";
        int count = hdpe ? 6 : 4;
        var initial = estimate(plan(line, outlet, target, 64));
        helper.assertTrue(initial.usedSlots() == count && initial.projectedCapacity().compareTo(new BigDecimal(target)) == 0
              && initial.shortfall().signum() == 0 && initial.currentCapacity().signum() == 0
              && initial.inputs().get(1).compareTo(new BigDecimal("1.1")) == 0
              && initial.inputs().get(2).compareTo(new BigDecimal("0.01")) == 0,
              "Incorrect joint demand " + initial);
        if (line.graph.nodes.containsKey(11)) {
            helper.assertTrue(initial.flows().get(new Link(2, 11)).compareTo(new BigDecimal("0.005")) == 0
                  && initial.flows().get(new Link(11, 5)).compareTo(new BigDecimal("0.01")) == 0, "Unequal merge");
        }
        var limited = estimate(plan(line, outlet, target, count - 1));
        helper.assertTrue(limited.usedSlots() == count - 1 && limited.shortfall().signum() > 0
              && limited.targetPower().isEmpty(), "Overcommitted budget");
        for (var stage : initial.stages()) {
            for (int i = 0; i < stage.equipment().additional(); i++) LineTestFixtures.installMachine(helper, line, stage.node());
        }
        var installed = estimate(plan(line, outlet, target, 64));
        helper.assertTrue(installed.usedSlots() == 0 && installed.currentPower() == initial.projectedPower()
              && installed.currentCapacity().equals(initial.projectedCapacity()), "Replanned installed devices");
        // 先让内部储罐和出口进入稳态，再对照完整周期内真实注入、抽取和扣电，避免用预存物料冒充产量。
        // 同级均分后，每丸约有 15 mB 氧气先进入内部缓存，填满前外排量低于稳态值。
        int warmup = hdpe ? 80_000 : 30_000;
        var totals = new HashMap<Integer, Long>();
        long energy = 0;
        for (int tick = 0; tick < warmup + 20_000; tick++) {
            for (int id : initial.inputs().keySet()) {
                long amount = line.graph.portTank(id).insert(100_000, false);
                if (tick >= warmup) totals.merge(id, amount, Long::sum);
            }
            LineTestFixtures.tickWithFullBattery(line, helper.getLevel());
            if (tick >= warmup) energy += line.battery.capacity() - line.battery.stored();
            for (int id : initial.exports().keySet()) {
                long amount = line.graph.portTank(id).extract(100_000, false);
                if (tick >= warmup) totals.merge(id, amount, Long::sum);
            }
        }
        var expected = new HashMap<Integer, Long>();
        initial.inputs().forEach((id, rate) -> expected.put(id, rate.multiply(BigDecimal.valueOf(20_000)).longValueExact()));
        initial.exports().forEach((id, rate) -> expected.put(id, rate.multiply(BigDecimal.valueOf(20_000)).longValueExact()));
        long average = initial.targetPower().orElseThrow().longValueExact();
        helper.assertTrue(expected.size() == 5 && totals.equals(expected) && average == (hdpe ? 933L : 305L)
              && energy == average * 20_000 && average < initial.projectedPower(),
              "Steady rates: " + totals + " expected " + expected + " J=" + energy);
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void missingOrCompetingDrain(GameTestHelper helper) {
        var graph = LineBlueprint.builtin("hdpe_pellets").graph();
        var missing = new GraphDefinition("Blocked", graph.nodes().stream().filter(n -> n.id() != 9).toList(),
              graph.links().stream().filter(l -> l.to() != 9).toList());
        var line = create(helper, missing);
        var result = plan(line, 8, "0.01", 64);
        helper.assertTrue(result.equals(new Blocked(3, GraphRecipes.SECONDARY, Reason.NO_SINK)), "Missing drain " + result);
        line.replaceGraph(new GraphDefinition("Competing", graph.nodes(), graph.links().stream()
              .map(link -> link.to() == 10 ? link.withPriority(1) : link).toList()));
        var conflict = plan(line, 8, "0.01", 64);
        helper.assertTrue(conflict.equals(new Blocked(5, GraphRecipes.SECONDARY, Reason.COMPETING_ROUTE)),
              "Unprotected feed " + conflict);
        helper.succeed();
    }
}
