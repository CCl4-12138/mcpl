package cn.mcpl.client.graph;

import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDefinition.Kind;
import cn.mcpl.graph.GraphDefinition.Link;
import cn.mcpl.graph.GraphDefinition.Node;
import cn.mcpl.graph.GraphDraft;
import cn.mcpl.graph.GraphMaterial;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import mekanism.api.RelativeSide;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

/** 保存尚未应用的节点、连线和端口设置，并维护配方推断预览。 */
final class GraphEditorDraft {
    private final List<Node> nodes = new ArrayList<>();
    private final List<Link> links = new ArrayList<>();
    private final List<Node> nodeView = Collections.unmodifiableList(nodes);
    private final List<Link> linkView = Collections.unmodifiableList(links);
    private final Set<RelativeSide> energyFaces = EnumSet.noneOf(RelativeSide.class);
    private final Set<Integer> inferredPorts = new HashSet<>();
    private final Set<Integer> inferredView = Collections.unmodifiableSet(inferredPorts);
    private final Set<Integer> forcedRemovals = new HashSet<>();
    private final Set<Integer> reconsider = new HashSet<>();
    private Set<Integer> previewAutoInputs = Set.of();
    private Map<Integer, Map<String, GraphMaterial>> knownMaterials = Map.of();
    private Map<Integer, List<GraphDraft.Problem>> problems = Map.of();
    private String name;

    void load(GraphDefinition graph) {
        replaceNodes(graph.nodes());
        links.clear();
        links.addAll(graph.links());
        name = graph.name();
        inferredPorts.clear();
        inferredPorts.addAll(graph.inferredPorts());
        forcedRemovals.clear();
        clearDisconnectedAutomaticInlets();
        reconsider.clear();
        previewAutoInputs = graph.automaticInputs();
        knownMaterials = GraphDraft.knownMaterials(nodes, links, inferredPorts);
        problems = Map.of();
        energyFaces.clear();
        energyFaces.addAll(graph.energyFaces());
    }

    List<Node> nodes() { return nodeView; }

    List<Link> links() { return linkView; }

    Set<Integer> inferredPorts() { return inferredView; }

    Set<Integer> forcedRemovals() { return Collections.unmodifiableSet(forcedRemovals); }

    // 供电面窗口直接修改草稿，关闭窗口后仍保留设置，等整份草稿应用。
    Set<RelativeSide> energyFaces() { return energyFaces; }

    String name() { return name; }

    void setName(String value) { name = value; }

    Node find(int id) { return nodes.stream().filter(node -> node.id() == id).findFirst().orElse(null); }

    int nextNodeId() {
        int id = 1;
        // 强制删除以旧节点 ID 提交，应用前保留这些 ID，避免误删同 ID 的新节点。
        while (find(id) != null || forcedRemovals.contains(id)) id++;
        return id;
    }

    void add(Node node) {
        nodes.add(node);
        if (node.external()) inferredPorts.add(node.id());
    }

    void replace(Node node) {
        int index = nodes.indexOf(find(node.id()));
        if (index >= 0) nodes.set(index, node);
    }

    void remove(int id, boolean force) {
        if (force) forcedRemovals.add(id);
        reconsiderDownstream(id);
        inferredPorts.remove(id);
        reconsider.remove(id);
        nodes.removeIf(node -> node.id() == id);
        links.removeIf(link -> link.from() == id || link.to() == id);
    }

    LinkResult connect(Link link) {
        if (links.stream().noneMatch(link::sameEndpoints)) {
            if (links.size() >= GraphDefinition.MAX_LINKS) return LinkResult.LIMIT;
            if (canReach(link.to(), link.from(), new HashSet<>())) return LinkResult.CYCLE;
            links.add(link);
            reconsiderDownstream(link.to());
        }
        return LinkResult.CONNECTED;
    }

    private boolean canReach(int current, int target, Set<Integer> seen) {
        return current == target || seen.add(current)
              && links.stream().anyMatch(link -> link.from() == current && canReach(link.to(), target, seen));
    }

    void replace(Link previous, Link updated) {
        // 优先级编辑保留原连线在列表中的位置。绘制和重叠连线的命中都使用这个顺序。
        links.set(links.indexOf(previous), updated);
    }

    void disconnect(Link link) {
        links.remove(link);
        reconsiderDownstream(link.to());
    }

    void fixMaterial(int id) { inferredPorts.remove(id); }

    void clearMaterial(Node node) {
        inferredPorts.add(node.id());
        replace(node.withPorts(List.of(), node.face()));
        reconsiderDownstream(node.id());
    }

    void bind(Node node) {
        replace(node);
        reconsider.remove(node.id());
        reconsiderDownstream(node.id());
    }

    void reconsiderDownstream(int start) {
        reconsider.addAll(GraphDefinition.downstream(links, Set.of(start)));
    }

    Set<Integer> automaticNodes() { return GraphDefinition.downstream(links, previewAutoInputs); }

    boolean waitsForFeed(int id) { return previewAutoInputs.contains(id); }

    GraphMaterial knownMaterial(int node, String port) {
        return knownMaterials.getOrDefault(node, Map.of()).get(port);
    }

    List<GraphDraft.Problem> problems(int node) {
        return problems.getOrDefault(node, List.of());
    }

    GraphDefinition compile(Level level) {
        return GraphDraft.compile(level, name.trim(), nodes, links, energyFaces, inferredPorts, reconsider);
    }

    /** 根据当前草稿重算推断结果。图还没接完整时，保留能推断的物料和具体端口诊断供画布显示。 */
    @Nullable IllegalArgumentException refreshPreview(Level level) {
        clearDisconnectedAutomaticInlets();
        problems = Map.of();
        previewAutoInputs = Set.of();
        IllegalArgumentException invalid = null;
        try {
            var planned = compile(level);
            replaceNodes(planned.nodes());
            previewAutoInputs = planned.automaticInputs();
            reconsider.clear();
        } catch (GraphDraft.Problem problem) {
            var preview = GraphDraft.preview(level, nodes, links, inferredPorts, reconsider);
            replaceNodes(preview.nodes());
            previewAutoInputs = preview.automaticInputs();
            problems = preview.problems().stream().collect(Collectors.groupingBy(GraphDraft.Problem::node));
        } catch (IllegalArgumentException error) {
            invalid = error;
        }
        knownMaterials = GraphDraft.knownMaterials(nodes, links, inferredPorts);
        return invalid;
    }

    private void replaceNodes(List<Node> updated) {
        nodes.clear();
        nodes.addAll(updated);
    }

    private void clearDisconnectedAutomaticInlets() {
        // 自动入口断线后清除此前推断出的端口物料，避免重新接线时沿用旧结果。
        nodes.replaceAll(node -> node.kind() == Kind.INPUT && inferredPorts.contains(node.id()) && !node.ports().isEmpty()
              && links.stream().noneMatch(link -> link.from() == node.id()) ? node.withPorts(List.of(), node.face()) : node);
    }

    /** 表示连线已存在或已加入，以及超限和成环两种拒绝原因。 */
    enum LinkResult { CONNECTED, LIMIT, CYCLE }
}
