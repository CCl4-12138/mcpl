package cn.mcpl.game;

import cn.mcpl.core.Tank;
import cn.mcpl.core.Work;
import cn.mcpl.game.GraphDefinition.Kind;
import cn.mcpl.game.GraphDefinition.Machine;
import cn.mcpl.game.GraphDefinition.Port;
import cn.mcpl.integration.MekDevices;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;

/** Menu diagnostics. Estimates assume every installed lane can run with enough stock, free space and power. */
final class GraphDiagnostics {
    private static final class PortStatus {
        double rate;
        boolean checked;
        boolean fits;

        void sample(double operations, long units, long available) {
            rate += operations * units;
            checked = true;
            fits |= available >= units;
        }
    }

    private GraphDiagnostics() {}

    static CompoundTag snapshot(LineBlockEntity host) {
        var graph = host.graph;
        var view = new CompoundTag();
        for (var node : graph.nodes.values()) {
            var diagnostics = new CompoundTag();
            var ports = new CompoundTag();
            var estimates = estimates(host, node);
            for (var port : node.definition().ports()) {
                var estimate = estimates.get(port.id());
                var state = new CompoundTag();
                if (estimate != null && estimate.checked) {
                    state.putLong("nominal", Math.round(estimate.rate * 100));
                    state.putBoolean("blocked", host.canRun() && !estimate.fits);
                }
                ports.put(port.id(), state);
            }
            diagnostics.put("ports", ports);
            String reason = reason(host, node, graph);
            if (!reason.isEmpty()) diagnostics.putString("reason", reason);
            if (node.definition().kind() == Kind.OUTPUT) diagnostics.putLong("extracted", graph.extractionRate(node.definition().id()));
            view.put(Integer.toString(node.definition().id()), diagnostics);
        }
        for (var link : graph.definition.links()) {
            if (graph.nodes.get(link.to()).definition().kind() != Kind.MACHINE) continue;
            var from = port(view, link.from(), link.fromPort());
            var to = port(view, link.to(), link.toPort());
            long nominal = to.getLong("nominal");
            from.putLong("demand", from.getLong("demand") + nominal);
        }
        return view;
    }

    private static CompoundTag port(CompoundTag view, int id, String key) {
        return view.getCompound(Integer.toString(id)).getCompound("ports").getCompound(key);
    }

    private static String reason(LineBlockEntity host, GraphRuntime.NodeState node, GraphRuntime graph) {
        return switch (node.definition().kind()) {
            case INPUT -> host.canRun() && node.output().amount() == 0 ? "input" : "";
            case OUTPUT -> host.canRun() && node.input().space() == 0 ? "extraction" : "";
            case MACHINE -> {
                String state = node.machine() == null ? node.processor().reason() : node.machine().reason(host.getLevel());
                yield state.equals("ready") && graph.powerLimited(node.definition().id()) ? "power_limited" : state;
            }
        };
    }

    private static Map<String, PortStatus> estimates(LineBlockEntity host, GraphRuntime.NodeState node) {
        var estimates = new HashMap<String, PortStatus>();
        var definition = node.definition();
        if (definition.external()) return estimates;
        var level = host.getLevel();
        if (node.machine() != null) {
            var recipe = node.machine().recipe(level);
            if (recipe != null) for (var group : node.devices().groups()) {
                var spec = group.spec();
                double operations = rated(group, MekDevices.enrichmentOperations(spec), MekDevices.enrichmentPeriod(spec));
                sample(estimates, GraphDefinition.IN, node.input(), true, operations, recipe.inputs().get(node.input()));
                sample(estimates, GraphDefinition.OUT, node.output(), false, operations, recipe.outputs().get(node.output()));
            }
            return estimates;
        }

        var operation = GraphRecipes.resolve(level, node.execution());
        if (operation == null) return estimates;
        if (node.towers() != null) {
            for (var tower : node.towers().towers.values()) {
                double operations = variableRate(tower.rate);
                long input = operation.inputs().get(GraphDefinition.IN);
                long output = operation.outputs().get(GraphDefinition.OUT);
                var inlet = estimates.computeIfAbsent(GraphDefinition.IN, key -> new PortStatus());
                inlet.sample(operations, input, tower.input.amount() + node.input().amount());
                sample(estimates, GraphDefinition.OUT, tower.output, false, operations, output);
            }
        } else {
            double sunlight = definition.machine() == Machine.ACTIVATING ? SolarConditions.measure(level, host.getBlockPos()).rate() : 0;
            for (var group : node.devices().groups()) {
                var spec = group.spec();
                if (definition.machine() == Machine.PUMP && !spec.filter()) continue;
                int period = 1;
                double operations;
                switch (definition.machine()) {
                    case PUMP -> {
                        period = MekDevices.pumpPeriod(spec);
                        operations = rated(group, 1, period);
                    }
                    case ACTIVATING -> operations = variableRate(sunlight) * group.count();
                    case SEPARATING, ROTARY, INFUSING, CENTRIFUGING, WASHING -> operations = (long) group.count() << spec.speed();
                    default -> {
                        int base = GraphMachine.basePeriod(definition.machine(), operation);
                        period = MekDevices.progressPeriod(spec, base);
                        operations = rated(group, MekDevices.progressOperations(spec, base), period);
                    }
                }
                addRecipeRates(estimates, node, operation, group, period, operations);
            }
        }
        return estimates;
    }

    private static void addRecipeRates(Map<String, PortStatus> estimates, GraphRuntime.NodeState node,
          GraphRecipes.Operation operation, DeviceBay.Group group, int period, double operations) {
        for (Port port : node.definition().ports()) {
            var units = (port.input() ? operation.inputs() : operation.outputs()).get(port.id());
            if (units == null) continue;
            Tank tank = node.tanks().get(port.id());
            if (port.input() && operation.perTickChemical() && port.id().equals(GraphRecipes.SECOND_IN)) {
                try {
                    units = MekDevices.chemicalCharge(group.spec(), units, period);
                } catch (ArithmeticException invalidCharge) {
                    continue;
                }
            }
            if (!port.discard()) sample(estimates, port.id(), tank, port.input(), operations, units);
            else estimates.computeIfAbsent(port.id(), key -> new PortStatus()).sample(operations, units, Long.MAX_VALUE);
        }
    }

    private static double rated(DeviceBay.Group group, int operations, int period) {
        return (double) group.count() * group.channels() * operations / period;
    }

    private static double variableRate(double rate) {
        if (rate <= 0) return 0;
        return rate < 1 ? 1.0 / Work.ticks(rate) : Math.floor(rate);
    }

    private static void sample(Map<String, PortStatus> estimates, String key, Tank tank, boolean input, double operations, long units) {
        estimates.computeIfAbsent(key, ignored -> new PortStatus()).sample(operations, units, input ? tank.amount() : tank.space());
    }
}
