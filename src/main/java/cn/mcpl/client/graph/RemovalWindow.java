package cn.mcpl.client.graph;

import cn.mcpl.client.screen.LineScreen;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.window.GuiWindow;
import mekanism.common.inventory.container.SelectedWindowData.WindowType;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.util.FormattedCharSequence;

/** 在应用草稿前分页展示服务端刚核算的回收和销毁清单。 */
final class RemovalWindow extends GuiWindow {
    private static final int WIDTH = 264, ROWS = 11;
    private final List<FormattedCharSequence> lines = new ArrayList<>();
    private final boolean changed;
    private int page;

    RemovalWindow(LineScreen screen, CompoundTag preview, Consumer<Boolean> reply) {
        super(screen, (screen.getXSize() - WIDTH) / 2, 37, WIDTH, 178, WindowType.UNSPECIFIED);
        changed = preview.getBoolean("changed");
        var messages = ComponentSerialization.CODEC.listOf().parse(NbtOps.INSTANCE, preview.get("lines")).getOrThrow();
        for (var message : messages) lines.addAll(screen.font().split(message, WIDTH - 24));
        button(screen, 10, 19, Component.literal("<"), () -> page = Math.max(0, page - 1));
        button(screen, 69, 19, Component.literal(">"), () -> page = Math.min(pages() - 1, page + 1));
        button(screen, 100, 65, Component.translatable("gui.cancel"), () -> { close(); reply.accept(false); });
        button(screen, 170, 84, Component.translatable("mcpl.loss.confirm").withStyle(net.minecraft.ChatFormatting.RED),
              () -> { close(); reply.accept(true); });
    }

    private int pages() { return Math.max(1, Math.ceilDiv(lines.size(), ROWS)); }

    private void button(LineScreen screen, int x, int width, Component label, Runnable action) {
        addChild(new MekanismButton(screen, relativeX + x, relativeY + 153, width, 16, label,
              (element, mx, my) -> { action.run(); return true; }, null));
    }

    @Override public void renderForeground(GuiGraphics graphics, int mouseX, int mouseY) {
        super.renderForeground(graphics, mouseX, mouseY);
        var font = gui().font();
        graphics.drawCenteredString(font, Component.translatable(changed ? "mcpl.loss.changed" : "mcpl.loss.review"),
              relativeX + WIDTH / 2, relativeY + 10, 0xff932b1c);
        for (int row = 0; row < ROWS && page * ROWS + row < lines.size(); row++) {
            graphics.drawString(font, lines.get(page * ROWS + row), relativeX + 12, relativeY + 28 + row * 11, 0xff303030, false);
        }
        graphics.drawCenteredString(font, (page + 1) + "/" + pages(), relativeX + 49, relativeY + 157, 0xff333333);
    }
}
