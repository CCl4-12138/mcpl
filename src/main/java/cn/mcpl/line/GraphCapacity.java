package cn.mcpl.line;

import cn.mcpl.core.Tank;
import cn.mcpl.core.Work;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDefinition.Machine;
import cn.mcpl.graph.GraphDefinition.Port;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.SolarConditions;
import java.util.HashMap;
import java.util.Map;

/** Per-port rates and stock for the next batch at the current operating point. */
final class GraphCapacity {
    static final class PortStatus {
        double rate;
        boolean checked;
        boolean fits;
        long batchStock;
        long unitsPerOperation;

        void sample(double operations, long units, long available, double required) {
            rate += operations * units;
            checked = true;
            fits |= available >= units;
            batchStock += Math.round(Math.clamp(required, 0, Integer.MAX_VALUE));
            unitsPerOperation = Math.max(unitsPerOperation, units);
        }
    }

    private GraphCapacity() {}

    static Map<String, PortStatus> estimates(LineBlockEntity host, GraphRuntime.NodeState node) {
        var estimates = new HashMap<String, PortStatus>();
        var definition = node.definition();
        if (definition.external()) return estimates;
        var level = host.getLevel();
        if (node.machine() != null) {
            var recipe = node.machine().recipe(level);
            if (recipe != null) for (var group : node.devices().groups()) {
                var spec = group.spec();
                long lanes = group.theoreticalOperations(MekDevices.itemProcessingOperations(spec));
                double operations = (double) lanes / MekDevices.itemProcessingPeriod(spec);
                sample(estimates, GraphDefinition.IN, node.input(), true, operations, lanes, recipe.inputs().get(node.input()));
                sample(estimates, GraphDefinition.OUT, node.output(), false, operations, lanes, recipe.outputs().get(node.output()));
            }
            return estimates;
        }

        var operation = GraphRecipes.resolve(level, node.execution());
        if (operation == null) return estimates;
        if (node.towers() != null) {
            long pending = ((TowerInputs) node.input()).pending().amount();
            for (var tower : node.towers().towers.values()) {
                double operations = variableRate(tower.rate);
                long input = operation.inputs().get(GraphDefinition.IN);
                long output = operation.outputs().get(GraphDefinition.OUT);
                var inlet = estimates.computeIfAbsent(GraphDefinition.IN, key -> new PortStatus());
                double batch = Math.max(1, operations) * input;
                inlet.sample(operations, input, tower.input.amount() + pending, batch - tower.input.amount());
                sample(estimates, GraphDefinition.OUT, tower.output, false, operations, Math.max(1, operations), output);
            }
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
                int period = 1;
                double operations;
                switch (definition.machine()) {
                    case PUMP -> {
                        period = MekDevices.pumpPeriod(spec);
                        operations = rated(group, MekDevices.pumpOperations(spec), period);
                        if (GraphRecipes.isHeavyWaterPump(node.execution())) {
                            var water = estimates.computeIfAbsent(GraphDefinition.IN, key -> new PortStatus());
                            water.checked = true;
                            water.fits = node.input().amount() > 0;
                            water.batchStock = 1;
                        }
                    }
                    case ACTIVATING -> operations = variableRate(sunlight.rate(spec.large())) * group.theoreticalOperations(MekDevices.solarParallelism(spec));
                    case SEPARATING, ROTARY, INFUSING, CENTRIFUGING, WASHING, PIGMENT_MIXING -> operations = GraphMachine.immediateOperations(group);
                    default -> {
                        int base = GraphMachine.basePeriod(definition.machine(), operation);
                        period = MekDevices.progressPeriod(spec, base);
                        operations = rated(group, MekDevices.progressOperations(spec, base), period);
                    }
                }
                double batch = definition.machine() == Machine.ACTIVATING
                      ? Math.max(group.theoreticalOperations(MekDevices.solarParallelism(spec)), operations) : operations * period;
                addRecipeRates(estimates, node, groupOperation, group, period, operations, batch);
            }
        }
        return estimates;
    }

    private static void addRecipeRates(Map<String, PortStatus> estimates, GraphRuntime.NodeState node,
          GraphRecipes.Operation operation, DeviceBay.Group group, int period, double operations, double batch) {
        for (Port port : node.definition().ports()) {
            var units = (port.input() ? operation.inputs() : operation.outputs()).get(port.id());
            if (units == null) continue;
            Tank tank = node.tanks().get(port.id());
            if (port.input() && operation.perTickChemical() && port.id().equals(GraphRecipes.SECOND_IN)) {
                try {
                    units = MekDevices.chemicalCharge(node.definition().machine().device(), group.spec(), units, period,
                          GraphMachine.basePeriod(node.definition().machine(), operation));
                } catch (ArithmeticException invalidCharge) {
                    continue;
                }
            }
            if (!port.discard()) sample(estimates, port.id(), tank, port.input(), operations, batch, units);
            else estimates.computeIfAbsent(port.id(), key -> new PortStatus()).sample(operations, units, Long.MAX_VALUE, 0);
        }
    }

    private static double rated(DeviceBay.Group group, long operations, int period) {
        return (double) group.theoreticalOperations(operations) / period;
    }

    private static double variableRate(double rate) {
        if (rate <= 0) return 0;
        return rate < 1 ? 1.0 / Work.ticks(rate) : Math.floor(rate);
    }

    private static void sample(Map<String, PortStatus> estimates, String key, Tank tank, boolean input, double operations, double batch, long units) {
        estimates.computeIfAbsent(key, ignored -> new PortStatus()).sample(operations, units, input ? tank.amount() : tank.space(), batch * units);
    }
}
