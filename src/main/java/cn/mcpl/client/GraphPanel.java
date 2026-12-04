package cn.mcpl.client;

import cn.mcpl.game.GraphDefinition;
import cn.mcpl.game.GraphDefinition.Link;
import cn.mcpl.game.GraphDefinition.Node;
import cn.mcpl.game.GraphDefinition.Port;
import cn.mcpl.game.GraphDefinition.Kind;
import cn.mcpl.game.GraphDefinition.RotaryMode;
import cn.mcpl.game.GraphDraft;
import cn.mcpl.game.LineMenu;
import cn.mcpl.game.GraphMaterial.Medium;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.minecraft.world.item.ItemStack;
import mekanism.client.gui.GuiUtils;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.network.chat.Component;

final class GraphPanel {
    static final int WIDTH = 318;
    static final int HEIGHT = 231;
    static final int CARD_WIDTH = 56;
    static final int CARD_HEIGHT = 25;
    private static final int LEFT = 6;
    private static final int TOP = 35;
    private static final int RIGHT = 312;
    private static final int BOTTOM = 216;
    private static final int FLOWING = 0xff205943;
    private static final int BLOCKED = 0xff9b5514;
    private static final int IDLE = 0xff595959;

    private record Segment(int x1, int y1, int x2, int y2) {
        int length() { return Math.abs(x2 - x1) + Math.abs(y2 - y1); }
        double distance(double x, double y) {
            double dx = x - Math.clamp(x, Math.min(x1, x2), Math.max(x1, x2));
            double dy = y - Math.clamp(y, Math.min(y1, y2), Math.max(y1, y2));
            return dx * dx + dy * dy;
        }
        boolean near(int x, int y) {
            return x >= Math.min(x1, x2) - 3 && x <= Math.max(x1, x2) + 3
                  && y >= Math.min(y1, y2) - 3 && y <= Math.max(y1, y2) + 3;
        }
    }

    private record Flow(String label, int color, List<Segment> segments) {}

    private GraphPanel() {}

    static boolean inside(double x, double y) { return x >= LEFT && x < RIGHT && y >= TOP && y < BOTTOM; }
    static int clampX(int x) { return Math.clamp(x, LEFT, RIGHT - CARD_WIDTH); }
    static int clampY(int y) { return Math.clamp(y, TOP, BOTTOM - CARD_HEIGHT); }

    static ScreenRectangle visibleCard(Node node) {
        return new ScreenRectangle(node.x(), node.y(), CARD_WIDTH, CARD_HEIGHT)
              .intersection(new ScreenRectangle(LEFT, TOP, RIGHT - LEFT, BOTTOM - TOP));
    }

    static Node hit(GraphDefinition graph, double x, double y) { return hit(graph.nodes(), x, y); }

    static Node hit(List<Node> nodes, double x, double y) {
        if (!inside(x, y)) return null;
        for (var node : nodes.reversed()) {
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

    record PortPin(Node node, GraphDraft.Pin port, int x, int y) {
        boolean same(PortPin other) {
            return other != null && node.id() == other.node.id() && port.id().equals(other.port.id());
        }
    }

    static PortPin portAt(List<Node> nodes, double x, double y) {
        if (!inside(x, y)) return null;
        for (Node node : nodes.reversed()) {
            var pins = GraphDraft.pins(node);
            PortPin closest = null;
            double distance = 5;
            for (var port : pins) {
                var pin = pin(node, port, pins);
                double vertical = Math.abs(y - pin.y());
                if (Math.abs(x - pin.x()) <= 4 && vertical <= 4 && vertical < distance) {
                    closest = pin;
                    distance = vertical;
                }
            }
            if (closest != null) return closest;
        }
        return null;
    }

    static Link linkAt(List<Node> nodes, List<Link> links, double x, double y) {
        if (!inside(x, y) || hit(nodes, x, y) != null) return null;
        Link closest = null;
        double best = 16;
        for (Link link : links.reversed()) {
            for (var segment : segments(nodes, link)) {
                double distance = segment.distance(x, y);
                if (distance < best) {
                    closest = link;
                    best = distance;
                }
            }
        }
        return closest;
    }

    static void drawEditor(GuiGraphics graphics, Font font, List<Node> nodes, List<Link> links,
          int left, int top, int mouseX, int mouseY, int selected, PortPin source, PortPin selectedPort, Link selectedWire,
          Set<Integer> automaticNodes, Set<Integer> inferredPorts, GraphEditor editor) {
        graphics.fill(LEFT, TOP, RIGHT, BOTTOM, 0xffa5a5a5);
        graphics.enableScissor(left + LEFT, top + TOP, left + RIGHT, top + BOTTOM);
        try {
            Link underMouse = linkAt(nodes, links, mouseX, mouseY);
            for (Link link : links) {
                var route = segments(nodes, link);
                var issue = editor.wireProblem(link);
                if (!linkEnabled(nodes, link)) paintDashed(graphics, route, 0xff858585);
                else if (link.equals(underMouse)) paint(graphics, route, 0xff74421c);
                else paint(graphics, route, issue != null && issue.waitingOnUpstream() ? 0xff858585 : IDLE);
            }
            if (selectedWire != null) {
                var route = segments(nodes, selectedWire);
                if (!linkEnabled(nodes, selectedWire)) paintDashed(graphics, route, 0xff28578b);
                else paint(graphics, route, 0xff28578b);
            }
            if (source != null && inside(mouseX, mouseY)) {
                int bend = (source.x() + mouseX) / 2;
                paint(graphics, List.of(new Segment(source.x(), source.y(), bend, source.y()),
                      new Segment(bend, source.y(), bend, mouseY), new Segment(bend, mouseY, mouseX, mouseY)), FLOWING);
            }
            for (Node node : nodes) {
                var issue = editor.nodeProblem(node.id());
                String detail = editor.problemDetail(issue);
                int border = node.id() == selected ? FLOWING : IDLE;
                if (detail != null && issue.port() == null && !issue.waitingOnUpstream()) border = problemColor(detail);
                if (detail == null) {
                    detail = editor.waitingForFeed(node) ? "mcpl.graph.status_waiting_feed"
                          : node.waitingForMaterial() ? "mcpl.graph.status_waiting_upstream" : node.rotaryMode() == null
                          ? automaticLabel(node, automaticNodes, inferredPorts) : modeKey(node.rotaryMode());
                }
                if (detail == null && editor.pendingMaterial(node)) detail = "mcpl.graph.waiting_match";
                drawNode(graphics, font, node, node.id() == selected ? 0xffd7e7e2 : 0xffc4c4c4,
                      border, detail);
            }
            PortPin under = portAt(nodes, mouseX, mouseY);
            for (Node node : nodes) {
                var pins = GraphDraft.pins(node);
                for (var port : pins) {
                    var pin = pin(node, port, pins);
                    int color = pin.same(source) || pin.same(selectedPort) ? 0xffe8a343 : node.portEnabled(port.id())
                          ? mediumColor(port.media().iterator().next()) : 0xff858585;
                    var issue = editor.portProblem(node.id(), port.id());
                    if (issue != null && !issue.waitingOnUpstream()) {
                        graphics.fill(pin.x() - 4, pin.y() - 4, pin.x() + 5, pin.y() + 5, problemColor(editor.problemDetail(issue)));
                    } else {
                        graphics.fill(pin.x() - 3, pin.y() - 3, pin.x() + 4, pin.y() + 4, 0xff434343);
                    }
                    graphics.fill(pin.x() - 2, pin.y() - 2, pin.x() + 3, pin.y() + 3, pin.same(under) ? 0xfff7dfa1 : color);
                }
            }
            if (nodes.isEmpty()) graphics.drawString(font, Component.translatable("mcpl.graph.canvas_empty"), 17, 51, 0xff333333, false);
        } finally {
            graphics.disableScissor();
        }
    }

    private static int problemColor(String detail) {
        return "mcpl.graph.status_no_match".equals(detail) ? 0xffa93228 : 0xffac651c;
    }

    private static void drawContents(GuiGraphics graphics, Font font, LineMenu menu, GraphDefinition graph, int mouseX, int mouseY) {
        long[] rates = menu.view().getLongArray("graph_flows");
        var flows = new ArrayList<Flow>();
        var occupied = new ArrayList<ScreenRectangle>();
        for (int i = 0; i < graph.links().size(); i++) {
            var link = graph.links().get(i);
            var from = graph.nodes().stream().filter(node -> node.id() == link.from()).findFirst().orElseThrow();
            long rate = i < rates.length ? rates[i] : 0;
            int color = rate > 0 ? FLOWING : IDLE;
            var segments = segments(graph.nodes(), link);
            if (!graph.linkEnabled(link)) {
                paintDashed(graphics, segments, 0xff858585);
                continue;
            }
            paint(graphics, segments, color);
            flows.add(new Flow(rateText(rate, from.port(link.fromPort()).material().medium()), color, segments));
        }
        for (var node : graph.nodes()) {
            int x = node.x(), y = node.y();
            occupied.add(new ScreenRectangle(x, y, CARD_WIDTH, CARD_HEIGHT));
            var port = displayPort(node);
            var state = diagnostics(menu, node);
            boolean rejected = state.contains("feed_issue");
            String detail = rejected ? "mcpl.graph.status_no_match"
                  : node.waitingForMaterial() ? node.kind() == Kind.INPUT ? "mcpl.graph.status_waiting_feed" : "mcpl.graph.status_waiting_upstream"
                  : node.rotaryMode() != null ? modeKey(node.rotaryMode())
                  : port == null || !materialPending(menu, node, port) ? null
                  : node.external() ? "mcpl.graph.auto_items" : "mcpl.graph.auto_recipe";
            drawNode(graphics, font, node, hit(graph, mouseX, mouseY) == node ? 0xffe5e5e5 : 0xffc4c4c4,
                  rejected ? problemColor(detail) : blocked(menu, node) ? BLOCKED : IDLE, detail);
            if (rejected) {
                var pin = pin(node, state.getString("feed_port"));
                if (pin != null) graphics.fill(pin.x() - 2, pin.y() - 2, pin.x() + 3, pin.y() + 3, problemColor(detail));
            }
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

    private static String rateText(long rate, Medium medium) {
        String unit = medium == Medium.ITEM ? "/t" : " mB/t";
        return (rate == 0 ? "0" : String.format(Locale.ROOT, "%.2f", rate / 100.0)) + unit;
    }

    static void diagnosticsTooltip(GuiGraphics graphics, Font font, LineMenu menu, int left, int top, int mouseX, int mouseY) {
        var graph = menu.graphDefinition();
        int x = mouseX - left;
        int y = mouseY - top;
        var node = hit(graph, x, y);
        if (node != null) {
            var state = diagnostics(menu, node);
            if (state.isEmpty()) return;
            var tooltip = new ArrayList<Component>();
            tooltip.add(node.external() ? materialLabel(menu, node, node.externalPort()) : GraphEditor.machineTitle(node.machine()));
            if (state.contains("feed_issue")) {
                var title = node.external() ? externalTitle(node.kind(), node.externalMedium()) : GraphEditor.machineTitle(node.machine());
                var pin = pin(node, state.getString("feed_port"));
                var materialId = net.minecraft.resources.ResourceLocation.tryParse(state.getString("feed_material"));
                if (pin != null && state.contains("feed_material") && materialId != null) {
                    var material = new cn.mcpl.game.GraphMaterial(pin.port().media().iterator().next(), materialId);
                    tooltip.add(Component.translatable("mcpl.graph.draft_rejects_material", title, material.name()));
                } else {
                    tooltip.add(Component.translatable(state.getString("feed_issue"), title));
                }
            }
            String reason = state.getString("reason");
            if (!reason.isEmpty()) tooltip.add(Component.translatable("mcpl.reason." + reason));
            for (var port : node.ports()) {
                if (!node.portEnabled(port.id())) continue;
                var values = state.getCompound("ports").getCompound(port.id());
                var medium = port.material().medium();
                if (!node.external()) tooltip.add(materialLabel(menu, node, port));
                if (materialPending(menu, node, port)) {
                    tooltip.add(bufferFlow(menu, node, port));
                    continue;
                }
                if (values.contains("nominal")) tooltip.add(Component.translatable(
                      port.input() ? "mcpl.diagnostic.nominal_input" : "mcpl.diagnostic.nominal_output",
                      rateText(values.getLong("nominal"), medium)));
                if (values.contains("demand")) tooltip.add(Component.translatable("mcpl.diagnostic.demand", rateText(values.getLong("demand"), medium)));
                tooltip.add(bufferFlow(menu, node, port));
                if (values.getBoolean("blocked")) tooltip.add(Component.translatable(
                      port.input() ? "mcpl.diagnostic.missing" : "mcpl.diagnostic.full", port.material().name()));
            }
            if (node.kind() == GraphDefinition.Kind.OUTPUT) tooltip.add(Component.translatable("mcpl.diagnostic.extracted",
                  rateText(state.getLong("extracted"), node.externalPort().material().medium())));
            graphics.renderComponentTooltip(font, tooltip, mouseX, mouseY);
            return;
        }
        var link = linkAt(graph.nodes(), graph.links(), x, y);
        if (link == null) return;
        if (!graph.linkEnabled(link)) {
            graphics.renderComponentTooltip(font, List.of(priorityLabel(link), Component.translatable("mcpl.rotary.inactive")), mouseX, mouseY);
            return;
        }
        int index = graph.links().indexOf(link);
        long[] rates = menu.view().getLongArray("graph_flows");
        var from = graph.nodes().stream().filter(source -> source.id() == link.from()).findFirst().orElseThrow();
        var target = graph.nodes().stream().filter(destination -> destination.id() == link.to()).findFirst().orElseThrow();
        var port = from.port(link.fromPort());
        var medium = port.material().medium();
        var tooltip = new ArrayList<Component>();
        tooltip.add(materialLabel(menu, from, port));
        tooltip.add(priorityLabel(link));
        tooltip.add(Component.translatable("mcpl.diagnostic.transfer", rateText(index < rates.length ? rates[index] : 0, medium)));
        var state = diagnostics(menu, target);
        var input = state.getCompound("ports").getCompound(link.toPort());
        if (target.kind() == GraphDefinition.Kind.OUTPUT) {
            tooltip.add(Component.translatable("mcpl.diagnostic.extracted", rateText(state.getLong("extracted"), medium)));
        } else if (input.contains("nominal") && !materialPending(menu, from, port)
              && !materialPending(menu, target, target.port(link.toPort()))) {
            tooltip.add(Component.translatable("mcpl.diagnostic.demand", rateText(input.getLong("nominal"), medium)));
        }
        String reason = state.getString("reason");
        if (!reason.isEmpty() && !reason.equals("ready")) tooltip.add(Component.translatable("mcpl.reason." + reason));
        graphics.renderComponentTooltip(font, tooltip, mouseX, mouseY);
    }

    static Component priorityLabel(Link link) { return Component.translatable("mcpl.graph.link_priority", link.priority()); }

    private static net.minecraft.nbt.CompoundTag diagnostics(LineMenu menu, Node node) {
        return menu.view().getCompound("graph_diagnostics").getCompound(Integer.toString(node.id()));
    }

    private static boolean blocked(LineMenu menu, Node node) {
        var state = diagnostics(menu, node);
        String reason = state.getString("reason");
        if (!reason.isEmpty() && !reason.equals("ready") && !reason.equals("paused")) return true;
        var ports = state.getCompound("ports");
        for (String key : ports.getAllKeys()) if (ports.getCompound(key).getBoolean("blocked")) return true;
        return false;
    }

    static Component materialLabel(LineMenu menu, Node node, Port port) {
        return materialPending(menu, node, port) ? Component.translatable("mcpl.graph.waiting_match") : port.material().name();
    }

    static boolean materialPending(LineMenu menu, Node node, Port port) {
        return materialPending(menu, node.id(), node.ports().indexOf(port));
    }

    static boolean materialPending(LineMenu menu, int node, int index) {
        int pending = menu.view().getCompound("graph_nodes").getCompound(Integer.toString(node)).getInt("pending_materials");
        return index >= 0 && (pending & (1 << index)) != 0;
    }

    static Component bufferFlow(LineMenu menu, Node node, Port port) {
        long[] rates = menu.view().getLongArray("graph_flows");
        var links = menu.graphDefinition().links();
        long total = 0;
        boolean connected = false;
        for (int i = 0; i < links.size(); i++) {
            var link = links.get(i);
            if (port.input() ? link.to() == node.id() && link.toPort().equals(port.id())
                  : link.from() == node.id() && link.fromPort().equals(port.id())) {
                connected = true;
                if (i < rates.length) total += rates[i];
            }
        }
        if (!connected) return Component.translatable("mcpl.graph.buffer_unlinked");
        return Component.translatable(port.input() ? "mcpl.graph.buffer_in" : "mcpl.graph.buffer_out", rateText(total, port.material().medium()));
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

    private static String automaticLabel(Node node, Set<Integer> nodes, Set<Integer> inferredPorts) {
        if (!nodes.contains(node.id()) || !usesAutomaticMaterial(node, inferredPorts)) return null;
        return node.external() ? "mcpl.graph.auto_items" : "mcpl.graph.auto_recipe";
    }

    private static boolean usesAutomaticMaterial(Node node, Set<Integer> inferredPorts) {
        return node.external() ? inferredPorts.contains(node.id()) : node.recipe().isEmpty();
    }

    static net.minecraft.network.chat.MutableComponent externalTitle(Kind kind, Medium medium) {
        return Component.translatable(kind == Kind.INPUT ? "mcpl.graph.typed_inlet" : "mcpl.graph.typed_outlet", medium.nameLabel());
    }

    static Component modeLabel(RotaryMode mode) { return Component.translatable(modeKey(mode)); }

    private static String modeKey(RotaryMode mode) { return "mcpl.rotary." + mode.name(); }

    private static int mediumColor(Medium medium) {
        return switch (medium) {
            case ITEM -> 0xff3a826b;
            case FLUID -> 0xff3d6890;
            case CHEMICAL -> 0xff986626;
        };
    }

    private static boolean linkEnabled(List<Node> nodes, Link link) {
        return nodes.stream().allMatch(node -> (node.id() != link.from() || node.portEnabled(link.fromPort()))
              && (node.id() != link.to() || node.portEnabled(link.toPort())));
    }

    private static void drawNode(GuiGraphics graphics, Font font, Node node, int background, int border, String detailKey) {
        int x = node.x(), y = node.y();
        graphics.fill(x, y, x + CARD_WIDTH, y + CARD_HEIGHT, background);
        graphics.renderOutline(x, y, CARD_WIDTH, CARD_HEIGHT, border);
        Component title = node.external() ? externalTitle(node.kind(), node.externalMedium())
              : GraphEditor.machineTitle(node.machine());
        graphics.drawString(font, font.plainSubstrByWidth(title.getString(), CARD_WIDTH - 6), x + 3, y + 3, 0xff333333, false);
        var port = displayPort(node);
        var icon = port == null || detailKey != null ? ItemStack.EMPTY : port.material().item();
        if (!icon.isEmpty()) GuiUtils.renderItem(graphics, icon, x + 3, y + 12, 0.65F, font, null, false);
        String detail = detailKey != null ? Component.translatable(detailKey).getString()
              : port == null ? Component.translatable(node.external() ? "mcpl.graph.auto_material" : "mcpl.graph.auto_recipe").getString()
              : port.material().name().getString();
        graphics.drawString(font, font.plainSubstrByWidth(detail, CARD_WIDTH - (icon.isEmpty() ? 6 : 18)),
              x + (icon.isEmpty() ? 3 : 15), y + 14, 0xff333333, false);
    }

    static Port displayPort(Node node) {
        if (node.external()) return node.ports().stream().findFirst().orElse(null);
        var port = node.port(node.processingOutput());
        return port == null ? node.port(cn.mcpl.game.GraphRecipes.SECONDARY) : port;
    }

    static PortPin pin(Node node, String id) {
        if (node == null || id == null) return null;
        var pins = GraphDraft.pins(node);
        return pins.stream().filter(port -> port.id().equals(id)).findFirst().map(port -> pin(node, port, pins)).orElse(null);
    }

    private static PortPin pin(Node node, GraphDraft.Pin port, List<GraphDraft.Pin> pins) {
        var ports = pins.stream().filter(candidate -> candidate.input() == port.input()).toList();
        int y = ports.size() <= 1 ? 13 : ports.size() == 2 ? 8 + ports.indexOf(port) * 9 : 5 + ports.indexOf(port) * 8;
        return new PortPin(node, port, node.x() + (port.input() ? 0 : CARD_WIDTH), node.y() + y);
    }

    private static List<Segment> segments(List<Node> nodes, Link link) {
        var from = nodes.stream().filter(node -> node.id() == link.from()).findFirst().orElseThrow();
        var to = nodes.stream().filter(node -> node.id() == link.to()).findFirst().orElseThrow();
        var source = pin(from, link.fromPort());
        var target = pin(to, link.toPort());
        int x1 = from.x() + CARD_WIDTH, x2 = to.x();
        int y1 = source == null ? from.y() + 13 : source.y();
        int y2 = target == null ? to.y() + 13 : target.y();
        if (x2 >= x1 + 8) {
            int bend = (x1 + x2) / 2;
            return List.of(new Segment(x1, y1, bend, y1), new Segment(bend, y1, bend, y2), new Segment(bend, y2, x2, y2));
        }
        int first = Math.min(RIGHT - 2, x1 + 5), last = Math.max(LEFT + 1, x2 - 5);
        int low = Math.min(from.y(), to.y()) + CARD_HEIGHT;
        int high = Math.max(from.y(), to.y());
        int lane = high - low >= 10 ? (high + low) / 2 : Math.min(from.y(), to.y()) - 6;
        if (lane < TOP + 1) lane = Math.min(BOTTOM - 2, Math.max(from.y(), to.y()) + CARD_HEIGHT + 6);
        return List.of(new Segment(x1, y1, first, y1), new Segment(first, y1, first, lane), new Segment(first, lane, last, lane),
              new Segment(last, lane, last, y2), new Segment(last, y2, x2, y2));
    }

    private static void paint(GuiGraphics graphics, List<Segment> segments, int color) {
        for (var segment : segments) line(graphics, segment.x1(), segment.y1(), segment.x2(), segment.y2(), color);
    }

    private static void paintDashed(GuiGraphics graphics, List<Segment> segments, int color) {
        for (var segment : segments) {
            int dx = Integer.compare(segment.x2(), segment.x1());
            int dy = Integer.compare(segment.y2(), segment.y1());
            for (int start = 0; start <= segment.length(); start += 5) {
                int end = Math.min(start + 2, segment.length());
                line(graphics, segment.x1() + start * dx, segment.y1() + start * dy,
                      segment.x1() + end * dx, segment.y1() + end * dy, color);
            }
        }
    }

    private static void line(GuiGraphics graphics, int x1, int y1, int x2, int y2, int color) {
        graphics.fill(Math.min(x1, x2), Math.min(y1, y2), Math.max(x1, x2) + 1, Math.max(y1, y2) + 1, color);
    }
}
