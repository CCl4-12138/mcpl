package cn.mcpl.client;

import java.util.function.Consumer;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.window.GuiWindow;
import mekanism.common.inventory.container.SelectedWindowData.WindowType;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

final class GraphBlueprintWindow extends GuiWindow {
    private static final int WIDTH = 176;
    private static final int HEIGHT = 151;

    GraphBlueprintWindow(LineScreen screen, Runnable copy, Runnable paste, Consumer<String> loadExample, boolean canClear, Runnable clear) {
        super(screen, (screen.getXSize() - WIDTH) / 2, (screen.getYSize() - HEIGHT) / 2, WIDTH, HEIGHT, WindowType.UNSPECIFIED);
        interactionStrategy = InteractionStrategy.NONE;
        boolean empty = screen.getMenu().graphDefinition().nodes().isEmpty();
        addAction(screen, 8, 22, "mcpl.blueprint.copy", true, copy);
        addAction(screen, 90, 22, "mcpl.blueprint.paste", empty, paste);
        addAction(screen, 8, 43, "mcpl.blueprint.iron", empty, () -> loadExample.accept("enrichment"));
        addAction(screen, 90, 43, "mcpl.blueprint.fusion", empty, () -> loadExample.accept("fusion_fuel"));
        addAction(screen, 8, 64, "mcpl.blueprint.fissile", empty, () -> loadExample.accept("fissile_fuel"));
        addAction(screen, 90, 64, "mcpl.blueprint.ethene", empty, () -> loadExample.accept("ethene"));
        addAction(screen, 8, 85, "mcpl.blueprint.hdpe", empty, () -> loadExample.accept("hdpe_pellets"));
        addAction(screen, 90, 85, "mcpl.blueprint.ore_3x", empty, () -> loadExample.accept("ore_3x"));
        addAction(screen, 8, 106, "mcpl.blueprint.ore_4x", empty, () -> loadExample.accept("ore_4x"));
        addAction(screen, 90, 106, "mcpl.blueprint.ore_5x", empty, () -> loadExample.accept("ore_5x"));
        addAction(screen, 49, 127, "mcpl.blueprint.clear", canClear, clear);
    }

    private void addAction(LineScreen screen, int x, int y, String label, boolean enabled, Runnable action) {
        var button = new MekanismButton(screen, relativeX + x, relativeY + y, 78, 16, Component.translatable(label),
              (element, mouseX, mouseY) -> {
                  close();
                  action.run();
                  return true;
              }, null);
        button.active = enabled;
        if (!enabled && !label.equals("mcpl.blueprint.clear")) {
            button.setTooltip(Tooltip.create(Component.translatable("mcpl.blueprint.import_requires_empty")));
        }
        addChild(button);
    }

    @Override public void renderForeground(GuiGraphics graphics, int mouseX, int mouseY) {
        super.renderForeground(graphics, mouseX, mouseY);
        var title = Component.translatable("mcpl.blueprint.menu");
        graphics.drawString(gui().font(), title, relativeX + (WIDTH - gui().font().width(title)) / 2, relativeY + 8, 0xff333333, false);
    }
}
