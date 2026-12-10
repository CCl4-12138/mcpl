package cn.mcpl.line;

import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.line.DeviceBay.Group;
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

/** Calculates upgrade changes before the device bay commits inventory and energy changes. */
final class DeviceUpgradePlan {
    /** Counts machines moving from an installed group into a proposed configuration. */
    record Move(Group source, Spec destination, int count) {}

    /** Predicts the battery capacity, resulting group count, and number of new group IDs needed. */
    record Projection(long capacity, int groupCount, int newGroups) {}

    private final List<Move> moves = new ArrayList<>();
    private final Map<Group, Integer> departing = new LinkedHashMap<>();

    private DeviceUpgradePlan() {}

    static DeviceUpgradePlan returnAll(Type type, Collection<Group> groups) {
        Spec clean = type.spec(0, 0, false, false);
        var plan = new DeviceUpgradePlan();
        for (Group group : groups) plan.addMove(group, clean.withTier(group.spec().tier()), group.count());
        return plan;
    }

    static @Nullable DeviceUpgradePlan allocate(Type type, Collection<Group> groups, Collection<UpgradeTarget> targets) {
        var assignments = new ArrayList<Move>();
        for (Group group : groups) assignments.add(new Move(group, group.spec(), group.count()));
        // Assign ordinary upgrades first so empowered upgrades see their proposed prerequisites.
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
                if (!type.supports(move.destination().tier(), upgrade)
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

    /** Returns a positive amount for refunds and a negative amount for parts consumed from the pool. */
    int poolDelta(Upgrade upgrade) {
        int delta = 0;
        for (Move move : moves) delta -= UpgradePool.delta(move.source().spec(), move.destination(), upgrade, move.count());
        return delta;
    }
}
