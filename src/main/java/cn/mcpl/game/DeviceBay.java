package cn.mcpl.game;

import cn.mcpl.McplMod;
import cn.mcpl.core.Batch;
import cn.mcpl.core.DeviceGroup;
import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.integration.MekDevices;
import cn.mcpl.integration.MekDevices.Type;
import java.util.Collection;
import java.util.EnumMap;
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
    static final int NODE_RETURNS = 9;
    static final List<Type> NODE_TYPES = java.util.Arrays.stream(LineFlow.Node.values()).map(LineFlow.Node::device)
          .filter(java.util.Objects::nonNull).toList();
    private static final int MAX_STACK_BYTES = 4_096;
    final ItemStackHandler items;
    final UpgradePool upgrades = new UpgradePool();
    private final EnumMap<Type, ItemStackHandler> nodeReturns = new EnumMap<>(Type.class);
    final TreeMap<Integer, Group> groups = new TreeMap<>();
    private final LineBlockEntity host;
    private int nextId = 1;
    private Pending pending;
    private String maintenanceStatus = "";

    private record Pending(int group, int count, Spec target, boolean local) {}

    static final class Group {
        final DeviceGroup device;
        Batch batch;

        Group(DeviceGroup device) { this.device = device; }
        int id() { return device.id(); }
        int count() { return device.count(); }
        int idle() { return count() - (batch == null ? 0 : batch.participants()); }
        Spec spec() { return device.spec(); }
    }

    DeviceBay(LineBlockEntity host) {
        this.host = host;
        items = new ItemStackHandler(SLOTS) {
            @Override protected void onContentsChanged(int slot) { host.setChanged(); }

            @Override public boolean isItemValid(int slot, ItemStack stack) {
                return slot < INPUTS && host.getLevel() != null && !stack.is(McplMod.LINE_ITEM.get())
                      && fitsStorage(stack, host.getLevel().registryAccess());
            }
        };
        for (Type type : NODE_TYPES) nodeReturns.put(type, new ItemStackHandler(NODE_RETURNS) {
            @Override protected void onContentsChanged(int slot) { host.setChanged(); }
        });
    }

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
    boolean hasMaintenance() { return pending != null; }
    boolean waitingForMaintenance(Group group) { return pending != null && pending.group() == group.id() && group.batch == null; }
    String maintenanceStatus() { return maintenanceStatus; }

    String maintenanceNode() {
        Group group = pending != null && pending.local() ? groups.get(pending.group()) : null;
        return group == null ? "" : group.spec().type();
    }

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
        return remove(id, count, false);
    }

    String remove(int id, int count, boolean local) {
        return requestRemoval(id, count, local, null);
    }

    String removeToCursor(int id, Consumer<ItemStack> receive) {
        return requestRemoval(id, 1, true, receive);
    }

    private String requestRemoval(int id, int count, boolean local, Consumer<ItemStack> receive) {
        if (hasMaintenance()) return "mcpl.error.maintenance";
        Group group = groups.get(id);
        if (group == null || count <= 0 || group.count() < count) return "mcpl.error.selection";
        if (group.idle() < count) return queue(group, count, null, local);
        return removeReady(group, count, local, receive);
    }

    String forceRemove(int id, int count) {
        Group group = groups.get(id);
        if (group == null || count != group.count()) return "mcpl.error.selection";
        if (pending != null && (pending.group() != id || pending.target() != null)) return "mcpl.error.maintenance";
        if (!ChemicalDisposal.canDiscard(group.batch)) return "mcpl.error.protected_material";
        String result = removeReady(group, count, true, null);
        if (!result.equals("mcpl.ok.removed")) return result;
        if (group.batch != null) {
            group.batch.discard();
            group.batch = null;
        }
        pending = null;
        maintenanceStatus = "";
        return "mcpl.ok.force_removed";
    }

    ItemStackHandler returns(Type type) { return nodeReturns.get(type); }

    private ItemPlan returnsPlan(Group group, boolean local) {
        return local ? new ItemPlan(returns(MekDevices.type(group.spec().type())), 0) : new ItemPlan(items);
    }

    private String removeReady(Group group, int count, boolean local, Consumer<ItemStack> receive) {
        try {
            long capacity = capacity() - Math.multiplyExact(MekDevices.type(group.spec().type()).capacity(group.spec()), count);
            ItemStack stack = MekDevices.make(group.spec(), 1);
            ItemPlan plan = receive == null ? returnsPlan(group, local) : null;
            if (plan != null && !plan.give(stack, count)) return "mcpl.error.return";
            host.discardEnergyAbove(capacity);
            host.battery.setCapacity(capacity);
            decrease(group, count);
            if (plan != null) plan.commit();
            else receive.accept(stack);
            host.setChanged();
            return "mcpl.ok.removed";
        } catch (ArithmeticException e) {
            return "mcpl.error.limit";
        }
    }

    String maintain(int id, int count, Spec target) {
        return maintain(id, count, target, false);
    }

    // Node commands validate their payment source before calling this and consume it only on success.
    String maintain(int id, int count, Spec target, boolean local) {
        if (hasMaintenance()) return "mcpl.error.maintenance";
        Group group = groups.get(id);
        if (group == null || count <= 0 || group.count() < count) return "mcpl.error.selection";
        Type type = MekDevices.type(group.spec().type());
        if (!type.valid(target)) return "mcpl.error.upgrades";
        if (group.spec().equals(target)) return "mcpl.ok.maintained";
        if (group.idle() < count) return queue(group, count, target, local);
        return maintainReady(group, count, target, local, local);
    }

    private String maintainReady(Group group, int count, Spec target, boolean paid, boolean local) {
        Type type = MekDevices.type(group.spec().type());
        Group destination = find(target);
        if (destination == null && groups.size() >= MAX_GROUPS && group.count() != count) return "mcpl.error.limit";
        try {
            long difference = type.capacity(target) - type.capacity(group.spec());
            long capacity = Math.addExact(capacity(), Math.multiplyExact(difference, count));
            if (!host.energyFits(capacity, 0)) return "mcpl.error.energy";
            ItemPlan plan = returnsPlan(group, local);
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

    private String queue(Group group, int count, Spec target, boolean local) {
        ItemPlan preview = returnsPlan(group, local);
        if (target == null) {
            if (!preview.give(MekDevices.make(group.spec(), 1), count)) return "mcpl.error.return";
        } else {
            String result = changeUpgrades(preview, group.spec(), target, count, !local, true, false);
            if (result != null) return result;
            ItemPlan cancel = returnsPlan(group, local);
            result = changeUpgrades(cancel, group.spec(), target, count, false, false, true);
            if (result != null) return result;
            if (!local) {
                ItemPlan charge = new ItemPlan(items);
                result = changeUpgrades(charge, group.spec(), target, count, true, false, false);
                if (result != null) return result;
                charge.commit();
            }
        }
        pending = new Pending(group.id(), count, target, local);
        maintenanceStatus = "mcpl.ok.queued";
        host.setChanged();
        return maintenanceStatus;
    }

    String cancelMaintenance() {
        if (pending == null) return "mcpl.error.selection";
        Group group = groups.get(pending.group());
        if (pending.target() != null) {
            ItemPlan plan = returnsPlan(group, pending.local());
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
        if (pending == null) return;
        Group group = groups.get(pending.group());
        if (group.batch != null) return;
        maintenanceStatus = pending.target() == null ? removeReady(group, pending.count(), pending.local(), null)
              : maintainReady(group, pending.count(), pending.target(), true, pending.local());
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
        return count <= MAX_DEVICES - groups().stream().mapToInt(Group::count).sum()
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

    long capacity() {
        long capacity = LineBlockEntity.BASE_CAPACITY;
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
        CompoundTag returns = new CompoundTag();
        nodeReturns.forEach((type, handler) -> {
            CompoundTag saved = handler.serializeNBT(registries);
            if (!saved.getList("Items", Tag.TAG_COMPOUND).isEmpty()) returns.put(type.key(), saved);
        });
        if (!returns.isEmpty()) data.put("node_returns", returns);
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
            if (pending.local()) operation.putBoolean("local", true);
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
                if (stack.is(McplMod.LINE_ITEM.get()) || !fitsStorage(stack, registries) || stack.getCount() > stack.getMaxStackSize()) {
                    throw new IllegalArgumentException("Invalid staged item");
                }
            }
        }
        CompoundTag returns = data.getCompound("node_returns");
        for (Type type : NODE_TYPES) {
            var handler = nodeReturns.get(type);
            CompoundTag saved = returns.getCompound(type.key());
            if (returns.contains(type.key()) && saved.getInt("Size") != NODE_RETURNS) throw new IllegalArgumentException("Invalid node returns size");
            saved.putInt("Size", NODE_RETURNS);
            handler.deserializeNBT(registries, saved);
            for (int i = 0; i < NODE_RETURNS; i++) {
                ItemStack stack = handler.getStackInSlot(i);
                if (!stack.isEmpty() && ((!stack.is(type.item()) && !MekDevices.upgradeItems().containsValue(stack.getItem()))
                      || !fitsStorage(stack, registries) || stack.getCount() > stack.getMaxStackSize())) {
                    throw new IllegalArgumentException("Invalid node return item");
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
            if (!MekDevices.type(spec.type()).valid(spec) || MekDevices.type(spec.type()) == Type.HEATER
                  || total > MAX_DEVICES || groups.putIfAbsent(id, new Group(new DeviceGroup(id, spec, count))) != null) {
                throw new IllegalArgumentException("Invalid saved group");
            }
            highest = Math.max(highest, id);
        }
        nextId = Math.max(Math.addExact(highest, 1), data.getInt("next"));
        pending = null;
        if (data.contains("maintenance")) {
            CompoundTag operation = data.getCompound("maintenance");
            Group group = groups.get(operation.getInt("group"));
            int count = operation.getInt("count");
            Spec target = operation.contains("target") ? readSpec(operation.getCompound("target")) : null;
            if (group == null || count < 1 || count > group.count()
                  || target != null && !MekDevices.type(group.spec().type()).valid(target)) {
                throw new IllegalArgumentException("Invalid maintenance state");
            }
            pending = new Pending(group.id(), count, target, operation.getBoolean("local"));
            maintenanceStatus = "mcpl.ok.queued";
        }
    }

    static CompoundTag writeSpec(Spec spec) {
        CompoundTag tag = new CompoundTag();
        tag.putString("type", spec.type());
        tag.putInt("speed", spec.speed());
        tag.putInt("energy", spec.energy());
        tag.putBoolean("filter", spec.filter());
        tag.putBoolean("quiet", spec.muffling());
        return tag;
    }

    static Spec readSpec(CompoundTag tag) {
        return new Spec(tag.getString("type"), tag.getInt("speed"), tag.getInt("energy"),
              tag.getBoolean("filter"), tag.getBoolean("quiet"));
    }
}
