package cn.mcpl.client;

import cn.mcpl.game.FusionPort;
import cn.mcpl.game.LineMenu;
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
import mekanism.common.tile.component.config.DataType;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.fluids.FluidStack;

final class LineDashboard {
    static final int WIDTH = 212;
    static final int HEIGHT = 148;
    private static final int TEXT = 0xff333333;
    private static final int TANK_Y = 46;
    private static final int TANK_WIDTH = 24;
    private static final int TANK_HEIGHT = 42;

    private final LineMenu menu;
    private final VariableCapacityFluidTank water;
    private final IChemicalTank fuel;
    private final IChemicalTank oxygen;
    private CompoundTag displayed;

    LineDashboard(LineMenu menu) {
        this.menu = menu;
        water = VariableCapacityFluidTank.input(() -> (int) FusionPort.WATER.capacity(menu.view()), stack -> true, null);
        fuel = VariableCapacityChemicalTank.createAllValid(() -> FusionPort.FUEL.capacity(menu.view()), null);
        oxygen = VariableCapacityChemicalTank.createAllValid(() -> FusionPort.OXYGEN.capacity(menu.view()), null);
    }

    void sync() {
        CompoundTag view = menu.view();
        if (view == displayed) return;
        displayed = view;
        water.setStack(new FluidStack(FusionPort.WATER.fluid(), (int) FusionPort.WATER.amount(view)));
        fuel.setStack(new ChemicalStack(FusionPort.FUEL.chemical(), FusionPort.FUEL.amount(view)));
        oxygen.setStack(new ChemicalStack(FusionPort.OXYGEN.chemical(), FusionPort.OXYGEN.amount(view)));
    }

    void addGauges(LineScreen screen, Consumer<GuiElement> addWidget) {
        var input = new GuiFluidGauge(() -> water, () -> List.of(water), GaugeType.STANDARD.with(DataType.INPUT),
              screen, 23, TANK_Y, TANK_WIDTH, TANK_HEIGHT) {
            @Override public List<Component> getTooltipText() { return List.of(amountLabel(FusionPort.WATER)); }
        };
        addWidget.accept(input.setLabel(name(FusionPort.WATER)));
        addWidget.accept(outputGauge(screen, fuel, FusionPort.FUEL, 82, DataType.OUTPUT_1));
        addWidget.accept(outputGauge(screen, oxygen, FusionPort.OXYGEN, 128, DataType.OUTPUT_2));
        addWidget.accept(new GuiVerticalPowerBar(screen, new IBarInfoHandler() {
            @Override public Component getTooltip() {
                var view = menu.view();
                return Component.translatable("mcpl.field.charge", FusionPort.ENERGY.amount(view), FusionPort.ENERGY.capacity(view));
            }

            @Override public double getLevel() {
                var view = menu.view();
                long capacity = FusionPort.ENERGY.capacity(view);
                return capacity <= 0 ? 0 : Math.min(1, FusionPort.ENERGY.amount(view) / (double) capacity);
            }
        }, 180, TANK_Y, TANK_HEIGHT - 2));
    }

    private GuiChemicalGauge outputGauge(LineScreen screen, IChemicalTank tank, FusionPort port, int x, DataType type) {
        var gauge = new GuiChemicalGauge(() -> tank, () -> List.of(tank), GaugeType.STANDARD.with(type),
              screen, x, TANK_Y, TANK_WIDTH, TANK_HEIGHT) {
            @Override public List<Component> getTooltipText() { return List.of(amountLabel(port)); }
        };
        return gauge.setLabel(name(port));
    }

    private Component amountLabel(FusionPort port) {
        var view = menu.view();
        return Component.translatable("mcpl.gauge.amount", port.amount(view), port.capacity(view));
    }

    static void draw(GuiGraphics graphics, Font font, Component title, CompoundTag view) {
        centered(graphics, font, title, WIDTH / 2, 10);
        graphics.fill(63, 32, 64, 106, 0xffa0a0a0);
        graphics.fill(163, 32, 164, 106, 0xffa0a0a0);
        centered(graphics, font, Component.translatable("mcpl.dashboard.inputs"), 36, 34);
        centered(graphics, font, Component.translatable("mcpl.dashboard.outputs"), 117, 34);
        drawAmount(graphics, font, FusionPort.WATER, view, 35, name(FusionPort.WATER));
        drawAmount(graphics, font, FusionPort.FUEL, view, 94, name(FusionPort.FUEL));
        drawAmount(graphics, font, FusionPort.OXYGEN, view, 140, name(FusionPort.OXYGEN));
        drawAmount(graphics, font, FusionPort.ENERGY, view, 183, Component.translatable("mcpl.dashboard.energy"));

        boolean enabled = view.getBoolean("enabled");
        String result = view.getString("result");
        String status = view.getBoolean("frozen") ? "mcpl.error.frozen"
              : !result.isEmpty() && !result.equals("mcpl.ok.queued") ? result
              : FusionPort.WATER.capacity(view) == 0 ? "mcpl.reason.idle"
              : enabled ? "mcpl.status.enabled" : view.getBoolean("paused") ? "mcpl.status.paused" : "mcpl.dashboard.redstone_wait";
        graphics.fill(11, 115, 15, 119, enabled ? 0xff3e852f : 0xffa86d25);
        String statusText = font.plainSubstrByWidth(Component.translatable(status).getString(), 181);
        graphics.drawString(font, statusText, 19, 113, TEXT, false);
    }

    private static void drawAmount(GuiGraphics graphics, Font font, FusionPort port, CompoundTag view, int center, Component label) {
        centered(graphics, font, label, center, 90);
        String amount = LineGraph.compact(port.amount(view)).replace(".0k", "k").replace(".0M", "M");
        String unit = port == FusionPort.ENERGY ? " J" : " mB";
        centered(graphics, font, Component.literal(amount + unit), center, 100);
    }

    private static Component name(FusionPort port) { return Component.translatable("mcpl.gauge." + port.key()); }

    private static void centered(GuiGraphics graphics, Font font, Component text, int x, int y) {
        graphics.drawString(font, text, x - font.width(text) / 2, y, TEXT, false);
    }

    enum TabIcon { FLOW, RECOVERY }

    static final class Tab extends Button {
        private final TabIcon icon;

        Tab(int x, int y, Component label, TabIcon icon, Runnable action) {
            super(x, y, 23, 22, label, ignored -> action.run(), DEFAULT_NARRATION);
            this.icon = icon;
            setTooltip(Tooltip.create(label));
        }

        @Override protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            int left = getX(), top = getY();
            graphics.fill(left + 2, top + 2, left + getWidth(), top + getHeight(), 0xff191919);
            graphics.fill(left, top, left + 21, top + 20, 0xffbcbcbc);
            graphics.fill(left, top, left + 20, top + 2, 0xfff4f4f4);
            graphics.fill(left, top + 2, left + 2, top + 19, 0xfff4f4f4);
            int x = left + 3, y = top + 3;
            graphics.fill(x, y, x + 16, y + 16, isHoveredOrFocused() ? 0xffdfdfdf : 0xff9b9b9b);
            if (icon == TabIcon.RECOVERY) {
                graphics.renderItem(new ItemStack(Items.CHEST), x, y);
            } else {
                graphics.fill(x + 4, y + 4, x + 12, y + 6, TEXT);
                graphics.fill(x + 10, y + 6, x + 12, y + 12, TEXT);
                graphics.fill(x + 2, y + 2, x + 7, y + 7, 0xff357b7e);
                graphics.fill(x + 9, y + 10, x + 14, y + 15, 0xff357b7e);
            }
        }
    }
}
