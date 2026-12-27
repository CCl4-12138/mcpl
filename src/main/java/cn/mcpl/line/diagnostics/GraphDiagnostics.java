package cn.mcpl.line.diagnostics;

import net.minecraft.world.level.Level;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDraft;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.line.processing.GraphCapacity;
import cn.mcpl.line.processing.NodeState;
import cn.mcpl.core.Tank;
import cn.mcpl.graph.GraphDefinition.Kind;
import net.minecraft.nbt.CompoundTag;

/** 从当前产线状态生成菜单诊断，展示理论需求、实际转运和阻塞等信息。 */
public final class GraphDiagnostics {
    /** 仅提供诊断需要的图结构、端口和计量读数，避免诊断层持有控制器。 */
    public interface Source {
        java.util.List<GraphDefinition.Link> activeLinks();
        java.util.Collection<NodeState> states();
        NodeState node(int id);
        Tank portTank(int id);
        boolean powerLimited(int id);
        long extractionRate(int id);
    }

    private GraphDiagnostics() {}

    public static CompoundTag snapshot(Source graph, Level level, boolean running, GraphDraft.Problem issue, long energy) {
        var view = new CompoundTag();
        for (var node : graph.states()) {
            var diagnostics = new CompoundTag();
            var ports = new CompoundTag();
            // 外部口只展示库存和实际流量，没有设备产能需要估算。
            var estimates = node.definition().external() ? null : GraphCapacity.estimates(level, node);
            boolean missing = false, full = false;
            for (var port : node.definition().ports()) {
                var estimate = estimates == null ? null : estimates.get(port.id());
                var state = new CompoundTag();
                if (estimate != null && estimate.checked()) {
                    // 保留协议 31 的百分之一字段，另传未舍入的每次运行量，供新界面先换算再显示。
                    state.putDouble("nominal_raw", estimate.rate());
                    state.putLong("nominal", Math.round(estimate.rate() * 100));
                    // 同一份检查结果同时用于端口提示和下一批诊断，缺料与满仓可同时出现。
                    boolean blocked = running && !estimate.fits();
                    state.putBoolean("blocked", blocked);
                    if (port.input()) missing |= blocked;
                    else full |= blocked;
                }
                ports.put(port.id(), state);
            }
            diagnostics.put("ports", ports);
            String reason = reason(level, running, node, graph);
            // 本批已预扣原料、预留产物空间。结算后的库存只决定下一批能否开工。
            if (!node.definition().external()) {
                String next = "";
                if (running && node.advanced()) {
                    next = reason.equals("recipe") ? "recipe" : missing && full ? "both" : missing ? "input" : full ? "output" : "";
                    reason = graph.powerLimited(node.definition().id()) ? "power_limited" : "running";
                }
                // 缺料或满罐时调度器不会申请电量。独立检查能否支付任意一组的一步，避免遗漏同时缺电。
                boolean alsoPower = running && !node.advanced() && (missing || full)
                      && !reason.equals("power") && !reason.equals("maintenance") && shortOfPower(node, level, energy);
                // 保持字段集合稳定，限制消失时也能用差量清空旧值。
                diagnostics.putIntArray("limits", node.history().counts());
                diagnostics.putString("next", next);
                diagnostics.putBoolean("also_power", alsoPower);
            }
            diagnostics.putString("reason", reason);
            if (issue != null && issue.node() == node.definition().id()) {
                diagnostics.putString("feed_issue", issue.key());
                if (issue.port() != null) diagnostics.putString("feed_port", issue.port());
                if (issue.material() != null) diagnostics.putString("feed_material", issue.material().id().toString());
            }
            if (node.definition().kind() == Kind.OUTPUT) diagnostics.putLong("extracted", graph.extractionRate(node.definition().id()));
            view.put(Integer.toString(node.definition().id()), diagnostics);
        }
        for (var link : graph.activeLinks()) {
            if (graph.node(link.to()).definition().kind() != Kind.MACHINE) continue;
            var from = port(view, link.from(), link.fromPort());
            var to = port(view, link.to(), link.toPort());
            from.putDouble("demand_raw", from.getDouble("demand_raw") + to.getDouble("nominal_raw"));
            long nominal = to.getLong("nominal");
            from.putLong("demand", from.getLong("demand") + nominal);
        }
        return view;
    }

    private static CompoundTag port(CompoundTag view, int id, String key) {
        return view.getCompound(Integer.toString(id)).getCompound("ports").getCompound(key);
    }

    /** 只检查可参与当前配方的设备组。蒸馏靠热量、活化靠日照，均不以电池余额判断能否开工。 */
    private static boolean shortOfPower(NodeState node, Level level, long energy) {
        var machine = node.definition().machine();
        if (node.towers() != null || machine == GraphDefinition.Machine.ACTIVATING || node.execution().waitingForMaterial()) return false;
        var op = node.machine() == null ? GraphRecipes.resolve(level, node.execution()) : null;
        if (node.machine() == null && op == null) return false;
        boolean eligible = false;
        for (var group : node.devices().groups()) {
            var spec = group.spec();
            if (node.devices().waitingForMaintenance(group) || node.installers() != null && node.installers().holds(group)) continue;
            if (machine == GraphDefinition.Machine.PUMP && !GraphRecipes.eligiblePump(node.execution(), spec)) continue;
            eligible = true;
            try {
                long cost = group.batch() != null ? group.batch().stepCost()
                      : op == null ? MekDevices.stepCost(machine.device(), spec)
                      : machine.model() == GraphDefinition.ProcessingModel.IMMEDIATE
                      ? MekDevices.immediateCost(machine.device(), spec, op.energyMultiplier())
                      : MekDevices.stepCost(machine.device(), spec, op.extraEnergy());
                if (cost <= energy) return false;
            } catch (ArithmeticException overflow) {
                // 与加工调度一致，本组超出可支付范围时继续检查其他组。
            }
        }
        return eligible;
    }

    private static String reason(Level level, boolean running, NodeState node, Source graph) {
        return switch (node.definition().kind()) {
            case INPUT -> running && graph.portTank(node.definition().id()).amount() == 0 ? "input" : "";
            case OUTPUT -> {
                Tank tank = graph.portTank(node.definition().id());
                yield running && tank.capacity() > 0 && tank.amount() > 0
                      && tank.amount() + tank.reserved() >= tank.capacity() ? "extraction" : "";
            }
            case MACHINE -> {
                if (!running) yield "paused";
                if (!node.advanced() && node.devices() != null) {
                    if (graph.powerLimited(node.definition().id())) yield "power";
                    var groups = node.devices().groups();
                    boolean allBusy = !groups.isEmpty();
                    for (var group : groups) {
                        if (!node.devices().waitingForMaintenance(group) && (node.installers() == null || !node.installers().holds(group))) {
                            allBusy = false;
                            break;
                        }
                    }
                    if (allBusy) yield "maintenance";
                }
                yield node.machine() == null ? node.processor().reason() : node.machine().reason(level);
            }
        };
    }

}
