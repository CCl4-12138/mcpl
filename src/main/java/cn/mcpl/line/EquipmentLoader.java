package cn.mcpl.line;

import cn.mcpl.core.DeviceIdentity;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.line.blueprint.BalancedBlueprint;
import cn.mcpl.line.menu.LineMenu.Feedback;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.TreeMap;
import mekanism.api.Upgrade;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;

/** 一次点击只从玩家主背包和快捷栏补齐当前目标，不保存可能随手动操作失效的进度。 */
final class EquipmentLoader {
    private EquipmentLoader() {}

    /** 同型号不同升级组合共用机器需求，升级先存入节点池。 */
    private static final class Demand {
        final LinkedHashMap<DeviceIdentity, Integer> devices = new LinkedHashMap<>();
        final EnumMap<Upgrade, Integer> upgrades = new EnumMap<>(Upgrade.class);
    }

    static Feedback load(LineBlockEntity line, Player player) {
        if (line.equipmentTarget().isEmpty()) return Feedback.message("mcpl.plan.unavailable");
        BalancedBlueprint plan;
        try {
            plan = BalancedBlueprint.decode(line.equipmentTarget());
        } catch (IllegalArgumentException | com.google.gson.JsonParseException invalid) {
            return Feedback.message("mcpl.plan.unavailable");
        }
        var needs = new TreeMap<Integer, Demand>();
        for (var group : plan.groups()) {
            var demand = needs.computeIfAbsent(group.node(), ignored -> new Demand());
            demand.devices.merge(group.spec().identity(), group.count(), Integer::sum);
            MekDevices.counts(group.spec()).forEach((upgrade, level) ->
                  demand.upgrades.merge(upgrade, level * group.count(), Integer::sum));
        }
        var inventory = player.getInventory();
        int machines = 0, parts = 0;
        String blocked = "";
        // 只相信服务端保存的目标。编辑后编号可能复用，维护中的节点也不能抢用已预留的升级。
        for (var node : plan.graph().nodes()) {
            if (!needs.containsKey(node.id())) continue;
            var state = line.graph.nodes.get(node.id());
            if (state == null || state.definition().machine() != node.machine()) {
                needs.remove(node.id());
                blocked = "mcpl.plan.changed";
            } else if (state.devices().upgradeMaintenancePending() || state.installers() != null && state.installers().busy()) {
                needs.remove(node.id());
                blocked = "mcpl.error.maintenance";
            }
        }
        for (var entry : needs.entrySet()) {
            var state = line.graph.nodes.get(entry.getKey());
            var bay = state.devices();
            var type = state.definition().machine().device();
            var devices = entry.getValue().devices;
            for (var group : bay.groups()) devices.computeIfPresent(group.spec().identity(), (id, n) -> n - group.count());
            for (var target : devices.entrySet()) {
                var identity = target.getKey();
                int missing = target.getValue();
                for (int slot = 0; missing > 0 && slot < Inventory.INVENTORY_SIZE; slot++) {
                    var stack = inventory.getItem(slot);
                    if (stack.isEmpty() || !stack.is(type.item(identity))) continue;
                    int count = Math.min(Math.min(missing, stack.getCount()), bay.deviceSlotsRemaining(identity));
                    if (count == 0) {
                        blocked = bay.installLimit(identity, 1);
                        break;
                    }
                    // 整组试装失败时，仅数量相关的拒绝值得缩小批次重试。失败不会写入设备或电池。
                    while (count > 0) {
                        String result = bay.installShared(stack, count, type);
                        if ("mcpl.ok.installed".equals(result)) {
                            inventory.removeItem(slot, count);
                            missing -= count;
                            machines += count;
                            break;
                        }
                        blocked = result;
                        if (!"mcpl.error.energy".equals(result) && !"mcpl.error.pool_full".equals(result)
                              && !"mcpl.error.install_upgrade_shortage".equals(result)) break;
                        count--;
                    }
                }
            }
        }
        // 带升级的机器已经贡献了库存，必须在所有装机完成后重新读取已生效和空闲总数。
        for (var entry : needs.entrySet()) {
            var state = line.graph.nodes.get(entry.getKey());
            var bay = state.devices();
            var type = state.definition().machine().device();
            for (var target : entry.getValue().upgrades.entrySet()) {
                var upgrade = target.getKey();
                int missing = target.getValue() - bay.held(type, upgrade);
                for (int slot = 0; missing > 0 && slot < Inventory.INVENTORY_SIZE; slot++) {
                    var stack = inventory.getItem(slot);
                    if (stack.isEmpty() || !stack.is(MekDevices.upgradeItems().get(upgrade))) continue;
                    int accepted = bay.deposit(type, upgrade, stack.copyWithCount(Math.min(stack.getCount(), missing)));
                    if (accepted == 0) continue;
                    inventory.removeItem(slot, accepted);
                    missing -= accepted;
                    parts += accepted;
                }
            }
        }
        if (machines + parts > 0) inventory.setChanged();
        Component message = machines + parts > 0 ? Component.translatable("mcpl.plan.loaded", machines, parts)
              : Component.translatable(blocked.isEmpty() ? "mcpl.plan.no_items" : blocked);
        return new Feedback("mcpl.plan.load", "", message);
    }
}
