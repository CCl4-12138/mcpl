package cn.mcpl.client;

import cn.mcpl.game.FusionPort;
import cn.mcpl.game.LineMenu;
import java.util.EnumMap;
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
import mekanism.common.capabilities.chemical.VariableCapacityChemicalTank;
import mekanism.common.capabilities.fluid.VariableCapacityFluidTank;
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
    private static final List<FusionPort> INPUTS = FusionPort.materialPorts().stream().filter(FusionPort::input).toList();
    private static final List<FusionPort> OUTPUTS = FusionPort.materialPorts().stream().filter(port -> !port.input()).toList();

    private final LineMenu menu;
    private final EnumMap<FusionPort, VariableCapacityFluidTank> fluidTanks = new EnumMap<>(FusionPort.class);
    private final EnumMap<FusionPort, IChemicalTank> chemicalTanks = new EnumMap<>(FusionPort.class);
    private CompoundTag displayed;

    LineDashboard(LineMenu menu) {
        this.menu = menu;
        for (FusionPort port : FusionPort.materialPorts()) {
            if (port.fluid() != null) {
                fluidTanks.put(port, VariableCapacityFluidTank.input(() -> (int) port.capacity(menu.view()), stack -> true, null));
            } else {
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
        addGauges(screen, addWidget, INPUTS, 13);
        addGauges(screen, addWidget, OUTPUTS, 101);
        addWidget.accept(new GuiProgress(() -> active(menu.view()), ProgressType.SMALL_RIGHT, screen, 66, 57));
        addWidget.accept(new GuiVerticalPowerBar(screen, new IBarInfoHandler() {
            @Override public Component getTooltip() { return energyLabel(menu.view()); }

            @Override public double getLevel() {
                var view = menu.view();
                long capacity = FusionPort.ENERGY.capacity(view);
                return capacity <= 0 ? 0 : Math.min(1, FusionPort.ENERGY.amount(view) / (double) capacity);
            }
        }, 162, TANK_Y, TANK_HEIGHT - 2));
    }

    private void addGauges(LineScreen screen, Consumer<GuiElement> addWidget, List<FusionPort> ports, int firstX) {
        for (int i = 0; i < ports.size(); i++) {
            FusionPort port = ports.get(i);
            int x = gaugeX(ports, firstX, i);
            var style = GaugeType.STANDARD.with(port.input() ? DataType.INPUT : i == 0 ? DataType.OUTPUT_1 : DataType.OUTPUT_2);
            var fluid = fluidTanks.get(port);
            if (fluid != null) {
                var gauge = new GuiFluidGauge(() -> fluid, () -> List.of(fluid), style, screen, x, TANK_Y, TANK_WIDTH, TANK_HEIGHT) {
                    @Override public List<Component> getTooltipText() { return portTooltip(port); }
                };
                addWidget.accept(gauge.setLabel(name(port)));
            } else {
                var chemical = chemicalTanks.get(port);
                var gauge = new GuiChemicalGauge(() -> chemical, () -> List.of(chemical), style, screen, x, TANK_Y, TANK_WIDTH, TANK_HEIGHT) {
                    @Override public List<Component> getTooltipText() { return portTooltip(port); }
                };
                addWidget.accept(gauge.setLabel(name(port)));
            }
        }
    }

    private static int gaugeX(List<FusionPort> ports, int firstX, int index) {
        return firstX + (ports.size() == 1 ? 12 : index * 25);
    }

    private List<Component> portTooltip(FusionPort port) {
        var view = menu.view();
        var amount = Component.translatable("mcpl.gauge.amount", port.amount(view), port.capacity(view));
        return port.input() ? List.of(amount) : List.of(amount,
              Component.translatable("mcpl.dashboard.output_rate", String.format(Locale.ROOT, "%.2f", port.outputRate(view))));
    }

    static Component energyLabel(CompoundTag view) {
        return EnergyDisplay.of(FusionPort.ENERGY.amount(view), FusionPort.ENERGY.capacity(view)).getTextComponent();
    }

    private static boolean active(CompoundTag view) {
        return view.getBoolean("enabled") && (view.getBoolean("processing")
              || view.getBoolean("output_active"));
    }

    private static String status(CompoundTag view) {
        if (view.getBoolean("frozen")) return "mcpl.error.frozen";
        String result = view.getString("result");
        if (result.startsWith("mcpl.error.")) return result;
        if (view.getLong("session") == 0) return "mcpl.reason.idle";
        if (view.getBoolean("paused")) return "mcpl.status.paused";
        if (!view.getBoolean("enabled")) return "mcpl.dashboard.redstone_wait";
        if (view.getBoolean("output_active")) return "mcpl.dashboard.producing";
        if (view.getBoolean("processing")) return "mcpl.dashboard.processing";
        if (OUTPUTS.stream().anyMatch(port -> port.capacity(view) > 0 && port.amount(view) >= port.capacity(view))) {
            return "mcpl.dashboard.output_full";
        }
        var stages = view.getCompound("stages");
        for (String key : List.of("brine", "distill")) {
            if ("heat".equals(stages.getCompound(key).getString("reason"))) return "mcpl.dashboard.wait_heat";
        }
        if (INPUTS.stream().anyMatch(port -> port.amount(view) == 0)) return "mcpl.dashboard.wait_input";
        return "mcpl.dashboard.wait";
    }

    static void draw(GuiGraphics graphics, Font font, Component title, CompoundTag view) {
        centered(graphics, font, title, WIDTH / 2, 10, WIDTH - 16);
        drawLabels(graphics, font, INPUTS, 13);
        drawLabels(graphics, font, OUTPUTS, 101);
        graphics.fill(9, 112, 13, 116, active(view) ? 0xff3e852f : 0xff846937);
        String text = font.plainSubstrByWidth(Component.translatable(status(view)).getString(), 144);
        graphics.drawString(font, text, 17, 110, TEXT, false);
    }

    private static void drawLabels(GuiGraphics graphics, Font font, List<FusionPort> ports, int firstX) {
        for (int i = 0; i < ports.size(); i++) {
            centered(graphics, font, name(ports.get(i)), gaugeX(ports, firstX, i) + TANK_WIDTH / 2, 94, ports.size() > 1 ? 25 : 50);
        }
    }

    private static Component name(FusionPort port) { return Component.translatable("mcpl.gauge." + port.key()); }

    private static void centered(GuiGraphics graphics, Font font, Component text, int x, int y, int width) {
        String label = font.plainSubstrByWidth(text.getString(), width);
        graphics.drawString(font, label, x - font.width(label) / 2, y, TEXT, false);
    }
}
