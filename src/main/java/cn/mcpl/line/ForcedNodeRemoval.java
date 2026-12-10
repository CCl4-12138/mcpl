package cn.mcpl.line;

import cn.mcpl.core.Batch;
import cn.mcpl.core.Tank;
import cn.mcpl.graph.GraphMaterial;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekMachineItems;
import cn.mcpl.machine.TowerAssembly;
import cn.mcpl.storage.ChemicalDisposal;
import cn.mcpl.storage.ChemicalStore;
import cn.mcpl.storage.ItemPlan;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/** 预先收集强制删节点时要返还的物品和要释放的辐射，等换图成功后处理。 */
final class ForcedNodeRemoval {
    /** 保存返还物品的样本及合计数量，实际返还时按堆叠限制拆分。 */
    private record Drop(ItemStack prototype, long count) {}

    private final ItemPlan backpack;
    private final List<Drop> overflow = new ArrayList<>();
    private double radiation;

    ForcedNodeRemoval(Player player) {
        backpack = ItemPlan.backpack(player.getInventory());
    }

    void collect(GraphRuntime.NodeState node) {
        // 对外节点只拥有自己的缓存；直连显示的机器库存由机器节点单独回收。
        var itemStores = new IdentityHashMap<Tank, ItemStack>();
        for (var port : node.definition().ports()) {
            var tank = node.tanks().get(port.id());
            if (port.material().medium() == GraphMaterial.Medium.ITEM) {
                var item = port.material().item();
                itemStores.put(tank, item);
                give(item, tank.amount());
            } else if (tank instanceof ChemicalStore chemical) {
                radiation += ChemicalDisposal.radiation(chemical.stack(chemical.amount()));
            }
        }
        var bay = node.devices();
        if (bay != null) {
            var type = node.definition().machine().device();
            for (var group : bay.groups()) {
                give(MekMachineItems.standard(type, group.spec().tier(), 1), group.count());
                collectBatch(group.batch, itemStores);
            }
            MekDevices.upgradeItems().forEach((kind, item) -> give(new ItemStack(item), bay.held(type, kind)));
        }
        var installers = node.installers();
        if (installers != null && installers.stock() > 0) give(installers.withdrawalStack(), installers.stock());
        var towers = node.towers();
        if (towers != null) {
            for (var tower : towers.towers.values()) {
                for (var part : TowerAssembly.parts(tower.height, 1)) give(new ItemStack(part.item()), part.count());
                if (tower.heater != null) give(TowerBay.heaterStack(tower), 1);
                collectBatch(tower.batch, itemStores);
            }
        }
    }

    private void collectBatch(Batch batch, Map<Tank, ItemStack> itemStores) {
        if (batch == null) return;
        radiation += ChemicalDisposal.heldRadiation(batch);
        int remaining = batch.remaining();
        batch.process().inputs().forEach((tank, amount) -> {
            var item = itemStores.get(tank);
            if (item != null) give(item, Math.multiplyExact(amount, remaining));
        });
    }

    void give(ItemStack stack) { give(stack, stack.getCount()); }

    private void give(ItemStack prototype, long count) {
        if (count <= 0) return;
        if (prototype.isEmpty()) throw new IllegalArgumentException("Missing item for node recovery");
        long remaining = backpack.giveAvailable(prototype, count);
        if (remaining > 0) overflow.add(new Drop(prototype, remaining));
    }

    void returnItems(Player player) {
        backpack.commit();
        for (var drop : overflow) {
            long remaining = drop.count();
            int stackSize = drop.prototype().getMaxStackSize();
            while (remaining > 0) {
                int size = (int) Math.min(remaining, stackSize);
                var entity = new ItemEntity(player.level(), player.getX(), player.getY() + 0.5, player.getZ(), drop.prototype().copyWithCount(size));
                entity.setDefaultPickUpDelay();
                player.level().addFreshEntity(entity);
                remaining -= size;
            }
        }
    }

    double radiation() { return radiation; }
}
