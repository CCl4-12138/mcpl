package cn.mcpl.line.processing;

import cn.mcpl.machine.ProcessingHost;
import cn.mcpl.line.device.DeviceBay;
import cn.mcpl.config.McplConfig;
import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.core.Work;
import cn.mcpl.graph.GraphDefinition.Machine;
import cn.mcpl.graph.GraphDefinition.Node;
import cn.mcpl.graph.GraphDefinition.Port;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.integration.mekanism.MekStorage;
import cn.mcpl.integration.mekanism.SolarConditions;
import java.util.Map;
import mekanism.common.config.MekanismConfig;
import net.minecraft.core.registries.BuiltInRegistries;

/** 按设备组和配方计算当前及拆机后的节点容量，供库存显示与缩容校验共用。 */
public final class NodeStorage {
    private final ProcessingHost host;
    private final Node node;
    private final DeviceBay devices;
    private long recipeTick = Long.MIN_VALUE;
    private GraphRecipes.Operation recipe;
    private SolarConditions standardSolar, largeSolar;

    public NodeStorage(ProcessingHost host, Node node, DeviceBay devices) {
        this.host = host;
        this.node = node;
        this.devices = devices;
    }

    public long capacity(Port port) {
        return capacity(port, Map.of());
    }

    public long capacity(Port port, Map<DeviceBay.Group, Integer> removals) {
        var type = node.machine().device();
        var material = port.material();
        boolean item = material.medium() == Medium.ITEM;
        int itemLimit = item && material.known() ? BuiltInRegistries.ITEM.get(material.id()).getDefaultMaxStackSize() : 64;
        var operation = McplConfig.expandTickStorage() ? operation() : null;
        long capacity = 0;
        for (var group : devices.groups()) {
            int count = group.count() - removals.getOrDefault(group, 0);
            if (count == 0) continue;
            var spec = group.spec();
            long nativeCapacity = item
                  ? MekStorage.items(type, spec, port.input(), port.id().equals(GraphRecipes.SECOND_IN), itemLimit)
                  : MekStorage.tank(type, spec, material.medium() == Medium.FLUID, port.input());
            long expanded = operation == null ? 0 : tickWork(port, operation, spec, group.channels());
            capacity += Math.min(Integer.MAX_VALUE, Work.scaleOperations(Math.max(nativeCapacity, expanded), count));
            if (capacity >= Integer.MAX_VALUE) return Integer.MAX_VALUE;
        }
        return capacity;
    }

    private GraphRecipes.Operation operation() {
        var level = host.level();
        if (level == null || node.recipe().isEmpty()) return null;
        if (recipeTick != level.getGameTime()) {
            recipeTick = level.getGameTime();
            recipe = GraphRecipes.storageOperation(level, node);
            standardSolar = largeSolar = null;
        }
        return recipe;
    }

    private long tickWork(Port port, GraphRecipes.Operation operation, Spec spec, int channels) {
        var machine = node.machine();
        if (machine == Machine.PUMP) {
            if (!GraphRecipes.eligiblePump(node, spec)) return 0;
            operation = GraphRecipes.pumpYield(node, operation, spec);
            if (operation == null) return 0;
        }
        long units = (port.input() ? operation.inputs() : operation.outputs()).getOrDefault(port.id(), 0L);
        if (units == 0) return 0;
        var work = MachineWork.of(machine, spec, operation);
        if (port.input()) {
            try {
                units = work.inputUnits(machine, spec, operation, port.id(), units);
            } catch (ArithmeticException invalidCharge) {
                return 0;
            }
        }
        long operations = work.operationsPerChannel();
        // 扩容为光照峰值留空间，避免昼夜变化造成容量反复缩放。
        if (machine == Machine.ACTIVATING) operations = Work.scaleOperations(operations, solarPeak(spec));
        return Work.scaleOperations(units, Math.min(Integer.MAX_VALUE, Work.scaleOperations(operations, channels)));
    }

    private long solarPeak(Spec spec) {
        var level = host.level();
        var pos = host.position();
        if (spec.large()) {
            if (largeSolar == null) largeSolar = SolarConditions.measureLarge(level, pos);
        } else if (standardSolar == null) standardSolar = SolarConditions.measure(level, pos);
        double localPeak = (spec.large() ? largeSolar : standardSolar).peak();
        long peak = (long) Math.ceil(Math.max(localPeak, MekanismConfig.general.maxSolarNeutronActivatorRate.get()));
        return Math.max(1, peak);
    }
}
