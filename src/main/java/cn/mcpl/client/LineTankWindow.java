package cn.mcpl.client;

import cn.mcpl.game.GraphDefinition;
import cn.mcpl.game.GraphMaterial.Medium;
import cn.mcpl.game.LineMenu;
import cn.mcpl.game.LineRecovery;
import java.util.List;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.window.GuiConfirmationDialog;
import mekanism.client.gui.element.window.GuiWindow;
import mekanism.common.inventory.container.SelectedWindowData.WindowType;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;

final class LineTankWindow extends GuiWindow {
    private static final int WIDTH = 158;
    private final LineScreen screen;
    private final int towerId;
    private final List<String> stores;
    private final GraphDefinition.Node node;
    private final long graphRevision;
    private int selected;

    LineTankWindow(LineScreen screen, int towerId, List<String> stores) {
        this(screen, towerId, stores, null);
    }

    LineTankWindow(LineScreen screen, GraphDefinition.Node node, int towerId, String portId) {
        this(screen, towerId, node.ports().stream().filter(port -> port.material().medium() != Medium.ITEM)
              .map(GraphDefinition.Port::id).toList(), node);
        if (portId != null) selected = Math.max(0, stores.indexOf(portId));
    }

    private LineTankWindow(LineScreen screen, int towerId, List<String> stores, GraphDefinition.Node node) {
        super(screen, (screen.getXSize() - WIDTH) / 2, 16, WIDTH, 102, WindowType.UNSPECIFIED);
        this.screen = screen;
        this.towerId = towerId;
        this.stores = stores;
        this.node = node;
        graphRevision = screen.getMenu().view().getLong("graph_revision");
        button(9, 25, 18, Component.literal("<"), () -> selected = Math.floorMod(selected - 1, stores.size()));
        button(131, 25, 18, Component.literal(">"), () -> selected = (selected + 1) % stores.size());
        button(9, 61, 77, Component.translatable("mcpl.buffer.take"), () -> send(LineMenu.DRAIN, 0));
        button(90, 61, 59, Component.translatable("mcpl.buffer.dump"), this::confirmDump);
    }

    private void button(int x, int y, int width, Component label, Runnable action) {
        addChild(new MekanismButton(screen, relativeX + x, relativeY + y, width, 16, label,
              (button, mx, my) -> { action.run(); return true; }));
    }

    private int selection() {
        if (node != null) return node.id() << 4 | node.ports().indexOf(node.port(stores.get(selected)));
        return towerId == 0 ? LineRecovery.STORES.indexOf(stores.get(selected)) : selected;
    }

    private long amount() {
        var view = screen.getMenu().view();
        if (node != null) view = view.getCompound("graph_nodes").getCompound(Integer.toString(node.id()));
        if (towerId == 0) return node == null ? view.getCompound("tanks").getLong(stores.get(selected)) : view.getLong(stores.get(selected));
        var towers = view.getList("towers", Tag.TAG_COMPOUND);
        for (int i = 0; i < towers.size(); i++) {
            var tower = towers.getCompound(i);
            if (tower.getInt("id") == towerId) return tower.getLong(node == null ? selected == 0 ? "input" : "output" : stores.get(selected));
        }
        return 0;
    }

    private Component label() {
        if (node != null) return node.port(stores.get(selected)).material().name();
        return Component.translatable(towerId == 0 ? "mcpl.tank." + stores.get(selected) : "mcpl.recover.tank_" + selected);
    }

    private void confirmDump() {
        long amount = amount();
        if (amount <= 0 || amount > Integer.MAX_VALUE) return;
        int index = selection();
        GuiConfirmationDialog.show(screen, Component.translatable("mcpl.buffer.dump_confirm", label(), amount),
              () -> send(LineMenu.DUMP, index, (int) amount), GuiConfirmationDialog.DialogType.DANGER);
    }

    private void send(int action, int options) { send(action, selection(), options); }

    private void send(int action, int selection, int options) {
        if (node == null) screen.send(action, towerId, selection, options);
        else if (graphRevision == screen.getMenu().view().getLong("graph_revision")) {
            screen.send(action == LineMenu.DUMP ? LineMenu.GRAPH_DUMP : LineMenu.GRAPH_DRAIN, selection, towerId, options);
        }
    }

    @Override public void renderForeground(GuiGraphics graphics, int mouseX, int mouseY) {
        super.renderForeground(graphics, mouseX, mouseY);
        String title = node != null && node.machine() == GraphDefinition.Machine.EVAPORATING
              ? towerId == 0 ? "mcpl.tower.node_buffers" : "mcpl.tower.single_tanks" : "mcpl.buffer.title";
        line(graphics, Component.translatable(title), 9);
        line(graphics, label(), 29);
        line(graphics, Component.literal(amount() + " mB"), 46);
        String result = screen.getMenu().view().getString("result");
        line(graphics, Component.translatable(result.isEmpty() ? "mcpl.recover.needs_pause" : result), 85);
    }

    private void line(GuiGraphics graphics, Component component, int y) {
        String value = gui().font().plainSubstrByWidth(component.getString(), WIDTH - 12);
        graphics.drawString(gui().font(), value, relativeX + (WIDTH - gui().font().width(value)) / 2, relativeY + y, 0xff333333, false);
    }
}
