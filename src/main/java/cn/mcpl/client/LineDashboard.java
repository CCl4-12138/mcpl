package cn.mcpl.client;

import cn.mcpl.game.GraphDefinition;
import cn.mcpl.game.LinePort;
import cn.mcpl.game.LineMenu;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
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

final class LineDashboard {
    static final int WIDTH = 176;
    static final int HEIGHT = 232;
    private static final int TEXT = 0xff333333;
    private static final int TANK_Y = 33;
    private static final int TANK_WIDTH = 18;
    private static final int TANK_HEIGHT = 52;
    private static final int PORT_SPACING = 24;
    private static final int GRAPH_INPUT_X = 9;
    private static final int GRAPH_OUTPUT_X = 143;
    private final LineMenu menu;
    private List<LinePort> inputs = List.of();
    private List<LinePort> outputs = List.of();
    private Set<String> automaticItems = Set.of();
    private final HashMap<LinePort, VariableCapacityFluidTank> fluidTanks = new HashMap<>();
    private final HashMap<LinePort, IChemicalTank> chemicalTanks = new HashMap<>();
    private CompoundTag displayed;

    LineDashboard(LineMenu menu) {
        this.menu = menu;
    }

    private void rebuildPorts() {
        displayed = null;
        fluidTanks.clear();
        chemicalTanks.clear();
        var ports = menu.ports().stream().filter(port -> port.medium() != TransmissionType.ENERGY).toList();
        var definition = menu.graphDefinition();
        int output = definition.automaticItemOutput();
        automaticItems = definition.automaticItemInput() == 0 ? Set.of() : definition.inferredPorts().contains(output)
              ? Set.of(Integer.toString(definition.automaticItemInput()), Integer.toString(output))
              : Set.of(Integer.toString(definition.automaticItemInput()));
        inputs = ports.stream().filter(LinePort::input).toList();
        outputs = ports.stream().filter(port -> !port.input()).toList();
        for (LinePort port : ports) {
            if (port.medium() == TransmissionType.FLUID) {
                fluidTanks.put(port, VariableCapacityFluidTank.input(() -> (int) port.capacity(menu.view()), stack -> true, null));
            } else if (port.medium() == TransmissionType.CHEMICAL) {
                chemicalTanks.put(port, VariableCapacityChemicalTank.createAllValid(() -> port.capacity(menu.view()), null));
            }
        }
    }

    void sync() {
        CompoundTag view = menu.view();
        if (view == displayed) return;
        displayed = view;
        fluidTanks.forEach((port, tank) -> tank.setStack(new FluidStack(port.fluid(), (int) port.amount(view))));
        chemicalTanks.forEach((port, tank) -> tank.setStack(new ChemicalStack(port.chemical(), port.amount(view))));
    }

    void addGauges(LineScreen screen, Consumer<GuiElement> addWidget) {
        rebuildPorts();
        addGauges(screen, addWidget, inputs, GRAPH_INPUT_X);
        addGauges(screen, addWidget, outputs, graphOutputStart());
        addWidget.accept(new GuiVerticalPowerBar(screen, new IBarInfoHandler() {
            @Override public Component getTooltip() { return energyLabel(menu.view()); }

            @Override public double getLevel() {
                var view = menu.view();
                long capacity = LinePort.ENERGY.capacity(view);
                return capacity <= 0 ? 0 : Math.min(1, LinePort.ENERGY.amount(view) / (double) capacity);
            }
        }, 162, TANK_Y, TANK_HEIGHT - 2));
    }

    private void addGauges(LineScreen screen, Consumer<GuiElement> addWidget, List<LinePort> ports, int firstX) {
        for (int i = 0; i < ports.size(); i++) {
            LinePort port = ports.get(i);
            int x = (firstX + i * PORT_SPACING);
            var style = GaugeType.STANDARD.with(port.input() ? DataType.INPUT : i == 0 ? DataType.OUTPUT_1 : DataType.OUTPUT_2);
            var fluid = fluidTanks.get(port);
            var node = menu.graphDefinition().nodes().stream()
                  .filter(candidate -> Integer.toString(candidate.id()).equals(port.key())).findFirst().orElseThrow();
            if (fluid != null) {
                var gauge = new GuiFluidGauge(() -> fluid, () -> List.of(fluid), style, screen, x, TANK_Y, TANK_WIDTH, TANK_HEIGHT) {
                    @Override public List<Component> getTooltipText() { return portTooltip(port); }
                    @Override public void onClick(double x, double y, int button) {
                        screen.openGraphTanks(node, 0);
                    }
                };
                addWidget.accept(gauge.setLabel(name(port)));
            } else if (port.medium() == TransmissionType.CHEMICAL) {
                var chemical = chemicalTanks.get(port);
                var gauge = new GuiChemicalGauge(() -> chemical, () -> List.of(chemical), style, screen, x, TANK_Y, TANK_WIDTH, TANK_HEIGHT) {
                    @Override public List<Component> getTooltipText() { return portTooltip(port); }
                    @Override public void onClick(double x, double y, int button) {
                        screen.openGraphTanks(node, 0);
                    }
                };
                addWidget.accept(gauge.setLabel(name(port)));
            } else if (port.medium() == TransmissionType.ITEM) {
                screen.addGraphSlot(addWidget, node, node.kind() == GraphDefinition.Kind.OUTPUT, x, 52);
            }
        }
    }

    private int graphOutputStart() { return GRAPH_OUTPUT_X - (outputs.size() - 1) * PORT_SPACING; }

    private List<Component> portTooltip(LinePort port) {
        var view = menu.view();
        var amount = Component.translatable("mcpl.gauge.amount", port.amount(view), port.capacity(view));
        return List.of(amount, faceLabel(port.face().getSerializedName()));
    }

    static Component energyLabel(CompoundTag view) {
        return EnergyDisplay.of(LinePort.ENERGY.amount(view), LinePort.ENERGY.capacity(view)).getTextComponent();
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
        if (view.getBoolean("paused")) return "mcpl.status.paused";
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
        centered(graphics, font, name.isBlank() ? Component.translatable("block.mcpl.production_line") : Component.literal(name), WIDTH / 2, 10, WIDTH - 16);
        drawGraphHeading(graphics, font, inputs, GRAPH_INPUT_X, GraphDefinition.Kind.INPUT);
        drawGraphHeading(graphics, font, outputs, graphOutputStart(), GraphDefinition.Kind.OUTPUT);
        drawLabels(graphics, font, inputs, GRAPH_INPUT_X);
        drawLabels(graphics, font, outputs, graphOutputStart());
        graphics.fill(9, 112, 13, 116, active(view) ? 0xff3e852f : 0xff846937);
        String text = font.plainSubstrByWidth(Component.translatable(status(view)).getString(), 144);
        graphics.drawString(font, text, 17, 110, TEXT, false);
    }

    private void drawGraphHeading(GuiGraphics graphics, Font font, List<LinePort> ports, int firstX, GraphDefinition.Kind kind) {
        if (ports.isEmpty()) return;
        int width = (ports.size() - 1) * PORT_SPACING + TANK_WIDTH;
        centered(graphics, font, Component.translatable("mcpl.graph.kind." + kind), firstX + width / 2, 23, 48);
    }

    private void drawLabels(GuiGraphics graphics, Font font, List<LinePort> ports, int firstX) {
        for (int i = 0; i < ports.size(); i++) {
            int x = (firstX + i * PORT_SPACING) + TANK_WIDTH / 2;
            var port = ports.get(i);
            centered(graphics, font, name(port), x, 88, PORT_SPACING - 1);
            centered(graphics, font, faceLabel(port.face().getSerializedName()), x, 99, PORT_SPACING - 1);
        }
    }

    static Component faceLabel(String face) { return Component.translatable("mcpl.side.face." + face); }

    private Component name(LinePort port) {
        if (automaticItems.contains(port.key()) && menu.view().getBoolean("auto_items_idle")) {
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
        String label = font.plainSubstrByWidth(text.getString(), width);
        graphics.drawString(font, label, x - font.width(label) / 2, y, TEXT, false);
    }
}
