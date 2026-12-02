package cn.mcpl.client;

import cn.mcpl.game.LineFlow.Edge;
import cn.mcpl.game.LineFlow.Node;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import mekanism.client.gui.GuiUtils;
import mekanism.common.registries.MekanismBlocks;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

final class LineFlowPanel {
    static final int WIDTH = 318;
    static final int HEIGHT = 231;
    private static final int CARD_WIDTH = 54;
    private static final int CARD_HEIGHT = 25;
    private static final int TEXT = 0xff252525;
    private static final int SUBTEXT = 0xff444444;

    private record Card(Node node, int x, int y) {
        boolean contains(double mouseX, double mouseY) {
            return mouseX >= x && mouseX < x + CARD_WIDTH && mouseY >= y && mouseY < y + CARD_HEIGHT;
        }
    }

    private record Link(Edge edge, int labelX, int labelY, int... points) {
        boolean contains(int x, int y, int labelWidth) {
            if (Math.abs(x - labelX) <= labelWidth / 2 + 3 && y >= labelY - 2 && y < labelY + 10) return true;
            for (int i = 2; i < points.length; i += 2) {
                if (x >= Math.min(points[i - 2], points[i]) - 2 && x <= Math.max(points[i - 2], points[i]) + 2
                      && y >= Math.min(points[i - 1], points[i + 1]) - 2 && y <= Math.max(points[i - 1], points[i + 1]) + 2) return true;
            }
            return false;
        }
    }

    private static final List<Card> CARDS = List.of(
          new Card(Node.WATER, 8, 111), new Card(Node.PUMP, 72, 65), new Card(Node.SEPARATE, 136, 65),
          new Card(Node.OXYGEN, 200, 65), new Card(Node.FUEL, 256, 65), new Card(Node.INFUSE, 256, 111),
          new Card(Node.BRINE, 8, 174), new Card(Node.DISTILL, 72, 174), new Card(Node.ROTARY, 136, 174),
          new Card(Node.ACTIVATE, 200, 174));

    private static final List<Link> LINKS = List.of(
          new Link(Edge.WATER_PUMP, 64, 94, 35, 111, 35, 77, 72, 77),
          new Link(Edge.PUMP_SEPARATION, 131, 51, 126, 77, 136, 77),
          new Link(Edge.SEPARATION_OXYGEN, 195, 51, 190, 77, 200, 77),
          new Link(Edge.SEPARATION_INFUSION, 211, 108, 163, 90, 163, 123, 256, 123),
          new Link(Edge.WATER_BRINE, 60, 147, 35, 136, 35, 174),
          new Link(Edge.BRINE_DISTILL, 67, 161, 62, 186, 72, 186),
          new Link(Edge.DISTILL_ROTARY, 131, 161, 126, 186, 136, 186),
          new Link(Edge.ROTARY_ACTIVATION, 195, 161, 190, 186, 200, 186),
          new Link(Edge.ACTIVATION_INFUSION, 252, 137, 227, 174, 227, 151, 283, 151, 283, 136),
          new Link(Edge.INFUSION_FUEL, 278, 94, 283, 111, 283, 90));

    private LineFlowPanel() {}

    static Node nodeAt(double x, double y) {
        for (Card card : CARDS) if (card.contains(x, y)) return card.node();
        return null;
    }

    static void draw(GuiGraphics graphics, Font font, CompoundTag view, int x, int y) {
        centered(graphics, font, Component.translatable("mcpl.graph.title").getString(), WIDTH / 2, 14, 0xff333333);
        graphics.fill(6, 36, 312, 202, 0xffa5a5a5);
        graphics.renderOutline(6, 36, 306, 166, 0xff656565);
        graphics.fill(7, 200, 311, 201, 0xffdddddd);
        graphics.drawString(font, Component.translatable("mcpl.graph.units"), 10, 51, SUBTEXT, false);
        var flows = view.getCompound("flows");
        for (Link link : LINKS) {
            var sample = flows.getCompound(link.edge().key());
            int color = sample.getDouble("average") > 0 ? 0xff205943 : 0xff595959;
            drawLink(graphics, link, color);
        }
        for (Card card : CARDS) {
            Node node = card.node();
            boolean hovered = card.contains(x, y);
            int accent = node.isPort() ? 0xff455f85 : node.towerStage() >= 0 ? 0xff805e38 : 0xff555555;
            graphics.fill(card.x(), card.y(), card.x() + CARD_WIDTH, card.y() + CARD_HEIGHT, hovered ? 0xffe5e5e5 : 0xffc4c4c4);
            graphics.renderOutline(card.x(), card.y(), CARD_WIDTH, CARD_HEIGHT, hovered ? 0xff222222 : accent);
            graphics.fill(card.x() + 1, card.y() + 1, card.x() + CARD_WIDTH - 1, card.y() + 2, 0xfff0f0f0);
            String title = Component.translatable("mcpl.graph.node." + node.key()).getString();
            centered(graphics, font, font.plainSubstrByWidth(title, CARD_WIDTH - 4), card.x() + CARD_WIDTH / 2, card.y() + 4, TEXT);
            if (node.isPort()) {
                centered(graphics, font, compact(node.port().amount(view)) + " mB", card.x() + CARD_WIDTH / 2, card.y() + 14, accent);
            } else {
                var icon = new ItemStack(node.towerStage() >= 0 ? MekanismBlocks.THERMAL_EVAPORATION_CONTROLLER.asItem() : node.device().item());
                GuiUtils.renderItem(graphics, icon, card.x() + 8, card.y() + 13, 0.65F, font, null, false);
                centered(graphics, font, "×" + deviceCount(view, node), card.x() + 34, card.y() + 14, TEXT);
            }
        }
        for (Link link : LINKS) {
            double average = flows.getCompound(link.edge().key()).getDouble("average");
            String text = label(link, average);
            int halfWidth = font.width(text) / 2 + 3;
            graphics.fill(link.labelX() - halfWidth, link.labelY() - 1, link.labelX() + halfWidth + 1, link.labelY() + 9, 0xffbdbdbd);
            centered(graphics, font, text, link.labelX(), link.labelY(), average > 0 ? 0xff154632 : SUBTEXT);
        }

        boolean enabled = view.getBoolean("enabled");
        String status = view.getBoolean("frozen") ? "mcpl.error.frozen"
              : view.getLong("session") == 0 ? "mcpl.reason.idle"
              : enabled ? "mcpl.status.enabled" : view.getBoolean("paused") ? "mcpl.status.paused" : "mcpl.dashboard.redstone_wait";
        graphics.fill(9, 214, 13, 218, enabled ? 0xff3e852f : 0xff846937);
        String state = font.plainSubstrByWidth(Component.translatable(status).getString(), 211);
        graphics.drawString(font, state, 17, 212, 0xff333333, false);
        if (!view.getBoolean("frozen")) {
            String energy = font.plainSubstrByWidth(LineDashboard.energyLabel(view).getString(), 142);
            graphics.drawString(font, energy, WIDTH - 9 - font.width(energy), 212, 0xff333333, false);
        }
    }

    private static int deviceCount(CompoundTag view, Node node) {
        int count = 0;
        if (node.towerStage() >= 0) {
            for (Tag entry : view.getList("towers", Tag.TAG_COMPOUND)) {
                if (((CompoundTag) entry).getInt("stage") == node.towerStage()) count++;
            }
        } else {
            for (Tag entry : view.getList("groups", Tag.TAG_COMPOUND)) {
                var group = (CompoundTag) entry;
                if (node.device().key().equals(group.getString("type"))) count += group.getInt("count");
            }
        }
        return count;
    }

    private static void drawLink(GuiGraphics graphics, Link link, int color) {
        int[] points = link.points();
        for (int i = 2; i < points.length; i += 2) {
            int x1 = points[i - 2], y1 = points[i - 1], x2 = points[i], y2 = points[i + 1];
            graphics.fill(Math.min(x1, x2), Math.min(y1, y2), Math.max(x1, x2) + 1, Math.max(y1, y2) + 1, color);
        }
        int end = points.length - 2;
        int x = points[end], y = points[end + 1];
        int dx = Integer.signum(x - points[end - 2]), dy = Integer.signum(y - points[end - 1]);
        for (int offset = 1; offset <= 3; offset++) {
            int ax = x - dx * offset, ay = y - dy * offset;
            graphics.fill(ax - Math.abs(dy) * offset, ay - Math.abs(dx) * offset,
                  ax + Math.abs(dy) * offset + 1, ay + Math.abs(dx) * offset + 1, color);
        }
    }

    static void tooltip(GuiGraphics graphics, Font font, CompoundTag view, int x, int y, int localX, int localY) {
        Node node = nodeAt(localX, localY);
        if (node != null) {
            String key = node.key();
            if (node.isPort()) {
                graphics.renderTooltip(font, List.of(Component.translatable("mcpl.graph.node." + key),
                      Component.translatable("mcpl.gauge.amount", node.port().amount(view), node.port().capacity(view)),
                      Component.translatable("mcpl.graph.open_port")), Optional.empty(), x, y);
            } else {
                var status = view.getCompound("stages").getCompound(key);
                String reason = status.getString("reason");
                graphics.renderTooltip(font, List.of(Component.translatable("mcpl.stage." + key),
                      Component.translatable("mcpl.flow." + key), Component.translatable("mcpl.tip.rates",
                            rate(status.getDouble("actual")), rate(status.getDouble("possible")), rate(status.getDouble("configured"))),
                      Component.translatable("mcpl.reason." + (reason.isEmpty() ? "idle" : reason)),
                      Component.translatable("mcpl.graph.open")), Optional.empty(), x, y);
            }
            return;
        }
        var flows = view.getCompound("flows");
        for (Link link : LINKS) {
            var sample = flows.getCompound(link.edge().key());
            double average = sample.getDouble("average");
            if (!link.contains(localX, localY, font.width(label(link, average)))) continue;
            graphics.renderTooltip(font, List.of(Component.translatable("mcpl.tank." + link.edge().material()),
                  Component.translatable("mcpl.graph.edge_rate", rate(average), sample.getLong("last"))), Optional.empty(), x, y);
            return;
        }
    }

    private static String label(Link link, double value) {
        return Component.translatable("mcpl.graph.material." + link.edge().material()).getString() + " " + rate(value);
    }

    private static void centered(GuiGraphics graphics, Font font, String label, int x, int y, int color) {
        graphics.drawString(font, label, x - font.width(label) / 2, y, color, false);
    }

    private static String rate(double value) {
        if (value == 0) return "0";
        return value >= 1_000 ? compact(Math.round(value)) : String.format(Locale.ROOT, "%.2f", value);
    }

    static String compact(long value) {
        if (value >= 1_000_000) return String.format(Locale.ROOT, "%.1fM", value / 1_000_000.0);
        if (value >= 1_000) return String.format(Locale.ROOT, "%.1fk", value / 1_000.0);
        return Long.toString(value);
    }
}
