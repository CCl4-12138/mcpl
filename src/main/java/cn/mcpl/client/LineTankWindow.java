package cn.mcpl.client;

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
    private int selected;

    LineTankWindow(LineScreen screen, int towerId, List<String> stores) {
        super(screen, (screen.getXSize() - WIDTH) / 2, 16, WIDTH, 102, WindowType.UNSPECIFIED);
        this.screen = screen;
        this.towerId = towerId;
        this.stores = stores;
        button(9, 25, 18, Component.literal("<"), () -> selected = Math.floorMod(selected - 1, stores.size()));
        button(131, 25, 18, Component.literal(">"), () -> selected = (selected + 1) % stores.size());
        button(9, 61, 77, Component.translatable("mcpl.buffer.take"), () -> send(LineMenu.DRAIN, 0));
        button(90, 61, 59, Component.translatable("mcpl.buffer.dump"), this::confirmDump);
    }

    private void button(int x, int y, int width, Component label, Runnable action) {
        addChild(new MekanismButton(screen, relativeX + x, relativeY + y, width, 16, label,
              (button, mx, my) -> { action.run(); return true; }));
    }

    private int selection() { return towerId == 0 ? LineRecovery.STORES.indexOf(stores.get(selected)) : selected; }

    private long amount() {
        var view = screen.getMenu().view();
        if (towerId == 0) return view.getCompound("tanks").getLong(stores.get(selected));
        var towers = view.getList("towers", Tag.TAG_COMPOUND);
        for (int i = 0; i < towers.size(); i++) {
            var tower = towers.getCompound(i);
            if (tower.getInt("id") == towerId) return tower.getLong(selected == 0 ? "input" : "output");
        }
        return 0;
    }

    private Component label() {
        return Component.translatable(towerId == 0 ? "mcpl.tank." + stores.get(selected) : "mcpl.recover.tank_" + selected);
    }

    private void confirmDump() {
        int amount = Math.toIntExact(amount());
        if (amount <= 0) return;
        int index = selection();
        GuiConfirmationDialog.show(screen, Component.translatable("mcpl.buffer.dump_confirm", label(), amount),
              () -> screen.send(LineMenu.DUMP, towerId, index, amount), GuiConfirmationDialog.DialogType.DANGER);
    }

    private void send(int action, int options) { screen.send(action, towerId, selection(), options); }

    @Override public void renderForeground(GuiGraphics graphics, int mouseX, int mouseY) {
        super.renderForeground(graphics, mouseX, mouseY);
        line(graphics, Component.translatable("mcpl.buffer.title"), 9);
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
