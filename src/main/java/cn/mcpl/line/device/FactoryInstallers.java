package cn.mcpl.line.device;

import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** 管理工厂等级安装器库存，预留设备组并推进整批工厂转级。 */
public final class FactoryInstallers {
    public static final int INSTALL_TICKS = SharedConstants.TICKS_PER_SECOND;
    /** 记录被预留的设备组及本批将升级的台数。 */
    record Target(int group, int count) {}

    private final Runnable changed;
    private final DeviceBay devices;
    private final Type type;
    private int from;
    private int stock;
    private List<Target> planned = List.of();
    private int progress;
    private String status = "";

    FactoryInstallers(Runnable changed, DeviceBay devices, Type type) {
        this.changed = changed;
        this.devices = devices;
        this.type = type;
    }

    public int from() { return from; }
    public int stock() { return stock; }
    public boolean busy() { return !planned.isEmpty(); }
    public String status() { return status; }
    public int progress() { return progress; }
    public int plannedCount() { return planned.stream().mapToInt(Target::count).sum(); }
    public int free() { return stock - plannedCount(); }
    public ItemStack withdrawalStack() {
        return new ItemStack(MekDevices.factoryInstaller(from), free() > 0 ? free() : stock);
    }

    public boolean holds(DeviceBay.Group group) {
        return group.batch() == null && planned.stream().anyMatch(entry -> entry.group() == group.id());
    }

    public int deposit(ItemStack source) {
        int tier = type.installerSource(source);
        if (tier < 0 || (stock != 0 && from != tier)) return 0;
        int count = Math.min(source.getCount(), source.getMaxStackSize() - stock);
        if (count > 0) {
            from = tier;
            stock += count;
            changed.run();
        }
        return count;
    }

    public void withdraw(int count) {
        if (count <= 0 || count > withdrawalStack().getCount()) throw new IllegalArgumentException("Invalid installer withdrawal");
        if (count > free()) clearBatch();
        stock -= count;
        changed.run();
    }

    private List<Target> batchTargets() {
        var eligible = devices.groups().stream().filter(group -> group.spec().identity().matchesFactorySource(from)).toList();
        var countByGroup = new LinkedHashMap<Integer, Integer>();
        int remaining = stock;
        for (var group : eligible) {
            int count = Math.min(remaining, group.idle());
            if (count > 0) countByGroup.put(group.id(), count);
            remaining -= count;
        }
        for (var group : eligible) {
            if (remaining == 0) break;
            int count = Math.min(remaining, group.count() - countByGroup.getOrDefault(group.id(), 0));
            if (count > 0) countByGroup.merge(group.id(), count, Integer::sum);
            remaining -= count;
        }
        return countByGroup.entrySet().stream().map(entry -> new Target(entry.getKey(), entry.getValue())).toList();
    }

    private void clearBatch() {
        planned = List.of();
        progress = 0;
        status = "";
    }

    public void tick() {
        if (!busy()) {
            if (stock == 0) {
                status = "";
                return;
            }
            if (devices.upgradeMaintenancePending()) {
                status = "mcpl.factory.wait_maintenance";
                return;
            }
            planned = batchTargets();
            if (!busy()) {
                status = "mcpl.factory.no_candidates";
                return;
            }
            changed.run();
        }
        if (planned.stream().anyMatch(target -> devices.group(target.group()).idle() < target.count())) {
            status = "mcpl.ok.queued";
            return;
        }
        if (progress < INSTALL_TICKS) {
            progress++;
            status = "";
            changed.run();
            if (progress < INSTALL_TICKS) return;
        }
        status = devices.convertFactoryGroups(type, planned, from);
        if (status.equals("mcpl.ok.factory_converted")) {
            stock -= plannedCount();
            clearBatch();
            changed.run();
        }
    }

    public CompoundTag save() {
        CompoundTag data = new CompoundTag();
        data.putInt("source_tier", from);
        data.putInt("stock", stock);
        if (progress > 0) data.putInt("progress", progress);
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

    public void load(CompoundTag data) {
        from = data.getInt("source_tier");
        stock = data.getInt("stock");
        if (stock == 0) from = 0;
        if (from < 0 || from >= type.tierCount() - 1 || stock < 0 || MekDevices.factoryInstaller(from) == Items.AIR
              || stock > new ItemStack(MekDevices.factoryInstaller(from)).getMaxStackSize()) {
            throw new IllegalArgumentException("Invalid saved installer stack");
        }
        var targets = new ArrayList<Target>();
        var seen = new HashSet<Integer>();
        for (Tag raw : data.getList("targets", Tag.TAG_COMPOUND)) {
            CompoundTag entry = (CompoundTag) raw;
            var target = new Target(entry.getInt("group"), entry.getInt("count"));
            var group = devices.group(target.group());
            if (!seen.add(target.group()) || group == null || !group.spec().identity().matchesFactorySource(from)
                  || target.count() <= 0 || target.count() > group.count()) {
                throw new IllegalArgumentException("Invalid saved factory conversion target");
            }
            targets.add(target);
        }
        planned = List.copyOf(targets);
        progress = data.getInt("progress");
        if (plannedCount() > stock || progress < 0 || progress > INSTALL_TICKS
              || (!busy() && progress != 0) || (busy() && devices.upgradeMaintenancePending())) {
            throw new IllegalArgumentException("Invalid saved factory conversion reservation");
        }
        status = "";
    }
}
