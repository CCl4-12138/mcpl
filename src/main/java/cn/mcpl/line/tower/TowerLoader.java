package cn.mcpl.line.tower;

import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekMachineItems;
import cn.mcpl.line.blueprint.BalancedBlueprint.Heater;
import cn.mcpl.line.blueprint.BalancedBlueprint.Tower;
import cn.mcpl.line.blueprint.BalancedBlueprint.TowerBank;
import cn.mcpl.machine.UpgradePool;
import cn.mcpl.storage.ItemPlan;
import java.util.ArrayList;
import java.util.Comparator;
import net.minecraft.world.entity.player.Inventory;

/** 按塔高和加热器配置续建，保留既有塔的储罐、余热和进行中的加工。 */
final class TowerLoader {
    private TowerLoader() {}

    static String load(TowerBay bay, TowerBank target, Inventory inventory) {
        var remaining = new ArrayList<>(target.units());
        var matches = new ArrayList<Tower>();
        var existing = new ArrayList<>(bay.towers.values());
        // 已有加热器的塔先认领目标。空塔优先匹配不加热的目标，不依赖可能已变化的塔编号。
        existing.sort(Comparator.comparingInt((TowerBay.Tower t) -> t.heater == null ? -1 : MekDevices.counts(t.heater).size()).reversed());
        for (var tower : existing) {
            var match = remaining.stream().filter(unit -> unit.height() == tower.height)
                  .filter(unit -> tower.heater == null || unit.heater().map(h -> canKeep(tower.heater, h.spec())).orElse(false))
                  .min(Comparator.comparingInt(unit -> unit.heater().map(h ->
                        (h.spec().equals(tower.heater) ? 1 : 3) + (h.power() == tower.power ? 0 : 1)).orElse(0)));
            if (match.isEmpty()) return "mcpl.plan.conflict";
            matches.add(match.get());
            remaining.remove(match.get());
        }
        String status = "";
        for (int i = 0; i < existing.size(); i++) {
            String result = configure(bay, existing.get(i), matches.get(i), inventory);
            if (!result.isEmpty()) status = result;
        }
        // 每座塔独立提交塔材，缺加热器也能先建塔。下一轮从实际状态重新匹配。
        for (var unit : remaining) {
            String result = bay.assemble(unit.height(), 1, ItemPlan.backpack(inventory));
            if (!"mcpl.ok.assembled".equals(result)) {
                status = "mcpl.error.parts".equals(result) ? "mcpl.plan.missing" : result;
                continue;
            }
            result = configure(bay, bay.towers.lastEntry().getValue(), unit, inventory);
            if (!result.isEmpty()) status = result;
        }
        return status;
    }

    private static String configure(TowerBay bay, TowerBay.Tower tower, Tower unit, Inventory inventory) {
        if (unit.heater().isEmpty()) return "";
        Heater target = unit.heater().get();
        if (tower.heater != null) {
            if (!tower.heater.equals(target.spec())) {
                var parts = ItemPlan.backpack(inventory);
                if (!reserve(parts, tower.heater, target.spec())) return "mcpl.plan.missing";
                parts.commit();
                tower.heater = target.spec();
                bay.power(tower.id, target.power());
            } else if (tower.power != target.power()) bay.power(tower.id, target.power());
            return "";
        }
        String status = "mcpl.plan.missing";
        var candidates = new ArrayList<Candidate>();
        for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
            var stack = inventory.getItem(slot);
            if (stack.isEmpty() || !stack.is(MekDevices.Type.HEATER.item())) continue;
            Spec source;
            try {
                source = MekMachineItems.read(stack).spec();
            } catch (IllegalArgumentException | ArithmeticException invalid) {
                status = "mcpl.plan.conflict";
                continue;
            }
            // 只补缺少的升级，不拆已有升级。原物品交给手动安装路径校验并转移电量。
            if (!canKeep(source, target.spec())) {
                status = "mcpl.plan.conflict";
                continue;
            }
            candidates.add(new Candidate(slot, source));
        }
        // 先用升级完全匹配的加热器，给其他塔（包括后续节点）留下普通机和散件。
        // 同等匹配度按背包槽位顺序尝试，带电设备无法入仓时仍可尝试下一台。
        candidates.sort(Comparator.comparing(candidate -> !candidate.spec().equals(target.spec())));
        for (var candidate : candidates) {
            int slot = candidate.slot();
            var stack = inventory.getItem(slot);
            var parts = ItemPlan.backpack(inventory);
            if (!reserve(parts, candidate.spec(), target.spec())) continue;
            String result = bay.attach(tower.id, stack);
            if (!"mcpl.ok.heater".equals(result)) {
                status = result;
                continue;
            }
            parts.commit();
            inventory.removeItem(slot, 1);
            tower.heater = target.spec();
            bay.power(tower.id, target.power());
            return "";
        }
        return status;
    }

    /** 保存通过组件校验的背包槽号和升级配置，实际安装仍由塔仓接收原物品。 */
    private record Candidate(int slot, Spec spec) {}

    private static boolean canKeep(Spec source, Spec target) {
        return source.identity().equals(target.identity()) && MekDevices.counts(source).entrySet().stream()
              .allMatch(entry -> UpgradePool.count(target, entry.getKey()) >= entry.getValue());
    }

    private static boolean reserve(ItemPlan parts, Spec source, Spec target) {
        for (var entry : MekDevices.upgradeItems().entrySet()) {
            int delta = UpgradePool.count(target, entry.getKey()) - UpgradePool.count(source, entry.getKey());
            if (delta < 0 || delta > 0 && !parts.takePlain(entry.getValue(), delta)) return false;
        }
        return true;
    }
}
