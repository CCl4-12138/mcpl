package cn.mcpl.line.device;

import cn.mcpl.core.Tank;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.line.device.DeviceBay.Group;
import cn.mcpl.storage.ChemicalDisposal;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

/** 预演取回设备对电池、库存和在制批次的影响，交由设备仓统一结算。 */
public sealed interface DeviceRemovalPlan {
    /** 记录校验通过的电池容量、各设备组取回数量和待退回的原料。 */
    record Ready(long energyCapacity, Map<Group, Integer> removals, Map<Tank, Long> refunds) implements DeviceRemovalPlan {}

    /** 记录拒绝原因及需要额外显示的库存缺口。 */
    record Blocked(String status, @Nullable Component detail) implements DeviceRemovalPlan {}

    /**
     * 按收取位置实际能容纳的台数预演缩容。候选组已由设备仓按等级和台数校验。
     * 这里只读取设备和库存，在拒绝取回时保留所有在制批次和已预留空间。
     */
    static DeviceRemovalPlan prepare(DeviceBay.Host host, DeviceBay bay, Type type, List<Group> candidates, int count) {
        var removals = select(candidates, count, Group::idle, Group::count);
        long energyCapacity = bay.capacity();
        for (var removal : removals.entrySet()) {
            energyCapacity -= type.capacity(removal.getKey().spec()) * removal.getValue();
        }
        if (removals.entrySet().stream().anyMatch(removal -> removal.getValue() > removal.getKey().idle()
              && !ChemicalDisposal.canDiscard(removal.getKey().batch()))) {
            return new Blocked("mcpl.error.protected_material", null);
        }

        var capacities = host.deviceTankCapacities(bay, removals);
        var refunds = new LinkedHashMap<Tank, Long>();
        var released = new LinkedHashMap<Tank, Long>();
        // 取消的在制份数退回原料，也释放尚未产出的预留空间；两者都计入缩容后的库存。
        removals.forEach((group, removed) -> {
            if (group.batch() == null) return;
            int cancelled = group.batch().unfinishedBeyond(group.operationsFor(group.count() - removed));
            if (cancelled == 0) return;
            group.batch().process().inputs().forEach((tank, units) -> refunds.merge(tank, units * cancelled, Long::sum));
            group.batch().process().outputs().forEach((tank, units) -> released.merge(tank, units * cancelled, Long::sum));
        });
        refunds.keySet().forEach(tank -> capacities.putIfAbsent(tank, tank.capacity()));
        for (var entry : capacities.entrySet()) {
            var tank = entry.getKey();
            long refund = refunds.getOrDefault(tank, 0L);
            long next = entry.getValue();
            long excess = tank.amount() + tank.reserved() - released.getOrDefault(tank, 0L) + refund - next;
            // 只阻止此次缩容或退料造成的超量，其他已经超量的库存仍可由玩家自行取走。
            if (excess > 0 && (refund > 0 || next < tank.capacity())) {
                return new Blocked("mcpl.error.remove_buffer", host.bufferShortfall(tank, excess));
            }
        }
        return new Ready(energyCapacity, Collections.unmodifiableMap(removals), Collections.unmodifiableMap(refunds));
    }

    /** 优先选择空闲设备，只有数量不足时才收回正在加工的设备。 */
    static <T> Map<T, Integer> select(List<T> candidates, int count, java.util.function.ToIntFunction<T> idle,
          java.util.function.ToIntFunction<T> size) {
        var removals = new LinkedHashMap<T, Integer>();
        int remaining = count;
        for (T group : candidates) {
            int removed = Math.min(remaining, idle.applyAsInt(group));
            if (removed > 0) removals.put(group, removed);
            remaining -= removed;
        }
        for (T group : candidates) {
            if (remaining == 0) break;
            int removed = Math.min(remaining, size.applyAsInt(group) - removals.getOrDefault(group, 0));
            if (removed > 0) removals.merge(group, removed, Integer::sum);
            remaining -= removed;
        }
        return removals;
    }
}
