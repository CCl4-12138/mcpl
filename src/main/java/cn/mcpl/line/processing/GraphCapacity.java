package cn.mcpl.line.processing;

import net.minecraft.world.level.Level;
import cn.mcpl.line.device.DeviceBay;
import cn.mcpl.core.Tank;
import cn.mcpl.core.Work;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDefinition.Machine;
import cn.mcpl.graph.GraphDefinition.Port;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.integration.mekanism.SolarConditions;
import java.util.HashMap;
import java.util.Map;

/** 按当前装机、配方和环境估算各端口的理论流量及下一批加工所需库存。 */
public final class GraphCapacity {
    /** 汇总多个设备组在同一端口的速率、库存需求和供料检查结果。 */
    public static final class PortStatus {
        private double rate;
        private boolean checked;
        private boolean fits;
        private long batchStock;
        private long unitsPerOperation;

        public double rate() { return rate; }
        public boolean checked() { return checked; }
        public boolean fits() { return fits; }
        public long batchStock() { return batchStock; }
        public long unitsPerOperation() { return unitsPerOperation; }

        private void sample(double operations, long units, long available, double required) {
            rate += operations * units;
            checked = true;
            fits |= available >= units;
            batchStock += Math.round(Math.clamp(required, 0, Integer.MAX_VALUE));
            unitsPerOperation = Math.max(unitsPerOperation, units);
        }
    }

    private GraphCapacity() {}

    public static Map<String, PortStatus> estimates(Level level, NodeState node) {
        var estimates = new HashMap<String, PortStatus>();
        var definition = node.definition();
        if (definition.external()) return estimates;
        if (node.machine() != null) {
            var recipe = node.machine().recipe(level);
            if (recipe != null) for (var group : node.devices().groups()) {
                var work = MachineWork.of(definition.machine(), group.spec(), null);
                long lanes = group.theoreticalOperations(work.operationsPerChannel());
                double operations = (double) lanes / work.period();
                sample(estimates, GraphDefinition.IN, node.input(), true, operations, lanes, recipe.inputs().get(node.input()));
                sample(estimates, GraphDefinition.OUT, node.output(), false, operations, lanes, recipe.outputs().get(node.output()));
            }
            return estimates;
        }

        var operation = GraphRecipes.resolve(level, node.execution());
        if (operation == null) return estimates;
        if (node.towers() != null) {
            var towers = node.towers();
            long pending = towers.pendingInput(node.input());
            towers.forEachCapacitySample((rate, inputAmount, outputSpace) -> {
                double operations = variableRate(rate);
                long input = operation.inputs().get(GraphDefinition.IN);
                long output = operation.outputs().get(GraphDefinition.OUT);
                var inlet = estimates.computeIfAbsent(GraphDefinition.IN, key -> new PortStatus());
                double batch = Math.max(1, operations) * input;
                inlet.sample(operations, input, inputAmount + pending, batch - inputAmount);
                estimates.computeIfAbsent(GraphDefinition.OUT, key -> new PortStatus())
                      .sample(operations, output, outputSpace, Math.max(1, operations) * output);
            });
        } else {
            var sunlight = definition.machine() == Machine.ACTIVATING
                  ? node.devices().solarRates(level) : SolarConditions.VariantRates.ZERO;
            for (var group : node.devices().groups()) {
                var spec = group.spec();
                var groupOperation = operation;
                if (definition.machine() == Machine.PUMP) {
                    if (!GraphRecipes.eligiblePump(node.execution(), spec)) continue;
                    groupOperation = GraphRecipes.pumpYield(node.execution(), operation, spec);
                    if (groupOperation == null) continue;
                }
                var work = MachineWork.of(definition.machine(), spec, groupOperation);
                long lanes = group.theoreticalOperations(work.operationsPerChannel());
                double operations = (double) lanes / work.period();
                double batch = operations * work.period();
                if (definition.machine() == Machine.ACTIVATING) {
                    // 诊断按当下光照估算速率，低光照时仍为一个完整批次留足原料。
                    operations = variableRate(sunlight.rate(spec.large())) * lanes;
                    batch = Math.max(lanes, operations);
                } else if (GraphRecipes.isHeavyWaterPump(node.execution())) {
                    var water = estimates.computeIfAbsent(GraphDefinition.IN, key -> new PortStatus());
                    water.checked = true;
                    water.fits = node.input().amount() > 0;
                    water.batchStock = 1;
                }
                addRecipeRates(estimates, node, groupOperation, group, work, operations, batch);
            }
        }
        return estimates;
    }

    private static void addRecipeRates(Map<String, PortStatus> estimates, NodeState node,
          GraphRecipes.Operation operation, DeviceBay.Group group, MachineWork work, double operations, double batch) {
        for (Port port : node.definition().ports()) {
            var units = (port.input() ? operation.inputs() : operation.outputs()).get(port.id());
            if (units == null) continue;
            Tank tank = node.tanks().get(port.id());
            if (port.input()) {
                try {
                    units = work.inputUnits(node.definition().machine(), group.spec(), operation, port.id(), units);
                } catch (ArithmeticException invalidCharge) {
                    continue;
                }
            }
            if (!port.discard()) sample(estimates, port.id(), tank, port.input(), operations, batch, units);
            else estimates.computeIfAbsent(port.id(), key -> new PortStatus()).sample(operations, units, Long.MAX_VALUE, 0);
        }
    }

    private static double variableRate(double rate) {
        if (rate <= 0) return 0;
        return rate < 1 ? 1.0 / Work.ticks(rate) : Math.floor(rate);
    }

    private static void sample(Map<String, PortStatus> estimates, String key, Tank tank, boolean input, double operations, double batch, long units) {
        estimates.computeIfAbsent(key, ignored -> new PortStatus()).sample(operations, units, input ? tank.amount() : tank.space(), batch * units);
    }
}
