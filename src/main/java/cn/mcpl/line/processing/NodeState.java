package cn.mcpl.line.processing;

import cn.mcpl.core.Tank;
import cn.mcpl.graph.GraphDefinition.Node;
import cn.mcpl.line.device.DeviceBay;
import cn.mcpl.line.device.FactoryInstallers;
import cn.mcpl.line.tower.TowerRuntime;
import java.util.Map;

/** 将节点定义和实际配方关联到当前库存、设备和加工状态。 */
public record NodeState(Node definition, Node execution, Map<String, Tank> tanks, NodeStorage storage,
                 ItemMachineRuntime machine, GraphMachine processor) {
    public Tank input() { return tanks.get(definition.processingInput()); }
    public Tank output() { return tanks.get(definition.processingOutput()); }
    public DeviceBay devices() { return machine != null ? machine.devices : processor == null ? null : processor.devices; }
    public TowerRuntime towers() { return processor == null ? null : processor.towers(); }
    public FactoryInstallers installers() { return machine != null ? machine.installers : processor == null ? null : processor.installers; }
    public boolean advanced() { return machine != null ? machine.advanced() : processor != null && processor.advanced(); }
    public boolean acceptsInput() {
        if (machine != null) return !machine.devices.groups().isEmpty();
        return processor == null || processor.acceptsInput(execution);
    }
}
