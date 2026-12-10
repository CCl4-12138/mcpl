package cn.mcpl.client.graph;

import cn.mcpl.client.screen.LineScreen;
import cn.mcpl.graph.LineBlueprint;
import java.util.function.Consumer;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.window.GuiWindow;
import mekanism.common.inventory.container.SelectedWindowData.WindowType;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

final class GraphBlueprintWindow extends GuiWindow {
    private static final int WIDTH = 176;
    private static final int EXAMPLE_ROW_HEIGHT = 21;
    private static final int CLEAR_Y = 43 + Math.ceilDiv(LineBlueprint.examples().size(), 2) * EXAMPLE_ROW_HEIGHT;
    private static final int HEIGHT = CLEAR_Y + 24;

    GraphBlueprintWindow(LineScreen screen, Runnable copy, Runnable paste, Consumer<String> loadExample, boolean canClear, Runnable clear) {
        super(screen, (screen.getXSize() - WIDTH) / 2, (screen.getYSize() - HEIGHT) / 2, WIDTH, HEIGHT, WindowType.UNSPECIFIED);
        interactionStrategy = InteractionStrategy.NONE;
        boolean empty = screen.getMenu().graphDefinition().nodes().isEmpty();
        addAction(screen, 8, 22, "mcpl.blueprint.copy", true, copy);
        addAction(screen, 90, 22, "mcpl.blueprint.paste", empty, paste);
        var examples = LineBlueprint.examples();
        for (int i = 0; i < examples.size(); i++) {
            var example = examples.get(i);
            addAction(screen, 8 + i % 2 * 82, 43 + i / 2 * EXAMPLE_ROW_HEIGHT, example.labelKey(), empty,
                  () -> loadExample.accept(example.id()));
        }
        addAction(screen, 49, CLEAR_Y, "mcpl.blueprint.clear", canClear, clear);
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
