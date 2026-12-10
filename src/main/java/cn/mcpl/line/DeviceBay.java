package cn.mcpl.line;

import cn.mcpl.config.McplConfig;
import cn.mcpl.core.Batch;
import cn.mcpl.core.DeviceGroup;
import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.core.Tank;
import cn.mcpl.core.Work;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.integration.mekanism.SolarConditions;
import cn.mcpl.machine.UpgradePool;
import cn.mcpl.machine.UpgradeTarget;
import cn.mcpl.storage.ChemicalDisposal;
import cn.mcpl.storage.ItemPlan;
import java.util.Collection;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import mekanism.api.Upgrade;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

final class DeviceBay {
    static final int MAX_GROUPS = 32;
    static final List<Type> NODE_TYPES = java.util.Arrays.stream(GraphDefinition.Machine.values()).map(GraphDefinition.Machine::device)
          .filter(java.util.Objects::nonNull).toList();
    final UpgradePool upgrades = new UpgradePool(NODE_TYPES);
    private final EnumMap<Upgrade, UpgradeTarget> allocations = new EnumMap<>(Upgrade.class);
    final TreeMap<Integer, Group> groups = new TreeMap<>();
    private final LineBlockEntity host;
    private final Type nodeDevice;
    private int nextId = 1;
    private boolean returningUpgrades;
    private long upgradeEnergyShortfall;

    private record Move(Group source, Spec destination, int count) {}

    static final class Group {
        final DeviceGroup device;
        Batch batch;

        Group(DeviceGroup device) { this.device = device; }
        int id() { return device.id(); }
        int count() { return device.count(); }
        int channels() { return MekDevices.type(spec().type()).channels(spec().tier()); }
        int operationsPerDevice() {
            return Type.ACTIVATOR.key().equals(spec().type()) ? (int) Math.min(Integer.MAX_VALUE, MekDevices.solarParallelism(spec()))
                  : channels() * MekDevices.timedBatchOperations(spec());
        }
        long theoreticalOperations(long operationsPerChannel) {
            return Work.scaleOperations(operationsPerChannel, (long) count() * channels());
        }
        int operationsFor(int machines) { return (int) Math.min(Integer.MAX_VALUE, (long) machines * operationsPerDevice()); }
        int idle() { return count() - (batch == null ? 0 : Math.ceilDiv(batch.participants(), operationsPerDevice())); }
        Spec spec() { return device.spec(); }
    }

    DeviceBay(LineBlockEntity host, Type nodeDevice) {
        this.host = host;
        this.nodeDevice = nodeDevice;
    }

    boolean accepts(Type type) { return nodeDevice == type; }

    int deviceSlotsRemaining(int tier) {
        return Math.min(host.deviceSlotsRemaining() / MekDevices.deviceWeight(tier), Math.max(0, McplConfig.nodeDeviceLimit() - count()));
    }

    String installLimit(int tier, int count) {
        if (count > host.deviceSlotsRemaining() / MekDevices.deviceWeight(tier)) return "mcpl.error.device_limit";
        return count > Math.max(0, McplConfig.nodeDeviceLimit() - count()) ? "mcpl.error.node_device_limit" : "";
    }

    Collection<Group> groups() { return groups.values(); }

    SolarConditions.VariantRates solarRates(Level level) {
        boolean standard = false;
        boolean large = false;
        for (var group : groups()) {
            if (group.spec().large()) large = true;
            else standard = true;
        }
        return SolarConditions.measureVariants(level, host.getBlockPos(), standard, large);
    }
    int allocated(Type type, Upgrade upgrade) {
        int total = 0;
        for (Group group : groups()) {
            if (group.spec().type().equals(type.key())) total += UpgradePool.count(group.spec(), upgrade) * group.count();
        }
        return total;
    }

    int held(Type type, Upgrade upgrade) {
        return allocated(type, upgrade) + upgrades.available(type, upgrade);
    }

    UpgradeTarget allocation(Upgrade upgrade) { return allocations.get(upgrade); }

    long missing(UpgradeTarget target) {
        return Math.max(0, target.required() - held(nodeDevice, target.upgrade()));
    }

    int withdrawable(Type type, Upgrade upgrade) {
        return upgrades.available(type, upgrade);
    }

    int deposit(Type type, Upgrade upgrade, ItemStack source) {
        if (!type.supports(upgrade) || !ItemStack.isSameItemSameComponents(new ItemStack(MekDevices.upgradeItems().get(upgrade)), source)) return 0;
        int inserted = Math.min(source.getCount(), Math.max(0, UpgradePool.MAX_HELD - held(type, upgrade)));
        if (inserted != 0) {
            upgrades.change(type, upgrade, inserted);
            host.setChanged();
        }
        return inserted;
    }

    void withdraw(Type type, Upgrade upgrade, int count) {
        if (count <= 0 || count > withdrawable(type, upgrade)) throw new IllegalArgumentException("Invalid upgrade withdrawal");
        upgrades.change(type, upgrade, -count);
        host.setChanged();
    }

    String planNodeAllocation(Type type, int count, Upgrade upgrade, int level) {
        return planNodeAllocations(type, List.of(new UpgradeTarget(upgrade, count, level)));
    }

    String planNodeAllocations(Type type, List<UpgradeTarget> targets) {
        if (pendingFactoryConversion() || returningUpgrades) return "mcpl.error.maintenance";
        if (!accepts(type) || targets.isEmpty()) return "mcpl.error.selection";
        var changes = new EnumMap<Upgrade, UpgradeTarget>(Upgrade.class);
        for (UpgradeTarget target : targets) {
            if (!validAllocation(target) || changes.putIfAbsent(target.upgrade(), target) != null) return "mcpl.error.selection";
        }
        var previous = new EnumMap<>(allocations);
        allocations.putAll(changes);
        String status = tryAllocations(true);
        if (status.equals("mcpl.error.energy")) {
            allocations.clear();
            allocations.putAll(previous);
            return status;
        }
        host.setChanged();
        return status;
    }

    void cancelAllocations() {
        if (allocations.isEmpty()) return;
        allocations.clear();
        host.setChanged();
    }

    boolean upgradeMaintenancePending() { return returningUpgrades || !allocations.isEmpty(); }

    String returnUpgrades(boolean cancel) {
        if (cancel) {
            if (!returningUpgrades) return "mcpl.error.selection";
            returningUpgrades = false;
            host.setChanged();
            return "mcpl.ok.cancelled";
        }
        if (pendingFactoryConversion()) return "mcpl.error.maintenance";
        String status = finishUpgradeReturn();
        if (status.equals("mcpl.error.energy")) return status;
        cancelAllocations();
        if (!status.equals("mcpl.ok.queued")) return status;
        returningUpgrades = true;
        host.setChanged();
        return status;
    }

    boolean returningUpgrades() { return returningUpgrades; }
    long upgradeEnergyShortfall() { return upgradeEnergyShortfall; }

    private String finishUpgradeReturn() {
        var moves = new ArrayList<Move>();
        var departing = new LinkedHashMap<Group, Integer>();
        Spec clean = nodeDevice.spec(0, 0, false, false);
        for (Group group : groups()) {
            addMove(moves, departing, group, clean.withTier(group.spec().tier()), group.count());
        }
        String status = applyMoves(nodeDevice, moves, departing, true);
        if (status.equals("mcpl.ok.queued") || status.equals("mcpl.error.energy")) return status;
        returningUpgrades = false;
        host.setChanged();
        return status.isEmpty() ? "mcpl.ok.upgrades_returned" : status;
    }

    private boolean validAllocation(UpgradeTarget target) {
        int machines = eligible(target.upgrade());
        return nodeDevice.supports(target.upgrade()) && target.level() >= 0 && target.level() <= MekDevices.upgradeLimit(target.upgrade())
              && machines > 0 && target.count() >= 0 && target.count() <= machines;
    }

    int eligible(Upgrade upgrade) {
        return groups.values().stream().filter(group -> nodeDevice.supports(group.spec().tier(), upgrade)).mapToInt(Group::count).sum();
    }

    int qualified(Upgrade upgrade) {
        return groups.values().stream().filter(group -> nodeDevice.supports(group.spec().tier(), upgrade)
              && MekDevices.eligibleForEmpowered(group.spec(), upgrade)).mapToInt(Group::count).sum();
    }

    String allocationStatus() { return tryAllocations(false); }

    private String tryAllocations(boolean apply) {
        if (allocations.isEmpty()) return "";
        if (allocations.values().stream().anyMatch(target -> missing(target) > 0)) return "mcpl.error.pool_shortage";
        String status = applyPlan(apply);
        if (!apply || !status.isEmpty()) return status;
        cancelAllocations();
        return "mcpl.ok.maintained";
    }

    private String applyPlan(boolean apply) {
        var assignments = new ArrayList<Move>();
        for (Group group : groups()) assignments.add(new Move(group, group.spec(), group.count()));
        var orderedTargets = allocations.values().stream()
              .sorted(java.util.Comparator.comparing(target -> MekDevices.empoweredPrerequisite(target.upgrade()) != null)).toList();
        for (UpgradeTarget target : orderedTargets) {
            // Assign against the proposed specs so all upgrade kinds commit in a single change.
            Upgrade upgrade = target.upgrade();
            int level = target.level();
            assignments.sort(java.util.Comparator.comparingInt(move -> {
                int current = UpgradePool.count(move.destination(), upgrade);
                return current == level ? 0 : current > 0 ? 1 : 2;
            }));
            var updated = new ArrayList<Move>();
            int remaining = level == 0 ? 0 : target.count();
            for (Move move : assignments) {
                if (!nodeDevice.supports(move.destination().tier(), upgrade)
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
            if (remaining > 0) return "mcpl.error.empowered_prerequisite";
            assignments = updated;
        }
        var moves = new ArrayList<Move>();
        var departing = new LinkedHashMap<Group, Integer>();
        for (Move move : assignments) addMove(moves, departing, move.source(), MekDevices.clearIneligibleEmpowered(move.destination()), move.count());
        return applyMoves(nodeDevice, moves, departing, apply);
    }

    private String applyMoves(Type type, List<Move> moves, LinkedHashMap<Group, Integer> departing, boolean apply) {
        if (apply) upgradeEnergyShortfall = 0;
        if (moves.isEmpty()) return "";
        try {
            long capacity = capacity();
            var surviving = new HashSet<Spec>();
            int survivingGroups = 0;
            for (Group group : groups()) {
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
            if (survivingGroups + newSpecs.size() > MAX_GROUPS || nextId > Integer.MAX_VALUE - newSpecs.size()) return "mcpl.error.limit";
            if (capacity < host.battery.capacity() && !host.energyFits(capacity, 0)) {
                if (apply) upgradeEnergyShortfall = host.energyAbove(capacity);
                return "mcpl.error.energy";
            }
            for (var entry : departing.entrySet()) if (entry.getKey().idle() < entry.getValue()) return "mcpl.ok.queued";
            if (apply) {
                for (Upgrade upgrade : Upgrade.values()) {
                    if (!type.supports(upgrade)) continue;
                    int refund = 0;
                    for (Move move : moves) refund -= UpgradePool.delta(move.source().spec(), move.destination(), upgrade, move.count());
                    if (refund != 0) upgrades.change(type, upgrade, refund);
                }
                departing.forEach(this::decrease);
                for (Move move : moves) add(move.destination(), move.count(), find(move.destination()));
                host.battery.setCapacity(capacity);
            }
            return "";
        } catch (ArithmeticException e) {
            return "mcpl.error.limit";
        }
    }

    private static void addMove(List<Move> moves, java.util.Map<Group, Integer> departing, Group source, Spec destination, int count) {
        if (count == 0 || source.spec().equals(destination)) return;
        moves.add(new Move(source, destination, count));
        departing.merge(source, count, Integer::sum);
    }

    boolean waitingForMaintenance(Group group) {
        if (group.batch != null) return false;
        return returningUpgrades ? upgradeEnergyShortfall == 0 && !MekDevices.counts(group.spec()).isEmpty()
              : allocationStatus().equals("mcpl.ok.queued");
    }

    String installShared(ItemStack source, int count, Type expected) {
        if (!accepts(expected)) return "mcpl.error.node_machine";
        if (count <= 0 || count > source.getCount()) return "mcpl.error.selection";
        if (returningUpgrades) return "mcpl.error.maintenance";
        try {
            var admission = MekDevices.read(source);
            if (admission.type() != expected) return "mcpl.error.node_machine";
            Spec target = expected.spec(0, 0, false, false).withTier(admission.spec().tier());
            String limit = installLimit(target.tier(), count);
            if (!limit.isEmpty()) return limit;
            var updated = new EnumMap<>(allocations);
            var stockChanges = new EnumMap<Upgrade, Integer>(Upgrade.class);
            var orderedUpgrades = MekDevices.upgradeItems().keySet().stream()
                  .sorted(java.util.Comparator.comparing((Upgrade upgrade) -> MekDevices.empoweredPrerequisite(upgrade) != null)
                        .thenComparingInt(Upgrade::ordinal)).toList();
            for (Upgrade upgrade : orderedUpgrades) {
                if (!expected.supports(upgrade)) continue;
                boolean eligible = expected.supports(target.tier(), upgrade) && MekDevices.eligibleForEmpowered(target, upgrade);
                int level = eligible ? uniformLevel(upgrade) : 0;
                target = MekDevices.withUpgrade(target, upgrade, level);
                long importedCount = (long) UpgradePool.count(admission.spec(), upgrade) * count;
                int inherited = level * count;
                if (importedCount > UpgradePool.MAX_HELD - held(expected, upgrade)) return "mcpl.error.pool_full";
                int imported = (int) importedCount;
                int remaining = withdrawable(expected, upgrade) + imported - inherited;
                var pending = updated.get(upgrade);
                if (eligible && pending != null && MekDevices.empoweredPrerequisite(upgrade) == null && pending.count() == eligible(upgrade)) {
                    pending = new UpgradeTarget(upgrade, pending.count() + count, pending.level());
                    updated.put(upgrade, pending);
                }
                long required = pending == null ? 0 : Math.max(0, pending.required() - allocated(expected, upgrade) - inherited);
                if (remaining < required) return "mcpl.error.install_upgrade_shortage";
                if (imported != inherited) stockChanges.put(upgrade, imported - inherited);
            }
            Group destination = find(target);
            if (destination == null && (groups.size() >= MAX_GROUPS || nextId == Integer.MAX_VALUE)) return "mcpl.error.limit";
            long capacity = Math.addExact(capacity(), Math.multiplyExact(expected.capacity(target), count));
            long moved = Math.multiplyExact(admission.energy(), count);
            if (!host.energyFits(capacity, moved)) return "mcpl.error.energy";
            stockChanges.forEach((kind, change) -> upgrades.change(expected, kind, change));
            allocations.putAll(updated);
            host.battery.setCapacity(capacity);
            host.battery.add(moved, false);
            add(target, count, destination);
            host.setChanged();
            return "mcpl.ok.installed";
        } catch (ArithmeticException e) {
            return "mcpl.error.limit";
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    private int uniformLevel(Upgrade upgrade) {
        int level = -1;
        for (Group group : groups()) {
            if (!nodeDevice.supports(group.spec().tier(), upgrade) || !MekDevices.eligibleForEmpowered(group.spec(), upgrade)) continue;
            int current = UpgradePool.count(group.spec(), upgrade);
            if (current == 0 || (level >= 0 && current != level)) return 0;
            level = current;
        }
        return Math.max(0, level);
    }

    String forceStack(Type type, int tier, int count, Consumer<ItemStack> receive) {
        return forceStack(type, tier, count, false, receive);
    }

    String forceStack(Type type, int tier, int count, boolean half, Consumer<ItemStack> receive) {
        return forceStack(type, tier, count, half, receive, ignored -> {});
    }

    String forceStack(Type type, int tier, int count, boolean half, Consumer<ItemStack> receive, Consumer<Component> explain) {
        return forceStack(type, tier, count, half, receive, explain, null);
    }

    String forceStack(Type type, int tier, int count, boolean half, Consumer<ItemStack> receive, Consumer<Component> explain,
          @Nullable ItemPlan backpack) {
        if (pendingFactoryConversion()) return "mcpl.error.maintenance";
        if (!accepts(type)) return "mcpl.error.node_machine";
        List<Group> candidates = groups.values().stream().filter(group -> group.spec().tier() == tier).toList();
        if (count <= 0 || count != candidates.stream().mapToInt(Group::count).sum()) return "mcpl.error.selection";
        ItemStack stack = new ItemStack(type.item(tier));
        int take;
        if (backpack == null) {
            take = Math.min(half ? Math.ceilDiv(count, 2) : count, stack.getMaxStackSize());
        } else {
            take = backpack.giveUpTo(stack, count);
            if (take == 0) return "mcpl.error.backpack";
        }
        long capacity = capacity();
        var removals = new LinkedHashMap<Group, Integer>();
        int remaining = take;
        // Take idle equipment first and keep active lanes that still fit.
        for (Group group : candidates) {
            int removed = Math.min(remaining, group.idle());
            if (removed > 0) removals.put(group, removed);
            remaining -= removed;
        }
        for (Group group : candidates) {
            if (remaining == 0) break;
            int removed = Math.min(remaining, group.count() - removals.getOrDefault(group, 0));
            if (removed > 0) removals.merge(group, removed, Integer::sum);
            remaining -= removed;
        }
        for (var removal : removals.entrySet()) capacity -= type.capacity(removal.getKey().spec()) * removal.getValue();
        if (removals.entrySet().stream().anyMatch(removal -> removal.getValue() > removal.getKey().idle()
              && !ChemicalDisposal.canDiscard(removal.getKey().batch))) {
            return "mcpl.error.protected_material";
        }
        var capacities = host.graph.deviceTankCapacities(this, removals);
        var refunds = new LinkedHashMap<Tank, Long>();
        var released = new LinkedHashMap<Tank, Long>();
        removals.forEach((group, removed) -> {
            if (group.batch == null) return;
            int cancelled = group.batch.unfinishedBeyond(group.operationsFor(group.count() - removed));
            if (cancelled == 0) return;
            group.batch.process().inputs().forEach((tank, units) -> refunds.merge(tank, units * cancelled, Long::sum));
            group.batch.process().outputs().forEach((tank, units) -> released.merge(tank, units * cancelled, Long::sum));
        });
        refunds.keySet().forEach(tank -> capacities.putIfAbsent(tank, tank.capacity()));
        for (var entry : capacities.entrySet()) {
            var tank = entry.getKey();
            long refund = refunds.getOrDefault(tank, 0L);
            long next = entry.getValue();
            long excess = tank.amount() + tank.reserved() - released.getOrDefault(tank, 0L) + refund - next;
            if (excess > 0 && (refund > 0 || next < tank.capacity())) {
                explain.accept(host.graph.bufferShortfall(tank, excess));
                return "mcpl.error.remove_buffer";
            }
        }
        host.discardEnergyAbove(capacity);
        host.battery.setCapacity(capacity);
        removals.forEach((group, removed) -> {
            if (group.batch != null) {
                group.batch.limitParticipants(group.operationsFor(group.count() - removed));
                if (group.batch.finished()) group.batch = null;
            }
            MekDevices.counts(group.spec()).forEach((kind, level) -> upgrades.change(type, kind, level * removed));
            decrease(group, removed);
        });
        if (allocations.values().stream().anyMatch(target -> !validAllocation(target))) cancelAllocations();
        refunds.forEach((tank, amount) -> tank.insert(amount, false));
        if (backpack == null) receive.accept(stack.copyWithCount(take));
        else backpack.commit();
        host.setChanged();
        return "mcpl.ok.force_removed";
    }

    private boolean pendingFactoryConversion() {
        var installers = host.installersFor(this);
        return installers != null && installers.busy();
    }

    String convertFactoryGroups(Type type, List<FactoryInstallers.Target> plan, int from) {
        if (!accepts(type) || plan.isEmpty() || from < 0 || from >= type.tierCount() - 1) return "mcpl.error.selection";
        record Conversion(Group source, Spec destination, int count) {}
        var changes = new ArrayList<Conversion>();
        var newGroups = new HashSet<Spec>();
        int emptied = 0;
        try {
            long capacity = capacity();
            for (var entry : plan) {
                Group source = groups.get(entry.group());
                if (source == null || !source.spec().type().equals(type.key()) || source.spec().tier() != from
                      || entry.count() <= 0 || entry.count() > source.count()) {
                    return "mcpl.error.selection";
                }
                if (source.idle() < entry.count()) return "mcpl.ok.queued";
                Spec destination = source.spec().withTier(from + 1);
                if (!type.valid(destination)) return "mcpl.error.upgrades";
                if (find(destination) == null) newGroups.add(destination);
                if (entry.count() == source.count()) emptied++;
                capacity = Math.addExact(capacity, Math.multiplyExact(
                      type.capacity(destination) - type.capacity(source.spec()), entry.count()));
                changes.add(new Conversion(source, destination, entry.count()));
            }
            if (groups.size() - emptied + newGroups.size() > MAX_GROUPS || nextId > Integer.MAX_VALUE - newGroups.size()) {
                return "mcpl.error.limit";
            }
            if (!host.energyFits(capacity, 0)) return "mcpl.error.energy";
            for (var change : changes) decrease(change.source(), change.count());
            for (var change : changes) add(change.destination(), change.count(), find(change.destination()));
            host.battery.setCapacity(capacity);
            host.setChanged();
            return "mcpl.ok.factory_converted";
        } catch (ArithmeticException e) {
            return "mcpl.error.limit";
        }
    }

    void finishMaintenance() {
        if (returningUpgrades) {
            finishUpgradeReturn();
            return;
        }
        tryAllocations(true);
    }

    private Group find(Spec spec) {
        for (Group group : groups()) if (group.spec().equals(spec)) return group;
        return null;
    }

    private void add(Spec spec, int count, Group existing) {
        if (existing != null) existing.device.changeCount(count);
        else {
            int id = nextId++;
            groups.put(id, new Group(new DeviceGroup(id, spec, count)));
        }
    }

    private void decrease(Group group, int count) {
        group.device.changeCount(-count);
        if (group.count() == 0) groups.remove(group.id());
    }

    int count() { return groups.values().stream().mapToInt(Group::count).sum(); }

    int deviceSlotsUsed() {
        return groups.values().stream().mapToInt(group -> group.count() * MekDevices.deviceWeight(group.spec().tier())).sum();
    }

    long capacity() { return host.deviceCapacity(); }

    long addedCapacity() {
        long capacity = 0;
        for (Group group : groups()) {
            capacity = Math.addExact(capacity, Math.multiplyExact(MekDevices.type(group.spec().type()).capacity(group.spec()), group.count()));
        }
        return capacity;
    }

    CompoundTag save() {
        CompoundTag data = new CompoundTag();
        CompoundTag availableUpgrades = upgrades.save();
        if (!availableUpgrades.isEmpty()) data.put("upgrade_pool", availableUpgrades);
        CompoundTag targets = new CompoundTag();
        allocations.forEach((upgrade, target) -> {
            CompoundTag entry = new CompoundTag();
            entry.putInt("count", target.count());
            entry.putInt("level", target.level());
            targets.put(upgrade.getSerializedName(), entry);
        });
        if (!targets.isEmpty()) data.put("upgrade_plan", targets);
        if (returningUpgrades) data.putBoolean("return_upgrades", true);
        ListTag entries = new ListTag();
        for (Group group : groups()) {
            CompoundTag entry = writeSpec(group.spec());
            entry.putInt("id", group.id());
            entry.putInt("count", group.count());
            entries.add(entry);
        }
        data.put("groups", entries);
        data.putInt("next", nextId);
        return data;
    }

    void load(CompoundTag data) {
        if (data.contains("upgrade_pool") && !data.contains("upgrade_pool", Tag.TAG_COMPOUND)) {
            throw new IllegalArgumentException("Invalid upgrade pool data");
        }
        upgrades.load(data.getCompound("upgrade_pool"));
        var entries = data.getList("groups", Tag.TAG_COMPOUND);
        if (entries.size() > MAX_GROUPS) throw new IllegalArgumentException("Too many saved groups");
        groups.clear();
        int total = 0;
        int highest = 0;
        for (Tag element : entries) {
            CompoundTag tag = (CompoundTag) element;
            Spec spec = readSpec(tag);
            int id = tag.getInt("id");
            int count = tag.getInt("count");
            total = Math.addExact(total, count);
            if (!MekDevices.type(spec.type()).valid(spec) || !accepts(MekDevices.type(spec.type()))
                  || MekDevices.counts(spec).values().stream().anyMatch(level -> (long) level * count > UpgradePool.MAX_HELD)
                  || total > McplConfig.HARD_NODE_DEVICE_LIMIT || groups.putIfAbsent(id, new Group(new DeviceGroup(id, spec, count))) != null) {
                throw new IllegalArgumentException("Invalid saved group");
            }
            highest = Math.max(highest, id);
        }
        nextId = Math.max(Math.addExact(highest, 1), data.getInt("next"));
        allocations.clear();
        returningUpgrades = data.getBoolean("return_upgrades");
        if (data.contains("upgrade_plan") && !data.contains("upgrade_plan", Tag.TAG_COMPOUND)) {
            throw new IllegalArgumentException("Invalid upgrade targets");
        }
        CompoundTag targets = data.getCompound("upgrade_plan");
        for (Upgrade upgrade : Upgrade.values()) {
            String key = upgrade.getSerializedName();
            if (!targets.contains(key)) continue;
            CompoundTag entry = targets.getCompound(key);
            var target = new UpgradeTarget(upgrade, entry.getInt("count"), entry.getInt("level"));
            if (!entry.contains("count", Tag.TAG_INT) || !entry.contains("level", Tag.TAG_INT) || !validAllocation(target)) {
                throw new IllegalArgumentException("Invalid upgrade target");
            }
            allocations.put(upgrade, target);
        }
        if (targets.size() != allocations.size()) throw new IllegalArgumentException("Invalid upgrade target kind");
        if (returningUpgrades && !allocations.isEmpty()) throw new IllegalArgumentException("Conflicting upgrade maintenance");
        for (Type type : NODE_TYPES) {
            for (Upgrade upgrade : Upgrade.values()) {
                if (held(type, upgrade) > UpgradePool.MAX_HELD) throw new IllegalArgumentException("Upgrade inventory exceeds capacity");
            }
        }
    }

    static CompoundTag writeSpec(Spec spec) {
        CompoundTag tag = new CompoundTag();
        tag.putString("type", spec.type());
        tag.putInt("speed", spec.speed());
        tag.putInt("energy", spec.energy());
        if (spec.chemical() != 0) tag.putInt("chemical", spec.chemical());
        if (spec.stack() != 0) tag.putInt("stack", spec.stack());
        if (spec.membrane()) tag.putBoolean("membrane", true);
        if (spec.empoweredSpeed() != 0) tag.putInt("empowered_speed", spec.empoweredSpeed());
        if (spec.empoweredEnergy() != 0) tag.putInt("empowered_energy", spec.empoweredEnergy());
        tag.putBoolean("filter", spec.filter());
        tag.putBoolean("quiet", spec.muffling());
        if (spec.tier() != 0) tag.putInt("tier", spec.tier());
        return tag;
    }

    static Spec readSpec(CompoundTag tag) {
        return new Spec(tag.getString("type"), tag.getInt("speed"), tag.getInt("energy"),
              tag.getBoolean("filter"), tag.getBoolean("quiet"), tag.getInt("tier"), tag.getInt("chemical"), tag.getInt("stack"),
              tag.getBoolean("membrane"), tag.getInt("empowered_speed"), tag.getInt("empowered_energy"));
    }
}
