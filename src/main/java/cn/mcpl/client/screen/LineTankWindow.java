package cn.mcpl.client.screen;

import cn.mcpl.client.graph.GraphPanel;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.line.menu.LineMenu;
import java.util.List;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.slot.GuiSlot;
import mekanism.client.gui.element.window.GuiWindow;
import mekanism.common.inventory.container.SelectedWindowData.WindowType;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

final class LineTankWindow extends GuiWindow {
    private static final int WIDTH = 158;
    private final LineScreen screen;
    private final int towerId;
    private final List<String> stores;
    private final GraphDefinition.Node node;
    private final long graphRevision;
    private final MekanismButton previous;
    private final MekanismButton next;
    private final MekanismButton take;
    private final MekanismButton dump;
    private final GuiSlot containerSlot;
    private int selected;

    LineTankWindow(LineScreen screen, GraphDefinition.Node node, int towerId, String portId) {
        super(screen, (screen.getXSize() - WIDTH) / 2, 16, WIDTH, 102, WindowType.UNSPECIFIED);
        this.screen = screen;
        this.towerId = towerId;
        stores = node.ports().stream().filter(port -> node.portEnabled(port.id()) && port.material().medium() != Medium.ITEM)
              .map(GraphDefinition.Port::id).toList();
        if (portId != null) selected = Math.max(0, stores.indexOf(portId));
        this.node = node;
        graphRevision = screen.getMenu().view().getLong("graph_revision");
        previous = button(9, 25, 18, Component.literal("<"), () -> selected = Math.floorMod(selected - 1, stores.size()));
        next = button(131, 25, 18, Component.literal(">"), () -> selected = (selected + 1) % stores.size());
        take = button(9, 61, 77, Component.translatable("mcpl.buffer.take"), this::drain);
        dump = button(90, 61, 59, Component.translatable("mcpl.buffer.dump"),
              () -> LineTankDumpButton.confirm(screen, node, port(), towerId, amount(), graphRevision));
        containerSlot = screen.tankContainerSlot(node, this::containerPort, towerId, relativeX + 131, relativeY + 41);
        addChild(containerSlot);
        refreshControls();
    }

    private MekanismButton button(int x, int y, int width, Component label, Runnable action) {
        var button = new MekanismButton(screen, relativeX + x, relativeY + y, width, 16, label,
              (source, mx, my) -> { action.run(); return true; }, null);
        addChild(button);
        return button;
    }

    private GraphDefinition.Port port() {
        return node.port(stores.get(selected));
    }

    private GraphDefinition.Port containerPort() {
        return isCurrent() ? port() : null;
    }

    boolean quickMoveFromInventory(int slot) {
        var port = containerPort();
        if (port == null) return false;
        screen.send(LineMenu.TANK_MOVE, node.portSelection(port), towerId, slot);
        return true;
    }

    private boolean isCurrent() {
        return graphRevision == screen.getMenu().view().getLong("graph_revision");
    }

    private long amount() {
        return screen.tankView(node, towerId).getLong(stores.get(selected));
    }

    private void drain() {
        if (isCurrent()) {
            screen.send(LineMenu.GRAPH_DRAIN, node.portSelection(port()), towerId, 0);
        }
    }

    private void refreshControls() {
        boolean current = isCurrent();
        previous.active = next.active = take.active = containerSlot.visible = current;
        String reason = current ? LineTankDumpButton.unavailableReason(screen, port(), amount(), graphRevision)
              : "mcpl.buffer.window_stale";
        dump.active = reason == null;
        dump.setTooltip(reason == null ? null : Tooltip.create(Component.translatable(reason)));
    }

    @Override public void renderBackgroundOverlay(GuiGraphics graphics, int mouseX, int mouseY) {
        refreshControls();
        super.renderBackgroundOverlay(graphics, mouseX, mouseY);
    }

    @Override public void renderForeground(GuiGraphics graphics, int mouseX, int mouseY) {
        super.renderForeground(graphics, mouseX, mouseY);
        String title = node.machine() == GraphDefinition.Machine.EVAPORATING
              ? towerId == 0 ? "mcpl.tower.node_tanks" : "mcpl.tower.single_tanks" : "mcpl.buffer.title";
        line(graphics, Component.translatable(title), 9);
        if (!isCurrent()) {
            line(graphics, Component.translatable("mcpl.buffer.window_stale"), 46);
            return;
        }
        var view = screen.getMenu().view();
        line(graphics, GraphPanel.materialLabel(screen.getMenu(), node, port()), 29);
        line(graphics, Component.literal(amount() + " mB"), 46);
        String result = Integer.toString(node.id()).equals(view.getString("result_node")) ? view.getString("result") : "";
        if (!result.isEmpty() || !view.getBoolean("paused")) {
            line(graphics, Component.translatable(result.isEmpty() ? "mcpl.recover.needs_pause" : result), 85);
        }
    }

    private void line(GuiGraphics graphics, Component component, int y) {
        String value = gui().font().plainSubstrByWidth(component.getString(), WIDTH - 12);
        graphics.drawString(gui().font(), value, relativeX + (WIDTH - gui().font().width(value)) / 2, relativeY + y, 0xff333333, false);
    }
}
