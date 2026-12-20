package cn.mcpl.line.recovery;

import cn.mcpl.line.processing.NodeState;
import cn.mcpl.core.Batch;
import cn.mcpl.core.Tank;
import cn.mcpl.graph.GraphMaterial;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekMachineItems;
import cn.mcpl.storage.ChemicalDisposal;
import cn.mcpl.storage.ChemicalStore;
import cn.mcpl.storage.ItemPlan;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.LinkedHashMap;
import net.minecraft.network.chat.Component;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.ComponentSerialization;
import java.util.Map;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/** 预先收集强制删节点时要返还的物品和要释放的辐射，等换图成功后处理。 */
public final class ForcedNodeRemoval {
    /** 保存返还物品的样本及合计数量，实际返还时按堆叠限制拆分。 */
    private record Drop(ItemStack prototype, long count) {}

    private final ItemPlan backpack;
    private final List<Drop> overflow = new ArrayList<>();
    private final List<Drop> returned = new ArrayList<>();
    private final Map<GraphMaterial, Long> lost = new LinkedHashMap<>();
    private double radiation;
    private long energy;
    private boolean fraction;
    // 余热会随环境持续变化，仅用于估算，不纳入 sameImpact，避免自然冷却导致反复确认。
    private double heat;

    /** 只保留可比较的结果，不把旧背包计划用于实际提交。 */
    public void energy(long stored, long capacity, boolean fractional) {
        energy = Math.max(0, stored - capacity);
        fraction = fractional && stored >= capacity;
    }

    public boolean sameImpact(ForcedNodeRemoval other) {
        return other != null && energy == other.energy && fraction == other.fraction && radiation == other.radiation
              && lost.equals(other.lost) && sameItems(returned, other.returned) && sameItems(overflow, other.overflow);
    }

    private static boolean sameItems(List<Drop> left, List<Drop> right) {
        if (left.size() != right.size()) return false;
        for (int i = 0; i < left.size(); i++) {
            var a = left.get(i);
            var b = right.get(i);
            if (a.count != b.count || !ItemStack.isSameItemSameComponents(a.prototype, b.prototype)) return false;
        }
        return true;
    }

    /** 只同步可读的清单，避免把物品组件或内部库存交给客户端决定。 */
    public CompoundTag preview(long token, int nodes, boolean changed) {
        var lines = new ArrayList<Component>();
        lines.add(Component.translatable("mcpl.loss.nodes", nodes));
        if (heat > 0) lines.add(Component.translatable("mcpl.loss.heat", String.format(java.util.Locale.ROOT, "%.3g", heat)));
        if (radiation > 0 && ChemicalDisposal.releasesRadiation()) lines.add(Component.translatable("mcpl.loss.radiation", Double.toString(radiation)));
        if (energy > 0 || fraction) lines.add(Component.translatable("mcpl.loss.energy", fraction ? energy + " + <1" : Long.toString(energy)));
        lost.forEach((material, count) -> lines.add(Component.translatable("mcpl.loss.destroy", material.name(), count)));
        for (var drop : overflow) lines.add(Component.translatable("mcpl.loss.drop", Component.translatable(drop.prototype.getDescriptionId()), drop.count));
        for (var drop : returned) lines.add(Component.translatable("mcpl.loss.return", Component.translatable(drop.prototype.getDescriptionId()), drop.count));
        var result = new CompoundTag();
        result.putLong("token", token);
        result.putBoolean("changed", changed);
        result.put("lines", ComponentSerialization.CODEC.listOf().encodeStart(NbtOps.INSTANCE, lines).getOrThrow());
        return result;
    }

    public ForcedNodeRemoval(Player player) {
        backpack = ItemPlan.backpack(player.getInventory());
    }

    public void collect(NodeState node) {
        // 对外节点只拥有自己的缓存；直连显示的机器库存由机器节点单独回收。
        var itemStores = new IdentityHashMap<Tank, ItemStack>();
        var media = new IdentityHashMap<Tank, GraphMaterial>();
        for (var port : node.definition().ports()) {
            var tank = node.tanks().get(port.id());
            if (port.material().medium() == GraphMaterial.Medium.ITEM) {
                var item = port.material().item();
                itemStores.put(tank, item);
                give(item, tank.amount());
            } else {
                media.put(tank, port.material());
                if (tank.amount() > 0) lost.merge(port.material(), tank.amount(), Math::addExact);
                if (tank instanceof ChemicalStore chemical) radiation += ChemicalDisposal.radiation(chemical.stack(chemical.amount()));
            }
        }
        var bay = node.devices();
        if (bay != null) {
            var type = node.definition().machine().device();
            for (var group : bay.groups()) {
                give(MekMachineItems.standard(type, group.spec().identity(), 1), group.count());
                collectBatch(group.batch(), itemStores, media, null);
            }
            MekDevices.upgradeItems().forEach((kind, item) -> give(new ItemStack(item), bay.held(type, kind)));
        }
        var installers = node.installers();
        if (installers != null && installers.stock() > 0) give(installers.withdrawalStack(), installers.stock());
        var towers = node.towers();
        if (towers != null) heat += towers.collectRemoval(this::give, batch -> collectBatch(batch, itemStores, media, media.get(node.input())));
    }

    private void collectBatch(Batch batch, Map<Tank, ItemStack> itemStores, Map<Tank, GraphMaterial> media, GraphMaterial towerInput) {
        if (batch == null) return;
        radiation += ChemicalDisposal.heldRadiation(batch);
        int remaining = batch.remaining();
        batch.process().inputs().forEach((tank, amount) -> {
            var item = itemStores.get(tank);
            long count = Math.multiplyExact(amount, remaining);
            if (item != null) give(item, count);
            else {
                // 塔内批次引用单塔储罐，外部节点展示的是聚合罐。
                var material = media.getOrDefault(tank, towerInput);
                if (material != null && count > 0) lost.merge(material, count, Math::addExact);
            }
        });
    }

    public void give(ItemStack stack) { give(stack, stack.getCount()); }

    private void give(ItemStack prototype, long count) {
        if (count <= 0) return;
        if (prototype.isEmpty()) throw new IllegalArgumentException("Missing item for node recovery");
        long remaining = backpack.giveAvailable(prototype, count);
        if (remaining < count) returned.add(new Drop(prototype.copy(), count - remaining));
        if (remaining > 0) overflow.add(new Drop(prototype.copy(), remaining));
    }

    public void returnItems(Player player) {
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

    public double radiation() { return radiation; }
}
