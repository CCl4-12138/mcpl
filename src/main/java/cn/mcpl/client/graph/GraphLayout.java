package cn.mcpl.client.graph;

import cn.mcpl.graph.GraphDefinition.Link;
import cn.mcpl.graph.GraphDefinition.Node;
import cn.mcpl.graph.GraphDraft;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 计算流程图卡片与端口的位置、连线路径和命中，不依赖渲染接口。 */
final class GraphLayout {
    static final int CARD_WIDTH = 56;
    static final int CARD_HEIGHT = 25;
    static final int LEFT = 6;
    static final int TOP = 35;
    static final int RIGHT = 312;
    static final int BOTTOM = 216;

    /** 保留当前节点和连线的快照，用于判断画布变化后是否需要重新布线。 */
    private record RouteLayout(List<Node> nodes, List<Link> links, Map<Link, List<Segment>> routes) {}
    private static RouteLayout layout = new RouteLayout(List.of(), List.of(), Map.of());

    private GraphLayout() {}

    static boolean inside(double x, double y) { return x >= LEFT && x < RIGHT && y >= TOP && y < BOTTOM; }
    static int clampX(int x) { return Math.clamp(x, LEFT, RIGHT - CARD_WIDTH); }
    static int clampY(int y) { return Math.clamp(y, TOP, BOTTOM - CARD_HEIGHT); }

    /** 绘制连线、定位速率标签和命中测试共用的一段水平或竖直线。 */
    record Segment(int x1, int y1, int x2, int y2) {
        int length() { return Math.abs(x2 - x1) + Math.abs(y2 - y1); }
        double distanceSquared(double x, double y) {
            double dx = x - Math.clamp(x, Math.min(x1, x2), Math.max(x1, x2));
            double dy = y - Math.clamp(y, Math.min(y1, y2), Math.max(y1, y2));
            return dx * dx + dy * dy;
        }
        boolean near(int x, int y) {
            return x >= Math.min(x1, x2) - 3 && x <= Math.max(x1, x2) + 3
                  && y >= Math.min(y1, y2) - 3 && y <= Math.max(y1, y2) + 3;
        }
    }

    static Node hit(List<Node> nodes, double x, double y) {
        if (!inside(x, y)) return null;
        for (var node : nodes.reversed()) {
            if (x >= node.x() && x < node.x() + CARD_WIDTH && y >= node.y() && y < node.y() + CARD_HEIGHT) return node;
        }
        return null;
    }

    /** 画布上一个端口的中心位置和逻辑端口信息。 */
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

    /** 在卡片之外查找距鼠标最近的连线。等距时优先选中按列表顺序后绘制的连线。 */
    static Link linkAt(List<Node> nodes, List<Link> links, double x, double y) {
        if (!inside(x, y) || hit(nodes, x, y) != null) return null;
        Link closest = null;
        double best = 16;
        var routes = routes(nodes, links);
        for (Link link : links.reversed()) {
            for (var segment : routes.get(link)) {
                double distance = segment.distanceSquared(x, y);
                if (distance < best) {
                    closest = link;
                    best = distance;
                }
            }
        }
        return closest;
    }

    /** 端口与连线的命中区重叠时，正在接线或点在端口中心附近就优先命中端口。 */
    static boolean preferPin(PortPin pin, Link wire, double x, boolean connecting) {
        return pin != null && (wire == null || connecting || Math.abs(x - pin.x()) < 3);
    }

    static PortPin pin(Node node, String id) {
        if (node == null || id == null) return null;
        var pins = GraphDraft.pins(node);
        return pins.stream().filter(port -> port.id().equals(id)).findFirst().map(port -> pin(node, port, pins)).orElse(null);
    }

    static PortPin pin(Node node, GraphDraft.Pin port, List<GraphDraft.Pin> pins) {
        var ports = pins.stream().filter(candidate -> candidate.input() == port.input()).toList();
        int y = ports.size() <= 1 ? 13 : ports.size() == 2 ? 8 + ports.indexOf(port) * 9 : 5 + ports.indexOf(port) * 8;
        return new PortPin(node, port, node.x() + (port.input() ? 0 : CARD_WIDTH), node.y() + y);
    }

    /** 绘制和命中读取同一组路径，拖动节点或修改连线时更新缓存。 */
    static Map<Link, List<Segment>> routes(List<Node> nodes, List<Link> links) {
        if (!nodes.equals(layout.nodes()) || !links.equals(layout.links())) {
            var routes = new HashMap<Link, List<Segment>>();
            // 先为每条线找出基础路径，再尝试给竖直段重叠的绕行连线换通道。
            for (var link : links) routes.put(link, segments(nodes, link, List.of()));
            for (var link : links) {
                var route = routes.get(link);
                if (route.size() <= 3) continue;
                var others = links.stream().filter(other -> !other.equals(link)).map(routes::get).toList();
                if (sharesVerticalTrack(route, others)) routes.put(link, segments(nodes, link, others));
            }
            // 编辑草稿会就地更新列表，缓存独立副本才能识别下一次移动或改线。
            layout = new RouteLayout(List.copyOf(nodes), List.copyOf(links), Map.copyOf(routes));
        }
        return layout.routes();
    }

    private static List<Segment> segments(List<Node> nodes, Link link, List<List<Segment>> others) {
        var from = nodes.stream().filter(node -> node.id() == link.from()).findFirst().orElseThrow();
        var to = nodes.stream().filter(node -> node.id() == link.to()).findFirst().orElseThrow();
        var source = pin(from, link.fromPort());
        var target = pin(to, link.toPort());
        int x1 = from.x() + CARD_WIDTH, x2 = to.x();
        int y1 = source == null ? from.y() + 13 : source.y();
        int y2 = target == null ? to.y() + 13 : target.y();
        if (x2 > x1) {
            // 优先尝试较短的路径。中间走线受阻时，再把竖直段放到邻近卡片的边缘。
            int middle = (x1 + x2) / 2;
            var direct = elbow(x1, y1, x2, y2, middle);
            if (clear(direct, nodes, to)) return direct;
            if (y1 != y2) {
                int nearest = Integer.MAX_VALUE;
                List<Segment> alternative = List.of();
                for (var node : nodes) {
                    for (int bend : new int[]{node.x() - 1, node.x() + CARD_WIDTH}) {
                        int distance = Math.abs(bend - middle);
                        if (bend <= x1 || bend >= x2 || distance >= nearest) continue;
                        var route = elbow(x1, y1, x2, y2, bend);
                        if (clear(route, nodes, to)) {
                            alternative = route;
                            nearest = distance;
                        }
                    }
                }
                if (!alternative.isEmpty()) return alternative;
            }
        }

        // 逆向连线或短路径受阻时，两端先离开端口，再从卡片之间或画布边缘绕过。
        int first = Math.min(RIGHT - 2, x1 + 4), last = Math.max(LEFT + 1, x2 - 4);
        int low = Math.min(from.y(), to.y()) + CARD_HEIGHT;
        int high = Math.max(from.y(), to.y());
        var lanes = new ArrayList<Integer>();
        if (low < high) lanes.add((high + low) / 2);
        for (var node : nodes) {
            lanes.add(node.y() - 4);
            lanes.add(node.y() + CARD_HEIGHT + 3);
        }
        lanes.add(TOP + 1);
        lanes.add(BOTTOM - 2);
        var best = List.<Segment>of();
        int bestCost = Integer.MAX_VALUE;
        for (int lane : lanes) {
            if (lane <= TOP || lane >= BOTTOM - 1) continue;
            int length = Math.abs(y1 - lane) + Math.abs(y2 - lane);
            if (length >= bestCost) continue;
            var route = detour(x1, y1, x2, y2, first, last, lane);
            // 优先使用空闲通道，即使要多绕一段，也尽量避开其他连线的竖直段。
            int cost = length + (sharesVerticalTrack(route, others) ? 2 * (BOTTOM - TOP) : 0);
            if (cost < bestCost && clear(route, nodes, to)) {
                best = route;
                bestCost = cost;
            }
        }
        if (!best.isEmpty()) return best;
        // 卡片重叠时可能找不到可用通道，保留一条尽量可见的连线。
        int lane = low < high ? (high + low) / 2 : high - 4 >= TOP ? high - 4 : low + 3;
        return detour(x1, y1, x2, y2, first, last, Math.clamp(lane, TOP + 1, BOTTOM - 2));
    }

    private static List<Segment> elbow(int x1, int y1, int x2, int y2, int bend) {
        if (y1 == y2) return List.of(new Segment(x1, y1, x2, y2));
        return List.of(new Segment(x1, y1, bend, y1), new Segment(bend, y1, bend, y2), new Segment(bend, y2, x2, y2));
    }

    private static List<Segment> detour(int x1, int y1, int x2, int y2, int first, int last, int lane) {
        return List.of(new Segment(x1, y1, first, y1), new Segment(first, y1, first, lane), new Segment(first, lane, last, lane),
              new Segment(last, lane, last, y2), new Segment(last, y2, x2, y2));
    }

    private static boolean clear(List<Segment> route, List<Node> nodes, Node target) {
        for (var node : nodes) {
            for (var line : route) {
                int right = Math.max(line.x1(), line.x2());
                // 最后一个像素允许接触目标卡片的入口。
                if (node == target && line == route.getLast() && line.x1() < line.x2()) right--;
                if (right >= node.x() && Math.min(line.x1(), line.x2()) < node.x() + CARD_WIDTH
                      && Math.max(line.y1(), line.y2()) >= node.y() && Math.min(line.y1(), line.y2()) < node.y() + CARD_HEIGHT) return false;
            }
        }
        return true;
    }

    private static boolean sharesVerticalTrack(List<Segment> route, List<List<Segment>> others) {
        for (var line : route) {
            if (line.x1() != line.x2() || line.y1() == line.y2()) continue;
            for (var other : others) {
                for (var segment : other) {
                    if (segment.x1() == line.x1() && segment.x2() == line.x1()
                          && Math.max(Math.min(line.y1(), line.y2()), Math.min(segment.y1(), segment.y2()))
                          < Math.min(Math.max(line.y1(), line.y2()), Math.max(segment.y1(), segment.y2()))) return true;
                }
            }
        }
        return false;
    }
}
