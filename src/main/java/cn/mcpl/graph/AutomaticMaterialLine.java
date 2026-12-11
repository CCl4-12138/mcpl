package cn.mcpl.graph;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import net.minecraft.world.level.Level;

/** 为自动入口收到的新物料推断下游配置，并保留其余入口的设置。 */
public final class AutomaticMaterialLine {
    /** 用入口和实际物料标识同一 tick 内可复用的推断请求。 */
    private record Feed(int inlet, GraphMaterial material) {}

    /** 携带可应用的换料配置，或用于诊断的匹配失败原因。 */
    public record Match(GraphDefinition graph, GraphDraft.Problem problem) {}

    private final GraphDefinition definition;
    private final Map<Integer, Set<Integer>> branches = new HashMap<>();
    private final Map<Feed, Match> variants = new HashMap<>();
    private long variantTick = Long.MIN_VALUE;

    public AutomaticMaterialLine(GraphDefinition definition, List<GraphDefinition.Link> activeLinks) {
        this.definition = definition;
        for (int root : definition.automaticInputs()) branches.put(root, GraphDefinition.downstream(activeLinks, Set.of(root)));
    }

    public boolean hasInput(int id) { return branches.containsKey(id); }

    public Set<Integer> fedInputs(BiPredicate<Integer, Set<Integer>> hasWorkOrStock) {
        var fed = new HashSet<Integer>();
        branches.forEach((inlet, branch) -> {
            if (branch.stream().anyMatch(id -> hasWorkOrStock.test(id, branch))) fed.add(inlet);
        });
        return fed;
    }

    /** 同一 tick 内复用同一物料的推断结果，供管道模拟和实际插入使用。候选配置由控制器决定是否应用。 */
    public Match variant(Level level, int inlet, GraphMaterial material) {
        if (variantTick != level.getGameTime() || variants.size() >= 32) {
            variants.clear();
            variantTick = level.getGameTime();
        }
        return variants.computeIfAbsent(new Feed(inlet, material), feed -> resolve(level, feed));
    }

    private Match resolve(Level level, Feed feed) {
        try {
            return new Match(GraphDraft.changeInput(level, definition, feed.inlet(), feed.material()), null);
        } catch (GraphDraft.Problem incompatible) {
            return new Match(null, incompatible);
        } catch (IllegalArgumentException incompatible) {
            return new Match(null, null);
        }
    }
}
