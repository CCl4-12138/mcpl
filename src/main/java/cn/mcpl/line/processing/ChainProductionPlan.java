package cn.mcpl.line.processing;

import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDefinition.Kind;
import cn.mcpl.graph.GraphDefinition.Machine;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.line.processing.NodeProductionPlan.Rate;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import net.minecraft.world.level.Level;

/** 沿选定出口反推固定配方单链。只读取当前图，独立的其他产线不参与计算。 */
public final class ChainProductionPlan {
    private ChainProductionPlan() {}

    /** 只有完整走到入口才返回装机建议，避免误用半条链的估算。 */
    public sealed interface Result permits Estimate, Blocked {}

    /** 标出第一个无法继续反推的节点。 */
    public record Blocked(int node, Reason reason) implements Result {}

    /** 区分拓扑限制、配方或设备缺失以及数值越界。 */
    public enum Reason {
        INVALID_OUTLET, DISCONNECTED, BRANCH, CYCLE, UNLOCKED, UNSUPPORTED, NO_RECIPE, INVALID_DEVICE, NUMERIC_LIMIT
    }

    /** 两个需求速率对应指定目标，设备估算中的速率对应整台机器满载，二者可能不同。 */
    public record Stage(int node, Spec candidate, BigDecimal inputDemand, BigDecimal outputDemand,
                        NodeProductionPlan.Estimate equipment) {}

    /** 工序按入口到出口排列。产能折算为终产物每刻数量，功率为路径上各组同时满载的 J/t。 */
    public record Estimate(int inlet, int outlet, List<Stage> stages, BigDecimal inputDemand,
                           BigDecimal currentCapacity, BigDecimal projectedCapacity, BigDecimal shortfall,
                           long currentPower, long projectedPower, int usedSlots) implements Result {}

    /** 反推期间保留每批比例，正向计算整条链的瓶颈时才把上游能力换成下游产量。 */
    private record Step(Stage stage, long input, long output, NodeProductionPlan.Computed capacity) {}

    /**
     * 每个节点指定一种追加配置。remainingSlots 是整机尚可用的设备额度，可传入更小的规划预算。
     * 额度不足时优先保留靠近出口的建议，仍列出各节点独立的理论缺口，不承诺这是最优分配。
     */
    public static Result estimate(Level level, GraphDefinition graph, Map<Integer, NodeState> nodes, int outlet,
                                  BigDecimal target, Map<Integer, Spec> candidates, int remainingSlots) {
        if (remainingSlots < 0) throw new IllegalArgumentException("Negative device budget");
        var demand = Rate.target(target);
        var end = nodes.get(outlet);
        if (end == null || end.definition().kind() != Kind.OUTPUT) return new Blocked(outlet, Reason.INVALID_OUTLET);
        var visited = new HashSet<Integer>();
        var steps = new ArrayList<Step>();
        int cursor = outlet;
        String port = end.definition().externalPort().id();
        int used = 0;
        while (visited.add(cursor)) {
            var state = nodes.get(cursor);
            if (state == null) return new Blocked(cursor, Reason.DISCONNECTED);
            if (state.definition().kind() == Kind.INPUT) {
                if (steps.isEmpty()) return new Blocked(cursor, Reason.DISCONNECTED);
                return summarize(cursor, outlet, steps, demand, target, used);
            }
            GraphDefinition.Link incoming = null;
            for (var link : graph.links()) {
                if (link.to() != cursor) continue;
                if (incoming != null) return new Blocked(cursor, Reason.BRANCH);
                incoming = link;
            }
            if (incoming == null) return new Blocked(cursor, Reason.DISCONNECTED);
            int source = incoming.from();
            if (graph.links().stream().filter(link -> link.from() == source).count() != 1) {
                return new Blocked(source, Reason.BRANCH);
            }
            if (cursor != outlet) {
                if (state.definition().recipe().isEmpty()) return new Blocked(cursor, Reason.UNLOCKED);
                var machine = state.definition().machine();
                if (state.devices() == null || machine == Machine.ACTIVATING || GraphRecipes.isHeavyWaterPump(state.execution())) {
                    return new Blocked(cursor, Reason.UNSUPPORTED);
                }
                var operation = NodeProductionPlan.recipe(level, state);
                if (operation == null) return new Blocked(cursor, Reason.NO_RECIPE);
                if (operation.inputs().size() != 1 || operation.outputs().size() != 1 || operation.perTickChemical()) {
                    return new Blocked(cursor, Reason.UNSUPPORTED);
                }
                long input = operation.inputs().getOrDefault(incoming.toPort(), 0L);
                long output = operation.outputs().getOrDefault(port, 0L);
                if (input <= 0 || output <= 0) return new Blocked(cursor, Reason.NO_RECIPE);
                var candidate = candidates.get(cursor);
                if (candidate == null) return new Blocked(cursor, Reason.INVALID_DEVICE);
                remainingSlots = Math.min(remainingSlots, state.devices().controllerSlotsRemaining());
                var result = NodeProductionPlan.calculate(state, port, demand, candidate, operation, remainingSlots - used);
                if (result instanceof NodeProductionPlan.Unavailable failure) {
                    return new Blocked(cursor, switch (failure) {
                        case INVALID_DEVICE -> Reason.INVALID_DEVICE;
                        case NUMERIC_LIMIT -> Reason.NUMERIC_LIMIT;
                        case NO_RECIPE, INVALID_OUTPUT -> Reason.NO_RECIPE;
                        case UNSUPPORTED -> Reason.UNSUPPORTED;
                    });
                }
                var capacity = (NodeProductionPlan.Computed) result;
                used += candidate.identity().weight() * capacity.estimate().additional();
                // 按目标而非取整后的满载能力向上游传递，避免每级都放大一遍余量。
                var required = demand.scale(input, output);
                steps.add(new Step(new Stage(cursor, candidate, required.decimal(), demand.decimal(),
                      capacity.estimate()), input, output, capacity));
                demand = required;
            }
            cursor = source;
            port = incoming.fromPort();
        }
        return new Blocked(cursor, Reason.CYCLE);
    }

    private static Result summarize(int inlet, int outlet, List<Step> steps, Rate demand, BigDecimal target, int used) {
        long before = 0, after = 0;
        Rate current = null, projected = null;
        var stages = new ArrayList<Stage>();
        for (var step : steps.reversed()) {
            var stage = step.stage();
            stages.add(stage);
            try {
                before = Math.addExact(before, stage.equipment().current().power());
                after = Math.addExact(after, stage.equipment().projected().power());
            } catch (ArithmeticException overflow) {
                return new Blocked(stage.node(), Reason.NUMERIC_LIMIT);
            }
            var capacity = step.capacity();
            current = current == null ? capacity.current() : current.scale(step.output(), step.input()).min(capacity.current());
            projected = projected == null ? capacity.projected() : projected.scale(step.output(), step.input()).min(capacity.projected());
        }
        return new Estimate(inlet, outlet, List.copyOf(stages), demand.decimal(), current.decimal(), projected.decimal(),
              Rate.target(target).minus(projected).decimal(), before, after, used);
    }
}
