package cn.mcpl.client;

import cn.mcpl.game.GraphDefinition;
import cn.mcpl.game.GraphMaterial.Medium;
import cn.mcpl.game.LineMenu;
import java.util.List;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.slot.GuiSlot;
import mekanism.client.gui.element.window.GuiWindow;
import mekanism.common.inventory.container.SelectedWindowData.WindowType;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;

final class LineTankWindow extends GuiWindow {
    private static final int WIDTH = 158;
    private final LineScreen screen;
    private final int towerId;
    private final List<String> stores;
    private final GraphDefinition.Node node;
    private final long graphRevision;
    private final MekanismButton dump;
    private final GuiSlot feed;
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
        button(9, 25, 18, Component.literal("<"), () -> selected = Math.floorMod(selected - 1, stores.size()));
        button(131, 25, 18, Component.literal(">"), () -> selected = (selected + 1) % stores.size());
        button(9, 61, 77, Component.translatable("mcpl.buffer.take"), this::drain);
        dump = button(90, 61, 59, Component.translatable("mcpl.buffer.dump"),
              () -> LineTankDumpButton.confirm(screen, node, port(), towerId, amount(), graphRevision));
        feed = screen.tankFeedSlot(node, this::feedPort, towerId, relativeX + 131, relativeY + 41);
        feed.visible = feedPort() != null;
        addChild(feed);
    }

    private MekanismButton button(int x, int y, int width, Component label, Runnable action) {
        var button = new MekanismButton(screen, relativeX + x, relativeY + y, width, 16, label,
              (source, mx, my) -> { action.run(); return true; });
        addChild(button);
        return button;
    }

    private GraphDefinition.Port port() {
        return node.port(stores.get(selected));
    }

    private GraphDefinition.Port feedPort() {
        return graphRevision == screen.getMenu().view().getLong("graph_revision")
              && (node.external() ? node.kind() == GraphDefinition.Kind.INPUT : port().input()) ? port() : null;
    }

    private long amount() {
        var view = screen.getMenu().view().getCompound("graph_nodes").getCompound(Integer.toString(node.id()));
        if (towerId == 0) return view.getLong(stores.get(selected));
        var towers = view.getList("towers", Tag.TAG_COMPOUND);
        for (int i = 0; i < towers.size(); i++) {
            var tower = towers.getCompound(i);
            if (tower.getInt("id") == towerId) return tower.getLong(stores.get(selected));
        }
        return 0;
    }

    private void drain() {
        if (graphRevision == screen.getMenu().view().getLong("graph_revision")) {
            screen.send(LineMenu.GRAPH_DRAIN, node.portSelection(port()), towerId, 0);
        }
    }

    @Override public void renderForeground(GuiGraphics graphics, int mouseX, int mouseY) {
        feed.visible = feedPort() != null;
        super.renderForeground(graphics, mouseX, mouseY);
        String title = node.machine() == GraphDefinition.Machine.EVAPORATING
              ? towerId == 0 ? "mcpl.tower.node_tanks" : "mcpl.tower.single_tanks" : "mcpl.buffer.title";
        line(graphics, Component.translatable(title), 9);
        var view = screen.getMenu().view();
        long stock = amount();
        String reason = LineTankDumpButton.unavailableReason(screen, port(), stock, graphRevision);
        dump.active = reason == null;
        dump.setTooltip(reason == null ? null : Tooltip.create(Component.translatable(reason)));
        line(graphics, GraphPanel.materialLabel(screen.getMenu(), node, port()), 29);
        line(graphics, Component.literal(stock + " mB"), 46);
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
