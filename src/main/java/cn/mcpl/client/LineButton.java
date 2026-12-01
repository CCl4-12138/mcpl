package cn.mcpl.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;

final class LineButton extends Button {
    private boolean selected;

    LineButton(int x, int y, int width, Component label, OnPress action) {
        super(x, y, width, 17, label, action, DEFAULT_NARRATION);
    }

    void setSelected(boolean selected) {
        this.selected = selected;
    }

    @Override
    protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        int x = getX();
        int y = getY();
        boolean highlighted = isHoveredOrFocused();
        int top = selected ? 0xff39767a : highlighted ? 0xffd7eeec : 0xffe3eae8;
        int bottom = selected ? 0xff285b61 : highlighted ? 0xffaaccc8 : 0xffb8c6c5;
        graphics.fillGradient(x, y, x + width, y + height, top, bottom);
        graphics.renderOutline(x, y, width, height, highlighted ? 0xff236268 : 0xff607477);
        graphics.fill(x + 1, y + 1, x + width - 1, y + 2, selected ? 0xff82bdac : 0xfff2f8f5);
        if (selected) graphics.fill(x + 1, y + height - 2, x + width - 1, y + height - 1, 0xff91d4b9);
        var font = Minecraft.getInstance().font;
        String label = font.plainSubstrByWidth(getMessage().getString(), width - 6);
        graphics.drawString(font, label, x + (width - font.width(label)) / 2,
              y + (height - font.lineHeight + 1) / 2, selected ? 0xfff5fff9 : 0xff203638, false);
    }
}
