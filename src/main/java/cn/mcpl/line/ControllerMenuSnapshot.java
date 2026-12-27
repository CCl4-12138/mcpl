package cn.mcpl.line;

import cn.mcpl.config.McplConfig;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.line.device.DeviceBay;
import cn.mcpl.line.device.FactoryInstallers;
import cn.mcpl.line.tower.TowerRuntime;
import cn.mcpl.persistence.DeviceSpecSaves;
import mekanism.api.Upgrade;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.entity.player.Player;

/** 采集控制器状态、节点库存和流程图诊断，供菜单同步。 */
final class ControllerMenuSnapshot {
    private ControllerMenuSnapshot() {}

    /** 读取一次控制器状态，返回菜单可以独立处理的快照。 */
    static CompoundTag capture(LineBlockEntity line, Player owner) {
        CompoundTag data = new CompoundTag();
        data.putBoolean("frozen", line.frozen());
        line.writePortView(data);
        data.putLong("position", line.getBlockPos().asLong());
        data.putString("facing", line.facing().getSerializedName());
        data.putBoolean("paused", line.paused());
        data.putBoolean("redstone", line.redstoneControl());
        data.put("auto_eject", line.ejector.save());
        data.putBoolean("enabled", line.canRun());
        data.putLong("graph_revision", line.graphRevision());
        if (LineDebugCommands.enabled(owner) && !line.frozen()) {
            var options = LineDebugCommands.options(line);
            data.putBoolean("debug_enabled", true);
            data.putInt("debug_speed_limit", MekDevices.upgradeLimit(Upgrade.SPEED));
            data.putInt("debug_energy_limit", MekDevices.upgradeLimit(Upgrade.ENERGY));
            data.putInt("debug_factory_limit", options.maxFactoryTier());
            data.putBoolean("debug_large", options.large());
            data.putInt("debug_empowered_speed_limit", options.empoweredSpeedLimit());
            data.putInt("debug_empowered_energy_limit", options.empoweredEnergyLimit());
        }
        if (!line.frozen()) putGraph(line, data);
        return data;
    }

    private static ListTag towerView(LineBlockEntity line, GraphDefinition.Node node, TowerRuntime runtime) {
        var towers = runtime.snapshot();
        for (var tag : towers) {
            var entry = (CompoundTag) tag;
            int id = entry.getInt("id");
            for (var port : node.ports()) putContainerSlot(line, entry, node, port, id);
        }
        return towers;
    }

    private static void putContainerSlot(LineBlockEntity line, CompoundTag view, GraphDefinition.Node node, GraphDefinition.Port port, int tower) {
        if (line.containerSlots.isEmpty()) return;
        var source = line.containerSlots.stack(new TankContainerSlots.Slot(node.portSelection(port), tower));
        if (source.isEmpty()) return;
        view.put("source_" + port.id(), source.save(line.getLevel().registryAccess()));
        view.putBoolean("infinite_" + port.id(), TankContainerSlots.isSink(source));
    }

    private static void putGraph(LineBlockEntity line, CompoundTag view) {
        var graph = line.graph;
        boolean enabled = view.getBoolean("enabled");
        view.putLong("work_clock", graph.workClock.rate());
        view.putInt("time_multiplier", enabled ? graph.executions() : 0);
        view.putLong("energy_used", enabled ? graph.totalEnergyUsed() : 0);
        view.putInt("device_count", line.deviceCount());
        view.putInt("device_slots_used", line.deviceSlotsUsed());
        view.putInt("device_limit", McplConfig.controllerDeviceLimit());
        view.putInt("node_device_limit", McplConfig.nodeDeviceLimit());
        view.put("graph", graph.definitionTag());
        if (!line.equipmentTarget().isEmpty()) view.putString("equipment_target", line.equipmentTarget());
        var knownMaterials = graph.knownMaterials();
        var diagnostics = line.graph.diagnostics(line);
        for (var meter : graph.meters) meter.write(diagnostics.getCompound(Integer.toString(meter.id())));
        var states = new CompoundTag();
        graph.nodes.forEach((id, node) -> {
            var state = new CompoundTag();
            // 反推清单在设置目标前就要核对现有设备，首次预览也需要机器类型。
            if (!node.definition().external()) {
                state.putString("target_machine", node.definition().machine().name());
            }
            int pending = 0;
            var ports = node.definition().ports();
            for (int index = 0; index < ports.size(); index++) {
                if (!knownMaterials.get(id).containsKey(ports.get(index).id())) pending |= 1 << index;
            }
            state.putInt("pending_materials", pending);
            node.tanks().forEach((key, owned) -> {
                var tank = graph.visibleTank(node, key);
                state.putLong(key, tank.amount());
                state.putLong(key + "_capacity", tank.capacity());
            });
            var direct = graph.directPort(id);
            if (direct != null) state.putInt("direct_machine", direct.machine());
            for (var port : ports) putContainerSlot(line, state, node.definition(), port, 0);
            if (node.devices() != null) {
                putGroups(state, node.devices());
                // 客户端按同步的配方参数估算设备与升级，不在客户端重新查找自动配方。
                if (node.towers() == null && !node.definition().ports().isEmpty() && !node.execution().waitingForMaterial()) {
                    var op = cn.mcpl.graph.GraphRecipes.storageOperation(line.getLevel(), node.execution());
                    if (op != null) {
                        if (node.definition().machine() == GraphDefinition.Machine.PUMP) {
                            state.putBoolean("membrane_mode", cn.mcpl.graph.GraphRecipes.usesMembrane(node.execution()));
                        }
                        state.putInt("duration", op.duration());
                        state.putLong("extra", op.extraEnergy());
                        state.putLong("mult", op.energyMultiplier());
                        if (node.definition().machine() == GraphDefinition.Machine.ACTIVATING) {
                            var sun = node.devices().solarRates(line.getLevel());
                            state.putDouble("sun", sun.rate(false));
                            state.putDouble("large_sun", sun.rate(true));
                        }
                    }
                }
                putUpgradePools(state, node.devices());
            }
            if (!node.definition().external()) {
                var status = diagnostics.getCompound(Integer.toString(id));
                state.putString("reason", status.getString("reason"));
                state.putString("next", status.getString("next"));
            }
            if (node.installers() != null) putFactoryInstallers(state, node.installers());
            if (node.towers() != null) {
                state.put("towers", towerView(line, node.definition(), node.towers()));
                state.putInt("heater_default", node.towers().defaultPower());
            }
            if (node.definition().kind() == GraphDefinition.Kind.MACHINE) state.putLong("energy_used", enabled ? graph.energyUsed(id) : 0);
            states.put(Integer.toString(id), state);
        });
        view.put("graph_nodes", states);
        view.put("graph_diagnostics", diagnostics);
        var lines = new long[graph.definition.links().size()];
        for (int i = 0; i < lines.length; i++) lines[i] = graph.average(i);
        view.putLongArray("graph_flows", lines);
        view.putBoolean("processing", graph.hadWork());
        view.putBoolean("output_active", graph.hadOutput());
    }

    private static void putGroups(CompoundTag view, DeviceBay bay) {
        ListTag groups = new ListTag();
        for (var group : bay.groups()) {
            CompoundTag entry = DeviceSpecSaves.menuEntry(group.spec());
            entry.putInt("id", group.id());
            entry.putInt("count", group.count());
            entry.putInt("idle", group.idle());
            entry.putLong("completed_rate", group.completedRate());
            entry.putLong("used", group.used());
            var upgrades = new CompoundTag();
            MekDevices.counts(group.spec()).forEach((upgrade, level) -> upgrades.putInt(upgrade.getSerializedName(), level));
            entry.put("effective_upgrades", upgrades);
            if (group.batch() != null) {
                entry.putInt("participants", group.batch().participants());
                entry.putInt("remaining", group.batch().remaining());
                var progress = group.batch().state().buckets().keySet();
                entry.putInt("progress_min", progress.stream().mapToInt(Integer::intValue).min().orElse(0));
                entry.putInt("progress_max", progress.stream().mapToInt(Integer::intValue).max().orElse(0));
                entry.putInt("period", group.batch().period());
            }
            groups.add(entry);
        }
        view.put("groups", groups);
    }

    private static void putUpgradePools(CompoundTag view, DeviceBay bay) {
        CompoundTag pools = new CompoundTag();
        for (Type type : DeviceBay.NODE_TYPES) {
            if (!bay.accepts(type)) continue;
            CompoundTag pool = new CompoundTag();
            boolean hasPlan = false;
            for (Upgrade upgrade : Upgrade.values()) {
                if (!type.supports(upgrade)) continue;
                CompoundTag counts = new CompoundTag();
                var summary = bay.upgradeCounts(type, upgrade);
                counts.putInt("held", summary.held());
                counts.putInt("free", summary.free());
                counts.putInt("active", summary.active());
                counts.putInt("eligible", summary.eligible());
                if (MekDevices.empoweredPrerequisite(upgrade) != null) counts.putInt("qualified", summary.qualified());
                var target = bay.allocation(upgrade);
                if (target != null) {
                    hasPlan = true;
                    var request = new CompoundTag();
                    request.putInt("count", target.count());
                    request.putInt("level", target.level());
                    request.putLong("missing", bay.missing(target));
                    counts.put("target", request);
                }
                pool.put(upgrade.getSerializedName(), counts);
            }
            if (bay.returningUpgrades()) pool.putBoolean("returning", true);
            if (hasPlan) pool.putString("plan_status", bay.allocationStatus());
            pools.put(type.key(), pool);
        }
        view.put("upgrade_pools", pools);
    }

    private static void putFactoryInstallers(CompoundTag view, FactoryInstallers bay) {
        var summary = new CompoundTag();
        summary.putInt("from", bay.from());
        summary.putInt("stock", bay.stock());
        summary.putInt("reserved", bay.plannedCount());
        summary.putInt("progress", bay.progress());
        summary.putInt("duration", FactoryInstallers.INSTALL_TICKS);
        summary.putString("status", bay.status());
        view.put("installers", summary);
    }
}
