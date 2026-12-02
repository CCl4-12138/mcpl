package cn.mcpl.client;

import cn.mcpl.game.GraphDefinition;
import cn.mcpl.game.LineMenu;
import mekanism.client.gui.GuiUtils;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

final class GraphPanel {
    static final int CARD_WIDTH = 66;
    static final int CARD_HEIGHT = 25;

    private GraphPanel() {}

    static GraphDefinition.Node hit(GraphDefinition graph, double x, double y) {
        for (var node : graph.nodes()) {
            if (x >= node.x() && x < node.x() + CARD_WIDTH && y >= node.y() && y < node.y() + CARD_HEIGHT) return node;
        }
        return null;
    }

    static void draw(GuiGraphics graphics, Font font, LineMenu menu, int mouseX, int mouseY) {
        var graph = menu.graphDefinition();
        graphics.drawString(font, Component.translatable("mcpl.graph.title"), 122, 16, 0xff333333, false);
        graphics.fill(6, 35, 312, 216, 0xffa5a5a5);
        graphics.enableScissor(6, 35, 312, 216);
        long[] rates = menu.view().getLongArray("graph_flows");
        for (int i = 0; i < graph.links().size(); i++) {
            var link = graph.links().get(i);
            var from = graph.nodes().stream().filter(node -> node.id() == link.from()).findFirst().orElseThrow();
            var to = graph.nodes().stream().filter(node -> node.id() == link.to()).findFirst().orElseThrow();
            int x1 = from.x() + CARD_WIDTH, x2 = to.x(), y1 = from.y() + 13, y2 = to.y() + 13;
            int bend = (x1 + x2) / 2;
            long rate = i < rates.length ? rates[i] : 0;
            int color = rate > 0 ? 0xff205943 : 0xff595959;
            line(graphics, x1, y1, bend, y1, color);
            line(graphics, bend, y1, bend, y2, color);
            line(graphics, bend, y2, x2, y2, color);
            if (rate > 0) graphics.drawString(font, Long.toString(rate), bend, Math.min(y1, y2) - 10, color, false);
        }
        for (var node : graph.nodes()) {
            int x = node.x(), y = node.y();
            graphics.fill(x, y, x + CARD_WIDTH, y + CARD_HEIGHT, hit(graph, mouseX, mouseY) == node ? 0xffe5e5e5 : 0xffc4c4c4);
            graphics.renderOutline(x, y, CARD_WIDTH, CARD_HEIGHT, 0xff555555);
            var icon = node.outputItem().isEmpty() ? node.inputItem() : node.outputItem();
            String label = font.plainSubstrByWidth(Component.translatable("mcpl.graph.kind." + node.kind().name()).getString()
                  + " " + node.id(), CARD_WIDTH - 5);
            graphics.drawString(font, label, x + 3, y + 3, 0xff333333, false);
            if (!icon.isEmpty()) GuiUtils.renderItem(graphics, icon, x + 3, y + 12, 0.65F, font, null, false);
            graphics.drawString(font, font.plainSubstrByWidth(icon.getHoverName().getString(), CARD_WIDTH - 18),
                  x + 15, y + 14, 0xff333333, false);
        }
        if (graph.nodes().isEmpty()) graphics.drawString(font, Component.translatable("mcpl.line.empty"), 126, 120, 0xff333333, false);
        graphics.disableScissor();
    }

    private static void line(GuiGraphics graphics, int x1, int y1, int x2, int y2, int color) {
        graphics.fill(Math.min(x1, x2), Math.min(y1, y2), Math.max(x1, x2) + 1, Math.max(y1, y2) + 1, color);
    }
}
