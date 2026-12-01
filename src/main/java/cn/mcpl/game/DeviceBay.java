package cn.mcpl.game;

import cn.mcpl.core.Batch;
import cn.mcpl.core.DeviceGroup;
import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.integration.MekDevices;
import cn.mcpl.integration.MekDevices.Type;
import java.util.Collection;
import java.util.TreeMap;
import mekanism.api.Upgrade;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.neoforged.neoforge.items.ItemStackHandler;

final class DeviceBay {
    static final int INPUTS = 18;
    static final int SLOTS = 27;
    static final int MAX_GROUPS = 32;
    static final int MAX_DEVICES = 256;
    final ItemStackHandler items;
    final TreeMap<Integer, Group> groups = new TreeMap<>();
    private final LineBlockEntity host;
    private int nextId = 1;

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
        };
    }

    Collection<Group> groups() { return groups.values(); }

    String install(int slot, int count, int targetId) {
        if (slot < 0 || slot >= INPUTS || count <= 0) return "mcpl.error.selection";
        ItemPlan plan = new ItemPlan(items);
        try {
            var admission = MekDevices.read(plan.stack(slot));
            if (admission.type() == Type.HEATER) return "mcpl.error.heater";
            Group chosen = groups.get(targetId);
            if (targetId != 0 && chosen == null) return "mcpl.error.selection";
            Spec target = chosen == null ? admission.spec() : chosen.spec();
            if (admission.type() != MekDevices.type(target.type())) return "mcpl.error.machine";
            Group destination = find(target);
            if (!canAdd(count, destination)) return "mcpl.error.limit";
            if (!plan.take(slot, count)) return "mcpl.error.selection";
            String upgrades = settleUpgrades(plan, admission.spec(), target, count);
            if (upgrades != null) return upgrades;
            long capacity = Math.addExact(capacity(), Math.multiplyExact(admission.type().capacity(target), count));
            long moved = Math.multiplyExact(admission.energy(), count);
            if (!host.energyFits(capacity, moved)) return "mcpl.error.energy";
            host.battery.setCapacity(capacity);
            host.battery.add(moved, false);
            add(target, count, destination);
            plan.commit();
            host.setChanged();
            return "mcpl.ok.installed";
        } catch (ArithmeticException e) {
            return "mcpl.error.limit";
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    String remove(int id, int count) {
        Group group = groups.get(id);
        if (group == null || count <= 0 || group.count() < count) return "mcpl.error.selection";
        if (group.idle() < count) return "mcpl.error.busy";
        try {
            long capacity = capacity() - Math.multiplyExact(MekDevices.type(group.spec().type()).capacity(group.spec()), count);
            if (!host.energyFits(capacity, 0)) return "mcpl.error.energy";
            ItemPlan plan = new ItemPlan(items);
            if (!plan.give(MekDevices.make(group.spec(), 1), count)) return "mcpl.error.return";
            host.battery.setCapacity(capacity);
            decrease(group, count);
            plan.commit();
            host.setChanged();
            return "mcpl.ok.removed";
        } catch (ArithmeticException e) {
            return "mcpl.error.limit";
        }
    }

    String maintain(int id, int count, Spec target) {
        Group group = groups.get(id);
        if (group == null || count <= 0 || group.count() < count) return "mcpl.error.selection";
        if (group.idle() < count) return "mcpl.error.busy";
        Type type = MekDevices.type(group.spec().type());
        if (!type.valid(target)) return "mcpl.error.upgrades";
        if (group.spec().equals(target)) return "mcpl.ok.maintained";
        Group destination = find(target);
        if (destination == null && groups.size() >= MAX_GROUPS && group.count() != count) return "mcpl.error.limit";
        try {
            long difference = type.capacity(target) - type.capacity(group.spec());
            long capacity = Math.addExact(capacity(), Math.multiplyExact(difference, count));
            if (!host.energyFits(capacity, 0)) return "mcpl.error.energy";
            ItemPlan plan = new ItemPlan(items);
            String upgrades = settleUpgrades(plan, group.spec(), target, count);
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
        var oldCounts = MekDevices.counts(from);
        var newCounts = MekDevices.counts(to);
        for (Upgrade upgrade : Upgrade.values()) {
            int delta = (newCounts.getOrDefault(upgrade, 0) - oldCounts.getOrDefault(upgrade, 0)) * count;
            if (delta == 0) continue;
            var item = MekDevices.upgradeItems().get(upgrade);
            if (delta > 0 && !plan.takePlain(item, delta)) return "mcpl.error.upgrades";
            if (delta < 0 && !plan.give(new net.minecraft.world.item.ItemStack(item), -delta)) return "mcpl.error.return";
        }
        return null;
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

    void load(HolderLookup.Provider registries, CompoundTag data) {
        if (data.contains("items")) {
            CompoundTag inventory = data.getCompound("items");
            if (inventory.getInt("Size") != SLOTS) throw new IllegalArgumentException("Invalid item inventory size");
            items.deserializeNBT(registries, inventory);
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
