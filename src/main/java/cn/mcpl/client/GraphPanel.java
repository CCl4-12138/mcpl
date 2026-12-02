package cn.mcpl.client;

import cn.mcpl.game.GraphDefinition;
import cn.mcpl.game.LineMenu;
import cn.mcpl.game.GraphMaterial.Medium;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import net.minecraft.world.item.ItemStack;
import mekanism.client.gui.GuiUtils;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.network.chat.Component;

final class GraphPanel {
    static final int CARD_WIDTH = 56;
    static final int CARD_HEIGHT = 25;
    private static final int LEFT = 6;
    private static final int TOP = 35;
    private static final int RIGHT = 312;
    private static final int BOTTOM = 216;
    private static final int FLOWING = 0xff205943;
    private static final int IDLE = 0xff595959;

    private record Segment(int x1, int y1, int x2, int y2) {
        int length() { return Math.abs(x2 - x1) + Math.abs(y2 - y1); }
        boolean near(int x, int y) {
            return x >= Math.min(x1, x2) - 3 && x <= Math.max(x1, x2) + 3
                  && y >= Math.min(y1, y2) - 3 && y <= Math.max(y1, y2) + 3;
        }
    }

    private record Flow(String label, int color, List<Segment> segments) {}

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
        var flows = new ArrayList<Flow>();
        var occupied = new ArrayList<ScreenRectangle>();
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
            int color = rate > 0 ? FLOWING : IDLE;
            var segments = List.of(new Segment(x1, y1, bend, y1), new Segment(bend, y1, bend, y2), new Segment(bend, y2, x2, y2));
            for (var segment : segments) line(graphics, segment.x1(), segment.y1(), segment.x2(), segment.y2(), color);
            String unit = from.port(link.fromPort()).material().medium() == Medium.ITEM ? "/t" : " mB/t";
            flows.add(new Flow((rate == 0 ? "0" : String.format(Locale.ROOT, "%.2f", rate / 100.0)) + unit, color, segments));
        }
        for (var node : graph.nodes()) {
            int x = node.x(), y = node.y();
            occupied.add(new ScreenRectangle(x, y, CARD_WIDTH, CARD_HEIGHT));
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
        Flow hovered = null;
        for (var flow : flows) {
            int width = font.width(flow.label()) + 6;
            var bounds = findLabelPosition(flow, width, occupied);
            if (bounds != null) {
                drawRate(graphics, font, flow, bounds);
                occupied.add(bounds);
            } else if (hit(graph, mouseX, mouseY) == null && flow.segments().stream().anyMatch(segment -> segment.near(mouseX, mouseY))) {
                hovered = flow;
            }
        }
        if (hovered != null) {
            int width = font.width(hovered.label()) + 6;
            drawRate(graphics, font, hovered, new ScreenRectangle(Math.clamp(mouseX + 6, LEFT, RIGHT - width),
                  Math.clamp(mouseY - 15, TOP, BOTTOM - 12), width, 12));
        }
        if (graph.nodes().isEmpty()) graphics.drawString(font, Component.translatable("mcpl.line.empty"), 126, 120, 0xff333333, false);
    }

    private static ScreenRectangle findLabelPosition(Flow flow, int width, List<ScreenRectangle> occupied) {
        for (var segment : flow.segments().stream().sorted(Comparator.comparingInt(Segment::length).reversed()).toList()) {
            int x = (segment.x1() + segment.x2()) / 2;
            int y = (segment.y1() + segment.y2()) / 2;
            var candidates = segment.x1() == segment.x2()
                  ? List.of(new ScreenRectangle(x + 3, y - 6, width, 12), new ScreenRectangle(x - width - 2, y - 6, width, 12))
                  : List.of(new ScreenRectangle(x - width / 2, y - 14, width, 12), new ScreenRectangle(x - width / 2, y + 3, width, 12));
            for (var bounds : candidates) {
                if (bounds.left() >= LEFT && bounds.right() <= RIGHT && bounds.top() >= TOP && bounds.bottom() <= BOTTOM
                      && occupied.stream().noneMatch(bounds::overlaps)) return bounds;
            }
            for (int dy : new int[]{-22, 14, -34, 26}) {
                var bounds = new ScreenRectangle(Math.clamp(x - width / 2, LEFT, RIGHT - width), y + dy, width, 12);
                if (bounds.top() >= TOP && bounds.bottom() <= BOTTOM && occupied.stream().noneMatch(bounds::overlaps)) return bounds;
            }
        }
        return null;
    }

    private static void drawRate(GuiGraphics graphics, Font font, Flow flow, ScreenRectangle bounds) {
        graphics.fill(bounds.left(), bounds.top(), bounds.right(), bounds.bottom(), 0xffdedede);
        graphics.drawString(font, flow.label(), bounds.left() + 3, bounds.top() + 2, flow.color(), false);
    }

    private static int portY(GraphDefinition.Node node, String key, boolean input) {
        var ports = node.ports().stream().filter(port -> port.input() == input).toList();
        return ports.size() <= 1 ? 13 : 8 + ports.indexOf(node.port(key)) * 9;
    }

    private static void line(GuiGraphics graphics, int x1, int y1, int x2, int y2, int color) {
        graphics.fill(Math.min(x1, x2), Math.min(y1, y2), Math.max(x1, x2) + 1, Math.max(y1, y2) + 1, color);
    }
}
