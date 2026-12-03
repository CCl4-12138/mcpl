package cn.mcpl.game;

import cn.mcpl.McplMod;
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
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.items.ItemStackHandler;

final class DeviceBay {
    static final int INPUTS = 18;
    static final int SLOTS = 27;
    static final int MAX_GROUPS = 32;
    static final int MAX_DEVICES = 256;
    static final List<Type> NODE_TYPES = java.util.Arrays.stream(GraphDefinition.Machine.values()).map(GraphDefinition.Machine::device)
          .filter(java.util.Objects::nonNull).toList();
    private static final int MAX_STACK_BYTES = 4_096;
    final ItemStackHandler items;
    final UpgradePool upgrades = new UpgradePool();
    private final EnumMap<Type, Allocation> allocations = new EnumMap<>(Type.class);
    final TreeMap<Integer, Group> groups = new TreeMap<>();
    private final LineBlockEntity host;
    private final Type nodeDevice;
    private int nextId = 1;
    private Pending pending;
    private String maintenanceStatus = "";

    private record Pending(int group, int count, Spec target) {}
    record Allocation(int group, int count, Upgrade upgrade, int level) {
        private static final int ALL_TIERS = Integer.MIN_VALUE;

        boolean bulk() { return group < 0; }
        boolean wholeNode() { return group == ALL_TIERS; }
        int tier() { return ~group; }
        boolean includesTier(int tier) { return wholeNode() || tier == tier(); }
    }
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

    DeviceBay(LineBlockEntity host) {
        this(host, null);
    }

    DeviceBay(LineBlockEntity host, Type nodeDevice) {
        this.host = host;
        this.nodeDevice = nodeDevice;
        items = new ItemStackHandler(SLOTS) {
            @Override protected void onContentsChanged(int slot) { host.setChanged(); }

            @Override public boolean isItemValid(int slot, ItemStack stack) {
                return slot < INPUTS && host.getLevel() != null && !McplMod.isController(stack)
                      && fitsStorage(stack, host.getLevel().registryAccess());
            }
        };
    }

    boolean accepts(Type type) { return nodeDevice == null ? host.accepts(type) : nodeDevice == type; }

    static boolean fitsStorage(ItemStack stack, HolderLookup.Provider registries) {
        return stack.isEmpty() || stack.saveOptional(registries).sizeInBytes() <= MAX_STACK_BYTES;
    }

    Collection<Group> groups() { return groups.values(); }
    int allocated(Type type, Upgrade upgrade) {
        int total = 0;
        for (Group group : groups()) {
            if (group.spec().type().equals(type.key())) total += UpgradePool.count(group.spec(), upgrade) * group.count();
        }
        return total;
    }

    int prepaid(Type type, Upgrade upgrade) {
        if (pending == null || pending.target() == null) return 0;
        Group group = groups.get(pending.group());
        return group.spec().type().equals(type.key())
              ? Math.max(0, UpgradePool.delta(group.spec(), pending.target(), upgrade, pending.count())) : 0;
    }
    int held(Type type, Upgrade upgrade) {
        return allocated(type, upgrade) + prepaid(type, upgrade) + upgrades.available(type, upgrade);
    }

    Allocation allocation(Type type) { return allocations.get(type); }

    private int required(Type type, Allocation target) {
        if (target.bulk()) return Math.max(0, bulkUpgradeDelta(type, target));
        Group group = groups.get(target.group());
        if (group == null) return 0;
        return Math.max(0, (target.level() - UpgradePool.count(group.spec(), target.upgrade())) * target.count());
    }

    int missing(Type type) {
        Allocation target = allocations.get(type);
        return target == null ? 0 : Math.max(0, required(type, target) - upgrades.available(type, target.upgrade()));
    }

    int reserved(Type type, Upgrade upgrade) {
        Allocation target = allocations.get(type);
        if (target == null || target.upgrade() != upgrade || missing(type) > 0) return 0;
        return required(type, target);
    }

    int withdrawable(Type type, Upgrade upgrade) {
        return upgrades.available(type, upgrade) - reserved(type, upgrade);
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

    String planAllocation(int id, int count, Upgrade upgrade, int level) {
        if (hasMaintenance() || pendingFactoryConversion()) return "mcpl.error.maintenance";
        Group group = groups.get(id);
        if (group == null) return "mcpl.error.selection";
        Type type = MekDevices.type(group.spec().type());
        Allocation target = new Allocation(id, count, upgrade, level);
        if (!validAllocation(type, target)) return "mcpl.error.selection";
        allocations.put(type, target);
        host.setChanged();
        return tryAllocation(type, target);
    }

    String planTierAllocation(Type type, int tier, int count, Upgrade upgrade, int level) {
        if (tier < 0 || tier > 4) return "mcpl.error.selection";
        return planBulkAllocation(type, new Allocation(~tier, count, upgrade, level));
    }

    String planNodeAllocation(Type type, int count, Upgrade upgrade, int level) {
        return planBulkAllocation(type, new Allocation(Allocation.ALL_TIERS, count, upgrade, level));
    }

    private String planBulkAllocation(Type type, Allocation target) {
        if (hasMaintenance() || pendingFactoryConversion()) return "mcpl.error.maintenance";
        if (!validAllocation(type, target)) return "mcpl.error.selection";
        allocations.put(type, target);
        host.setChanged();
        return tryAllocation(type, target);
    }

    boolean cancelAllocation(Type type) {
        if (allocations.remove(type) == null) return false;
        host.setChanged();
        return true;
    }

    private boolean validAllocation(Type type, Allocation target) {
        if (!type.supports(target.upgrade()) || target.level() < 0 || target.level() > MekDevices.upgradeLimit(target.upgrade())) return false;
        if (target.bulk()) {
            int total = allocationGroups(type, target).stream().mapToInt(Group::count).sum();
            return total > 0 && target.count() >= 0 && target.count() <= total;
        }
        Group group = groups.get(target.group());
        return group != null && type.key().equals(group.spec().type()) && target.count() > 0 && target.count() <= group.count();
    }

    String allocationStatus(Type type) {
        Allocation target = allocations.get(type);
        if (target == null) return "";
        if (!validAllocation(type, target)) return "mcpl.error.selection";
        if (missing(type) > 0) return "mcpl.error.pool_shortage";
        if (target.bulk()) return applyBulkAllocation(type, target, false);
        Group group = groups.get(target.group());
        if (group.idle() < target.count()) return "mcpl.ok.queued";
        return allocationCapacityStatus(type, group, target);
    }

    private String allocationCapacityStatus(Type type, Group group, Allocation target) {
        Spec spec = MekDevices.withUpgrade(group.spec(), target.upgrade(), target.level());
        if (find(spec) == null && groups.size() >= MAX_GROUPS && target.count() != group.count()) return "mcpl.error.limit";
        try {
            long nextCapacity = allocationCapacity(type, group, spec, target.count());
            return host.energyFits(nextCapacity, 0) ? "" : "mcpl.error.energy";
        } catch (ArithmeticException e) {
            return "mcpl.error.limit";
        }
    }

    private long allocationCapacity(Type type, Group source, Spec target, int count) {
        return Math.addExact(capacity(), Math.multiplyExact(type.capacity(target) - type.capacity(source.spec()), count));
    }

    private String tryAllocation(Type type, Allocation target) {
        if (!validAllocation(type, target)) {
            cancelAllocation(type);
            return "mcpl.error.selection";
        }
        if (target.bulk()) {
            if (missing(type) > 0) return "mcpl.error.pool_shortage";
            String status = applyBulkAllocation(type, target, true);
            if (!status.isEmpty()) return status;
            cancelAllocation(type);
            return "mcpl.ok.maintained";
        }
        String status = allocationStatus(type);
        if (!status.isEmpty()) return status;
        Group group = groups.get(target.group());
        Spec spec = MekDevices.withUpgrade(group.spec(), target.upgrade(), target.level());
        if (!spec.equals(group.spec())) {
            long capacity = allocationCapacity(type, group, spec, target.count());
            Group destination = find(spec);
            int delta = UpgradePool.delta(group.spec(), spec, target.upgrade(), target.count());
            upgrades.change(type, target.upgrade(), -delta);
            host.battery.setCapacity(capacity);
            decrease(group, target.count());
            add(spec, target.count(), destination);
        }
        cancelAllocation(type);
        return "mcpl.ok.maintained";
    }

    private List<Group> tierGroups(Type type, int tier) {
        return groups.values().stream().filter(group -> type.key().equals(group.spec().type()) && group.spec().tier() == tier).toList();
    }

    private List<Group> allocationGroups(Type type, Allocation target) {
        return groups.values().stream().filter(group -> type.key().equals(group.spec().type())
              && target.includesTier(group.spec().tier())).toList();
    }

    private int bulkUpgradeDelta(Type type, Allocation target) {
        int active = 0;
        for (Group group : allocationGroups(type, target)) active += UpgradePool.count(group.spec(), target.upgrade()) * group.count();
        return target.level() * target.count() - active;
    }

    private String applyBulkAllocation(Type type, Allocation target, boolean apply) {
        var ordered = new ArrayList<>(allocationGroups(type, target));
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
            if (!host.energyFits(capacity, 0)) return "mcpl.error.energy";
            if (apply) {
                upgrades.change(type, upgrade, -bulkUpgradeDelta(type, target));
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

    boolean hasMaintenance() { return pending != null; }

    boolean waitingForMaintenance(Group group) {
        if (group.batch != null) return false;
        if (pending != null) return pending.group() == group.id();
        Type type = MekDevices.type(group.spec().type());
        int tier = group.spec().tier();
        Allocation target = allocation(type);
        return target != null && target.bulk() && target.includesTier(tier) && allocationStatus(type).equals("mcpl.ok.queued");
    }
    String maintenanceStatus() { return maintenanceStatus; }

    String install(int slot, int count, int targetId, Type expected) {
        if (hasMaintenance()) return "mcpl.error.maintenance";
        if (slot < 0 || slot >= INPUTS || count <= 0) return "mcpl.error.selection";
        ItemPlan plan = new ItemPlan(items);
        ItemStack source = plan.stack(slot).copy();
        if (!plan.take(slot, count)) return "mcpl.error.selection";
        return install(source, count, targetId, expected, plan);
    }

    String installDirect(ItemStack source, int count, Type expected) {
        if (hasMaintenance()) return "mcpl.error.maintenance";
        if (count <= 0 || count > source.getCount()) return "mcpl.error.selection";
        return install(source, count, 0, expected, null);
    }

    String installShared(ItemStack source, int count, Type expected) {
        if (hasMaintenance()) return "mcpl.error.maintenance";
        if (!accepts(expected)) return "mcpl.error.node_machine";
        if (count <= 0 || count > source.getCount()) return "mcpl.error.selection";
        try {
            var admission = MekDevices.read(source);
            if (admission.type() != expected) return "mcpl.error.node_machine";
            Spec target = expected.spec(0, 0, false, false).withTier(admission.spec().tier());
            Group destination = find(target);
            if (!canAdd(count, destination)) return "mcpl.error.limit";
            var imported = MekDevices.counts(admission.spec());
            for (var entry : imported.entrySet()) {
                if (entry.getValue() * count > UpgradePool.MAX_HELD - held(expected, entry.getKey())) return "mcpl.error.pool_full";
            }
            long capacity = Math.addExact(capacity(), Math.multiplyExact(expected.capacity(target), count));
            long moved = Math.multiplyExact(admission.energy(), count);
            if (!host.energyFits(capacity, moved)) return "mcpl.error.energy";
            imported.forEach((kind, level) -> upgrades.change(expected, kind, level * count));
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

    private String install(ItemStack source, int count, int targetId, Type expected, ItemPlan plan) {
        try {
            var admission = MekDevices.read(source);
            if (admission.type() == Type.HEATER) return "mcpl.error.heater";
            if (admission.type() != expected) return "mcpl.error.node_machine";
            Group chosen = groups.get(targetId);
            if (targetId != 0 && chosen == null) return "mcpl.error.selection";
            Spec target = chosen == null ? admission.spec() : chosen.spec();
            if (admission.type() != MekDevices.type(target.type())) return "mcpl.error.machine";
            Group destination = find(target);
            if (!canAdd(count, destination)) return "mcpl.error.limit";
            if (plan != null) {
                String upgrades = settleUpgrades(plan, admission.spec(), target, count);
                if (upgrades != null) return upgrades;
            }
            long capacity = Math.addExact(capacity(), Math.multiplyExact(admission.type().capacity(target), count));
            long moved = Math.multiplyExact(admission.energy(), count);
            if (!host.energyFits(capacity, moved)) return "mcpl.error.energy";
            host.battery.setCapacity(capacity);
            host.battery.add(moved, false);
            add(target, count, destination);
            if (plan != null) plan.commit();
            host.setChanged();
            return "mcpl.ok.installed";
        } catch (ArithmeticException e) {
            return "mcpl.error.limit";
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    String remove(int id, int count) {
        return requestRemoval(id, count, null);
    }

    String removeToCursor(int id, Consumer<ItemStack> receive) {
        return requestRemoval(id, 1, receive);
    }

    String forceStack(Type type, int tier, int count, Consumer<ItemStack> receive) {
        if (pendingFactoryConversion()) return "mcpl.error.maintenance";
        List<Group> candidates = tierGroups(type, tier);
        if (count <= 0 || count != candidates.stream().mapToInt(Group::count).sum()) return "mcpl.error.selection";
        if (pending != null && (pending.target() != null || !candidates.contains(groups.get(pending.group())))) {
            return "mcpl.error.maintenance";
        }
        if (candidates.stream().anyMatch(group -> !ChemicalDisposal.canDiscard(group.batch))) {
            return "mcpl.error.protected_material";
        }
        ItemStack stack = new ItemStack(type.item(tier));
        stack.setCount(Math.min(count, stack.getMaxStackSize()));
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
        pending = null;
        maintenanceStatus = "";
        receive.accept(stack);
        host.setChanged();
        return "mcpl.ok.force_removed";
    }

    private String requestRemoval(int id, int count, Consumer<ItemStack> receive) {
        if (hasMaintenance() || pendingFactoryConversion()) return "mcpl.error.maintenance";
        Group group = groups.get(id);
        if (group == null || count <= 0 || group.count() < count) return "mcpl.error.selection";
        if (group.idle() < count) return queue(group, count, null);
        return removeReady(group, count, receive);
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
                    return "mcpl.error.pilot_preview";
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

    private String removeReady(Group group, int count, Consumer<ItemStack> receive) {
        try {
            long capacity = capacity() - Math.multiplyExact(MekDevices.type(group.spec().type()).capacity(group.spec()), count);
            Type type = MekDevices.type(group.spec().type());
            ItemStack stack = new ItemStack(type.item(group.spec().tier()));
            ItemPlan plan = receive == null ? new ItemPlan(items) : null;
            if (plan != null && !plan.give(stack, count)) return "mcpl.error.return";
            host.discardEnergyAbove(capacity);
            host.battery.setCapacity(capacity);
            MekDevices.counts(group.spec()).forEach((kind, level) -> upgrades.change(type, kind, level * count));
            decrease(group, count);
            Allocation target = allocation(type);
            if (target != null && !validAllocation(type, target)) cancelAllocation(type);
            if (plan != null) plan.commit();
            else receive.accept(stack);
            host.setChanged();
            return "mcpl.ok.removed";
        } catch (ArithmeticException e) {
            return "mcpl.error.limit";
        }
    }

    String maintain(int id, int count, Spec target) {
        if (hasMaintenance()) return "mcpl.error.maintenance";
        Group group = groups.get(id);
        if (group == null || count <= 0 || group.count() < count) return "mcpl.error.selection";
        Type type = MekDevices.type(group.spec().type());
        if (!type.valid(target)) return "mcpl.error.upgrades";
        if (group.spec().equals(target)) return "mcpl.ok.maintained";
        if (group.idle() < count) return queue(group, count, target);
        return maintainReady(group, count, target, false);
    }

    private String maintainReady(Group group, int count, Spec target, boolean paid) {
        Type type = MekDevices.type(group.spec().type());
        Group destination = find(target);
        if (destination == null && groups.size() >= MAX_GROUPS && group.count() != count) return "mcpl.error.limit";
        try {
            long difference = type.capacity(target) - type.capacity(group.spec());
            long capacity = Math.addExact(capacity(), Math.multiplyExact(difference, count));
            if (!host.energyFits(capacity, 0)) return "mcpl.error.energy";
            ItemPlan plan = new ItemPlan(items);
            String upgrades = changeUpgrades(plan, group.spec(), target, count, !paid, true, false);
            if (upgrades != null) return upgrades;
            host.battery.setCapacity(capacity);
            decrease(group, count);
            add(target, count, destination);
            plan.commit();
            host.setChanged();
            return "mcpl.ok.maintained";
        } catch (ArithmeticException e) {
            return "mcpl.error.limit";
        }
    }

    private static String settleUpgrades(ItemPlan plan, Spec from, Spec to, int count) {
        return changeUpgrades(plan, from, to, count, true, true, false);
    }

    private static String changeUpgrades(ItemPlan plan, Spec from, Spec to, int count,
          boolean charge, boolean refundExcess, boolean refundPayment) {
        var oldCounts = MekDevices.counts(from);
        var newCounts = MekDevices.counts(to);
        for (Upgrade upgrade : Upgrade.values()) {
            int delta = (newCounts.getOrDefault(upgrade, 0) - oldCounts.getOrDefault(upgrade, 0)) * count;
            if (delta == 0) continue;
            var item = MekDevices.upgradeItems().get(upgrade);
            if (delta > 0 && charge && !plan.takePlain(item, delta)) return "mcpl.error.upgrades";
            if (delta > 0 && refundPayment && !plan.give(new net.minecraft.world.item.ItemStack(item), delta)) return "mcpl.error.return";
            if (delta < 0 && refundExcess && !plan.give(new net.minecraft.world.item.ItemStack(item), -delta)) return "mcpl.error.return";
        }
        return null;
    }

    private String queue(Group group, int count, Spec target) {
        ItemPlan preview = new ItemPlan(items);
        if (target == null) {
            if (!preview.give(new ItemStack(MekDevices.type(group.spec().type()).item(group.spec().tier())), count)) return "mcpl.error.return";
        } else {
            String result = changeUpgrades(preview, group.spec(), target, count, true, true, false);
            if (result != null) return result;
            ItemPlan cancel = new ItemPlan(items);
            result = changeUpgrades(cancel, group.spec(), target, count, false, false, true);
            if (result != null) return result;
            ItemPlan charge = new ItemPlan(items);
            result = changeUpgrades(charge, group.spec(), target, count, true, false, false);
            if (result != null) return result;
            charge.commit();
        }
        pending = new Pending(group.id(), count, target);
        maintenanceStatus = "mcpl.ok.queued";
        host.setChanged();
        return maintenanceStatus;
    }

    String cancelMaintenance() {
        if (pending == null) return "mcpl.error.selection";
        Group group = groups.get(pending.group());
        if (pending.target() != null) {
            ItemPlan plan = new ItemPlan(items);
            String result = changeUpgrades(plan, group.spec(), pending.target(), pending.count(), false, false, true);
            if (result != null) return result;
            plan.commit();
        }
        pending = null;
        maintenanceStatus = "";
        host.setChanged();
        return "mcpl.ok.cancelled";
    }

    void finishMaintenance() {
        if (pending == null) {
            for (Type type : NODE_TYPES) {
                Allocation target = allocations.get(type);
                if (target != null) tryAllocation(type, target);
            }
            return;
        }
        Group group = groups.get(pending.group());
        if (group.batch != null) return;
        maintenanceStatus = pending.target() == null ? removeReady(group, pending.count(), null)
              : maintainReady(group, pending.count(), pending.target(), true);
        if (maintenanceStatus.startsWith("mcpl.ok.")) {
            pending = null;
            host.setChanged();
        }
    }

    private Group find(Spec spec) {
        for (Group group : groups()) if (group.spec().equals(spec)) return group;
        return null;
    }

    private boolean canAdd(int count, Group destination) {
        return count <= MAX_DEVICES - host.deviceCount()
              && (destination != null || groups.size() < MAX_GROUPS);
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

    CompoundTag save(HolderLookup.Provider registries) {
        CompoundTag data = new CompoundTag();
        data.put("items", items.serializeNBT(registries));
        CompoundTag availableUpgrades = upgrades.save();
        if (!availableUpgrades.isEmpty()) data.put("upgrade_pool", availableUpgrades);
        CompoundTag targets = new CompoundTag();
        allocations.forEach((type, target) -> {
            CompoundTag entry = new CompoundTag();
            entry.putInt("group", target.group());
            entry.putInt("count", target.count());
            entry.putInt("upgrade", target.upgrade().ordinal());
            entry.putInt("level", target.level());
            targets.put(type.key(), entry);
        });
        if (!targets.isEmpty()) data.put("upgrade_targets", targets);
        ListTag entries = new ListTag();
        for (Group group : groups()) {
            CompoundTag entry = writeSpec(group.spec());
            entry.putInt("id", group.id());
            entry.putInt("count", group.count());
            entries.add(entry);
        }
        data.put("groups", entries);
        data.putInt("next", nextId);
        if (pending != null) {
            CompoundTag operation = new CompoundTag();
            operation.putInt("group", pending.group());
            operation.putInt("count", pending.count());
            if (pending.target() != null) operation.put("target", writeSpec(pending.target()));
            data.put("maintenance", operation);
        }
        return data;
    }

    void load(HolderLookup.Provider registries, CompoundTag data) {
        if (data.contains("upgrade_pool") && !data.contains("upgrade_pool", Tag.TAG_COMPOUND)) {
            throw new IllegalArgumentException("Invalid upgrade pool data");
        }
        upgrades.load(data.getCompound("upgrade_pool"));
        if (data.contains("items")) {
            CompoundTag inventory = data.getCompound("items");
            if (inventory.getInt("Size") != SLOTS) throw new IllegalArgumentException("Invalid item inventory size");
            items.deserializeNBT(registries, inventory);
            for (int slot = 0; slot < SLOTS; slot++) {
                ItemStack stack = items.getStackInSlot(slot);
                if (McplMod.isController(stack) || !fitsStorage(stack, registries) || stack.getCount() > stack.getMaxStackSize()) {
                    throw new IllegalArgumentException("Invalid staged item");
                }
            }
        }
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
                  || total > MAX_DEVICES || groups.putIfAbsent(id, new Group(new DeviceGroup(id, spec, count))) != null) {
                throw new IllegalArgumentException("Invalid saved group");
            }
            highest = Math.max(highest, id);
        }
        nextId = Math.max(Math.addExact(highest, 1), data.getInt("next"));
        pending = null;
        maintenanceStatus = "";
        if (data.contains("maintenance") && !data.getCompound("maintenance").getBoolean("local")) {
            CompoundTag operation = data.getCompound("maintenance");
            Group group = groups.get(operation.getInt("group"));
            int count = operation.getInt("count");
            Spec target = operation.contains("target") ? readSpec(operation.getCompound("target")) : null;
            if (group == null || count < 1 || count > group.count()
                  || target != null && !MekDevices.type(group.spec().type()).valid(target)) {
                throw new IllegalArgumentException("Invalid maintenance state");
            }
            pending = new Pending(group.id(), count, target);
            maintenanceStatus = "mcpl.ok.queued";
        }
        allocations.clear();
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
            var target = new Allocation(entry.getInt("group"), entry.getInt("count"), Upgrade.values()[kind], entry.getInt("level"));
            if (!validAllocation(type, target)) throw new IllegalArgumentException("Invalid upgrade target");
            allocations.put(type, target);
        }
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
