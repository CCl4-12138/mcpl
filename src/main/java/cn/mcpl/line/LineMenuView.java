package cn.mcpl.line;

import cn.mcpl.config.McplConfig;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import java.util.List;
import mekanism.api.Upgrade;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.world.entity.player.Player;

/** 组装供客户端显示的菜单快照，包含控制器状态、节点库存和流程图诊断。 */
final class LineMenuView {
    private LineMenuView() {}

    static CompoundTag debugReply(int sequence, List<Component> messages) {
        var reply = new CompoundTag();
        reply.putInt("sequence", sequence);
        reply.put("messages", ComponentSerialization.CODEC.listOf().encodeStart(NbtOps.INSTANCE, messages).getOrThrow());
        return reply;
    }

    static CompoundTag build(LineBlockEntity line, Player owner, long session, LineMenu.Feedback feedback, String editError, CompoundTag debugReply) {
        CompoundTag data = new CompoundTag();
        data.putLong("session", session);
        data.putBoolean("frozen", line.frozen());
        line.writePortView(data);
        data.putLong("position", line.getBlockPos().asLong());
        data.putString("facing", line.facing().getSerializedName());
        data.putBoolean("paused", line.paused());
        data.putBoolean("redstone", line.redstoneControl());
        data.put("auto_eject", line.ejector.save());
        data.putBoolean("enabled", line.canRun());
        data.putString("result", feedback.key());
        data.putString("result_node", feedback.node());
        if (feedback.detail() != null) data.put("result_detail", ComponentSerialization.CODEC.encodeStart(NbtOps.INSTANCE, feedback.detail()).getOrThrow());
        data.putLong("graph_revision", line.graphRevision());
        data.putString("graph_error", editError);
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
        if (!debugReply.isEmpty()) data.put("debug_reply", debugReply);
        if (!line.frozen()) putGraph(line, data);
        return data;
    }

    private static ListTag towerView(LineBlockEntity line, GraphDefinition.Node node, TowerBay bay) {
        ListTag towers = new ListTag();
        for (var tower : bay.towers.values()) {
            CompoundTag entry = new CompoundTag();
            entry.putInt("id", tower.id);
            entry.putInt("height", tower.height);
            entry.putLong("input", tower.input.amount());
            entry.putLong("output", tower.output.amount());
            entry.putLong("input_capacity", tower.input.capacity());
            entry.putLong("output_capacity", tower.output.capacity());
            entry.putBoolean("busy", tower.batch != null);
            entry.putDouble("temperature", tower.temperature());
            entry.putLong("power", tower.power);
            entry.putLong("supplied", tower.supplied);
            entry.putBoolean("heater", tower.heater != null);
            entry.putDouble("transfer", tower.transfer);
            entry.putDouble("loss", tower.loss);
            entry.putDouble("rate", tower.rate);
            entry.putLong("produced", tower.produced);
            for (var port : node.ports()) putContainerSlot(line, entry, node, port, tower.id);
            towers.add(entry);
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
        view.putLong("energy_used", enabled ? graph.totalEnergyUsed() : 0);
        view.putInt("device_count", line.deviceCount());
        view.putInt("device_slots_used", line.deviceSlotsUsed());
        view.putInt("device_limit", McplConfig.controllerDeviceLimit());
        view.putInt("node_device_limit", McplConfig.nodeDeviceLimit());
        view.put("graph", graph.definitionTag());
        var knownMaterials = graph.knownMaterials();
        var states = new CompoundTag();
        graph.nodes.forEach((id, node) -> {
            var state = new CompoundTag();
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
                putUpgradePools(state, node.devices());
            }
            if (node.machine() != null) {
                state.putString("reason", node.machine().reason(line.getLevel()));
            }
            if (node.installers() != null) putFactoryInstallers(state, node.installers());
            if (node.processor() != null) state.putString("reason", node.processor().reason());
            if (node.towers() != null) state.put("towers", towerView(line, node.definition(), node.towers()));
            if (node.definition().kind() == GraphDefinition.Kind.MACHINE) state.putLong("energy_used", enabled ? graph.energyUsed(id) : 0);
            states.put(Integer.toString(id), state);
        });
        view.put("graph_nodes", states);
        view.put("graph_diagnostics", GraphDiagnostics.snapshot(line));
        var lines = new long[graph.definition.links().size()];
        for (int i = 0; i < lines.length; i++) lines[i] = graph.average(i);
        view.putLongArray("graph_flows", lines);
        view.putBoolean("processing", graph.hadWork());
        view.putBoolean("output_active", graph.hadOutput());
    }

    private static void putGroups(CompoundTag view, DeviceBay bay) {
        ListTag groups = new ListTag();
        for (var group : bay.groups()) {
            CompoundTag entry = DeviceBay.writeSpec(group.spec());
            entry.putInt("id", group.id());
            entry.putInt("count", group.count());
            entry.putInt("idle", group.idle());
            var upgrades = new CompoundTag();
            MekDevices.counts(group.spec()).forEach((upgrade, level) -> upgrades.putInt(upgrade.getSerializedName(), level));
            entry.put("effective_upgrades", upgrades);
            if (group.batch != null) {
                entry.putInt("participants", group.batch.participants());
                entry.putInt("remaining", group.batch.remaining());
                var progress = group.batch.state().buckets().keySet();
                entry.putInt("progress_min", progress.stream().mapToInt(Integer::intValue).min().orElse(0));
                entry.putInt("progress_max", progress.stream().mapToInt(Integer::intValue).max().orElse(0));
                entry.putInt("period", group.batch.period());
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
                counts.putInt("held", bay.held(type, upgrade));
                counts.putInt("free", bay.withdrawable(type, upgrade));
                counts.putInt("active", bay.allocated(type, upgrade));
                counts.putInt("eligible", bay.eligible(upgrade));
                if (MekDevices.empoweredPrerequisite(upgrade) != null) counts.putInt("qualified", bay.qualified(upgrade));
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
            if (bay.returningUpgrades()) {
                pool.putBoolean("returning", true);
                pool.putLong("return_energy_shortfall", bay.upgradeEnergyShortfall());
            }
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
