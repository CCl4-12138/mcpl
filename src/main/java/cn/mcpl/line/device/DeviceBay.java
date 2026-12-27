package cn.mcpl.line.device;

import cn.mcpl.config.McplConfig;
import cn.mcpl.core.Batch;
import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.core.DeviceGroup;
import cn.mcpl.core.DeviceIdentity;
import cn.mcpl.core.Tank;
import cn.mcpl.core.Work;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekMachineItems;
import cn.mcpl.integration.mekanism.SolarConditions;
import cn.mcpl.machine.UpgradePool;
import cn.mcpl.machine.UpgradeTarget;
import cn.mcpl.persistence.DeviceSpecSaves;
import cn.mcpl.storage.ItemPlan;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import mekanism.api.Upgrade;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

/** 管理节点已安装的设备，统一结算设备变更、升级库存和控制器电量。 */
public final class DeviceBay {
    /** 设备仓可使用的装机额度、供电和缩容校验，由控制器提供。 */
    public interface Host {
        int deviceSlotsRemaining();
        long deviceCapacity();
        BlockPos position();
        long batteryCapacity();
        boolean energyFits(long capacity, long added);
        void updateBattery(long capacity, long added);
        void shrinkBatteryAfterRemoval(long capacity);
        boolean factoryConversionPending(DeviceBay bay);
        Map<Tank, Long> deviceTankCapacities(DeviceBay bay, Map<Group, Integer> removals);
        Component bufferShortfall(Tank tank, long excess);
        void setChanged();
    }

    public static final int MAX_GROUPS = 32;
    public static final List<Type> NODE_TYPES = java.util.Arrays.stream(GraphDefinition.Machine.values()).map(GraphDefinition.Machine::device)
          .filter(java.util.Objects::nonNull).toList();
    private final UpgradePool upgrades = new UpgradePool(NODE_TYPES);
    private final EnumMap<Upgrade, UpgradeTarget> allocations = new EnumMap<>(Upgrade.class);
    private final TreeMap<Integer, Group> groups = new TreeMap<>();
    private final Collection<Group> groupsView = Collections.unmodifiableCollection(groups.values());
    private final Host host;
    private final Type nodeDevice;
    private int nextId = 1;
    private boolean returningUpgrades;

    /** 将相同配置的设备合为一组，并跟踪占用加工通道的批次。 */
    public static final class Group {
        private final DeviceGroup device;
        private final cn.mcpl.line.diagnostics.FlowWindow completed = new cn.mcpl.line.diagnostics.FlowWindow();
        private long delivered;
        private long spent;
        private long used;

        /** 只累计真实交付和实扣电量。外部加速引起的多次推进共用同一个世界刻。 */
        public void recordWork(long count, long energy) {
            delivered += count;
            spent += energy;
        }

        public void sampleWork(long elapsed) {
            completed.sample(delivered, elapsed);
            used = elapsed == 0 ? used + spent : spent;
            spent = delivered = 0;
        }

        public long completedRate() { return completed.rate(); }
        public long used() { return used; }
        private @Nullable Batch batch;

        Group(DeviceGroup device) { this.device = device; }
        public int id() { return device.id(); }
        public int count() { return device.count(); }
        public int channels() { return spec().identity().channels(); }
        int operationsPerDevice() {
            return Type.ACTIVATOR.key().equals(spec().type()) ? (int) Math.min(Integer.MAX_VALUE, MekDevices.solarParallelism(spec()))
                  : channels() * MekDevices.timedBatchOperations(spec());
        }
        public long theoreticalOperations(long operationsPerChannel) {
            return Work.scaleOperations(operationsPerChannel, (long) count() * channels());
        }
        public int operationsFor(int machines) { return (int) Math.min(Integer.MAX_VALUE, (long) machines * operationsPerDevice()); }
        public int idle() { return count() - (batch == null ? 0 : Math.ceilDiv(batch.participants(), operationsPerDevice())); }
        public Spec spec() { return device.spec(); }

        /** 返回当前在制批次，由节点调度推进。 */
        public @Nullable Batch batch() { return batch; }

        /** 更新节点已预留物料的批次引用，结算或取消批次后可清空。 */
        public void setBatch(@Nullable Batch batch) { this.batch = batch; }
    }

    public DeviceBay(Host host, Type nodeDevice) {
        this.host = host;
        this.nodeDevice = nodeDevice;
    }

    public boolean accepts(Type type) { return nodeDevice == type; }

    /** 多节点一起预演时共用整机额度，按设备权重扣减，不能向每个节点重复发放。 */
    public int controllerSlotsRemaining() { return host.deviceSlotsRemaining(); }

    public int deviceSlotsRemaining(DeviceIdentity identity) {
        return Math.min(host.deviceSlotsRemaining() / identity.weight(), Math.max(0, McplConfig.nodeDeviceLimit() - count()));
    }

    public String installLimit(DeviceIdentity identity, int count) {
        if (count > host.deviceSlotsRemaining() / identity.weight()) return "mcpl.error.device_limit";
        return count > Math.max(0, McplConfig.nodeDeviceLimit() - count()) ? "mcpl.error.node_device_limit" : "";
    }

    /** 按设备组编号迭代，调用方可以推进批次，设备组增减由设备仓负责。 */
    public Collection<Group> groups() { return groupsView; }

    public @Nullable Group group(int id) { return groups.get(id); }

    public boolean hasUnassignedUpgrades() { return !upgrades.save().isEmpty(); }

    public FactoryInstallers createInstallers() { return new FactoryInstallers(host::setChanged, this, nodeDevice); }

    public SolarConditions.VariantRates solarRates(Level level) {
        boolean standard = false;
        boolean large = false;
        for (var group : groups()) {
            if (group.spec().large()) large = true;
            else standard = true;
        }
        return SolarConditions.measureVariants(level, host.position(), standard, large);
    }
    public int allocated(Type type, Upgrade upgrade) {
        int total = 0;
        for (Group group : groups()) {
            if (group.spec().type().equals(type.key())) total += UpgradePool.count(group.spec(), upgrade) * group.count();
        }
        return total;
    }

    public int held(Type type, Upgrade upgrade) {
        return allocated(type, upgrade) + upgrades.available(type, upgrade);
    }

    /** 菜单中一种升级的即时分配情况，不跨刷新保留。 */
    public record UpgradeCounts(int active, int free, int eligible, int qualified) {
        public int held() { return active + free; }
    }

    /** 一次遍历兼顾型号和强化前置。已装件数按设备类型统计，可用台数仍按整个节点统计。 */
    public UpgradeCounts upgradeCounts(Type type, Upgrade upgrade) {
        int active = 0, eligible = 0, qualified = 0;
        boolean empowered = MekDevices.empoweredPrerequisite(upgrade) != null;
        for (var group : groups()) {
            var spec = group.spec();
            if (spec.type().equals(type.key())) active += UpgradePool.count(spec, upgrade) * group.count();
            if (!nodeDevice.supports(spec.identity(), upgrade)) continue;
            eligible += group.count();
            if (empowered && MekDevices.eligibleForEmpowered(spec, upgrade)) qualified += group.count();
        }
        return new UpgradeCounts(active, withdrawable(type, upgrade), eligible, qualified);
    }

    public UpgradeTarget allocation(Upgrade upgrade) { return allocations.get(upgrade); }

    public long missing(UpgradeTarget target) {
        return Math.max(0, target.required() - held(nodeDevice, target.upgrade()));
    }

    public int withdrawable(Type type, Upgrade upgrade) {
        return upgrades.available(type, upgrade);
    }

    public int deposit(Type type, Upgrade upgrade, ItemStack source) {
        if (!type.supports(upgrade) || !ItemStack.isSameItemSameComponents(new ItemStack(MekDevices.upgradeItems().get(upgrade)), source)) return 0;
        int inserted = Math.min(source.getCount(), Math.max(0, UpgradePool.MAX_HELD - held(type, upgrade)));
        if (inserted != 0) {
            upgrades.change(type, upgrade, inserted);
            host.setChanged();
        }
        return inserted;
    }

    public void withdraw(Type type, Upgrade upgrade, int count) {
        if (count <= 0 || count > withdrawable(type, upgrade)) throw new IllegalArgumentException("Invalid upgrade withdrawal");
        upgrades.change(type, upgrade, -count);
        host.setChanged();
    }

    public String planNodeAllocation(Type type, int count, Upgrade upgrade, int level) {
        return planNodeAllocations(type, List.of(new UpgradeTarget(upgrade, count, level)));
    }

    /** 只在菜单快照的副本上预演，沿用实际分组、覆盖顺序和强化升级前置规则。 */
    public static long previewCapacity(Type type, List<DeviceGroup> snapshot, long capacity,
          Collection<UpgradeTarget> targets, boolean returnAll) {
        var groups = snapshot.stream().map(Group::new).toList();
        var plan = returnAll ? DeviceUpgradePlan.returnAll(type, groups) : DeviceUpgradePlan.allocate(type, groups, targets);
        if (plan == null || plan.isEmpty()) return capacity;
        try {
            return plan.project(type, groups, capacity).capacity();
        } catch (ArithmeticException overflow) {
            // 服务端会拒绝越界的方案，不会扣电。
            return capacity;
        }
    }

    public String planNodeAllocations(Type type, List<UpgradeTarget> targets) {
        if (pendingFactoryConversion() || returningUpgrades) return "mcpl.error.maintenance";
        if (!accepts(type) || targets.isEmpty()) return "mcpl.error.selection";
        var changes = new EnumMap<Upgrade, UpgradeTarget>(Upgrade.class);
        for (UpgradeTarget target : targets) {
            if (!validAllocation(target) || changes.putIfAbsent(target.upgrade(), target) != null) return "mcpl.error.selection";
        }
        allocations.putAll(changes);
        String status = tryAllocations(true);
        host.setChanged();
        return status;
    }

    public void cancelAllocations() {
        if (allocations.isEmpty()) return;
        allocations.clear();
        host.setChanged();
    }

    public boolean upgradeMaintenancePending() { return returningUpgrades || !allocations.isEmpty(); }

    public String returnUpgrades(boolean cancel) {
        if (cancel) {
            if (!returningUpgrades) return "mcpl.error.selection";
            returningUpgrades = false;
            host.setChanged();
            return "mcpl.ok.cancelled";
        }
        if (pendingFactoryConversion()) return "mcpl.error.maintenance";
        String status = finishUpgradeReturn();
        cancelAllocations();
        if (!status.equals("mcpl.ok.queued")) return status;
        returningUpgrades = true;
        host.setChanged();
        return status;
    }

    public boolean returningUpgrades() { return returningUpgrades; }

    private String finishUpgradeReturn() {
        String status = applyUpgradePlan(DeviceUpgradePlan.returnAll(nodeDevice, groups()), true);
        if (status.equals("mcpl.ok.queued")) return status;
        returningUpgrades = false;
        host.setChanged();
        return status.isEmpty() ? "mcpl.ok.upgrades_returned" : status;
    }

    private boolean validAllocation(UpgradeTarget target) {
        int machines = eligible(target.upgrade());
        return nodeDevice.supports(target.upgrade()) && target.level() >= 0 && target.level() <= MekDevices.upgradeLimit(target.upgrade())
              && machines > 0 && target.count() >= 0 && target.count() <= machines;
    }

    public int eligible(Upgrade upgrade) {
        return groups.values().stream().filter(group -> nodeDevice.supports(group.spec().identity(), upgrade)).mapToInt(Group::count).sum();
    }

    public int qualified(Upgrade upgrade) {
        return groups.values().stream().filter(group -> nodeDevice.supports(group.spec().identity(), upgrade)
              && MekDevices.eligibleForEmpowered(group.spec(), upgrade)).mapToInt(Group::count).sum();
    }

    public String allocationStatus() { return tryAllocations(false); }

    private String tryAllocations(boolean apply) {
        if (allocations.isEmpty()) return "";
        if (allocations.values().stream().anyMatch(target -> missing(target) > 0)) return "mcpl.error.pool_shortage";
        var plan = DeviceUpgradePlan.allocate(nodeDevice, groups(), allocations.values());
        if (plan == null) return "mcpl.error.empowered_prerequisite";
        String status = applyUpgradePlan(plan, apply);
        if (!apply || !status.isEmpty()) return status;
        cancelAllocations();
        return "mcpl.ok.maintained";
    }

    /** 蓝图只在整组到齐时一次结算。忙碌或缩容会丢电时保留现状，等玩家下次点击重试。 */
    public String applyBlueprint(Map<Spec, Integer> targets) {
        if (upgradeMaintenancePending() || pendingFactoryConversion()) return "mcpl.error.maintenance";
        for (var entry : targets.entrySet()) {
            if (entry.getValue() <= 0 || !nodeDevice.valid(entry.getKey())) return "mcpl.plan.conflict";
        }
        var plan = DeviceUpgradePlan.exact(groups(), targets);
        if (plan == null) return "mcpl.plan.conflict";
        if (plan.isEmpty()) return "";
        for (Upgrade upgrade : MekDevices.upgradeItems().keySet()) {
            if (nodeDevice.supports(upgrade) && withdrawable(nodeDevice, upgrade) + plan.poolDelta(upgrade) < 0) {
                return "mcpl.plan.missing";
            }
        }
        if (!plan.ready()) return "mcpl.plan.busy";
        try {
            long next = plan.project(nodeDevice, groups(), capacity()).capacity();
            if (next < host.batteryCapacity() && !host.energyFits(next, 0)) return "mcpl.error.energy";
        } catch (ArithmeticException overflow) {
            return "mcpl.error.limit";
        }
        String status = applyUpgradePlan(plan, true);
        if (status.isEmpty()) host.setChanged();
        return status;
    }

    private String applyUpgradePlan(DeviceUpgradePlan plan, boolean apply) {
        if (plan.isEmpty()) return "";
        try {
            var projection = plan.project(nodeDevice, groups(), capacity());
            if (projection.groupCount() > MAX_GROUPS || nextId > Integer.MAX_VALUE - projection.newGroups()) {
                return "mcpl.error.limit";
            }
            long capacity = projection.capacity();
            if (!plan.ready()) return "mcpl.ok.queued";
            // 等需要调整的设备空闲后，再一起结算升级库存和设备组变更。
            if (apply) {
                for (Upgrade upgrade : Upgrade.values()) {
                    if (!nodeDevice.supports(upgrade)) continue;
                    int delta = plan.poolDelta(upgrade);
                    if (delta != 0) upgrades.change(nodeDevice, upgrade, delta);
                }
                plan.departing().forEach(this::decrease);
                for (var move : plan.moves()) add(move.destination(), move.count(), find(move.destination()));
                // 等待期间仍可充放电。只有实际缩容时才按此刻的余额丢弃超额部分。
                if (capacity < host.batteryCapacity()) host.shrinkBatteryAfterRemoval(capacity);
                else host.updateBattery(capacity, 0);
            }
            return "";
        } catch (ArithmeticException e) {
            return "mcpl.error.limit";
        }
    }

    public boolean waitingForMaintenance(Group group) {
        if (group.batch != null) return false;
        return returningUpgrades ? !MekDevices.counts(group.spec()).isEmpty()
              : allocationStatus().equals("mcpl.ok.queued");
    }

    /** 预演装机对共享升级池和电池的影响，校验通过后安装。原物品的扣减由调用方根据结果处理。 */
    public String installShared(ItemStack source, int count, Type expected) {
        return installShared(source, count, expected, null);
    }

    /** 配平补机不继承当前组的升级。随设备带入的升级留在共享池，装齐后再按蓝图精确分配。 */
    public String installForBlueprint(ItemStack source, int count, Type expected, Map<Spec, Integer> targets) {
        if (upgradeMaintenancePending() || pendingFactoryConversion()) return "mcpl.error.maintenance";
        return installShared(source, count, expected, targets);
    }

    private String installShared(ItemStack source, int count, Type expected, @Nullable Map<Spec, Integer> targets) {
        if (!accepts(expected)) return "mcpl.error.node_machine";
        if (count <= 0 || count > source.getCount()) return "mcpl.error.selection";
        if (returningUpgrades) return "mcpl.error.maintenance";
        try {
            var admission = MekMachineItems.read(source);
            if (admission.type() != expected) return "mcpl.error.node_machine";
            Spec target = expected.spec(0, 0, false, false).withIdentity(admission.spec().identity());
            String limit = installLimit(target.identity(), count);
            if (!limit.isEmpty()) return limit;
            var updated = new EnumMap<>(allocations);
            var stockChanges = new EnumMap<Upgrade, Integer>(Upgrade.class);
            // 先确定普通升级等级，再判断新设备是否满足强化升级的前置条件。
            var orderedUpgrades = MekDevices.upgradeItems().keySet().stream()
                  .sorted(java.util.Comparator.comparing((Upgrade upgrade) -> MekDevices.empoweredPrerequisite(upgrade) != null)
                        .thenComparingInt(Upgrade::ordinal)).toList();
            for (Upgrade upgrade : orderedUpgrades) {
                if (!expected.supports(upgrade)) continue;
                boolean eligible = expected.supports(target.identity(), upgrade) && MekDevices.eligibleForEmpowered(target, upgrade);
                int level = targets == null && eligible ? uniformLevel(upgrade) : 0;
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
                // 新设备按节点统一配置领用升级后，升级池仍要留足已提交等待生效的用量。
                long required = pending == null ? 0 : Math.max(0, pending.required() - allocated(expected, upgrade) - inherited);
                if (remaining < required) return "mcpl.error.install_upgrade_shortage";
                if (imported != inherited) stockChanges.put(upgrade, imported - inherited);
            }
            Group destination = find(target);
            if (destination == null && (groups.size() >= MAX_GROUPS || nextId == Integer.MAX_VALUE)) return "mcpl.error.limit";
            long capacity = Math.addExact(capacity(), Math.multiplyExact(expected.capacity(target), count));
            long moved = Math.multiplyExact(admission.energy(), count);
            if (!host.energyFits(capacity, moved)) {
                if (targets != null && finishChargedSetup(targets, target, count, stockChanges, capacity, moved)) {
                    return "mcpl.ok.installed";
                }
                return "mcpl.error.energy";
            }
            stockChanges.forEach((kind, change) -> upgrades.change(expected, kind, change));
            allocations.putAll(updated);
            host.updateBattery(capacity, moved);
            add(target, count, destination);
            host.setChanged();
            return "mcpl.ok.installed";
        } catch (ArithmeticException e) {
            return "mcpl.error.limit";
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    /** 裸机放不下随机器带入的电量时，只有本批能立即完成整个节点的配平才可使用升级后的容量。 */
    private boolean finishChargedSetup(Map<Spec, Integer> targets, Spec bare, int count,
          EnumMap<Upgrade, Integer> imported, long capacity, long moved) {
        if (targets.entrySet().stream().anyMatch(e -> e.getValue() <= 0 || !nodeDevice.valid(e.getKey()))) return false;
        // 临时组只参与预演，避免失败时已经写入机器、升级或电量。
        var incoming = new Group(new DeviceGroup(nextId, bare, count));
        var candidates = new ArrayList<>(groups());
        candidates.add(incoming);
        var plan = DeviceUpgradePlan.exact(candidates, targets);
        if (plan == null || !plan.ready()) return false;
        var projection = plan.project(nodeDevice, candidates, capacity);
        int kept = count - plan.departing().getOrDefault(incoming, 0);
        if (projection.groupCount() > MAX_GROUPS
              || nextId > Integer.MAX_VALUE - projection.newGroups() - (kept > 0 ? 1 : 0)
              || !host.energyFits(projection.capacity(), moved)) return false;
        for (Upgrade upgrade : MekDevices.upgradeItems().keySet()) {
            if (!nodeDevice.supports(upgrade)) continue;
            int delta = imported.getOrDefault(upgrade, 0) + plan.poolDelta(upgrade);
            if (withdrawable(nodeDevice, upgrade) + delta < 0) return false;
            imported.put(upgrade, delta);
        }
        // 临时组不在设备仓内，只落入保留的裸机和实际目标组，电池一次性更新到最终容量。
        imported.forEach((kind, delta) -> upgrades.change(nodeDevice, kind, delta));
        plan.departing().forEach((group, amount) -> {
            if (group != incoming) decrease(group, amount);
        });
        if (kept > 0) add(bare, kept, find(bare));
        for (var move : plan.moves()) add(move.destination(), move.count(), find(move.destination()));
        host.updateBattery(projection.capacity(), moved);
        host.setChanged();
        return true;
    }

    private int uniformLevel(Upgrade upgrade) {
        int level = -1;
        for (Group group : groups()) {
            if (!nodeDevice.supports(group.spec().identity(), upgrade) || !MekDevices.eligibleForEmpowered(group.spec(), upgrade)) continue;
            int current = UpgradePool.count(group.spec(), upgrade);
            if (current == 0 || (level >= 0 && current != level)) return 0;
            level = current;
        }
        return Math.max(0, level);
    }

    public String forceStack(Type type, DeviceIdentity identity, int count, Consumer<ItemStack> receive) {
        return forceStack(type, identity, count, false, receive);
    }

    public String forceStack(Type type, DeviceIdentity identity, int count, boolean half, Consumer<ItemStack> receive) {
        return forceStack(type, identity, count, half, receive, ignored -> {});
    }

    public String forceStack(Type type, DeviceIdentity identity, int count, boolean half, Consumer<ItemStack> receive, Consumer<Component> explain) {
        return forceStack(type, identity, count, half, receive, explain, null);
    }

    /** 先预演物品接收和节点缩容，全部可行时才结算；失败时背包、光标及节点状态不变。 */
    public String forceStack(Type type, DeviceIdentity identity, int count, boolean half, Consumer<ItemStack> receive, Consumer<Component> explain,
          @Nullable ItemPlan backpack) {
        if (pendingFactoryConversion()) return "mcpl.error.maintenance";
        if (!accepts(type)) return "mcpl.error.node_machine";
        List<Group> candidates = groups.values().stream().filter(group -> group.spec().identity().equals(identity)).toList();
        if (count <= 0 || count != candidates.stream().mapToInt(Group::count).sum()) return "mcpl.error.selection";
        ItemStack stack = MekMachineItems.standard(type, identity, 1);
        int take;
        if (backpack == null) {
            take = Math.min(half ? Math.ceilDiv(count, 2) : count, stack.getMaxStackSize());
        } else {
            take = backpack.giveUpTo(stack, count);
            if (take == 0) return "mcpl.error.backpack";
        }
        var plan = DeviceRemovalPlan.prepare(host, this, type, candidates, take);
        return switch (plan) {
            case DeviceRemovalPlan.Blocked blocked -> {
                if (blocked.detail() != null) explain.accept(blocked.detail());
                yield blocked.status();
            }
            case DeviceRemovalPlan.Ready ready -> {
                applyRemoval(type, ready);
                if (backpack == null) receive.accept(stack.copyWithCount(take));
                else backpack.commit();
                host.setChanged();
                yield "mcpl.ok.force_removed";
            }
        };
    }

    /** 按已通过校验的方案缩容、收回升级并退料，保持仍能由剩余通道继续加工的批次。 */
    private void applyRemoval(Type type, DeviceRemovalPlan.Ready plan) {
        host.shrinkBatteryAfterRemoval(plan.energyCapacity());
        plan.removals().forEach((group, removed) -> {
            if (group.batch != null) {
                group.batch.limitParticipants(group.operationsFor(group.count() - removed));
                if (group.batch.finished()) group.batch = null;
            }
            MekDevices.counts(group.spec()).forEach((kind, level) -> upgrades.change(type, kind, level * removed));
            decrease(group, removed);
        });
        if (allocations.values().stream().anyMatch(target -> !validAllocation(target))) cancelAllocations();
        plan.refunds().forEach((tank, amount) -> tank.insert(amount, false));
    }

    private boolean pendingFactoryConversion() {
        return host.factoryConversionPending(this);
    }

    String convertFactoryGroups(Type type, List<FactoryInstallers.Target> plan, int from) {
        if (!accepts(type) || plan.isEmpty() || from < 0 || from >= type.tierCount() - 1) return "mcpl.error.selection";
        /** 记录通过校验的一笔工厂转级变更，等整批计划确认后再生效。 */
        record Conversion(Group source, Spec destination, int count) {}
        var changes = new ArrayList<Conversion>();
        var newGroups = new HashSet<Spec>();
        int emptied = 0;
        try {
            long capacity = capacity();
            for (var entry : plan) {
                Group source = groups.get(entry.group());
                if (source == null || !source.spec().type().equals(type.key()) || !source.spec().identity().matchesFactorySource(from)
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
            host.updateBattery(capacity, 0);
            host.setChanged();
            return "mcpl.ok.factory_converted";
        } catch (ArithmeticException e) {
            return "mcpl.error.limit";
        }
    }

    public void finishMaintenance() {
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

    public int count() { return groups.values().stream().mapToInt(Group::count).sum(); }

    public int deviceSlotsUsed() {
        return groups.values().stream().mapToInt(group -> group.count() * group.spec().identity().weight()).sum();
    }

    long capacity() { return host.deviceCapacity(); }

    public long addedCapacity() {
        long capacity = 0;
        for (Group group : groups()) {
            capacity = Math.addExact(capacity, Math.multiplyExact(MekDevices.type(group.spec().type()).capacity(group.spec()), group.count()));
        }
        return capacity;
    }

    public CompoundTag save() {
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
            CompoundTag entry = DeviceSpecSaves.write(group.spec());
            entry.putInt("id", group.id());
            entry.putInt("count", group.count());
            entries.add(entry);
        }
        data.put("groups", entries);
        data.putInt("next", nextId);
        return data;
    }

    public void load(CompoundTag data) {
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
            Spec spec = DeviceSpecSaves.read(tag);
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
}
