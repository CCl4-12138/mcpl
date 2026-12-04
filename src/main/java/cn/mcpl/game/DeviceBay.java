package cn.mcpl.game;

import cn.mcpl.core.Batch;
import cn.mcpl.core.DeviceGroup;
import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.integration.MekDevices;
import cn.mcpl.integration.MekDevices.Type;
import java.util.Collection;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.TreeMap;
import java.util.function.Consumer;
import mekanism.api.Upgrade;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;

final class DeviceBay {
    static final int MAX_GROUPS = 32;
    static final List<Type> NODE_TYPES = java.util.Arrays.stream(GraphDefinition.Machine.values()).map(GraphDefinition.Machine::device)
          .filter(java.util.Objects::nonNull).toList();
    final UpgradePool upgrades = new UpgradePool();
    private final EnumMap<Type, Allocation> allocations = new EnumMap<>(Type.class);
    final TreeMap<Integer, Group> groups = new TreeMap<>();
    private final LineBlockEntity host;
    private final Type nodeDevice;
    private int nextId = 1;
    private boolean returningUpgrades;

    record Allocation(int count, Upgrade upgrade, int level) {}
    private record Move(Group source, Spec destination, int count) {}

    static final class Group {
        final DeviceGroup device;
        Batch batch;

        Group(DeviceGroup device) { this.device = device; }
        int id() { return device.id(); }
        int count() { return device.count(); }
        int channels() { return MekDevices.type(spec().type()).channels(spec().tier()); }
        int idle() { return count() - (batch == null ? 0 : Math.ceilDiv(batch.participants(), channels())); }
        Spec spec() { return device.spec(); }
    }

    DeviceBay(LineBlockEntity host, Type nodeDevice) {
        this.host = host;
        this.nodeDevice = nodeDevice;
    }

    boolean accepts(Type type) { return nodeDevice == type; }

    int deviceSlotsRemaining() {
        return Math.min(host.deviceSlotsRemaining(), Math.max(0, McplConfig.nodeDeviceLimit() - count()));
    }

    String installLimit(int count) {
        if (count > host.deviceSlotsRemaining()) return "mcpl.error.device_limit";
        return count > Math.max(0, McplConfig.nodeDeviceLimit() - count()) ? "mcpl.error.node_device_limit" : "";
    }

    Collection<Group> groups() { return groups.values(); }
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

    Allocation allocation(Type type) { return allocations.get(type); }

    private int required(Type type, Allocation target) {
        return Math.max(0, allocationDelta(type, target));
    }

    private int allocationDelta(Type type, Allocation target) {
        return target.level() * target.count() - allocated(type, target.upgrade());
    }

    int missing(Type type) {
        Allocation target = allocations.get(type);
        return target == null ? 0 : Math.max(0, required(type, target) - upgrades.available(type, target.upgrade()));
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
        var target = new Allocation(count, upgrade, level);
        if (pendingFactoryConversion() || returningUpgrades) return "mcpl.error.maintenance";
        if (!validAllocation(type, target)) return "mcpl.error.selection";
        var pending = allocation(type);
        if (pending != null && pending.upgrade() != upgrade) return "mcpl.error.pool_pending";
        allocations.put(type, target);
        host.setChanged();
        return tryAllocation(type, target);
    }

    boolean cancelAllocation(Type type) {
        if (allocations.remove(type) == null) return false;
        host.setChanged();
        return true;
    }

    boolean upgradeMaintenancePending() { return returningUpgrades || allocation(nodeDevice) != null; }

    String returnUpgrades(boolean cancel) {
        if (cancel) {
            if (!returningUpgrades) return "mcpl.error.selection";
            returningUpgrades = false;
            host.setChanged();
            return "mcpl.ok.cancelled";
        }
        if (pendingFactoryConversion()) return "mcpl.error.maintenance";
        cancelAllocation(nodeDevice);
        returningUpgrades = true;
        host.setChanged();
        return finishUpgradeReturn();
    }

    boolean returningUpgrades() { return returningUpgrades; }

    private String finishUpgradeReturn() {
        var moves = new ArrayList<Move>();
        var departing = new LinkedHashMap<Group, Integer>();
        Spec clean = nodeDevice.spec(0, 0, false, false);
        for (Group group : groups()) {
            addMove(moves, departing, group, clean.withTier(group.spec().tier()), group.count());
        }
        String status = applyMoves(nodeDevice, moves, departing, true, true);
        // Only a running batch can make a return retryable.
        if (status.equals("mcpl.ok.queued")) return status;
        returningUpgrades = false;
        host.setChanged();
        return status.isEmpty() ? "mcpl.ok.upgrades_returned" : status;
    }

    private boolean validAllocation(Type type, Allocation target) {
        int machines = count();
        return accepts(type) && type.supports(target.upgrade()) && target.level() >= 0 && target.level() <= MekDevices.upgradeLimit(target.upgrade())
              && machines > 0 && target.count() >= 0 && target.count() <= machines;
    }

    String allocationStatus(Type type) {
        Allocation target = allocations.get(type);
        if (target == null) return "";
        if (!validAllocation(type, target)) return "mcpl.error.selection";
        if (missing(type) > 0) return "mcpl.error.pool_shortage";
        return applyBulkAllocation(type, target, false);
    }

    private String tryAllocation(Type type, Allocation target) {
        if (!validAllocation(type, target)) {
            cancelAllocation(type);
            return "mcpl.error.selection";
        }
        if (missing(type) > 0) return "mcpl.error.pool_shortage";
        String status = applyBulkAllocation(type, target, true);
        if (!status.isEmpty()) return status;
        cancelAllocation(type);
        return "mcpl.ok.maintained";
    }

    private String applyBulkAllocation(Type type, Allocation target, boolean apply) {
        var ordered = new ArrayList<>(groups());
        Upgrade upgrade = target.upgrade();
        int level = target.level();
        // Keep already matching machines in place before redistributing upgrades.
        ordered.sort(java.util.Comparator.comparingInt(group -> {
            int current = UpgradePool.count(group.spec(), upgrade);
            return current == level ? 0 : current > 0 ? 1 : 2;
        }));
        var moves = new ArrayList<Move>();
        var departing = new LinkedHashMap<Group, Integer>();
        int remaining = level == 0 ? 0 : target.count();
        for (Group group : ordered) {
            int selected = Math.min(remaining, group.count());
            remaining -= selected;
            addMove(moves, departing, group, MekDevices.withUpgrade(group.spec(), upgrade, level), selected);
            addMove(moves, departing, group, MekDevices.withUpgrade(group.spec(), upgrade, 0), group.count() - selected);
        }
        return applyMoves(type, moves, departing, apply, false);
    }

    private String applyMoves(Type type, List<Move> moves, LinkedHashMap<Group, Integer> departing,
          boolean apply, boolean returnAll) {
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
            for (var entry : departing.entrySet()) if (entry.getKey().idle() < entry.getValue()) return "mcpl.ok.queued";
            if (!returnAll && !host.energyFits(capacity, 0)) return "mcpl.error.energy";
            if (apply) {
                for (Upgrade upgrade : Upgrade.values()) {
                    if (!type.supports(upgrade)) continue;
                    int refund = 0;
                    for (Move move : moves) refund -= UpgradePool.delta(move.source().spec(), move.destination(), upgrade, move.count());
                    if (refund != 0) upgrades.change(type, upgrade, refund);
                }
                departing.forEach(this::decrease);
                for (Move move : moves) add(move.destination(), move.count(), find(move.destination()));
                if (returnAll) host.discardEnergyAbove(capacity);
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
        return returningUpgrades ? !MekDevices.counts(group.spec()).isEmpty() : allocationStatus(nodeDevice).equals("mcpl.ok.queued");
    }

    String installShared(ItemStack source, int count, Type expected) {
        if (!accepts(expected)) return "mcpl.error.node_machine";
        if (count <= 0 || count > source.getCount()) return "mcpl.error.selection";
        if (returningUpgrades) return "mcpl.error.maintenance";
        try {
            var admission = MekDevices.read(source);
            if (admission.type() != expected) return "mcpl.error.node_machine";
            Spec target = expected.spec(0, 0, false, false).withTier(admission.spec().tier());
            String limit = installLimit(count);
            if (!limit.isEmpty()) return limit;
            var pending = allocation(expected);
            if (pending != null && pending.count() == count()) {
                pending = new Allocation(pending.count() + count, pending.upgrade(), pending.level());
            }
            var stockChanges = new EnumMap<Upgrade, Integer>(Upgrade.class);
            for (Upgrade upgrade : Upgrade.values()) {
                if (!expected.supports(upgrade)) continue;
                int level = uniformLevel(upgrade);
                target = MekDevices.withUpgrade(target, upgrade, level);
                int imported = UpgradePool.count(admission.spec(), upgrade) * count;
                int inherited = level * count;
                if (imported > UpgradePool.MAX_HELD - held(expected, upgrade)) return "mcpl.error.pool_full";
                int remaining = withdrawable(expected, upgrade) + imported - inherited;
                int required = pending == null || pending.upgrade() != upgrade ? 0
                      : Math.max(0, pending.count() * pending.level() - allocated(expected, upgrade) - inherited);
                if (remaining < required) return "mcpl.error.install_upgrade_shortage";
                if (imported != inherited) stockChanges.put(upgrade, imported - inherited);
            }
            Group destination = find(target);
            if (destination == null && (groups.size() >= MAX_GROUPS || nextId == Integer.MAX_VALUE)) return "mcpl.error.limit";
            long capacity = Math.addExact(capacity(), Math.multiplyExact(expected.capacity(target), count));
            long moved = Math.multiplyExact(admission.energy(), count);
            if (!host.energyFits(capacity, moved)) return "mcpl.error.energy";
            stockChanges.forEach((kind, change) -> upgrades.change(expected, kind, change));
            if (pending != null) allocations.put(expected, pending);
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
        if (groups.isEmpty()) return 0;
        int level = UpgradePool.count(groups.firstEntry().getValue().spec(), upgrade);
        if (level == 0) return 0;
        for (Group group : groups()) {
            if (UpgradePool.count(group.spec(), upgrade) != level) return 0;
        }
        return level;
    }

    String forceStack(Type type, int tier, int count, Consumer<ItemStack> receive) {
        return forceStack(type, tier, count, false, receive);
    }

    String forceStack(Type type, int tier, int count, boolean half, Consumer<ItemStack> receive) {
        if (pendingFactoryConversion()) return "mcpl.error.maintenance";
        if (!accepts(type)) return "mcpl.error.node_machine";
        List<Group> candidates = groups.values().stream().filter(group -> group.spec().tier() == tier).toList();
        if (count <= 0 || count != candidates.stream().mapToInt(Group::count).sum()) return "mcpl.error.selection";
        ItemStack stack = new ItemStack(type.item(tier));
        stack.setCount(Math.min(half ? Math.ceilDiv(count, 2) : count, stack.getMaxStackSize()));
        long capacity = capacity();
        var removals = new LinkedHashMap<Group, Integer>();
        int remaining = stack.getCount();
        // When only one stack fits, take idle equipment first and keep active lanes that still fit.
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
        var previousCapacities = host.graph.deviceTankCapacities(this);
        host.discardEnergyAbove(capacity);
        host.battery.setCapacity(capacity);
        removals.forEach((group, removed) -> {
            if (group.batch != null) {
                group.batch.limitParticipants((group.count() - removed) * group.channels());
                if (group.batch.finished()) group.batch = null;
            }
            MekDevices.counts(group.spec()).forEach((kind, level) -> upgrades.change(type, kind, level * removed));
            decrease(group, removed);
        });
        Allocation target = allocation(type);
        if (target != null && !validAllocation(type, target)) cancelAllocation(type);
        previousCapacities.forEach((tank, previousCapacity) -> {
            if (tank.capacity() < previousCapacity) ChemicalDisposal.trimExcess(tank);
        });
        receive.accept(stack);
        host.setChanged();
        return "mcpl.ok.force_removed";
    }

    private boolean pendingFactoryConversion() {
        var installers = host.installersFor(this);
        return installers != null && installers.busy();
    }

    String convertFactoryGroups(Type type, List<FactoryInstallers.Target> plan, int from) {
        if (!type.supportsFactories() || !accepts(type) || plan.isEmpty() || from < 0 || from > 3) return "mcpl.error.selection";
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
                    return "mcpl.error.factory_preview";
                }
                if (source.idle() < entry.count()) return "mcpl.ok.queued";
                Spec destination = source.spec().withTier(from + 1);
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
        Allocation target = allocations.get(nodeDevice);
        if (target != null) tryAllocation(nodeDevice, target);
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

    long bufferCapacity(long perChannel) {
        long channels = groups.values().stream().mapToLong(group -> (long) group.count() * group.channels()).sum();
        return perChannel * Math.max(1, channels);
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
        allocations.forEach((type, target) -> {
            CompoundTag entry = new CompoundTag();
            entry.putInt("count", target.count());
            entry.putInt("upgrade", target.upgrade().ordinal());
            entry.putInt("level", target.level());
            targets.put(type.key(), entry);
        });
        if (!targets.isEmpty()) data.put("upgrade_targets", targets);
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
                  || total > McplConfig.HARD_NODE_DEVICE_LIMIT || groups.putIfAbsent(id, new Group(new DeviceGroup(id, spec, count))) != null) {
                throw new IllegalArgumentException("Invalid saved group");
            }
            highest = Math.max(highest, id);
        }
        nextId = Math.max(Math.addExact(highest, 1), data.getInt("next"));
        allocations.clear();
        returningUpgrades = data.getBoolean("return_upgrades");
        if (data.contains("upgrade_targets") && !data.contains("upgrade_targets", Tag.TAG_COMPOUND)) {
            throw new IllegalArgumentException("Invalid upgrade targets");
        }
        CompoundTag targets = data.getCompound("upgrade_targets");
        for (String key : targets.getAllKeys()) {
            Type type = MekDevices.type(key);
            CompoundTag entry = targets.getCompound(key);
            int kind = entry.getInt("upgrade");
            if (!NODE_TYPES.contains(type) || !entry.contains("upgrade", Tag.TAG_INT) || kind < 0 || kind >= Upgrade.values().length) {
                throw new IllegalArgumentException("Invalid upgrade target kind");
            }
            var target = new Allocation(entry.getInt("count"), Upgrade.values()[kind], entry.getInt("level"));
            if (!validAllocation(type, target)) throw new IllegalArgumentException("Invalid upgrade target");
            allocations.put(type, target);
        }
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
        tag.putBoolean("filter", spec.filter());
        tag.putBoolean("quiet", spec.muffling());
        if (spec.tier() != 0) tag.putInt("tier", spec.tier());
        return tag;
    }

    static Spec readSpec(CompoundTag tag) {
        return new Spec(tag.getString("type"), tag.getInt("speed"), tag.getInt("energy"),
              tag.getBoolean("filter"), tag.getBoolean("quiet"), tag.getInt("tier"), tag.getInt("chemical"));
    }
}
