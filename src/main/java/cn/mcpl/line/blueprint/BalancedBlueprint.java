package cn.mcpl.line.blueprint;

import cn.mcpl.config.McplConfig;
import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDefinition.Machine;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.line.device.DeviceBay;
import cn.mcpl.machine.TowerAssembly;
import cn.mcpl.machine.UpgradePool;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import mekanism.api.Upgrade;

/** 配平蓝图只描述期望的装机结果，不持有设备、库存或运行状态。 */
public record BalancedBlueprint(GraphDefinition graph, List<Group> groups, List<TowerBank> towers) {
    /** 同一节点只有设备身份和每台升级完全相同才可合并，不能用升级总数取平均。 */
    public record Group(int node, Spec spec, int count) {
        public Group {
            if (count < 1 || count > McplConfig.nodeDeviceLimit()) throw new IllegalArgumentException("Invalid device count at node " + node);
        }
    }

    /** 一座塔的建造目标。无加热器时不携带功率，也不记录运行时的塔编号。 */
    public record Tower(int height, Optional<Heater> heater) {
        public Tower {
            Objects.requireNonNull(heater);
            if (height < TowerAssembly.MIN_HEIGHT || height > TowerAssembly.MAX_HEIGHT) throw new IllegalArgumentException("Invalid tower height");
        }
    }

    /** 加热器自身的配置和设定功率，不包含余热。 */
    public record Heater(Spec spec, int power) {
        public Heater {
            if (!Type.HEATER.valid(spec) || power < 0 || power > TowerAssembly.MAX_POWER) throw new IllegalArgumentException("Invalid heater");
        }
    }

    /** 按塔序保留各塔设置，默认功率 -1 表示新加热器沿用自身设置。 */
    public record TowerBank(int node, int defaultPower, List<Tower> units) {
        public TowerBank {
            units = List.copyOf(units);
            if (units.size() > TowerAssembly.MAX_PER_NODE || defaultPower < -1 || defaultPower > TowerAssembly.MAX_POWER) {
                throw new IllegalArgumentException("Invalid tower configuration at node " + node);
            }
        }
    }

    public BalancedBlueprint {
        Map<Integer, Machine> machines = new HashMap<>();
        for (var node : graph.nodes()) if (!node.external()) machines.put(node.id(), node.machine());
        groups = mergeGroups(machines, groups);
        towers = List.copyOf(towers);
        int total = 0;
        for (var bank : towers) {
            // 删除已核对的节点，重复的塔列表不能覆盖前一份目标。
            if (machines.remove(bank.node()) != Machine.EVAPORATING) throw new IllegalArgumentException("Invalid or duplicate tower node " + bank.node());
            total += bank.units().size();
            if (total > TowerAssembly.MAX_PER_CONTROLLER) throw new IllegalArgumentException("Too many towers");
        }
    }

    private static List<Group> mergeGroups(Map<Integer, Machine> machines, List<Group> groups) {
        // 多个加工批次可以引用同一种配置，按首次出现顺序汇总，供后续分批装机复用。
        Map<Integer, Map<Spec, Integer>> merged = new LinkedHashMap<>();
        Map<Integer, Integer> counts = new HashMap<>();
        Map<Integer, Map<Upgrade, Long>> pools = new HashMap<>();
        int slots = 0;
        for (var group : groups) {
            int id = group.node();
            var machine = machines.get(id);
            var spec = group.spec();
            if (machine == null || machine.device() == null || !machine.device().valid(spec)
                  || !MekDevices.clearIneligibleEmpowered(spec).equals(spec)) {
                throw new IllegalArgumentException("Unavailable device or unsupported upgrades at node " + id + ": " + spec);
            }
            // 大型机器按一台计入节点，按四格计入控制器。重复组同样占用额度。
            slots += spec.identity().weight() * group.count();
            if (slots > McplConfig.controllerDeviceLimit()) throw new IllegalArgumentException("Controller device limit exceeded");
            var bySpec = merged.computeIfAbsent(id, ignored -> new LinkedHashMap<>());
            bySpec.merge(spec, group.count(), Integer::sum);
            if (counts.merge(id, group.count(), Integer::sum) > McplConfig.nodeDeviceLimit() || bySpec.size() > DeviceBay.MAX_GROUPS) {
                throw new IllegalArgumentException("Device or group limit exceeded at node " + id);
            }
            var pool = pools.computeIfAbsent(id, ignored -> new HashMap<>());
            for (var entry : MekDevices.counts(spec).entrySet()) {
                if (pool.merge(entry.getKey(), (long) entry.getValue() * group.count(), Long::sum) > UpgradePool.MAX_HELD) {
                    throw new IllegalArgumentException("Upgrade pool limit exceeded at node " + id);
                }
            }
        }
        return merged.entrySet().stream().flatMap(node -> node.getValue().entrySet().stream()
              .map(entry -> new Group(node.getKey(), entry.getKey(), entry.getValue()))).toList();
    }

    public String encode() { return BalancedBlueprintCodec.encode(this); }
    public static BalancedBlueprint decode(String text) { return BalancedBlueprintCodec.decode(text); }
}
