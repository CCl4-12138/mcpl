package cn.mcpl.client.screen;

import cn.mcpl.client.LabelText;

import cn.mcpl.client.graph.GraphEditor;
import cn.mcpl.client.graph.GraphPanel;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.LinePort;
import cn.mcpl.line.menu.LineMenu;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.function.Consumer;
import mekanism.api.chemical.ChemicalStack;
import mekanism.api.chemical.IChemicalTank;
import mekanism.client.gui.element.GuiElement;
import mekanism.client.gui.element.bar.GuiBar.IBarInfoHandler;
import mekanism.client.gui.element.bar.GuiVerticalPowerBar;
import mekanism.client.gui.element.gauge.GaugeType;
import mekanism.client.gui.element.gauge.GuiChemicalGauge;
import mekanism.client.gui.element.gauge.GuiFluidGauge;
import mekanism.common.capabilities.chemical.VariableCapacityChemicalTank;
import mekanism.common.capabilities.fluid.VariableCapacityFluidTank;
import mekanism.common.lib.transmitter.TransmissionType;
import mekanism.common.tile.component.config.DataType;
import mekanism.common.util.text.EnergyDisplay;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.fluids.FluidStack;

/** 控制器主界面。按当前入口和出口数量分配横向空间，绘制库存与运行摘要。 */
final class LineDashboard {
    private static final int MIN_WIDTH = 176;

    /** 以九列背包为最小宽度。只按逻辑物料口计数，库存变化、自动换料和供电面不触发布局变化。 */
    static int width(GraphDefinition graph) {
        int ports = (int) graph.nodes().stream().filter(GraphDefinition.Node::external).count();
        // 优先给长名称留出列间距，仍以原八口面板宽度为上限。
        return Math.clamp(ports * 38 + 32, MIN_WIDTH, 240);
    }

    static int inventoryX(int width) {
        return (width - 9 * 18) / 2 + 1;
    }
    static final int HEIGHT = 232;
    private static final int TEXT = 0xff333333;
    private static final int TANK_Y = 33;
    private static final int TANK_WIDTH = 18;
    private static final int TANK_HEIGHT = 45;
    private int portSpacing = 26;
    private int inputX;
    private int outputX;
    private final LineMenu menu;
    private List<LinePort> inputs = List.of();
    private List<LinePort> outputs = List.of();
    private final HashMap<LinePort, VariableCapacityFluidTank> fluidTanks = new HashMap<>();
    private final HashMap<LinePort, IChemicalTank> chemicalTanks = new HashMap<>();
    private CompoundTag displayed;
    private int width = MIN_WIDTH;

    LineDashboard(LineMenu menu) {
        this.menu = menu;
    }

    /** 大数字向下截断，避免尚未满仓时显示成满额。悬停始终提供精确数量。 */
    static String compactCount(long count) {
        if (count < 1_000) return Long.toString(count);
        long scale = 1_000;
        int unit = 0;
        while (count / scale >= 1_000 && unit < 5) {
            scale *= 1_000;
            unit++;
        }
        long whole = count / scale;
        long digit = count % scale / (scale / 10);
        return whole + (whole < 100 && digit > 0 ? "." + digit : "") + "KMBTPE".charAt(unit);
    }

    /** 八口时仍为每个容器保留独立点击区域。单侧布局整体居中。 */
    private void layoutPorts() {
        // 为右侧电量条和两组端口留白，槽位、点击区域和名称共用同一列距。
        int count = inputs.size() + outputs.size();
        int gap = inputs.isEmpty() || outputs.isEmpty() ? 0 : 6;
        portSpacing = Math.clamp((width - 32) / Math.max(1, count), 26, 40);
        inputX = (width - 10 - count * portSpacing - gap) / 2 + (portSpacing - TANK_WIDTH) / 2;
        outputX = inputX + inputs.size() * portSpacing + gap;
    }

    private void rebuildPorts() {
        displayed = null;
        fluidTanks.clear();
        chemicalTanks.clear();
        var ports = menu.ports().stream().filter(port -> port.medium() != TransmissionType.ENERGY).toList();
        inputs = ports.stream().filter(LinePort::input).toList();
        outputs = ports.stream().filter(port -> !port.input()).toList();
        for (LinePort port : ports) {
            if (port.medium() == TransmissionType.FLUID) {
                fluidTanks.put(port, VariableCapacityFluidTank.input(() -> displayedFluid(port.capacity(menu.view())), stack -> true, null));
            } else if (port.medium() == TransmissionType.CHEMICAL) {
                chemicalTanks.put(port, VariableCapacityChemicalTank.createAllValid(() -> port.capacity(menu.view()), null));
            }
        }
    }

    void sync() {
        CompoundTag view = menu.view();
        if (view == displayed) return;
        displayed = view;
        fluidTanks.forEach((port, tank) -> {
            long capacity = port.capacity(view);
            long amount = Math.min(port.amount(view), capacity);
            int rendered = capacity <= Integer.MAX_VALUE ? (int) amount
                  : (int) Math.round(Integer.MAX_VALUE * (amount / (double) capacity));
            tank.setStack(new FluidStack(port.fluid(), rendered));
        });
        chemicalTanks.forEach((port, tank) -> tank.setStack(new ChemicalStack(port.chemical(), Math.min(port.amount(view), port.capacity(view)))));
    }

    void addGauges(LineScreen screen, Consumer<GuiElement> addWidget) {
        rebuildPorts();
        width = screen.getXSize();
        layoutPorts();
        addGauges(screen, addWidget, inputs, inputX);
        addGauges(screen, addWidget, outputs, outputX);
        addWidget.accept(new GuiVerticalPowerBar(screen, new IBarInfoHandler() {
            @Override public Component getTooltip() { return energyLabel(menu.view()); }

            @Override public double getLevel() {
                var view = menu.view();
                long capacity = LinePort.ENERGY.capacity(view);
                return capacity <= 0 ? 0 : Math.min(1, LinePort.ENERGY.amount(view) / (double) capacity);
            }
        }, width - 14, TANK_Y, TANK_HEIGHT - 2));
    }

    private void addGauges(LineScreen screen, Consumer<GuiElement> addWidget, List<LinePort> ports, int firstX) {
        for (int i = 0; i < ports.size(); i++) {
            LinePort port = ports.get(i);
            int x = (firstX + i * portSpacing);
            var style = GaugeType.STANDARD.with(port.input() ? DataType.INPUT : i == 0 ? DataType.OUTPUT_1 : DataType.OUTPUT_2);
            var fluid = fluidTanks.get(port);
            var node = menu.graphDefinition().nodes().stream()
                  .filter(candidate -> Integer.toString(candidate.id()).equals(port.key())).findFirst().orElseThrow();
            int height = TANK_HEIGHT - 18;
            if (fluid != null) {
                var gauge = new GuiFluidGauge(() -> fluid, () -> List.of(fluid), style, screen, x, TANK_Y, TANK_WIDTH, height) {
                    @Override public List<Component> getTooltipText() { return portTooltip(port); }
                    @Override public void onClick(double x, double y, int button) {
                        screen.openGraphTanks(node, 0);
                    }
                };
                addWidget.accept(gauge);
            } else if (port.medium() == TransmissionType.CHEMICAL) {
                var chemical = chemicalTanks.get(port);
                var gauge = new GuiChemicalGauge(() -> chemical, () -> List.of(chemical), style, screen, x, TANK_Y, TANK_WIDTH, height) {
                    @Override public List<Component> getTooltipText() { return portTooltip(port); }
                    @Override public void onClick(double x, double y, int button) {
                        screen.openGraphTanks(node, 0);
                    }
                };
                addWidget.accept(gauge);
            } else if (port.medium() == TransmissionType.ITEM) {
                screen.addGraphSlot(addWidget, node, node.externalPort(), x, TANK_Y + TANK_HEIGHT - 18);
                continue;
            }
            addWidget.accept(screen.tankContainerSlot(node, node::externalPort, 0, x, TANK_Y + height));
            addWidget.accept(new LineTankDumpButton(screen, node, node.externalPort(), x - 1, TANK_Y + TANK_HEIGHT + 1));
        }
    }



    private static int displayedFluid(long amount) { return (int) Math.min(amount, Integer.MAX_VALUE); }

    private List<Component> portTooltip(LinePort port) {
        var view = menu.view();
        var amount = Component.translatable("mcpl.gauge.amount", port.amount(view), port.capacity(view));
        return withStorageSource(menu, port.key(), List.of(name(port), amount, faceLabel(port.face().getSerializedName())));
    }

    static List<Component> withStorageSource(LineMenu menu, String key, List<Component> labels) {
        int machine = menu.view().getCompound("graph_nodes").getCompound(key).getInt("direct_machine");
        var tooltip = new ArrayList<>(labels);
        for (var port : menu.ports()) {
            if (key.equals(port.key()) && !port.input()) {
                boolean enabled = menu.view().getCompound("auto_eject").getBoolean(port.medium().getTransmission());
                tooltip.add(Component.translatable(enabled ? "mcpl.side.eject_on" : "mcpl.side.eject_off"));
                break;
            }
        }
        if (machine == 0) return tooltip;
        menu.graphDefinition().nodes().stream().filter(node -> node.id() == machine).findFirst().ifPresent(node ->
              tooltip.add(Component.translatable("mcpl.dashboard.direct_stock", GraphEditor.machineTitle(node.machine()))));
        return tooltip;
    }

    static List<Component> energyTooltip(CompoundTag view) {
        var usage = energyUsage(view.getLong("energy_used"));
        int multiplier = view.getInt("time_multiplier");
        long average = view.getLong("work_clock");
        if (multiplier <= 1 && average <= 100) return List.of(energyLabel(view), usage);
        return List.of(energyLabel(view), usage, Component.translatable("mcpl.energy.multiplier", multiplier),
              Component.translatable("mcpl.energy.average_clock", cn.mcpl.client.RateDisplay.measured(average, true)));
    }

    static Component energyLabel(CompoundTag view) {
        return EnergyDisplay.of(LinePort.ENERGY.amount(view), LinePort.ENERGY.capacity(view)).getTextComponent();
    }

    static Component energyUsage(long joulesPerTick) {
        return Component.translatable("mcpl.energy.usage", EnergyDisplay.of(joulesPerTick).getTextComponent());
    }

    private static boolean active(CompoundTag view) {
        return view.getBoolean("enabled") && (view.getBoolean("processing") || view.getBoolean("output_active"));
    }

    private String status(CompoundTag view) {
        if (view.getBoolean("frozen")) return "mcpl.error.frozen";
        String result = view.getString("result");
        if (result.startsWith("mcpl.error.")) return result;
        if (view.getLong("session") == 0) return "mcpl.reason.idle";
        if (menu.graphDefinition().nodes().isEmpty()) return "mcpl.line.empty";
        if (view.getBoolean("paused")) return result.equals("mcpl.ok.dumped") ? result : "mcpl.status.paused";
        if (!view.getBoolean("enabled")) return "mcpl.dashboard.redstone_wait";
        if (view.getBoolean("output_active")) return "mcpl.dashboard.producing";
        if (view.getBoolean("processing")) return "mcpl.dashboard.processing";
        if (outputs.stream().anyMatch(port -> port.capacity(view) > 0 && port.amount(view) >= port.capacity(view))) {
            return "mcpl.dashboard.output_full";
        }
        if (inputs.stream().anyMatch(port -> port.amount(view) == 0)) return "mcpl.dashboard.wait_input";
        return "mcpl.dashboard.wait";
    }

    void draw(GuiGraphics graphics, Font font, CompoundTag view) {
        var name = menu.graphDefinition().name();
        centered(graphics, font, name.isBlank() ? Component.translatable("block.mcpl.production_line") : Component.literal(name), width / 2, 10, width - 16);
        drawGraphHeading(graphics, font, inputs, inputX, GraphDefinition.Kind.INPUT);
        drawGraphHeading(graphics, font, outputs, outputX, GraphDefinition.Kind.OUTPUT);
        drawLabels(graphics, font, inputs, inputX);
        drawLabels(graphics, font, outputs, outputX);
        graphics.fill(9, 103, width - 9, 104, 0xff969696);
        graphics.fill(9, 104, width - 9, 105, 0xffeeeeee);
        graphics.fill(10, 110, 14, 114, active(view) ? 0xff3e852f : 0xff846937);
        String power = energyUsage(view.getLong("energy_used")).getString();
        int powerX = width - 8 - font.width(power);
        graphics.drawString(font, power, powerX, 108, TEXT, false);
        String text = Component.translatable(status(view)).getString();
        LabelText.draw(graphics, font, text, 18, 108, powerX - 22, TEXT, false, false);
    }

    private void drawGraphHeading(GuiGraphics graphics, Font font, List<LinePort> ports, int firstX, GraphDefinition.Kind kind) {
        if (ports.isEmpty()) return;
        int width = (ports.size() - 1) * portSpacing + TANK_WIDTH;
        centered(graphics, font, Component.translatable("mcpl.graph.kind." + kind), firstX + width / 2, 23, 48);
    }

    private void drawLabels(GuiGraphics graphics, Font font, List<LinePort> ports, int firstX) {
        for (int i = 0; i < ports.size(); i++) {
            int x = (firstX + i * portSpacing) + TANK_WIDTH / 2;
            var port = ports.get(i);
            centered(graphics, font, name(port), x, 91, portSpacing - 4);
            if (!port.input() && menu.view().getCompound("auto_eject").getBoolean(port.medium().getTransmission())) {
                // 绿色箭头只表示已开启主动弹出，不代表相邻容器本刻接收了物料。
                graphics.fill(x + 10, 68, x + 15, 70, 0xff236a45);
                graphics.fill(x + 12, 66, x + 13, 72, 0xff236a45);
                graphics.fill(x + 13, 67, x + 14, 71, 0xff236a45);
            }
        }
    }

    static Component faceLabel(String face) { return Component.translatable("mcpl.side.face." + face); }

    private Component name(LinePort port) {
        if (GraphPanel.materialPending(menu, Integer.parseInt(port.key()), 0)) {
            return Component.translatable("mcpl.graph.auto_item_short");
        }
        return switch (port.medium()) {
            case ITEM -> port.item().getHoverName();
            case FLUID -> new FluidStack(port.fluid(), 1).getHoverName();
            case CHEMICAL -> new ChemicalStack(port.chemical(), 1).getTextComponent();
            default -> Component.empty();
        };
    }

    private static void centered(GuiGraphics graphics, Font font, Component text, int x, int y, int width) {
        LabelText.draw(graphics, font, text.getString(), x - width / 2, y, width, TEXT, true, false);
    }
}
