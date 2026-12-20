package cn.mcpl.client;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

/** 在卡片或储罐下方的单行区域内绘制标签，保留原字号能放下的文字。 */
public final class LabelText {
    private LabelText() {}

    public static void draw(GuiGraphics graphics, Font font, String text, int x, int y, int width, int color,
                            boolean centered, boolean numeric) {
        if (width <= 0 || text.isEmpty()) return;
        int length = font.width(text);
        // 超长模组名保留可读字号并标明省略，速率则始终保留完整数字和单位。
        if (!numeric && length > width * 1.6F) {
            text = font.plainSubstrByWidth(text, (int) (width * 1.6F) - font.width("…")) + "…";
            length = font.width(text);
        }
        float scale = length > width ? (float) width / length : 1;
        if (centered) x += (width - Math.round(length * scale)) / 2;
        graphics.pose().pushPose();
        graphics.pose().translate(x, y + Math.round((1 - scale) * font.lineHeight / 2), 0);
        graphics.pose().scale(scale, scale, 1);
        graphics.drawString(font, text, 0, 0, color, false);
        graphics.pose().popPose();
    }
}
