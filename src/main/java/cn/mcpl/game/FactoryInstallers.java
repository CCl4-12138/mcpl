package cn.mcpl.game;

import cn.mcpl.integration.MekDevices;
import cn.mcpl.integration.MekDevices.Type;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;

final class FactoryInstallers {
    record Target(int group, int count) {}

    private final LineBlockEntity host;
    private final DeviceBay devices;
    final Type type;
    private int from;
    private int stock;
    private List<Target> planned = List.of();
    private String status = "";

    FactoryInstallers(LineBlockEntity host, DeviceBay devices, Type type) {
        this.host = host;
        this.devices = devices;
        this.type = type;
    }

    int from() { return from; }
    int stock() { return stock; }
    boolean busy() { return !planned.isEmpty(); }
    String status() { return status; }
    int plannedCount() { return planned.stream().mapToInt(Target::count).sum(); }
    int free() { return stock - plannedCount(); }
    ItemStack freeStack() { return new ItemStack(MekDevices.factoryInstaller(from), free()); }

    boolean holds(DeviceBay.Group group) {
        return group.batch == null && planned.stream().anyMatch(entry -> entry.group() == group.id());
    }

    int deposit(ItemStack source) {
        for (int tier = 0; tier < 4; tier++) {
            var prototype = new ItemStack(MekDevices.factoryInstaller(tier));
            if (!ItemStack.isSameItemSameComponents(prototype, source) || stock != 0 && from != tier) continue;
            int count = Math.min(source.getCount(), prototype.getMaxStackSize() - stock);
            if (count > 0) {
                from = tier;
                stock += count;
                host.setChanged();
            }
            return count;
        }
        return 0;
    }

    void withdraw(int count) {
        if (count <= 0 || count > free()) throw new IllegalArgumentException("Invalid installer withdrawal");
        stock -= count;
        host.setChanged();
    }

    List<Target> candidates() {
        var result = new ArrayList<Target>();
        for (var group : devices.groups()) {
            if (group.spec().tier() == from) result.add(new Target(group.id(), group.count()));
        }
        return result;
    }

    int previewToken() {
        return 31 * (31 * (31 * from + stock) + candidates().hashCode()) + (busy() ? 1 : 0);
    }

    String request(int count, int token) {
        if (busy() || devices.hasMaintenance() || devices.allocation(type) != null) return "mcpl.error.maintenance";
        if (count <= 0 || count > stock || token != previewToken()) return "mcpl.error.pilot_preview";
        var selected = new ArrayList<Target>();
        int remaining = count;
        for (var entry : candidates()) {
            int picked = Math.min(entry.count(), remaining);
            selected.add(new Target(entry.group(), picked));
            remaining -= picked;
            if (remaining == 0) break;
        }
        if (remaining != 0) return "mcpl.error.pilot_preview";
        planned = List.copyOf(selected);
        host.setChanged();
        finish();
        return status;
    }

    boolean cancel() {
        if (!busy()) return false;
        planned = List.of();
        status = "";
        host.setChanged();
        return true;
    }

    void finish() {
        if (!busy()) return;
        status = devices.convertFactoryGroups(type, planned, from);
        if (status.equals("mcpl.ok.factory_converted")) {
            stock -= plannedCount();
            planned = List.of();
            host.setChanged();
        }
    }

    CompoundTag save() {
        CompoundTag data = new CompoundTag();
        data.putInt("source_tier", from);
        data.putInt("stock", stock);
        ListTag targets = new ListTag();
        for (Target target : planned) {
            CompoundTag entry = new CompoundTag();
            entry.putInt("group", target.group());
            entry.putInt("count", target.count());
            targets.add(entry);
        }
        data.put("targets", targets);
        return data;
    }

    void load(CompoundTag data) {
        from = data.getInt("source_tier");
        stock = data.getInt("stock");
        if (from < 0 || from > 3 || stock < 0 || stock > new ItemStack(MekDevices.factoryInstaller(from)).getMaxStackSize()) {
            throw new IllegalArgumentException("Invalid saved installer stack");
        }
        var targets = new ArrayList<Target>();
        var seen = new HashSet<Integer>();
        for (Tag raw : data.getList("targets", Tag.TAG_COMPOUND)) {
            CompoundTag entry = (CompoundTag) raw;
            var target = new Target(entry.getInt("group"), entry.getInt("count"));
            var group = devices.groups.get(target.group());
            if (!seen.add(target.group()) || group == null || group.spec().tier() != from
                  || target.count() <= 0 || target.count() > group.count()) {
                throw new IllegalArgumentException("Invalid saved factory conversion target");
            }
            targets.add(target);
        }
        planned = List.copyOf(targets);
        if (plannedCount() > stock || busy() && (devices.hasMaintenance() || devices.allocation(type) != null)) {
            throw new IllegalArgumentException("Invalid saved factory conversion reservation");
        }
        status = busy() ? "mcpl.ok.queued" : "";
    }
}
