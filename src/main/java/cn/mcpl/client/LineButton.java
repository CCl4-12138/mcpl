package cn.mcpl.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;

final class LineButton extends Button {
    LineButton(int x, int y, int width, Component label, OnPress action) {
        super(x, y, width, 17, label, action, DEFAULT_NARRATION);
    }

    @Override
    protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        int x = getX();
        int y = getY();
        boolean highlighted = isHoveredOrFocused();
        int top = highlighted ? 0xffd7eeec : 0xffe3eae8;
        int bottom = highlighted ? 0xffaaccc8 : 0xffb8c6c5;
        graphics.fillGradient(x, y, x + width, y + height, top, bottom);
        graphics.renderOutline(x, y, width, height, highlighted ? 0xff236268 : 0xff607477);
        graphics.fill(x + 1, y + 1, x + width - 1, y + 2, 0xfff2f8f5);
        var font = Minecraft.getInstance().font;
        String label = font.plainSubstrByWidth(getMessage().getString(), width - 6);
        graphics.drawString(font, label, x + (width - font.width(label)) / 2,
              y + (height - font.lineHeight + 1) / 2, 0xff203638, false);
    }
}
