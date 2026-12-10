package cn.mcpl.line;

import cn.mcpl.core.Tank;
import cn.mcpl.graph.GraphDefinition.Kind;
import net.minecraft.nbt.CompoundTag;

/** Menu diagnostics sampled from the live graph and the current operating point. */
final class GraphDiagnostics {
    private GraphDiagnostics() {}

    static CompoundTag snapshot(LineBlockEntity host) {
        var graph = host.graph;
        var issue = host.feedProblem();
        var view = new CompoundTag();
        for (var node : graph.nodes.values()) {
            var diagnostics = new CompoundTag();
            var ports = new CompoundTag();
            var estimates = GraphCapacity.estimates(host, node);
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
            diagnostics.putString("reason", reason);
            if (issue != null && issue.node() == node.definition().id()) {
                diagnostics.putString("feed_issue", issue.key());
                if (issue.port() != null) diagnostics.putString("feed_port", issue.port());
                if (issue.material() != null) diagnostics.putString("feed_material", issue.material().id().toString());
            }
            if (node.definition().kind() == Kind.OUTPUT) diagnostics.putLong("extracted", graph.extractionRate(node.definition().id()));
            view.put(Integer.toString(node.definition().id()), diagnostics);
        }
        for (var link : graph.definition.links()) {
            if (!graph.definition.linkEnabled(link) || graph.nodes.get(link.to()).definition().kind() != Kind.MACHINE) continue;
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
            case INPUT -> host.canRun() && graph.portTank(node.definition().id()).amount() == 0 ? "input" : "";
            case OUTPUT -> {
                Tank tank = graph.portTank(node.definition().id());
                yield host.canRun() && tank.capacity() > 0 && tank.amount() > 0
                      && tank.amount() + tank.reserved() >= tank.capacity() ? "extraction" : "";
            }
            case MACHINE -> {
                String state = node.machine() == null ? node.processor().reason() : node.machine().reason(host.getLevel());
                yield state.equals("ready") && graph.powerLimited(node.definition().id()) ? "power_limited" : state;
            }
        };
    }

}
