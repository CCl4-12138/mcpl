package cn.mcpl.client.graph;

import cn.mcpl.client.screen.LineScreen;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.line.blueprint.BlueprintPreset;
import java.util.EnumMap;
import java.util.function.BiConsumer;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.window.GuiWindow;
import mekanism.common.inventory.container.SelectedWindowData.WindowType;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

/** 从内置蓝图本身生成端口说明，避免在提示中锁定自动配方的示例物料。 */
final class GraphBlueprintWindow extends GuiWindow {
    private static final int WIDTH = 234;
    private static final int EXAMPLE_ROW_HEIGHT = 21;
    private static final int FIRST_EXAMPLE_Y = 65;
    private static final int CLEAR_Y = FIRST_EXAMPLE_Y + Math.ceilDiv(LineBlueprint.examples().size(), 2) * EXAMPLE_ROW_HEIGHT;
    private static final int HEIGHT = CLEAR_Y + 24;

    private final EnumMap<BlueprintPreset, MekanismButton> tabs = new EnumMap<>(BlueprintPreset.class);
    private BlueprintPreset selected = BlueprintPreset.LAYOUT;

    GraphBlueprintWindow(LineScreen screen, Runnable copy, Runnable copyTarget, Runnable paste, BiConsumer<String, BlueprintPreset> loadExample, boolean canClear, Runnable clear) {
        super(screen, (screen.getXSize() - WIDTH) / 2, (screen.getYSize() - HEIGHT) / 2, WIDTH, HEIGHT, WindowType.UNSPECIFIED);
        interactionStrategy = InteractionStrategy.NONE;
        boolean empty = screen.getMenu().graphDefinition().nodes().isEmpty();
        addAction(screen, 8, 22, "mcpl.blueprint.copy", true, copy);
        addAction(screen, 119, 22, "mcpl.blueprint.paste", empty, paste);
        // 切换档位不关闭窗口，也不发送请求。每次重新打开默认选普通布局。
        for (var preset : BlueprintPreset.values()) {
            var tab = new MekanismButton(screen, relativeX + 8 + 74 * preset.ordinal(), relativeY + 43, 70, 16,
                  Component.translatable(preset.label()), (element, mx, my) -> {
                      selected = preset;
                      tabs.forEach((mode, button) -> button.active = mode != selected);
                      return true;
                  }, null);
            tab.active = empty && preset != selected;
            tab.setTooltip(Tooltip.create(Component.translatable(preset.label() + "_hint")));
            tabs.put(preset, tab);
            addChild(tab);
        }
        var examples = LineBlueprint.examples();
        for (int i = 0; i < examples.size(); i++) {
            var example = examples.get(i);
            var button = addAction(screen, 8 + i % 2 * 111, FIRST_EXAMPLE_Y + i / 2 * EXAMPLE_ROW_HEIGHT, example.labelKey(), empty,
                  () -> loadExample.accept(example.id(), selected));
            if (empty) {
                var graph = LineBlueprint.builtin(example.id()).graph();
                var text = Component.translatable(example.labelKey());
                for (var node : graph.nodes()) {
                    if (!node.external()) continue;
                    var name = graph.automaticPort(node.id()) || node.ports().isEmpty()
                          ? Component.translatable("mcpl.graph.auto_material") : node.externalPort().material().name();
                    text.append("\n").append(GraphPanel.externalTitle(node.kind(), node.externalMedium())).append(" · ").append(name);
                }
                button.setTooltip(Tooltip.create(text));
            }
        }
        var target = addAction(screen, 8, CLEAR_Y, "mcpl.plan.copy", !empty, copyTarget);
        target.setTooltip(Tooltip.create(Component.translatable("mcpl.plan.copy_hint")));
        addAction(screen, 119, CLEAR_Y, "mcpl.blueprint.clear", canClear, clear);
    }

    private MekanismButton addAction(LineScreen screen, int x, int y, String label, boolean enabled, Runnable action) {
        var button = new MekanismButton(screen, relativeX + x, relativeY + y, 107, 16, Component.translatable(label),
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
        return button;
    }

    @Override public void renderForeground(GuiGraphics graphics, int mouseX, int mouseY) {
        super.renderForeground(graphics, mouseX, mouseY);
        var title = Component.translatable("mcpl.blueprint.menu");
        graphics.drawString(gui().font(), title, relativeX + (WIDTH - gui().font().width(title)) / 2, relativeY + 8, 0xff333333, false);
    }
}
