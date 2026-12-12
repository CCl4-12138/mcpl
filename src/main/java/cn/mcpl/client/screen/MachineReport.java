package cn.mcpl.client.screen;

import cn.mcpl.client.graph.GraphPanel;
import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.core.DeviceIdentity;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.line.processing.MachineWork;
import cn.mcpl.persistence.DeviceSpecSaves;
import cn.mcpl.client.RateDisplay;
import java.util.ArrayList;
import java.util.Map;
import java.util.function.Consumer;
import mekanism.api.Upgrade;
import mekanism.client.gui.element.GuiElement;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import static cn.mcpl.client.screen.LineMachinePanel.*;

/** 按设备组展示统计。翻页只读取已同步快照，不发送菜单请求。 */
final class MachineReport {
    private final MachineNodeView node;
    private int page;

    MachineReport(MachineNodeView node) { this.node = node; }

    /** 每次控制器推进的满载估计，未计外部时间倍率。 */
    private record Estimate(long lanes, int period, long cost) {
        double rate() { return lanes / (double) period; }
        double energy() { return (double) lanes * cost; }
    }

    private Estimate estimate(Spec spec, int count) {
        var state = node.state();
        var machine = node.menu().graphDefinition().nodes().stream().filter(n -> n.id() == node.id()).findFirst().orElseThrow().machine();
        var op = new GraphRecipes.Operation(Map.of(), Map.of(), state.getLong("mult"), false,
              state.getInt("duration"), state.getLong("extra"));
        if (!state.contains("duration")) return new Estimate(0, 1, 0);
        // 泵的可用性取决于实际运行配方和预览中的升级，不能把未装过滤器的泵计入重水产能。
        if (machine == GraphDefinition.Machine.PUMP && (state.getBoolean("membrane_mode")
              ? !spec.advancedPump() || !spec.membrane() : !spec.filter() || MekDevices.pumpHeavyWaterAmount(spec) <= 0)) {
            return new Estimate(0, 1, 0);
        }
        var work = MachineWork.of(machine, spec, op);
        long lanes = cn.mcpl.core.Work.scaleOperations(work.operationsPerChannel(), (long) count * spec.identity().channels());
        if (machine == GraphDefinition.Machine.ACTIVATING) {
            double sun = state.getDouble(spec.large() ? "large_sun" : "sun");
            if (sun <= 0) return new Estimate(0, 1, 0);
            return new Estimate(cn.mcpl.core.Work.scaleOperations(Math.max(1L, (long) sun), lanes),
                  sun >= 1 ? 1 : cn.mcpl.core.Work.ticks(sun), 0);
        }
        long cost = machine.model() == GraphDefinition.ProcessingModel.IMMEDIATE
              ? MekDevices.immediateCost(node.type(), spec, op.energyMultiplier())
              : MekDevices.stepCost(node.type(), spec, op.extraEnergy());
        return new Estimate(lanes, work.period(), cost);
    }

    void addWidgets(LineScreen screen, Consumer<GuiElement> add) {
        int size = node.state().getList("groups", Tag.TAG_COMPOUND).size();
        page = Math.min(page, size);
        addButton(screen, add, 164, 42, 68, Component.translatable(page == 0 ? "mcpl.run.group" : "mcpl.run.overview"), () -> {
            page = page == 0 ? 1 : 0;
            screen.refreshMachinePanel();
        }).active = size > 0;
        if (page > 0) {
            addButton(screen, add, 8, 42, 14, Component.literal("‹"), () -> { page--; screen.refreshMachinePanel(); }).active = page > 1;
            addButton(screen, add, 142, 42, 14, Component.literal("›"), () -> { page++; screen.refreshMachinePanel(); }).active = page < size;
        }
    }

    private static boolean expanded() { return net.minecraft.client.gui.screens.Screen.hasShiftDown(); }

    private double multiplier() { return Math.max(1, node.menu().view().getLong("work_clock") / 100.0); }

    private Component total(DeviceIdentity filter, Map<Upgrade, Integer> changes, boolean full) {
        double energy = 0, rate = 0;
        try {
            for (var tag : node.state().getList("groups", Tag.TAG_COMPOUND)) {
                var group = (CompoundTag) tag;
                var spec = DeviceSpecSaves.menuSpec(group);
                if (filter != null && !spec.identity().equals(filter)) continue;
                for (var change : changes.entrySet()) {
                    if (node.type().supports(spec.identity(), change.getKey())) {
                        spec = MekDevices.withUpgrade(spec, change.getKey(), change.getValue());
                    }
                }
                var estimate = estimate(spec, group.getInt("count"));
                energy += estimate.energy();
                rate += estimate.rate();
            }
        } catch (ArithmeticException invalid) {
            return Component.translatable("mcpl.error.limit");
        }
        return Component.translatable("mcpl.run.speed", RateDisplay.estimate(rate * multiplier(), full), LineDashboard.energyUsage((long) (energy * multiplier())));
    }

    Component summary(DeviceIdentity filter) { return total(filter, Map.of(), expanded()); }

    Component preview(Map<Upgrade, Integer> changes) {
        return Component.translatable("mcpl.run.change").append("\n").append(summary(null)).append("\n→ ").append(total(null, changes, expanded()));
    }

    /** 固定宽度表格保留短格式，按住 Shift 在表格上显示完整数值，避免覆盖利用率列。 */
    void tooltip(GuiGraphics g, Font f, GraphDefinition.Node machine, int x, int y) {
        if (!expanded()) return;
        var lines = new ArrayList<Component>();
        var groups = node.state().getList("groups", Tag.TAG_COMPOUND);
        if (page > 0 && page <= groups.size()) {
            var group = groups.getCompound(page - 1);
            try {
                var work = estimate(DeviceSpecSaves.menuSpec(group), group.getInt("count"));
                lines.add(Component.translatable("mcpl.run.cycle", work.period(), work.lanes(), work.cost()));
                lines.add(Component.translatable("mcpl.run.done", RateDisplay.measured(group.getLong("completed_rate"), true),
                      RateDisplay.estimate(work.rate() * multiplier(), true)));
            } catch (ArithmeticException invalid) {
                lines.add(Component.translatable("mcpl.error.limit"));
            }
        } else {
            var ports = node.menu().view().getCompound("graph_diagnostics").getCompound(Integer.toString(node.id())).getCompound("ports");
            lines.add(Component.translatable("mcpl.run.rates").withStyle(net.minecraft.ChatFormatting.GOLD));
            for (var port : machine.ports()) {
                if (!machine.portEnabled(port.id()) || port.discard()) continue;
                var data = ports.getCompound(port.id());
                var medium = port.material().medium();
                var theoretical = multiplier() == 1 ? RateDisplay.measured(data.getLong("nominal"), true)
                      : RateDisplay.estimate(data.getLong("nominal") / 100.0 * multiplier(), true);
                lines.add(Component.literal(port.input() ? "↓ " : "↑ ").append(GraphPanel.materialLabel(node.menu(), machine, port))
                      .append("  " + RateDisplay.measured(data.getLong("actual"), true) + " / " + theoretical
                            + (medium == cn.mcpl.graph.GraphMaterial.Medium.ITEM ? "/t" : " mB/t")));
            }
            lines.add(summary(null));
        }
        g.renderComponentTooltip(f, lines, x, y);
    }

    void draw(GuiGraphics g, Font f, GraphDefinition.Node machine) {
        var groups = node.state().getList("groups", Tag.TAG_COMPOUND);
        if (page > 0 && page <= groups.size()) {
            var group = groups.getCompound(page - 1);
            var spec = DeviceSpecSaves.menuSpec(group);
            int count = group.getInt("count");
            centered(g, f, Component.literal(page + " / " + groups.size()), 82, 44, 110);
            label(g, f, Component.translatable("mcpl.run.work", tierLabel(spec.identity()), count, count * spec.identity().channels()), 9, 59, 222);
            try {
                var estimate = estimate(spec, count);
                label(g, f, Component.translatable("mcpl.run.cycle", estimate.period(), estimate.lanes(), estimate.cost()), 9, 72, 222);
                label(g, f, Component.translatable("mcpl.run.done", RateDisplay.measured(group.getLong("completed_rate"), false),
                      RateDisplay.estimate(estimate.rate() * multiplier(), false)), 9, 85, 140);
            } catch (ArithmeticException invalid) {
                label(g, f, Component.translatable("mcpl.error.limit"), 9, 72, 222);
            }
            label(g, f, LineDashboard.energyUsage(group.getLong("used")), 151, 85, 81);
            var text = Component.empty();
            MekDevices.counts(spec).forEach((upgrade, level) -> text.append(Component.translatable(upgrade.getTranslationKey())).append(" ×" + level + "  "));
            label(g, f, text, 9, 98, 222);
            if (group.contains("period")) label(g, f, Component.translatable("mcpl.run.progress", group.getInt("remaining"),
                  group.getInt("progress_min"), group.getInt("progress_max"), group.getInt("period")), 9, 112, 222);
            return;
        }
        int count = 0, channels = 0;
        for (var tag : groups) {
            var group = (CompoundTag) tag;
            count += group.getInt("count");
            channels += group.getInt("count") * cn.mcpl.core.DeviceSlot.decode(group.getInt("tier")).channels();
        }
        label(g, f, Component.translatable("mcpl.run.summary", count, channels, machine.powerPriority()), 9, 44, 153);
        label(g, f, Component.translatable("mcpl.run.head"), 9, 58, 222);
        var ports = node.menu().view().getCompound("graph_diagnostics").getCompound(Integer.toString(node.id())).getCompound("ports");
        int y = 69;
        for (var port : machine.ports()) {
            if (!machine.portEnabled(port.id()) || port.discard()) continue;
            var data = ports.getCompound(port.id());
            double actual = data.getLong("actual") / 100.0;
            double nominal = data.getLong("nominal") / 100.0 * multiplier();
            label(g, f, Component.literal(port.input() ? "↓ " : "↑ ").append(GraphPanel.materialLabel(node.menu(), machine, port)), 9, y, 72);
            String rates = RateDisplay.measured(data.getLong("actual"), false) + " / " + RateDisplay.estimate(nominal, false)
                  + (port.material().medium() == cn.mcpl.graph.GraphMaterial.Medium.ITEM ? "/t" : " mB/t");
            label(g, f, Component.literal(f.width(rates) > 109 ? rates.replace(" ", "") : rates), 82, y, 109);
            label(g, f, Component.literal(!port.input() && nominal > 0 ? Math.round(100 * actual / nominal) + "%" : "—"), 194, y, 37);
            y += 11;
        }
        label(g, f, Component.translatable("mcpl.run.cost", total(null, Map.of(), false)), 9, 126, 222);
    }
}
