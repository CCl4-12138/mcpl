package cn.mcpl.line.processing;

import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDefinition.Machine;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.line.device.DeviceBay;
import cn.mcpl.machine.UpgradePool;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import mekanism.api.Upgrade;
import net.minecraft.world.level.Level;

/** 按一个输出端口的目标速率反推追加设备。只在请求时计算，按常速满载估算，不改变运行图。 */
public final class NodeProductionPlan {
    private NodeProductionPlan() {}

    /** 无法给出可靠建议时说明原因，避免把未解析的配方误报成零产能。 */
    public sealed interface Result permits Unavailable, Estimate {}

    /** 特殊工况、配方和数值边界需要调用方分别提示。 */
    public enum Unavailable implements Result, Calculation {
        UNSUPPORTED, NO_RECIPE, INVALID_OUTPUT, INVALID_DEVICE, NUMERIC_LIMIT
    }

    /** 按端口 ID 记录满载时每刻的物料量，功率为 J/t。 */
    public record Load(Map<String, BigDecimal> inputs, Map<String, BigDecimal> outputs, long power) {}

    /** required 为理论追加数，additional 为额度内可追加数，升级缺件已扣除节点空闲库存。 */
    public record Estimate(BigInteger required, int additional, Map<Upgrade, Integer> missingUpgrades,
                           Load current, Load projected, BigDecimal shortfall) implements Result {}

    /** 目标单位为件/t 或 mB/t。按新批次配方计算，不用在制批次和最近流量推测满载能力。 */
    public static Result estimate(Level level, NodeState node, String output, BigDecimal target, Spec candidate) {
        var demand = Rate.target(target);
        if (node.definition().external() || node.devices() == null) return Unavailable.UNSUPPORTED;
        var result = calculate(node, output, demand, candidate, recipe(level, node), Integer.MAX_VALUE);
        return switch (result) {
            case Computed computed -> computed.estimate();
            case Unavailable reason -> reason;
        };
    }

    /** 单链需要精确速率换算瓶颈，单节点界面只使用最终的十进制显示值。 */
    sealed interface Calculation permits Computed, Unavailable {}

    /** 保留选定端口在追加前后的精确产能。 */
    record Computed(Estimate estimate, Rate current, Rate projected) implements Calculation {}

    static boolean validCandidate(MekDevices.Type type, Spec spec) {
        return spec != null && type.valid(spec) && MekDevices.clearIneligibleEmpowered(spec).equals(spec);
    }

    static Calculation calculate(NodeState node, String output, Rate target, Spec candidate,
                                 GraphRecipes.Operation operation, int remainingSlots) {
        return calculate(node, output, target, candidate, operation, remainingSlots, 0);
    }

    static Calculation calculate(NodeState node, String output, Rate target, Spec candidate,
                                 GraphRecipes.Operation operation, int remainingSlots, int minimum) {
        var machine = node.definition().machine();
        if (node.definition().external() || node.devices() == null || machine == Machine.ACTIVATING
              || node.towers() != null) return Unavailable.UNSUPPORTED;
        var type = machine.device();
        if (!validCandidate(type, candidate)) {
            return Unavailable.INVALID_DEVICE;
        }
        try {
            if (operation == null) return Unavailable.NO_RECIPE;
            if (operation.outputs().getOrDefault(output, 0L) <= 0) return Unavailable.INVALID_OUTPUT;
            var bay = node.devices();
            var total = new Totals();
            int matching = 0;
            for (var group : bay.groups()) {
                if (group.spec().equals(candidate)) matching += group.count();
                total.include(node, operation, group.spec(), group.count());
            }
            var single = new Totals();
            long singleLanes = single.include(node, operation, candidate, 1);
            var unit = single.outputs.get(output);
            if (unit == null || unit.numerator.signum() == 0) return Unavailable.INVALID_DEVICE;
            var current = total.load();
            var before = total.outputs.getOrDefault(output, Rate.ZERO);
            var gap = target.minus(before);
            BigInteger required = gap.ceilDivide(unit).max(BigInteger.valueOf(minimum));
            int limit = Math.min(bay.deviceSlotsRemaining(candidate.identity()), remainingSlots / candidate.identity().weight());
            if (matching == 0 && bay.groups().size() >= DeviceBay.MAX_GROUPS) limit = 0;
            var upgrades = MekDevices.counts(candidate);
            for (var entry : upgrades.entrySet()) {
                limit = Math.min(limit, (UpgradePool.MAX_HELD - bay.allocated(type, entry.getKey())) / entry.getValue());
            }
            int additional = required.min(BigInteger.valueOf(limit)).intValueExact();
            var missing = new EnumMap<Upgrade, Integer>(Upgrade.class);
            for (var entry : upgrades.entrySet()) {
                int need = additional * entry.getValue() - bay.withdrawable(type, entry.getKey());
                if (need > 0) missing.put(entry.getKey(), need);
            }
            if (additional > 0) {
                // 同配置会合并成一个组，执行层每组可结算的份数有 int 边界。
                if ((long) (matching + additional) * singleLanes > Integer.MAX_VALUE) return Unavailable.NUMERIC_LIMIT;
                total.include(node, operation, candidate, additional);
            }
            var after = total.outputs.getOrDefault(output, Rate.ZERO);
            return new Computed(new Estimate(required, additional, Map.copyOf(missing), current, total.load(),
                  target.minus(after).decimal()), before, after);
        } catch (ArithmeticException overflow) {
            return Unavailable.NUMERIC_LIMIT;
        }
    }

    /** 普通物品机由运行时按真实输入解析，其余节点直接用当前世界的配方。 */
    static GraphRecipes.Operation recipe(Level level, NodeState node) {
        if (node.machine() == null) return GraphRecipes.resolve(level, node.execution());
        var process = node.machine().recipe(level);
        return process == null ? null : new GraphRecipes.Operation(
              Map.of(GraphDefinition.IN, process.inputs().get(node.input())),
              Map.of(GraphDefinition.OUT, process.outputs().get(node.output())), 1, false, 0, 0);
    }

    /** 累计各组独立周期的产出、原料和耗电，包含未被选为目标的副产物。 */
    private static final class Totals {
        final Map<String, Rate> inputs = new HashMap<>();
        final Map<String, Rate> outputs = new HashMap<>();
        long power;

        /** 返回本组并行份数。未安装对应过滤或离子膜升级的泵不贡献产能。 */
        long include(NodeState node, GraphRecipes.Operation recipe, Spec spec, int count) {
            var machine = node.definition().machine();
            if (machine == Machine.PUMP) {
                if (!GraphRecipes.eligiblePump(node.execution(), spec)) return 0;
                recipe = GraphRecipes.pumpYield(node.execution(), recipe, spec);
                if (recipe == null) return 0;
            }
            var work = MachineWork.of(machine, spec, recipe);
            long parallel = Math.multiplyExact(work.operationsPerChannel(), (long) spec.identity().channels());
            // 高倍率工厂可能在一个周期内产出超过槽容量。按能实际预扣和预留的份数同时折算产量与耗电。
            for (var port : node.execution().ports()) {
                if (port.discard() || (port.input() && GraphRecipes.isHeavyWaterPump(node.execution()))) continue;
                long units = (port.input() ? recipe.inputs() : recipe.outputs()).getOrDefault(port.id(), 0L);
                if (units == 0) continue;
                if (port.input()) units = work.inputUnits(machine, spec, recipe, port.id(), units);
                parallel = Math.min(parallel, node.storage().plannedCapacity(port, spec) / units);
            }
            long lanes = Math.multiplyExact(parallel, count);
            if (lanes > Integer.MAX_VALUE) throw new ArithmeticException("Operation limit");
            // 计时机每刻为所有并行份数付费，只有物料速率需要除以周期。
            long cost = switch (machine.model()) {
                case IMMEDIATE -> MekDevices.immediateCost(machine.device(), spec, recipe.energyMultiplier());
                case ITEM -> MekDevices.stepCost(machine.device(), spec);
                default -> MekDevices.stepCost(machine.device(), spec, recipe.extraEnergy());
            };
            power = Math.addExact(power, Math.multiplyExact(cost, lanes));
            if (!GraphRecipes.isHeavyWaterPump(node.execution())) {
                for (var input : recipe.inputs().entrySet()) {
                    long units = work.inputUnits(machine, spec, recipe, input.getKey(), input.getValue());
                    inputs.merge(input.getKey(), rate(units, lanes, work.period()), Rate::plus);
                }
            }
            recipe.outputs().forEach((port, units) -> outputs.merge(port, rate(units, lanes, work.period()), Rate::plus));
            return lanes;
        }

        private static Rate rate(long units, long lanes, int period) {
            return new Rate(BigInteger.valueOf(units).multiply(BigInteger.valueOf(lanes)), BigInteger.valueOf(period));
        }

        Load load() {
            return new Load(decimals(inputs), decimals(outputs), power);
        }

        private static Map<String, BigDecimal> decimals(Map<String, Rate> rates) {
            var result = new HashMap<String, BigDecimal>();
            rates.forEach((id, rate) -> result.put(id, rate.decimal()));
            return Map.copyOf(result);
        }
    }

    /** 保留精确分数直到台数向上取整，避免循环小数导致恰好达标时多推荐一台。 */
    record Rate(BigInteger numerator, BigInteger denominator) {
        static final Rate ZERO = new Rate(BigInteger.ZERO, BigInteger.ONE);
        static final Rate ONE = new Rate(BigInteger.ONE, BigInteger.ONE);

        // 汇流后再分流会反复相乘分母，每次运算后约分以限制中间整数大小。
        Rate {
            if (denominator.signum() <= 0) throw new ArithmeticException("Invalid denominator");
            var gcd = numerator.gcd(denominator);
            numerator = numerator.divide(gcd);
            denominator = denominator.divide(gcd);
        }

        Rate times(Rate other) {
            return new Rate(numerator.multiply(other.numerator), denominator.multiply(other.denominator));
        }

        Rate divide(Rate other) {
            return new Rate(numerator.multiply(other.denominator), denominator.multiply(other.numerator));
        }

        Rate max(Rate other) {
            return numerator.multiply(other.denominator).compareTo(other.numerator.multiply(denominator)) >= 0 ? this : other;
        }

        static Rate target(BigDecimal value) {
            if (value.signum() < 0 || value.precision() > 64 || value.scale() < -64 || value.scale() > 64) {
                throw new IllegalArgumentException("Invalid production target");
            }
            return new Rate(value.unscaledValue().multiply(BigInteger.TEN.pow(Math.max(0, -value.scale()))),
                  BigInteger.TEN.pow(Math.max(0, value.scale())));
        }

        Rate scale(long units, long per) {
            return new Rate(numerator.multiply(BigInteger.valueOf(units)), denominator.multiply(BigInteger.valueOf(per)));
        }

        Rate min(Rate other) {
            return numerator.multiply(other.denominator).compareTo(other.numerator.multiply(denominator)) <= 0 ? this : other;
        }

        Rate plus(Rate other) {
            return new Rate(numerator.multiply(other.denominator).add(other.numerator.multiply(denominator)),
                  denominator.multiply(other.denominator));
        }

        Rate minus(Rate other) {
            return new Rate(numerator.multiply(other.denominator).subtract(other.numerator.multiply(denominator))
                  .max(BigInteger.ZERO), denominator.multiply(other.denominator));
        }

        BigInteger ceilDivide(Rate unit) {
            var divisor = denominator.multiply(unit.numerator);
            return numerator.multiply(unit.denominator).add(divisor).subtract(BigInteger.ONE).divide(divisor);
        }

        BigDecimal decimal() {
            return new BigDecimal(numerator).divide(new BigDecimal(denominator), MathContext.DECIMAL128);
        }
    }
}
