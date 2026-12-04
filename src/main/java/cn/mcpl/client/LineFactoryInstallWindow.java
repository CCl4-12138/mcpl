package cn.mcpl.client;

import cn.mcpl.game.LineMenu;
import cn.mcpl.integration.MekDevices;
import java.util.List;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.slot.GuiSlot;
import mekanism.client.gui.element.slot.SlotType;
import mekanism.client.gui.element.window.GuiConfirmationDialog;
import mekanism.client.gui.element.window.GuiConfirmationDialog.DialogType;
import mekanism.client.gui.element.window.GuiWindow;
import mekanism.common.inventory.container.SelectedWindowData.WindowType;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;

final class LineFactoryInstallWindow extends GuiWindow {
    private static final int WIDTH = 172;
    private static final int HEIGHT = 127;
    private final LineMenu menu;
    private final int target;
    private final MekDevices.Type type;
    private final java.util.function.Supplier<CompoundTag> state;
    private int requested;

    LineFactoryInstallWindow(LineScreen screen, int target, MekDevices.Type type, java.util.function.Supplier<CompoundTag> state) {
        super(screen, (screen.getXSize() - WIDTH) / 2, 7, WIDTH, HEIGHT, WindowType.UNSPECIFIED);
        menu = screen.getMenu();
        this.target = target;
        this.type = type;
        this.state = state;
        addChild(new GuiSlot(SlotType.NORMAL, screen, relativeX + 14, relativeY + 28)
              .stored(this::icon)
              .setRenderHover(true)
              .hover(slot -> List.of(Component.translatable("mcpl.factory.installer_help"),
                    Component.translatable("mcpl.factory.installer_stock", preview().getInt("stock"), preview().getInt("reserved"))))
              .click((element, x, y) -> {
                  if (menu.getCarried().isEmpty()) send(LineMenu.FACTORY_WITHDRAW, 0, Screen.hasShiftDown() ? 1 : 0);
                  else send(LineMenu.FACTORY_DEPOSIT, 0, -1);
                  return true;
              }));
        button(screen, 11, 70, 21, Component.literal("−"), () -> change(-1)).setTooltip(LineScreen.adjustmentTooltip());
        button(screen, 140, 70, 21, Component.literal("+"), () -> change(1)).setTooltip(LineScreen.adjustmentTooltip());
        button(screen, 11, 91, 69, Component.translatable("mcpl.factory.confirm_button"), () -> confirm(screen));
        button(screen, 87, 91, 74, Component.translatable("mcpl.pool.cancel"), () -> {
            if (preview().getInt("reserved") > 0) send(LineMenu.FACTORY_CANCEL, 0, 0);
        });
    }

    private CompoundTag preview() { return state.get().getCompound("installers"); }

    private ItemStack icon() {
        var preview = preview();
        return preview.getInt("stock") == 0 ? ItemStack.EMPTY
              : new ItemStack(MekDevices.factoryInstaller(preview.getInt("from")), preview.getInt("stock"));
    }

    private int available() {
        var preview = preview();
        int count = 0;
        var candidates = preview.getList("eligible", Tag.TAG_COMPOUND);
        for (int i = 0; i < candidates.size(); i++) count += candidates.getCompound(i).getInt("count");
        return Math.min(count, preview.getInt("stock"));
    }

    private int count() { return requested == 0 ? available() : Math.min(available(), requested); }

    private void change(int delta) {
        int max = available();
        if (max > 0) requested = Math.clamp(count() + delta * LineScreen.adjustmentStep(), 1, max);
    }

    private void confirm(LineScreen screen) {
        var preview = preview();
        int count = count();
        if (count == 0 || preview.getInt("reserved") > 0 || screen.getWindows().size() != 1) return;
        int from = preview.getInt("from"), token = preview.getInt("token");
        Component summary = Component.translatable("mcpl.factory.confirm",
              LineMachinePanel.tierLabel(from), LineMachinePanel.tierLabel(from + 1), count)
              .append("\n").append(Component.translatable("mcpl.factory.preview_counts",
                    tierCount(from) - count, tierCount(from + 1) + count));
        GuiConfirmationDialog.show(screen, summary,
              () -> send(LineMenu.FACTORY_APPLY, count, token), DialogType.NORMAL);
    }

    private int tierCount(int tier) {
        int count = 0;
        for (Tag tag : state.get().getList("groups", Tag.TAG_COMPOUND)) {
            var group = (CompoundTag) tag;
            if (type.key().equals(group.getString("type")) && group.getInt("tier") == tier) count += group.getInt("count");
        }
        return count;
    }

    private void send(int action, int count, int options) {
        if (menu.view().getLong("session") != 0) PacketDistributor.sendToServer(menu.request(action, target, count, options));
    }

    private MekanismButton button(LineScreen screen, int x, int y, int width, Component label, Runnable action) {
        var control = new MekanismButton(screen, relativeX + x, relativeY + y, width, 15, label,
              (element, mx, my) -> { action.run(); return true; });
        addChild(control);
        return control;
    }

    @Override public void renderForeground(GuiGraphics graphics, int mouseX, int mouseY) {
        super.renderForeground(graphics, mouseX, mouseY);
        var preview = preview();
        int from = preview.getInt("from");
        centered(graphics, Component.translatable("mcpl.factory.installer"), WIDTH / 2, 8, 148);
        if (preview.getInt("stock") == 0) {
            centered(graphics, Component.translatable("mcpl.factory.insert_installer"), 102, 33, 122);
        } else {
            centered(graphics, Component.translatable("mcpl.factory.from_to", LineMachinePanel.tierLabel(from),
                  LineMachinePanel.tierLabel(from + 1)), 102, 30, 124);
            centered(graphics, Component.translatable("mcpl.factory.installer_stock", preview.getInt("stock"),
                  preview.getInt("reserved")), 102, 44, 124);
        }
        int count = preview.getInt("reserved") > 0 ? preview.getInt("reserved") : count();
        centered(graphics, Component.translatable("mcpl.pool.device_count", count), WIDTH / 2, 74, 108);
        String result = menu.view().getString("result");
        String status = result.startsWith("mcpl.error.") ? result : preview.getString("status");
        if (status.isEmpty() && preview.getInt("stock") > 0 && count == 0) status = "mcpl.factory.no_candidates";
        if (!status.isEmpty()) centered(graphics, Component.translatable(status), WIDTH / 2, 113, 156);
    }

    private void centered(GuiGraphics graphics, Component text, int x, int y, int width) {
        var font = gui().font();
        String label = font.plainSubstrByWidth(text.getString(), width);
        graphics.drawString(font, label, relativeX + x - font.width(label) / 2, relativeY + y, 0xff333333, false);
    }
}
