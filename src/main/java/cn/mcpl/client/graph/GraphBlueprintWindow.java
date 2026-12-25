package cn.mcpl.client.graph;

import cn.mcpl.client.screen.LineScreen;
import cn.mcpl.graph.GraphDefinition.Kind;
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
    private static final int WIDTH = 266, FIRST_ROW = 55, ROW_HEIGHT = 16;
    private static final int FOOTER = FIRST_ROW + LineBlueprint.examples().size() * ROW_HEIGHT + 4;
    private static final int HEIGHT = FOOTER + 24;

    private final EnumMap<BlueprintPreset, MekanismButton> tabs = new EnumMap<>(BlueprintPreset.class);
    private BlueprintPreset selected = BlueprintPreset.LAYOUT;

    GraphBlueprintWindow(LineScreen screen, Runnable copy, Runnable copyTarget, Runnable paste, BiConsumer<String, BlueprintPreset> loadExample, boolean canClear, Runnable clear) {
        super(screen, (screen.getXSize() - WIDTH) / 2, (screen.getYSize() - HEIGHT) / 2, WIDTH, HEIGHT, WindowType.UNSPECIFIED);
        interactionStrategy = InteractionStrategy.NONE;
        boolean empty = screen.getMenu().graphDefinition().nodes().isEmpty();
        // 切换档位不关闭窗口，也不发送请求。每次重新打开默认选普通布局。
        for (var preset : BlueprintPreset.values()) {
            var tab = new MekanismButton(screen, relativeX + 8 + 84 * preset.ordinal(), relativeY + 21, 82, 17,
                  Component.empty(), (element, mx, my) -> {
                      selected = preset;
                      tabs.forEach((mode, button) -> button.active = mode != selected);
                      return true;
                  }, null) {
                @Override public void drawBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
                    int x = getRelativeX(), y = getRelativeY();
                    boolean current = preset == selected;
                    graphics.fill(x, y, x + 82, y + 17, current ? 0xff285d54 : active && isMouseOver(mouseX, mouseY) ? 0xffe3f3ec : 0xffd4d4d4);
                    var label = Component.translatable(preset.label());
                    graphics.drawString(font(), label, x + (82 - font().width(label)) / 2, y + 5, current ? -1 : 0xff333333, false);
                }
            };
            tab.active = empty && preset != selected;
            tab.setTooltip(Tooltip.create(Component.translatable(preset.label() + "_hint")));
            tabs.put(preset, tab);
            addChild(tab);
        }
        var examples = LineBlueprint.examples();
        for (int i = 0; i < examples.size(); i++) {
            var example = examples.get(i);
            var graph = LineBlueprint.builtin(example.id()).graph();
            // 统计布局里的工序节点，切换配平档位不会把并行设备误计为额外工序。
            int stages = (int) graph.nodes().stream().filter(n -> !n.external()).count();
            int inputs = (int) graph.nodes().stream().filter(n -> n.kind() == Kind.INPUT).count();
            int outputs = graph.nodes().size() - stages - inputs;
            int row = i;
            var button = new MekanismButton(screen, relativeX + 8, relativeY + FIRST_ROW + row * ROW_HEIGHT, WIDTH - 16,
                  ROW_HEIGHT, Component.empty(), (element, mx, my) -> {
                      close();
                      loadExample.accept(example.id(), selected);
                      return true;
                  }, null) {
                @Override public void drawBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
                    int x = getRelativeX(), y = getRelativeY();
                    boolean hover = active && isMouseOver(mouseX, mouseY);
                    graphics.fill(x, y, x + WIDTH - 16, y + ROW_HEIGHT, hover ? 0xffb9e4d5 : row % 2 == 0 ? 0xffdddddd : 0xffcecece);
                    if (hover) graphics.fill(x, y, x + 2, y + ROW_HEIGHT, 0xff285d54);
                    int color = active ? 0xff252525 : 0xff717171;
                    graphics.drawString(font(), Component.translatable(example.labelKey()), x + 6, y + 4, color, false);
                    center(graphics, Component.literal(Integer.toString(stages)), 153, y + 4, color);
                    center(graphics, Component.literal(Integer.toString(inputs)), 194, y + 4, color);
                    center(graphics, Component.literal(Integer.toString(outputs)), 232, y + 4, color);
                }
            };
            button.active = empty;
            addChild(button);
            if (!empty) {
                button.setTooltip(Tooltip.create(Component.translatable("mcpl.blueprint.import_requires_empty")));
            } else {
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
        addAction(screen, 8, 52, "mcpl.blueprint.paste", empty, paste);
        addAction(screen, 64, 58, "mcpl.blueprint.copy", true, copy);
        var target = addAction(screen, 126, 66, "mcpl.plan.copy", !empty, copyTarget);
        target.setTooltip(Tooltip.create(Component.translatable("mcpl.plan.copy_hint")));
        addAction(screen, 200, 58, "mcpl.blueprint.clear", canClear, clear);
    }

    private MekanismButton addAction(LineScreen screen, int x, int width, String label, boolean enabled, Runnable action) {
        var button = new MekanismButton(screen, relativeX + x, relativeY + FOOTER, width, 16, Component.translatable(label),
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

    private void center(GuiGraphics graphics, Component label, int x, int y, int color) {
        graphics.drawString(gui().font(), label, relativeX + x - gui().font().width(label) / 2, y, color, false);
    }

    @Override public void renderForeground(GuiGraphics graphics, int mouseX, int mouseY) {
        super.renderForeground(graphics, mouseX, mouseY);
        graphics.fill(relativeX + 8, relativeY + 41, relativeX + WIDTH - 8, relativeY + FIRST_ROW, 0xff435354);
        graphics.drawString(gui().font(), Component.translatable("mcpl.blueprint.line"), relativeX + 14, relativeY + 44, -1, false);
        center(graphics, Component.translatable("mcpl.blueprint.stages"), 153, relativeY + 44, -1);
        center(graphics, Component.translatable("mcpl.blueprint.inputs"), 194, relativeY + 44, -1);
        center(graphics, Component.translatable("mcpl.blueprint.outputs"), 232, relativeY + 44, -1);
        var title = Component.translatable("mcpl.blueprint.menu");
        graphics.drawString(gui().font(), title, relativeX + (WIDTH - gui().font().width(title)) / 2, relativeY + 8, 0xff333333, false);
    }
}
