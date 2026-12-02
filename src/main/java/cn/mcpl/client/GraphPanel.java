package cn.mcpl.client;

import cn.mcpl.game.GraphDefinition;
import cn.mcpl.game.LineMenu;
import java.util.Locale;
import net.minecraft.world.item.ItemStack;
import mekanism.client.gui.GuiUtils;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

final class GraphPanel {
    static final int CARD_WIDTH = 56;
    static final int CARD_HEIGHT = 25;
    private static final int LEFT = 6;
    private static final int TOP = 35;
    private static final int RIGHT = 312;
    private static final int BOTTOM = 216;

    private GraphPanel() {}

    static GraphDefinition.Node hit(GraphDefinition graph, double x, double y) {
        if (x < LEFT || x >= RIGHT || y < TOP || y >= BOTTOM) return null;
        for (var node : graph.nodes()) {
            if (x >= node.x() && x < node.x() + CARD_WIDTH && y >= node.y() && y < node.y() + CARD_HEIGHT) return node;
        }
        return null;
    }

    static void draw(GuiGraphics graphics, Font font, LineMenu menu, int leftPos, int topPos, int mouseX, int mouseY) {
        var graph = menu.graphDefinition();
        graphics.fill(LEFT, TOP, RIGHT, BOTTOM, 0xffa5a5a5);
        // GuiGraphics clips in screen coordinates even when the pose is translated for container labels.
        graphics.enableScissor(leftPos + LEFT, topPos + TOP, leftPos + RIGHT, topPos + BOTTOM);
        try {
            drawContents(graphics, font, menu, graph, mouseX - leftPos, mouseY - topPos);
        } finally {
            graphics.disableScissor();
        }
    }

    private static void drawContents(GuiGraphics graphics, Font font, LineMenu menu, GraphDefinition graph, int mouseX, int mouseY) {
        long[] rates = menu.view().getLongArray("graph_flows");
        for (int i = 0; i < graph.links().size(); i++) {
            var link = graph.links().get(i);
            var from = graph.nodes().stream().filter(node -> node.id() == link.from()).findFirst().orElseThrow();
            var to = graph.nodes().stream().filter(node -> node.id() == link.to()).findFirst().orElseThrow();
            boolean reverse = from.x() > to.x();
            int x1 = from.x() + (reverse ? 0 : CARD_WIDTH);
            int x2 = to.x() + (reverse ? CARD_WIDTH : 0);
            int y1 = from.y() + portY(from, link.fromPort(), false);
            int y2 = to.y() + portY(to, link.toPort(), true);
            int bend = (x1 + x2) / 2;
            long rate = i < rates.length ? rates[i] : 0;
            int color = rate > 0 ? 0xff205943 : 0xff595959;
            line(graphics, x1, y1, bend, y1, color);
            line(graphics, bend, y1, bend, y2, color);
            line(graphics, bend, y2, x2, y2, color);
            if (rate > 0) {
                String unit = from.port(link.fromPort()).material().medium() == cn.mcpl.game.GraphMaterial.Medium.ITEM ? "/t" : " mB/t";
                graphics.drawString(font, String.format(Locale.ROOT, "%.2f", rate / 100.0) + unit, bend, Math.min(y1, y2) - 9, color, false);
            }
        }
        for (var node : graph.nodes()) {
            int x = node.x(), y = node.y();
            graphics.fill(x, y, x + CARD_WIDTH, y + CARD_HEIGHT, hit(graph, mouseX, mouseY) == node ? 0xffe5e5e5 : 0xffc4c4c4);
            graphics.renderOutline(x, y, CARD_WIDTH, CARD_HEIGHT, 0xff555555);
            Component title = node.external() ? Component.translatable("mcpl.graph.kind." + node.kind().name())
                  : GraphEditorWindow.machineTitle(node.machine());
            graphics.drawString(font, font.plainSubstrByWidth(title.getString(), CARD_WIDTH - 6), x + 3, y + 3, 0xff333333, false);
            var port = node.external() ? node.externalPort() : node.port(GraphDefinition.OUT);
            var icon = port != null ? port.material().item() : ItemStack.EMPTY;
            if (!icon.isEmpty()) GuiUtils.renderItem(graphics, icon, x + 3, y + 12, 0.65F, font, null, false);
            String detail = port == null ? "" : port.material().name().getString();
            graphics.drawString(font, font.plainSubstrByWidth(detail, CARD_WIDTH - (icon.isEmpty() ? 6 : 18)),
                  x + (icon.isEmpty() ? 3 : 15), y + 14, 0xff333333, false);
        }
        if (graph.nodes().isEmpty()) graphics.drawString(font, Component.translatable("mcpl.line.empty"), 126, 120, 0xff333333, false);
    }

    private static int portY(GraphDefinition.Node node, String key, boolean input) {
        var ports = node.ports().stream().filter(port -> port.input() == input).toList();
        return ports.size() <= 1 ? 13 : 8 + ports.indexOf(node.port(key)) * 9;
    }

    private static void line(GuiGraphics graphics, int x1, int y1, int x2, int y2, int color) {
        graphics.fill(Math.min(x1, x2), Math.min(y1, y2), Math.max(x1, x2) + 1, Math.max(y1, y2) + 1, color);
    }
}
