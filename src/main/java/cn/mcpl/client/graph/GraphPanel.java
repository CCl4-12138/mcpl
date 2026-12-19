package cn.mcpl.client.graph;

import static cn.mcpl.client.graph.GraphLayout.BOTTOM;
import static cn.mcpl.client.graph.GraphLayout.CARD_HEIGHT;
import static cn.mcpl.client.graph.GraphLayout.CARD_WIDTH;
import static cn.mcpl.client.graph.GraphLayout.LEFT;
import static cn.mcpl.client.graph.GraphLayout.RIGHT;
import static cn.mcpl.client.graph.GraphLayout.TOP;

import cn.mcpl.client.RateDisplay;
import cn.mcpl.client.graph.GraphLayout.PortPin;
import cn.mcpl.client.graph.GraphLayout.Segment;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.OutletTrace;
import cn.mcpl.graph.GraphDefinition.Kind;
import cn.mcpl.graph.GraphDefinition.Link;
import cn.mcpl.graph.GraphDefinition.Node;
import cn.mcpl.graph.GraphDefinition.Port;
import cn.mcpl.graph.GraphDefinition.RotaryMode;
import cn.mcpl.graph.GraphDraft;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.line.menu.LineMenu;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.minecraft.ChatFormatting;
import net.minecraft.world.item.ItemStack;
import mekanism.client.gui.GuiUtils;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.network.chat.Component;

/** 绘制流程图、节点状态和速率提示，使用统一的画布坐标与连线路径。 */
public final class GraphPanel {
    public static final int WIDTH = 318;
    public static final int HEIGHT = 231;
    private static final int FLOWING = 0xff205943;
    private static final int BLOCKED = 0xff9b5514;
    private static final int IDLE = 0xff595959;

    /** 一条连线的速率标签及其可用于放置标签的线段。 */
    private record Flow(String label, int color, List<Segment> segments) {}

    private GraphPanel() {}

    public static ScreenRectangle visibleCard(Node node) {
        return new ScreenRectangle(node.x(), node.y(), CARD_WIDTH, CARD_HEIGHT)
              .intersection(new ScreenRectangle(LEFT, TOP, RIGHT - LEFT, BOTTOM - TOP));
    }

    public static Node hit(GraphDefinition graph, double x, double y) { return GraphLayout.hit(graph.nodes(), x, y); }

    /** 仅切换展示层，连线命中和诊断数据始终使用同一份运行图。 */
    public enum Mode {
        FLOW, CAPACITY, DIAGNOSTIC, SIMPLE;
        public Mode next() { return values()[(ordinal() + 1) % values().length]; }
        public String key() { return "mcpl.views." + name().toLowerCase(Locale.ROOT); }
    }

    public static void draw(GuiGraphics graphics, Font font, LineMenu menu, int leftPos, int topPos, int mouseX, int mouseY, Mode mode, int outlet) {
        var graph = menu.graphDefinition();
        graphics.fill(LEFT, TOP, RIGHT, BOTTOM, 0xffa5a5a5);
        // 即使绘制坐标已平移到界面内，裁剪区域仍要使用屏幕坐标。
        graphics.enableScissor(leftPos + LEFT, topPos + TOP, leftPos + RIGHT, topPos + BOTTOM);
        try {
            drawContents(graphics, font, menu, graph, mouseX - leftPos, mouseY - topPos, mode, outlet);
        } finally {
            graphics.disableScissor();
        }
    }

    static void drawEditor(GuiGraphics graphics, Font font, List<Node> nodes, List<Link> links,
          int left, int top, int mouseX, int mouseY, int selected, PortPin source, PortPin selectedPort, Link selectedWire,
          Set<Integer> automaticNodes, Set<Integer> inferredPorts, GraphEditor editor) {
        graphics.fill(LEFT, TOP, RIGHT, BOTTOM, 0xffa5a5a5);
        graphics.enableScissor(left + LEFT, top + TOP, left + RIGHT, top + BOTTOM);
        try {
            var routes = GraphLayout.routes(nodes, links);
            Link underMouse = GraphLayout.linkAt(nodes, links, mouseX, mouseY);
            PortPin under = GraphLayout.portAt(nodes, mouseX, mouseY);
            if (GraphLayout.preferPin(under, underMouse, mouseX, source != null)) underMouse = null;
            else under = null;
            for (Link link : links) {
                var route = routes.get(link);
                var issue = editor.wireProblem(link);
                if (!linkEnabled(nodes, link)) paintDashed(graphics, route, 0xff858585);
                else if (link.equals(underMouse)) paint(graphics, route, 0xff74421c);
                else paint(graphics, route, issue != null && issue.waitingOnUpstream() ? 0xff858585 : IDLE);
            }
            if (selectedWire != null) {
                var route = routes.getOrDefault(selectedWire, List.of());
                if (!linkEnabled(nodes, selectedWire)) paintDashed(graphics, route, 0xff28578b);
                else paint(graphics, route, 0xff28578b);
            }
            if (source != null && GraphLayout.inside(mouseX, mouseY)) {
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
            for (Node node : nodes) {
                var pins = GraphDraft.pins(node);
                for (var port : pins) {
                    var pin = GraphLayout.pin(node, port, pins);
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

    private static void drawContents(GuiGraphics graphics, Font font, LineMenu menu, GraphDefinition graph, int mouseX, int mouseY, Mode mode, int outlet) {
        var trace = mode == Mode.DIAGNOSTIC && outlet >= 0
              ? OutletTrace.find(graph, menu.view().getCompound("graph_diagnostics"), outlet) : OutletTrace.NONE;
        Node focus = hit(graph, mouseX, mouseY);
        var adjacent = new java.util.HashSet<Integer>();
        long[] rates = menu.view().getLongArray("graph_flows");
        var flows = new ArrayList<Flow>();
        var occupied = new ArrayList<ScreenRectangle>();
        var routes = GraphLayout.routes(graph.nodes(), graph.links());
        for (int i = 0; i < graph.links().size(); i++) {
            var link = graph.links().get(i);
            var from = graph.nodes().stream().filter(node -> node.id() == link.from()).findFirst().orElseThrow();
            long rate = i < rates.length ? rates[i] : 0;
            int color = rate > 0 ? FLOWING : IDLE;
            var segments = routes.get(link);
            if (!graph.linkEnabled(link)) {
                paintDashed(graphics, segments, 0xff858585);
                continue;
            }
            if (trace != OutletTrace.NONE ? trace.links().contains(link)
                  : focus != null && (focus.id() == link.from() || focus.id() == link.to())) {
                color = 0xff146caf;
                adjacent.add(link.from());
                adjacent.add(link.to());
            }
            paint(graphics, segments, color);
            if (mode == Mode.FLOW) flows.add(new Flow(RateDisplay.material(rate, from.port(link.fromPort()).material().medium(), false), color, segments));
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
            if (!rejected && mode == Mode.DIAGNOSTIC && !state.getString("reason").isEmpty()) {
                detail = "mcpl.reason." + state.getString("reason");
            }
            // 产能按主产物口展示，分流后的单条线不能代表整台机器产量。
            boolean numeric = false;
            Component caption = detail == null ? null : Component.translatable(detail);
            if (!rejected && mode == Mode.CAPACITY && !node.external() && port != null && !materialPending(menu, node, port)) {
                var values = state.getCompound("ports").getCompound(port.id());
                if (values.contains("nominal")) {
                    numeric = true;
                    String rate = RateDisplay.theoretical(values, "nominal", port.material().medium(), false, menu.view());
                    // 先去掉单位前的空格，较宽的字体再按卡片宽度等比缩小。
                    caption = Component.literal(font.width(rate) > CARD_WIDTH - 6 ? rate.replace(" ", "") : rate);
                }
            }
            drawCard(graphics, font, node, focus == node ? 0xffe5e5e5 : adjacent.contains(node.id()) ? 0xffc2dae6 : 0xffc4c4c4,
                  rejected ? problemColor(detail) : blocked(menu, node) ? BLOCKED : IDLE, caption, numeric);
            if (trace.stops().contains(node.id()) || node.id() == outlet) {
                graphics.renderOutline(x, y, CARD_WIDTH, CARD_HEIGHT,
                      trace.stops().contains(node.id()) ? 0xffb63818 : 0xff146caf);
            }
            if (rejected) {
                var pin = GraphLayout.pin(node, state.getString("feed_port"));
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
                // 走线附近放不下常驻标签时，等鼠标靠近再临时显示速率。
                hovered = flow;
            }
        }
        if (hovered != null) {
            int width = font.width(hovered.label()) + 6;
            drawRate(graphics, font, hovered, new ScreenRectangle(Math.clamp(mouseX + 6, LEFT, RIGHT - width),
                  Math.clamp(mouseY - 15, TOP, BOTTOM - 12), width, 12));
        }
        if (graph.nodes().isEmpty()) {
            var view = menu.view();
            String key = view.getBoolean("frozen") ? "mcpl.graph.frozen"
                  : view.getLong("session") == 0 ? "mcpl.graph.syncing" : "mcpl.line.empty";
            var message = Component.translatable(key);
            graphics.drawString(font, message, (LEFT + RIGHT - font.width(message)) / 2, 120, 0xff333333, false);
        }
    }

    private static String rateText(long rate, Medium medium) {
        return RateDisplay.material(rate, medium, net.minecraft.client.gui.screens.Screen.hasShiftDown());
    }

    public static void diagnosticsTooltip(GuiGraphics graphics, Font font, LineMenu menu, int left, int top, int mouseX, int mouseY, Mode mode) {
        var graph = menu.graphDefinition();
        int x = mouseX - left;
        int y = mouseY - top;
        var node = hit(graph, x, y);
        if (node != null) {
            var state = diagnostics(menu, node);
            if (state.isEmpty()) return;
            var tooltip = new ArrayList<Component>();
            tooltip.add((node.external() ? materialLabel(menu, node, node.externalPort()) : GraphEditor.machineTitle(node.machine()))
                  .copy().withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
            if (state.contains("feed_issue")) {
                var title = node.external() ? externalTitle(node.kind(), node.externalMedium()) : GraphEditor.machineTitle(node.machine());
                var pin = GraphLayout.pin(node, state.getString("feed_port"));
                var materialId = net.minecraft.resources.ResourceLocation.tryParse(state.getString("feed_material"));
                if (pin != null && state.contains("feed_material") && materialId != null) {
                    var material = new cn.mcpl.graph.GraphMaterial(pin.port().media().iterator().next(), materialId);
                    tooltip.add(Component.translatable("mcpl.graph.draft_rejects_material", title, material.name()).withStyle(ChatFormatting.RED));
                } else {
                    tooltip.add(Component.translatable(state.getString("feed_issue"), title).withStyle(ChatFormatting.RED));
                }
            }
            String reason = state.getString("reason");
            if (!reason.isEmpty()) tooltip.add(reasonLabel(reason));
            if (mode == Mode.DIAGNOSTIC) appendLimits(tooltip, node, state, reason);
            if (state.getBoolean("also_power")) tooltip.add(reasonLabel("power"));
            String next = state.getString("next");
            if (!next.isEmpty()) tooltip.add(Component.translatable("mcpl.next." + next).withStyle(ChatFormatting.YELLOW));
            int width = Math.max(100, Math.min(210, graphics.guiWidth() / 2 - 18));
            if (node.external()) {
                var port = node.externalPort();
                var values = state.getCompound("ports").getCompound(port.id());
                tooltip.add(bufferFlow(menu, node, port).copy().withStyle(ChatFormatting.AQUA));
                if (!materialPending(menu, node, port)) appendDemand(menu, tooltip, values, port);
            } else {
                appendPorts(tooltip, menu, node, state.getCompound("ports"), true, font, width);
                appendPorts(tooltip, menu, node, state.getCompound("ports"), false, font, width);
            }
            if (node.kind() == GraphDefinition.Kind.OUTPUT) tooltip.add(Component.translatable("mcpl.diagnostic.extracted",
                  rateText(state.getLong("extracted"), node.externalPort().material().medium())));
            if (mode == Mode.DIAGNOSTIC) {
                var wrapped = new ArrayList<net.minecraft.util.FormattedCharSequence>();
                for (var line : tooltip) wrapped.addAll(font.split(line, width));
                graphics.renderTooltip(font, wrapped, mouseX, mouseY);
            } else graphics.renderComponentTooltip(font, tooltip, mouseX, mouseY);
            return;
        }
        var link = GraphLayout.linkAt(graph.nodes(), graph.links(), x, y);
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
            tooltip.add(Component.translatable("mcpl.diagnostic.demand", RateDisplay.theoretical(input, "nominal", medium, net.minecraft.client.gui.screens.Screen.hasShiftDown(), menu.view())));
        }
        String reason = state.getString("reason");
        if (!reason.isEmpty() && !reason.equals("ready")) tooltip.add(reasonLabel(reason));
        graphics.renderComponentTooltip(font, tooltip, mouseX, mouseY);
    }

    /** 旧服务端没有历史字段时仅提示当前原因。近期记录不能用来推断当前停机。 */
    private static void appendLimits(List<Component> lines, Node node, net.minecraft.nbt.CompoundTag state, String reason) {
        int[] counts = state.getIntArray("limits");
        if (counts.length == 4 && counts[0] > 0) {
            lines.add(Component.translatable("mcpl.limits.window", counts[0]).withStyle(ChatFormatting.GRAY));
            lines.add(Component.translatable("mcpl.limits.counts", counts[1], counts[2], counts[3]).withStyle(ChatFormatting.AQUA));
        }
        String hint = switch (reason) {
            case "power", "power_limited" -> "power";
            case "input" -> node.external() ? "supply" : node.waitingForMaterial() ? "recipe" : "input";
            case "running", "ready" -> counts.length == 4 && counts[3] > 0 ? "power" : "";
            case "output", "extraction", "sun", "heat", "recipe" -> reason;
            default -> "";
        };
        if (!hint.isEmpty()) lines.add(Component.translatable("mcpl.limits." + hint, node.powerPriority())
              .withStyle(ChatFormatting.YELLOW));
    }

    private static Component reasonLabel(String reason) {
        return Component.translatable("mcpl.reason." + reason).withStyle(switch (reason) {
            case "running", "ready" -> ChatFormatting.GREEN;
            case "recipe", "output", "extraction" -> ChatFormatting.RED;
            default -> ChatFormatting.YELLOW;
        });
    }

    // 分方向列出端口。分子是线上实际转运，分母是配方理论值，未匹配时不能拿示例配方补数。
    private static void appendPorts(List<Component> lines, LineMenu menu, Node node, net.minecraft.nbt.CompoundTag ports, boolean input, Font font, int width) {
        boolean first = true;
        for (var port : node.ports()) {
            if (port.input() != input || !node.portEnabled(port.id())) continue;
            if (first) {
                lines.add(Component.translatable(input ? "mcpl.tip.inputs" : "mcpl.tip.outputs")
                      .withStyle(input ? ChatFormatting.AQUA : ChatFormatting.GREEN));
                first = false;
            }
            var values = ports.getCompound(port.id());
            var medium = port.material().medium();
            boolean pending = materialPending(menu, node, port);
            long rate = transferRate(menu, node, port);
            var row = Component.literal("  ").append(materialLabel(menu, node, port)).append("  ");
            var numbers = Component.empty().append(rate < 0 ? Component.translatable("mcpl.graph.buffer_unlinked").withStyle(ChatFormatting.YELLOW)
                  : Component.literal(rateText(rate, medium)).withStyle(input ? ChatFormatting.AQUA : ChatFormatting.GREEN));
            numbers.append(Component.literal(" / " + (!pending && values.contains("nominal")
                  ? RateDisplay.theoretical(values, "nominal", medium, net.minecraft.client.gui.screens.Screen.hasShiftDown(), menu.view()) : "—")).withStyle(ChatFormatting.GRAY));
            if (!pending && values.getBoolean("blocked")) {
                numbers.append("  ").append(Component.translatable(input ? "mcpl.tip.short" : "mcpl.tip.full").withStyle(ChatFormatting.RED));
            }
            // 名称过长或 Shift 展开时，优先保证两项数值不会挤掉物料名。
            if (font.width(row) + font.width(numbers) > width) {
                lines.add(row);
                lines.add(Component.literal("    ").append(numbers));
            } else lines.add(row.append(numbers));
            if (!pending) appendDemand(menu, lines, values, port);
        }
    }

    private static void appendDemand(LineMenu menu, List<Component> lines, net.minecraft.nbt.CompoundTag values, Port port) {
        if (values.contains("demand")) lines.add(Component.translatable("mcpl.diagnostic.demand",
              RateDisplay.theoretical(values, "demand", port.material().medium(), net.minecraft.client.gui.screens.Screen.hasShiftDown(), menu.view())).withStyle(ChatFormatting.GRAY));
    }

    static Component priorityLabel(Link link) { return Component.translatable("mcpl.graph.link_priority", link.priority()); }

    private static net.minecraft.nbt.CompoundTag diagnostics(LineMenu menu, Node node) {
        return menu.view().getCompound("graph_diagnostics").getCompound(Integer.toString(node.id()));
    }

    private static boolean blocked(LineMenu menu, Node node) {
        var state = diagnostics(menu, node);
        String reason = state.getString("reason");
        if (reason.equals("running") || reason.equals("paused")) return false;
        if (!reason.isEmpty() && !reason.equals("ready")) return true;
        var ports = state.getCompound("ports");
        for (String key : ports.getAllKeys()) if (ports.getCompound(key).getBoolean("blocked")) return true;
        return false;
    }

    public static Component materialLabel(LineMenu menu, Node node, Port port) {
        return materialPending(menu, node, port) ? Component.translatable("mcpl.graph.waiting_match") : port.material().name();
    }

    public static boolean materialPending(LineMenu menu, Node node, Port port) {
        return materialPending(menu, node.id(), node.ports().indexOf(port));
    }

    public static boolean materialPending(LineMenu menu, int node, int index) {
        int pending = menu.view().getCompound("graph_nodes").getCompound(Integer.toString(node)).getInt("pending_materials");
        return index >= 0 && (pending & (1 << index)) != 0;
    }

    public static Component bufferFlow(LineMenu menu, Node node, Port port) {
        long total = transferRate(menu, node, port);
        if (total < 0) return Component.translatable("mcpl.graph.buffer_unlinked");
        return Component.translatable(port.input() ? "mcpl.graph.buffer_in" : "mcpl.graph.buffer_out", rateText(total, port.material().medium()));
    }

    /** 汇总同端口的分支流量，-1 表示未连接，区别于已连接但没有转运。 */
    private static long transferRate(LineMenu menu, Node node, Port port) {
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
        return connected ? total : -1;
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

    public static net.minecraft.network.chat.MutableComponent externalTitle(Kind kind, Medium medium) {
        return Component.translatable(kind == Kind.INPUT ? "mcpl.graph.typed_inlet" : "mcpl.graph.typed_outlet", medium.nameLabel());
    }

    public static Component modeLabel(RotaryMode mode) { return Component.translatable(modeKey(mode)); }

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
        drawCard(graphics, font, node, background, border, detailKey == null ? null : Component.translatable(detailKey), false);
    }

    private static void drawCard(GuiGraphics graphics, Font font, Node node, int background, int border, Component caption, boolean numeric) {
        int x = node.x(), y = node.y();
        graphics.fill(x, y, x + CARD_WIDTH, y + CARD_HEIGHT, background);
        graphics.renderOutline(x, y, CARD_WIDTH, CARD_HEIGHT, border);
        Component title = node.external() ? externalTitle(node.kind(), node.externalMedium())
              : GraphEditor.machineTitle(node.machine());
        graphics.drawString(font, font.plainSubstrByWidth(title.getString(), CARD_WIDTH - 6), x + 3, y + 3, 0xff333333, false);
        var port = displayPort(node);
        var icon = port == null || caption != null ? ItemStack.EMPTY : port.material().item();
        if (!icon.isEmpty()) GuiUtils.renderItem(graphics, icon, x + 3, y + 12, 0.65F, font, null, false);
        String detail = caption != null ? caption.getString()
              : port == null ? Component.translatable(node.external() ? "mcpl.graph.auto_material" : "mcpl.graph.auto_recipe").getString()
              : port.material().name().getString();
        if (numeric && font.width(detail) > CARD_WIDTH - 6) {
            float scale = (CARD_WIDTH - 6F) / font.width(detail);
            graphics.pose().pushPose();
            graphics.pose().translate(x + 3, y + 14, 0);
            graphics.pose().scale(scale, scale, 1);
            graphics.drawString(font, detail, 0, 0, 0xff333333, false);
            graphics.pose().popPose();
            return;
        }
        graphics.drawString(font, font.plainSubstrByWidth(detail, CARD_WIDTH - (icon.isEmpty() ? 6 : 18)),
              x + (icon.isEmpty() ? 3 : 15), y + 14, 0xff333333, false);
    }

    static Port displayPort(Node node) {
        if (node.external()) return node.ports().stream().findFirst().orElse(null);
        var port = node.port(node.processingOutput());
        return port == null ? node.port(cn.mcpl.graph.GraphRecipes.SECONDARY) : port;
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
