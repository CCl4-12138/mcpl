package cn.mcpl.line.processing;

import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDefinition.Kind;
import cn.mcpl.graph.GraphDefinition.Link;
import cn.mcpl.graph.GraphDefinition.Node;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.line.processing.NodeProductionPlan.Rate;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.world.level.Level;

/** 从一个目标出口逆推固定配方有向无环图。按每单位终产物归一化，避免在分支处重复计算共用工序。 */
public final class GraphProductionPlan {
    private GraphProductionPlan() {}

    /** 只有物料去向和来源均明确才给出稳态方案。 */
    public sealed interface Result permits Estimate, Blocked {}

    /** 无法安全推断时返回问题节点和端口，空端口表示整个节点受限。 */
    public record Blocked(int node, String port, Reason reason) implements Result {}

    /** 区分缺线、余料堵塞、竞争支路和无法按固定比例折算的工况。 */
    public enum Reason {
        INVALID_OUTLET, DISCONNECTED, UNLOCKED, NO_RECIPE, INVALID_DEVICE, UNSUPPORTED,
        NO_SINK, COMPETING_ROUTE, NUMERIC_LIMIT, BATCH_RESERVE
    }

    /** 目标工况的各端口总流量，含联产的余料。设备负载仍按整组满载计算。 */
    public record Stage(int node, Spec candidate, Map<String, BigDecimal> inputs, Map<String, BigDecimal> outputs,
                        Map<String, BigDecimal> surplus, NodeProductionPlan.Estimate equipment) {}

    /** 原料与外排按外部节点汇总。容量仅针对本次分配比例，功率分别给出装机前后满载上限和目标平均值。 */
    public record Estimate(List<Stage> stages, Map<Integer, BigDecimal> inputs, Map<Integer, BigDecimal> exports,
                           Map<Link, BigDecimal> flows, BigDecimal currentCapacity, BigDecimal projectedCapacity,
                           BigDecimal shortfall, long currentPower, long projectedPower, Optional<BigDecimal> targetPower,
                           int usedSlots) implements Result {}

    /**
     * 按锁定配方、常速、充足供电和按需外排估算。优先从最高优先级来源取料，同级等分。
     * 预算由下游向上游分配，设备取整后仍按原目标传递需求。查询不改变库存、路由或设备。
     */
    public static Result estimate(Level level, GraphDefinition graph, Map<Integer, NodeState> nodes, int outlet,
                                  BigDecimal target, Map<Integer, Spec> candidates, int remainingSlots) {
        return estimate(level, graph, nodes, outlet, Rate.target(target), candidates, remainingSlots);
    }

    /** 菜单传入精确分数，避免每分钟换算的舍入误差在设备数量向上取整时被放大。 */
    static Result estimate(Level level, GraphDefinition graph, Map<Integer, NodeState> nodes, int outlet,
                           Rate target, Map<Integer, Spec> candidates, int remainingSlots) {
        var first = solve(level, graph, nodes, outlet, target, candidates, remainingSlots, Map.of());
        if (!(first instanceof Estimate plan) || plan.shortfall().signum() != 0) return first;
        // 先按平均流量求解，再检查低优先级外排抢走脉冲产物的风险。补机时重新核算整线额度和耗电。
        var reserve = BatchReserve.minimum(level, nodes, plan);
        return reserve.isEmpty() ? first : solve(level, graph, nodes, outlet, target, candidates, remainingSlots, reserve);
    }

    private static Result solve(Level level, GraphDefinition graph, Map<Integer, NodeState> nodes, int outlet,
                                Rate goal, Map<Integer, Spec> candidates, int remainingSlots,
                                Map<Integer, Integer> reserve) {
        if (remainingSlots < 0) throw new IllegalArgumentException("Negative device budget");
        var end = nodes.get(outlet);
        if (end == null || end.definition().kind() != Kind.OUTPUT) return new Blocked(outlet, "", Reason.INVALID_OUTLET);
        var routing = new Routing(graph, outlet);
        String endPort = end.definition().externalPort().id();
        if (!routing.supply(outlet, endPort, Rate.ONE)) return new Blocked(outlet, endPort, Reason.DISCONNECTED);
        var stages = new ArrayList<Stage>();
        var inputs = new HashMap<Integer, Rate>();
        Rate current = null, projected = null;
        long before = 0, after = 0;
        Rate powerPerUnit = Rate.ZERO;
        boolean uniform = true;
        int used = 0;
        for (var node : graph.topologicalOrder().reversed()) {
            int id = node.id();
            var demand = routing.demand.get(id);
            if (demand == null) continue;
            if (node.kind() == Kind.INPUT) {
                if (routing.links.stream().anyMatch(link -> link.from() == id && !routing.flows.containsKey(link))) {
                    return new Blocked(id, node.externalPort().id(), Reason.COMPETING_ROUTE);
                }
                inputs.put(id, demand.get(node.externalPort().id()));
                continue;
            }
            var state = nodes.get(id);
            if (state == null) return new Blocked(id, "", Reason.DISCONNECTED);
            if (node.recipe().isEmpty()) return new Blocked(id, "", Reason.UNLOCKED);
            if (state.devices() == null || node.machine() == GraphDefinition.Machine.ACTIVATING
                  || GraphRecipes.isHeavyWaterPump(state.execution())) return new Blocked(id, "", Reason.UNSUPPORTED);
            var spec = candidates.get(id);
            if (!NodeProductionPlan.validCandidate(node.machine().device(), spec)) {
                return new Blocked(id, "", Reason.INVALID_DEVICE);
            }
            try {
                var operation = NodeProductionPlan.recipe(level, state);
                if (operation == null) return new Blocked(id, "", Reason.NO_RECIPE);
                // 同一输出口的分支需求已累加。不同产物由同一次加工产生，只取所需加工次数的最大值。
                Rate runs = Rate.ZERO;
                for (var entry : demand.entrySet()) {
                    long units = operation.outputs().getOrDefault(entry.getKey(), 0L);
                    if (units <= 0) return new Blocked(id, entry.getKey(), Reason.NO_RECIPE);
                    runs = runs.max(entry.getValue().scale(1, units));
                }
                var yields = new HashMap<String, Rate>();
                var surplus = new HashMap<String, Rate>();
                for (var output : operation.outputs().entrySet()) {
                    String port = output.getKey();
                    var produced = runs.scale(output.getValue(), 1);
                    yields.put(port, produced);
                    var extra = produced.minus(demand.getOrDefault(port, Rate.ZERO));
                    if (!extra.equals(Rate.ZERO)) surplus.put(port, extra);
                    var blocked = routing.drain(node, port, extra);
                    if (blocked != null) return blocked;
                }
                var needs = new HashMap<String, Rate>();
                for (var input : operation.inputs().entrySet()) {
                    String port = input.getKey();
                    long units = input.getValue();
                    if (operation.perTickChemical() && GraphRecipes.SECOND_IN.equals(port)) {
                        units = charge(node, operation, spec, port, input.getValue());
                        // 不同升级组每批试剂用量不一致时，实际消耗还取决于组内调度顺序。
                        for (var group : state.devices().groups()) {
                            if (charge(node, operation, group.spec(), port, input.getValue()) != units) {
                                return new Blocked(id, port, Reason.UNSUPPORTED);
                            }
                        }
                    }
                    var required = runs.scale(units, 1);
                    if (!routing.supply(id, port, required)) return new Blocked(id, port, Reason.DISCONNECTED);
                    needs.put(port, required);
                }
                // 任一被需求的产物都可用于设备换算，但必须按联产后的实际总量计算。
                String reference = demand.keySet().stream().sorted().findFirst().orElseThrow();
                var ratio = yields.get(reference);
                remainingSlots = Math.min(remainingSlots, state.devices().controllerSlotsRemaining());
                int minimum = reserve.getOrDefault(id, 0);
                var calculation = NodeProductionPlan.calculate(state, reference, ratio.times(goal), spec, operation,
                      remainingSlots - used, minimum);
                if (calculation instanceof NodeProductionPlan.Unavailable failure) {
                    return new Blocked(id, reference, switch (failure) {
                        case INVALID_DEVICE -> Reason.INVALID_DEVICE;
                        case NUMERIC_LIMIT -> Reason.NUMERIC_LIMIT;
                        case NO_RECIPE, INVALID_OUTPUT -> Reason.NO_RECIPE;
                        case UNSUPPORTED -> Reason.UNSUPPORTED;
                    });
                }
                var capacity = (NodeProductionPlan.Computed) calculation;
                var equipment = capacity.estimate();
                if (equipment.additional() < minimum) return new Blocked(id, reference, Reason.BATCH_RESERVE);
                used += equipment.additional() * spec.identity().weight();
                before = Math.addExact(before, equipment.current().power());
                after = Math.addExact(after, equipment.projected().power());
                // 每个节点能力换算成终产物单位后取最小值，不能把共用上游的能力在各分支重复计入。
                var oldLimit = capacity.current().divide(ratio);
                var newLimit = capacity.projected().divide(ratio);
                // 同配置每份耗电相同，按目标利用率折算。混装时各组分担量取决于调度，不猜平均值。
                if (newLimit.equals(Rate.ZERO) || state.devices().groups().stream().anyMatch(g -> !g.spec().equals(spec))) {
                    uniform = false;
                } else {
                    powerPerUnit = powerPerUnit.plus(Rate.ONE.scale(equipment.projected().power(), 1).divide(newLimit));
                }
                current = current == null ? oldLimit : current.min(oldLimit);
                projected = projected == null ? newLimit : projected.min(newLimit);
                stages.add(new Stage(id, spec, scale(needs, goal), scale(yields, goal), scale(surplus, goal), equipment));
            } catch (ArithmeticException overflow) {
                return new Blocked(id, "", Reason.NUMERIC_LIMIT);
            }
        }
        if (stages.isEmpty()) return new Blocked(outlet, endPort, Reason.DISCONNECTED);
        var shortfall = goal.minus(projected);
        Optional<BigDecimal> targetPower = uniform && shortfall.equals(Rate.ZERO)
              ? Optional.of(powerPerUnit.times(goal).decimal()) : Optional.empty();
        return new Estimate(List.copyOf(stages.reversed()), scale(inputs, goal), scale(routing.exports, goal),
              scale(routing.flows, goal), current.decimal(), projected.decimal(), shortfall.decimal(),
              before, after, targetPower, used);
    }

    private static long charge(Node node, GraphRecipes.Operation operation, Spec spec, String port, long units) {
        return MachineWork.of(node.machine(), spec, operation).inputUnits(node.machine(), spec, operation, port, units);
    }

    private static <K> Map<K, BigDecimal> scale(Map<K, Rate> rates, Rate target) {
        var amounts = new HashMap<K, BigDecimal>();
        rates.forEach((key, rate) -> amounts.put(key, rate.times(target).decimal()));
        return Map.copyOf(amounts);
    }

    /** 只为本次预览记录每条连线的份额。余料外排不再反向生成加工需求。 */
    private static final class Routing {
        final GraphDefinition graph;
        final List<Link> links;
        final Map<Integer, Map<String, Rate>> demand = new HashMap<>();
        final Map<Integer, Rate> exports = new HashMap<>();
        final Map<Link, Rate> flows = new HashMap<>();

        Routing(GraphDefinition graph, int outlet) {
            this.graph = graph;
            links = graph.links().stream().filter(graph::linkEnabled).toList();
            exports.put(outlet, Rate.ONE);
        }

        boolean supply(int node, String port, Rate amount) {
            var sources = links.stream().filter(l -> l.to() == node && l.toPort().equals(port)).toList();
            if (sources.isEmpty()) return false;
            var active = highest(sources);
            var share = amount.scale(1, active.size());
            for (var link : active) {
                flows.put(link, share);
                demand.computeIfAbsent(link.from(), ignored -> new HashMap<>()).merge(link.fromPort(), share, Rate::plus);
            }
            return true;
        }

        /** 未纳入求解的支路不能抢占原料。低优先级出口只抽取满足下游之后的剩余量。 */
        Blocked drain(Node node, String port, Rate extra) {
            var outgoing = links.stream().filter(l -> l.from() == node.id() && l.fromPort().equals(port)).toList();
            var drains = outgoing.stream().filter(l -> !flows.containsKey(l)).toList();
            var minimum = outgoing.stream().filter(flows::containsKey).mapToInt(Link::priority).min();
            for (var link : drains) {
                if (minimum.isPresent() && link.priority() >= minimum.getAsInt()
                      || graph.nodes().stream().noneMatch(n -> n.id() == link.to() && n.kind() == Kind.OUTPUT)) {
                    return new Blocked(node.id(), port, Reason.COMPETING_ROUTE);
                }
            }
            if (extra.equals(Rate.ZERO)) return null;
            var definition = node.port(port);
            if (definition.discard()) return null;
            if (drains.isEmpty()) return definition.overflow() ? null : new Blocked(node.id(), port, Reason.NO_SINK);
            var active = highest(drains);
            var share = extra.scale(1, active.size());
            for (var link : active) {
                flows.put(link, share);
                exports.merge(link.to(), share, Rate::plus);
            }
            return null;
        }

        private static List<Link> highest(List<Link> links) {
            int priority = links.stream().mapToInt(Link::priority).max().orElseThrow();
            return links.stream().filter(l -> l.priority() == priority).toList();
        }
    }
}
