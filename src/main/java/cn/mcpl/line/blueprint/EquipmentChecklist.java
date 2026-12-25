package cn.mcpl.line.blueprint;

import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.graph.GraphDefinition.Machine;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.machine.TowerAssembly;
import cn.mcpl.persistence.DeviceSpecSaves;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.Item;

/** 从菜单实际库存计算清单。预览传入空快照，导入后的差额每次从节点重新计算。 */
public record EquipmentChecklist(List<Entry> totals, List<Stage> stages) {
    /** 升级池持有量已含生效部分，备用件不重复计入已安装数量。 */
    public record Entry(Item item, int required, int active, int spare, int missing) {}

    /** 单个节点的物资与完全匹配的配置数。物资齐备不代表分配正确。 */
    public record Stage(int node, Machine machine, List<Entry> entries, int matched, int required, int installed,
                        boolean incompatible, boolean defaultMismatch) {
        public boolean excess() { return installed > required; }
    }

    /** 同一物品先逐节点算缺口，再累加；其他节点的余量不能自动调拨。 */
    private static final class Balance {
        int required, active, spare, missing;

        Entry entry(Item item) { return new Entry(item, required, active, spare, missing); }

        void add(Entry e) {
            required += e.required;
            active += e.active;
            spare += e.spare;
            missing += e.missing;
        }
    }

    public static EquipmentChecklist calculate(BalancedBlueprint plan, CompoundTag nodes) {
        var totals = new LinkedHashMap<Item, Balance>();
        var stages = new ArrayList<Stage>();
        for (var node : plan.graph().nodes()) {
            if (node.external()) continue;
            var state = nodes.getCompound(Integer.toString(node.id()));
            // 节点被删除、编号被其他机型复用时，不能把新设备或升级池误算到旧目标。
            boolean incompatible = !nodes.isEmpty() && !node.machine().name().equals(state.getString("target_machine"));
            if (incompatible) state = new CompoundTag();
            var items = new LinkedHashMap<Item, Balance>();
            var expected = new HashMap<Spec, Integer>();
            int required = 0, installed = 0, matched = 0;
            boolean defaultMismatch = false;
            for (var group : plan.groups()) {
                if (group.node() != node.id()) continue;
                expected.put(group.spec(), group.count());
                required += group.count();
                equipment(items, group.spec(), group.count(), true);
            }
            for (var tag : state.getList("groups", Tag.TAG_COMPOUND)) {
                var group = (CompoundTag) tag;
                var spec = DeviceSpecSaves.menuSpec(group);
                int count = group.getInt("count");
                installed += count;
                equipment(items, spec, count, false);
                int left = expected.getOrDefault(spec, 0);
                matched += Math.min(count, left);
                expected.put(spec, Math.max(0, left - count));
            }
            if (node.machine().device() != null) {
                var pool = state.getCompound("upgrade_pools").getCompound(node.machine().device().key());
                MekDevices.upgradeItems().forEach((upgrade, item) -> {
                    var stock = pool.getCompound(upgrade.getSerializedName());
                    int spare = stock.getInt("held") - stock.getInt("active");
                    if (spare > 0) items.computeIfAbsent(item, ignored -> new Balance()).spare += spare;
                });
            } else {
                var desired = new ArrayList<BalancedBlueprint.Tower>();
                for (var bank : plan.towers()) {
                    if (bank.node() != node.id()) continue;
                    desired.addAll(bank.units());
                    // 默认功率只影响以后装入的加热器，独立提示，不扣减已匹配塔数。
                    defaultMismatch = state.contains("heater_default") && state.getInt("heater_default") != bank.defaultPower();
                }
                required = desired.size();
                for (var tower : desired) towerItems(items, tower, true);
                for (var tag : state.getList("towers", Tag.TAG_COMPOUND)) {
                    var tower = (CompoundTag) tag;
                    var heater = tower.getBoolean("heater") ? Optional.of(new BalancedBlueprint.Heater(
                          DeviceSpecSaves.menuSpec(tower.getCompound("heater_spec")), tower.getInt("power"))) : Optional.<BalancedBlueprint.Heater>empty();
                    var actual = new BalancedBlueprint.Tower(tower.getInt("height"), heater);
                    towerItems(items, actual, false);
                    installed++;
                    if (desired.remove(actual)) matched++;
                }
            }
            var rows = new ArrayList<Entry>();
            items.forEach((item, balance) -> {
                balance.missing = Math.max(0, balance.required - balance.active - balance.spare);
                var entry = balance.entry(item);
                rows.add(entry);
                totals.computeIfAbsent(item, ignored -> new Balance()).add(entry);
            });
            stages.add(new Stage(node.id(), node.machine(), List.copyOf(rows), matched, required, installed, incompatible, defaultMismatch));
        }
        return new EquipmentChecklist(totals.entrySet().stream().map(e -> e.getValue().entry(e.getKey())).toList(), List.copyOf(stages));
    }

    private static void towerItems(Map<Item, Balance> items, BalancedBlueprint.Tower tower, boolean target) {
        for (var part : TowerAssembly.parts(tower.height(), 1)) add(items, part.item(), part.count(), target);
        tower.heater().ifPresent(heater -> equipment(items, heater.spec(), 1, target));
    }

    private static void equipment(Map<Item, Balance> items, Spec spec, int count, boolean target) {
        add(items, MekDevices.type(spec.type()).item(spec.identity()), count, target);
        MekDevices.counts(spec).forEach((upgrade, level) -> add(items, MekDevices.upgradeItems().get(upgrade), level * count, target));
    }

    private static void add(Map<Item, Balance> items, Item item, int count, boolean target) {
        var balance = items.computeIfAbsent(item, ignored -> new Balance());
        if (target) balance.required += count;
        else balance.active += count;
    }
}
