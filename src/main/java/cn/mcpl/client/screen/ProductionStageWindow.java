package cn.mcpl.client.screen;

import cn.mcpl.client.LabelText;
import cn.mcpl.client.graph.GraphEditor;
import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.core.DeviceIdentity;
import cn.mcpl.graph.GraphDefinition.Node;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.line.processing.ProductionSettings;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import mekanism.api.Upgrade;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.window.GuiWindow;
import mekanism.common.inventory.container.SelectedWindowData.WindowType;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

/** 在规划草稿上逐工序选择设备。翻页保留修改，取消或关闭窗口丢弃这一轮的所有修改。 */
final class ProductionStageWindow extends GuiWindow {
    private static final int WIDTH = 304, HEIGHT = 223, ROWS = 8;
    private final LineScreen screen;
    private final List<Node> nodes;
    private final ProductionSettings defaults;
    private final Map<Integer, Spec> edits;
    private final List<MekanismButton> rows = new ArrayList<>(), controls = new ArrayList<>();
    private final String[] titles = new String[ROWS];
    private final MekanismButton previous, next, left, right, reset, resetAll;
    private final List<Upgrade> upgrades = ProductionSettings.upgrades();
    private List<Upgrade> options;
    private int selected;

    ProductionStageWindow(LineScreen screen, List<Node> nodes, ProductionSettings defaults, Map<Integer, Spec> initial,
                          Consumer<Map<Integer, Spec>> accept) {
        super(screen, (screen.getXSize() - WIDTH) / 2, (screen.getYSize() - HEIGHT) / 2, WIDTH, HEIGHT, WindowType.UNSPECIFIED);
        this.screen = screen;
        this.nodes = nodes;
        this.defaults = defaults;
        edits = new HashMap<>(initial);
        for (int i = 0; i < ROWS; i++) {
            int row = i;
            rows.add(button(9, 24 + i * 19, 130, "", () -> select(page() * ROWS + row)));
        }
        previous = button(9, 177, 24, "‹", () -> select((page() - 1) * ROWS));
        next = button(115, 177, 24, "›", () -> select((page() + 1) * ROWS));
        left = button(149, 43, 18, "‹", () -> changeModel(-1));
        right = button(277, 43, 18, "›", () -> changeModel(1));
        for (int i = 0; i < upgrades.size(); i++) {
            int row = i;
            for (int sign : new int[]{-1, 1}) {
                controls.add(button(sign < 0 ? 149 : 277, 63 + 18 * i, 18, sign < 0 ? "−" : "+",
                      () -> changeUpgrade(options.get(row), sign * LineScreen.adjustmentStep())));
            }
        }
        reset = button(149, 177, 146, "mcpl.production.inherit", () -> {
            edits.remove(node().id());
            refresh();
        });
        resetAll = button(9, 198, 130, "mcpl.production.reset_all", () -> {
            edits.clear();
            refresh();
        });
        button(149, 198, 71, "gui.cancel", this::close);
        button(224, 198, 71, "gui.done", () -> { accept.accept(Map.copyOf(edits)); close(); });
        refresh();
    }

    private int page() { return selected / ROWS; }
    private Node node() { return nodes.get(selected); }

    private Spec current(Node node) {
        var custom = edits.get(node.id());
        return custom == null ? defaults.candidate(node) : custom;
    }

    private void select(int index) {
        selected = index;
        refresh();
    }

    private void changeModel(int direction) {
        var models = ProductionSettings.models(node());
        var spec = current(node());
        int index = models.indexOf(spec.identity());
        // 型号按实际注册顺序切换，大型机和先进泵不会被当作更高一级工厂。
        var id = models.get(Math.floorMod(index + direction, models.size()));
        edits.put(node().id(), ProductionSettings.configure(node(), id, MekDevices.counts(spec)));
        refresh();
    }

    private void changeUpgrade(Upgrade upgrade, int delta) {
        var spec = current(node());
        var levels = new EnumMap<Upgrade, Integer>(Upgrade.class);
        levels.putAll(MekDevices.counts(spec));
        ProductionSettings.adjust(levels, upgrade, levels.getOrDefault(upgrade, 0) + delta);
        edits.put(node().id(), ProductionSettings.configure(node(), spec.identity(), levels));
        refresh();
    }

    private void refresh() {
        previous.active = page() > 0;
        next.active = (page() + 1) * ROWS < nodes.size();
        for (int i = 0; i < ROWS; i++) {
            int index = page() * ROWS + i;
            var row = rows.get(i);
            row.visible = row.active = index < nodes.size();
            if (!row.visible) continue;
            var node = nodes.get(index);
            var spec = current(node);
            String prefix = (index == selected ? "> " : "") + (edits.containsKey(node.id()) ? "*" : "") + "#" + node.id() + " ";
            var title = Component.literal(prefix).append(GraphEditor.machineTitle(node.machine()));
            titles[i] = title.getString();
            row.setTooltip(Tooltip.create(title.append("\n").append(node.machine().device().item(spec.identity()).getDescription())));
        }
        var type = node().machine().device();
        DeviceIdentity id = current(node()).identity();
        left.active = right.active = ProductionSettings.models(node()).size() > 1;
        options = upgrades.stream().filter(upgrade -> type.supports(id, upgrade)).toList();
        for (int i = 0; i < controls.size(); i++) {
            var control = controls.get(i);
            control.visible = control.active = i / 2 < options.size();
            if (!control.visible) continue;
            var upgrade = options.get(i / 2);
            control.setTooltip(MekDevices.empoweredPrerequisite(upgrade) == null ? LineScreen.adjustmentTooltip()
                  : Tooltip.create(Component.translatable("mcpl.debug.empowered_hint")));
        }
        reset.active = edits.containsKey(node().id());
        resetAll.active = !edits.isEmpty();
    }

    private MekanismButton button(int x, int y, int width, String key, Runnable action) {
        var label = key.length() <= 1 ? Component.literal(key) : Component.translatable(key);
        var button = new MekanismButton(screen, relativeX + x, relativeY + y, width, 16, label,
              (element, mx, my) -> { action.run(); return true; }, null);
        addChild(button);
        return button;
    }

    @Override public void renderForeground(GuiGraphics graphics, int mouseX, int mouseY) {
        super.renderForeground(graphics, mouseX, mouseY);
        // 英文机名往往长于按钮，按可用宽度缩放并在悬停时保留完整型号。
        for (int i = 0; i < ROWS && rows.get(i).visible; i++) {
            LabelText.draw(graphics, gui().font(), titles[i], relativeX + 13, relativeY + 28 + i * 19,
                  122, 0xffffffff, true, false);
        }
        center(graphics, Component.translatable("mcpl.production.stages"), 152, 9, 0xff333333);
        center(graphics, Component.literal((page() + 1) + " / " + Math.ceilDiv(nodes.size(), ROWS)), 74, 181, 0xff333333);
        var spec = current(node());
        boolean custom = edits.containsKey(node().id());
        center(graphics, Component.translatable(custom ? "mcpl.production.custom" : "mcpl.production.global", node().id()),
              222, 28, custom ? 0xff155844 : 0xff333333);
        center(graphics, LineMachinePanel.tierLabel(spec.identity()), 222, 47, 0xff333333);
        var counts = MekDevices.counts(spec);
        for (int i = 0; i < options.size(); i++) {
            var upgrade = options.get(i);
            var text = LineMachineUpgrades.upgradeName(upgrade).copy().append(" " + counts.getOrDefault(upgrade, 0)
                  + "/" + MekDevices.upgradeLimit(upgrade));
            center(graphics, text, 222, 67 + 18 * i, 0xff333333);
        }
        if (spec.filter() || spec.membrane()) {
            center(graphics, Component.translatable(spec.filter() ? "mcpl.production.filter" : "mcpl.production.membrane"),
                  222, 159, 0xff155844);
        }
    }

    private void center(GuiGraphics graphics, Component text, int x, int y, int color) {
        graphics.drawString(gui().font(), text, relativeX + x - gui().font().width(text) / 2, relativeY + y, color, false);
    }
}
