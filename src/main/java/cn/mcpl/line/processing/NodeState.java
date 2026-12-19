package cn.mcpl.line.processing;

import cn.mcpl.core.Tank;
import cn.mcpl.core.LimitWindow;
import cn.mcpl.graph.GraphDefinition.Node;
import cn.mcpl.line.device.DeviceBay;
import cn.mcpl.line.device.FactoryInstallers;
import cn.mcpl.line.tower.TowerRuntime;
import java.util.Map;

/** 将节点定义和实际配方关联到当前库存、设备和加工状态。 */
public record NodeState(Node definition, Node execution, Map<String, Tank> tanks, NodeStorage storage,
                 ItemMachineRuntime machine, GraphMachine processor, LimitWindow history) {
    /** 结算后只记录实际受阻的原因，在制批次推进时忽略下一批的物料检查。 */
    public void sampleLimits(long elapsed, boolean running, boolean limited) {
        int flags = limited ? LimitWindow.POWER : 0;
        if (running && !advanced()) {
            int material = machine != null ? machine.materialLimits() : processor.materialLimits();
            // 在制批次已预扣原料。若所有设备都在等待续批供电，空槽不能算缺料。
            if (material != 0 && canStartBatch()) flags |= material;
        }
        history.sample(elapsed, running, flags);
    }

    private boolean canStartBatch() {
        if (devices() == null) return true;
        for (var group : devices().groups()) {
            if (group.batch() == null && !devices().waitingForMaintenance(group)
                  && (installers() == null || !installers().holds(group))) return true;
        }
        return false;
    }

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
