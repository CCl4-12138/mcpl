package cn.mcpl.line.device;

import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.line.device.DeviceBay.Group;
import cn.mcpl.machine.UpgradePool;
import cn.mcpl.machine.UpgradeTarget;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import mekanism.api.Upgrade;
import org.jetbrains.annotations.Nullable;

/** 计算升级调整方案，供设备仓校验并结算库存和电量。 */
final class DeviceUpgradePlan {
    /** 记录从现有设备组调整为目标配置的台数。 */
    record Move(Group source, Spec destination, int count) {}

    /** 记录调整后的电池容量、设备组数量和需要分配的新组 ID 数量。 */
    record Projection(long capacity, int groupCount, int newGroups) {}

    private final List<Move> moves = new ArrayList<>();
    private final Map<Group, Integer> departing = new LinkedHashMap<>();

    private DeviceUpgradePlan() {}

    /** 先保留完全匹配的设备，再在同一型号内配对剩余台数，避免把工厂等级或升级组合打散。 */
    static @Nullable DeviceUpgradePlan exact(Collection<Group> groups, Map<Spec, Integer> targets) {
        var remaining = new LinkedHashMap<>(targets);
        var sources = new LinkedHashMap<Group, Integer>();
        for (var group : groups) {
            int kept = Math.min(group.count(), remaining.getOrDefault(group.spec(), 0));
            if (kept > 0) remaining.merge(group.spec(), -kept, Integer::sum);
            if (kept < group.count()) sources.put(group, group.count() - kept);
        }
        var plan = new DeviceUpgradePlan();
        for (var source : sources.entrySet()) {
            int left = source.getValue();
            for (var target : remaining.entrySet()) {
                if (!source.getKey().spec().identity().equals(target.getKey().identity())) continue;
                int moved = Math.min(left, target.getValue());
                plan.addMove(source.getKey(), target.getKey(), moved);
                left -= moved;
                target.setValue(target.getValue() - moved);
                if (left == 0) break;
            }
            if (left != 0) return null;
        }
        return remaining.values().stream().allMatch(n -> n == 0) ? plan : null;
    }

    static DeviceUpgradePlan returnAll(Type type, Collection<Group> groups) {
        Spec clean = type.spec(0, 0, false, false);
        var plan = new DeviceUpgradePlan();
        for (Group group : groups) plan.addMove(group, clean.withIdentity(group.spec().identity()), group.count());
        return plan;
    }

    static @Nullable DeviceUpgradePlan allocate(Type type, Collection<Group> groups, Collection<UpgradeTarget> targets) {
        var assignments = new ArrayList<Move>();
        for (Group group : groups) assignments.add(new Move(group, group.spec(), group.count()));
        // 先分配普通升级，再按计划中的普通升级等级检查强化升级的前置条件。
        var orderedTargets = targets.stream()
              .sorted(Comparator.comparing(target -> MekDevices.empoweredPrerequisite(target.upgrade()) != null)).toList();
        for (UpgradeTarget target : orderedTargets) {
            Upgrade upgrade = target.upgrade();
            int level = target.level();
            assignments.sort(Comparator.comparingInt(move -> {
                int current = UpgradePool.count(move.destination(), upgrade);
                return current == level ? 0 : current > 0 ? 1 : 2;
            }));
            var updated = new ArrayList<Move>();
            int remaining = level == 0 ? 0 : target.count();
            for (Move move : assignments) {
                if (!type.supports(move.destination().identity(), upgrade)
                      || !MekDevices.eligibleForEmpowered(move.destination(), upgrade)) {
                    updated.add(move);
                    continue;
                }
                int selected = Math.min(remaining, move.count());
                remaining -= selected;
                if (selected > 0) updated.add(new Move(move.source(), MekDevices.withUpgrade(move.destination(), upgrade, level), selected));
                if (selected < move.count()) updated.add(new Move(move.source(), MekDevices.withUpgrade(move.destination(), upgrade, 0),
                      move.count() - selected));
            }
            if (remaining > 0) return null;
            assignments = updated;
        }
        var plan = new DeviceUpgradePlan();
        for (Move move : assignments) plan.addMove(move.source(), MekDevices.clearIneligibleEmpowered(move.destination()), move.count());
        return plan;
    }

    private void addMove(Group source, Spec destination, int count) {
        if (count == 0 || source.spec().equals(destination)) return;
        moves.add(new Move(source, destination, count));
        departing.merge(source, count, Integer::sum);
    }

    boolean isEmpty() { return moves.isEmpty(); }

    List<Move> moves() { return Collections.unmodifiableList(moves); }

    Map<Group, Integer> departing() { return Collections.unmodifiableMap(departing); }

    Projection project(Type type, Collection<Group> groups, long capacity) {
        var surviving = new HashSet<Spec>();
        int survivingGroups = 0;
        for (Group group : groups) {
            if (departing.getOrDefault(group, 0) < group.count()) {
                surviving.add(group.spec());
                survivingGroups++;
            }
        }
        var newSpecs = new HashSet<Spec>();
        for (Move move : moves) {
            if (!surviving.contains(move.destination())) newSpecs.add(move.destination());
            capacity = Math.addExact(capacity, Math.multiplyExact(
                  type.capacity(move.destination()) - type.capacity(move.source().spec()), move.count()));
        }
        return new Projection(capacity, survivingGroups + newSpecs.size(), newSpecs.size());
    }

    boolean ready() {
        for (var entry : departing.entrySet()) if (entry.getKey().idle() < entry.getValue()) return false;
        return true;
    }

    /** 计算升级池的库存变化，正数表示退回，负数表示消耗。 */
    int poolDelta(Upgrade upgrade) {
        int delta = 0;
        for (Move move : moves) delta -= UpgradePool.delta(move.source().spec(), move.destination(), upgrade, move.count());
        return delta;
    }
}
