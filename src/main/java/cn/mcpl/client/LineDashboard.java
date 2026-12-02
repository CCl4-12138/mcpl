package cn.mcpl.client;

import cn.mcpl.game.LinePort;
import cn.mcpl.game.LineMenu;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import mekanism.api.chemical.ChemicalStack;
import mekanism.api.chemical.IChemicalTank;
import mekanism.client.gui.element.GuiElement;
import mekanism.client.gui.element.bar.GuiBar.IBarInfoHandler;
import mekanism.client.gui.element.bar.GuiVerticalPowerBar;
import mekanism.client.gui.element.gauge.GaugeType;
import mekanism.client.gui.element.gauge.GuiChemicalGauge;
import mekanism.client.gui.element.gauge.GuiFluidGauge;
import mekanism.client.gui.element.progress.GuiProgress;
import mekanism.client.gui.element.progress.ProgressType;
import mekanism.client.gui.element.slot.GuiSlot;
import mekanism.client.gui.element.slot.SlotType;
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
    private static final int TANK_HEIGHT = 58;
    private final LineMenu menu;
    private final List<LinePort> inputs;
    private final List<LinePort> outputs;
    private final HashMap<LinePort, VariableCapacityFluidTank> fluidTanks = new HashMap<>();
    private final HashMap<LinePort, IChemicalTank> chemicalTanks = new HashMap<>();
    private CompoundTag displayed;

    LineDashboard(LineMenu menu) {
        this.menu = menu;
        var ports = menu.definition().ports().stream().filter(port -> port.medium() != TransmissionType.ENERGY).toList();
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
        addGauges(screen, addWidget, inputs, 13);
        addGauges(screen, addWidget, outputs, 101);
        if (!menu.definition().cards().isEmpty()) {
            addWidget.accept(new GuiProgress(() -> active(menu.view()), ProgressType.SMALL_RIGHT, screen, 66, 57));
        }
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
            int x = gaugeX(ports, firstX, i);
            var style = GaugeType.STANDARD.with(port.input() ? DataType.INPUT : i == 0 ? DataType.OUTPUT_1 : DataType.OUTPUT_2);
            var fluid = fluidTanks.get(port);
            if (fluid != null) {
                var gauge = new GuiFluidGauge(() -> fluid, () -> List.of(fluid), style, screen, x, TANK_Y, TANK_WIDTH, TANK_HEIGHT) {
                    @Override public List<Component> getTooltipText() { return portTooltip(port); }
                };
                addWidget.accept(gauge.setLabel(name(port)));
            } else if (port.medium() == TransmissionType.CHEMICAL) {
                var chemical = chemicalTanks.get(port);
                var gauge = new GuiChemicalGauge(() -> chemical, () -> List.of(chemical), style, screen, x, TANK_Y, TANK_WIDTH, TANK_HEIGHT) {
                    @Override public List<Component> getTooltipText() { return portTooltip(port); }
                };
                addWidget.accept(gauge.setLabel(name(port)));
            } else if (port.medium() == TransmissionType.ITEM) {
                addWidget.accept(new GuiSlot(SlotType.NORMAL, screen, x, 52)
                      .stored(port::item)
                      .hover(slot -> List.of(name(port), Component.translatable("mcpl.gauge.item_amount",
                            port.amount(menu.view()), port.capacity(menu.view())))));
            }
        }
    }

    private static int gaugeX(List<LinePort> ports, int firstX, int index) {
        return firstX + (ports.size() == 1 ? 12 : index * 25);
    }

    private List<Component> portTooltip(LinePort port) {
        var view = menu.view();
        var amount = Component.translatable("mcpl.gauge.amount", port.amount(view), port.capacity(view));
        return port.rateKey() == null ? List.of(amount) : List.of(amount,
              Component.translatable("mcpl.dashboard.output_rate", String.format(Locale.ROOT, "%.2f", port.outputRate(view))));
    }

    static Component energyLabel(CompoundTag view) {
        return EnergyDisplay.of(LinePort.ENERGY.amount(view), LinePort.ENERGY.capacity(view)).getTextComponent();
    }

    private static boolean active(CompoundTag view) {
        return view.getBoolean("enabled") && (view.getBoolean("processing")
              || view.getBoolean("output_active"));
    }

    private String status(CompoundTag view) {
        if (view.getBoolean("frozen")) return "mcpl.error.frozen";
        String result = view.getString("result");
        if (result.startsWith("mcpl.error.")) return result;
        if (view.getLong("session") == 0) return "mcpl.reason.idle";
        if (menu.definition().cards().isEmpty() && menu.graphDefinition().nodes().isEmpty()) return "mcpl.line.empty";
        if (view.getBoolean("paused")) return "mcpl.status.paused";
        if (!view.getBoolean("enabled")) return "mcpl.dashboard.redstone_wait";
        if (view.getBoolean("output_active")) return "mcpl.dashboard.producing";
        if (view.getBoolean("processing")) return "mcpl.dashboard.processing";
        if (outputs.stream().anyMatch(port -> port.capacity(view) > 0 && port.amount(view) >= port.capacity(view))) {
            return "mcpl.dashboard.output_full";
        }
        var stages = view.getCompound("stages");
        for (var card : menu.definition().cards()) {
            if ("heat".equals(stages.getCompound(card.node().key()).getString("reason"))) return "mcpl.dashboard.wait_heat";
        }
        if (inputs.stream().anyMatch(port -> port.amount(view) == 0)) return "mcpl.dashboard.wait_input";
        return "mcpl.dashboard.wait";
    }

    void draw(GuiGraphics graphics, Font font, CompoundTag view) {
        var name = menu.fusionLayout() == null ? menu.graphDefinition().name() : menu.fusionLayout().name();
        centered(graphics, font, name.isBlank() ? menu.definition().title() : Component.literal(name), WIDTH / 2, 10, WIDTH - 16);
        drawLabels(graphics, font, inputs, 13);
        drawLabels(graphics, font, outputs, 101);
        graphics.fill(9, 112, 13, 116, active(view) ? 0xff3e852f : 0xff846937);
        String text = font.plainSubstrByWidth(Component.translatable(status(view)).getString(), 144);
        graphics.drawString(font, text, 17, 110, TEXT, false);
    }

    private static void drawLabels(GuiGraphics graphics, Font font, List<LinePort> ports, int firstX) {
        for (int i = 0; i < ports.size(); i++) {
            centered(graphics, font, name(ports.get(i)), gaugeX(ports, firstX, i) + TANK_WIDTH / 2, 94, ports.size() > 1 ? 25 : 50);
        }
    }

    private static Component name(LinePort port) { return Component.translatable("mcpl.gauge." + port.key()); }

    private static void centered(GuiGraphics graphics, Font font, Component text, int x, int y, int width) {
        String label = font.plainSubstrByWidth(text.getString(), width);
        graphics.drawString(font, label, x - font.width(label) / 2, y, TEXT, false);
    }
}
