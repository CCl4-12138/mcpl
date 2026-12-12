package cn.mcpl.line.processing;

import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.graph.GraphDefinition.Machine;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.integration.mekanism.MekDevices;
import org.jetbrains.annotations.Nullable;

/** 描述单通道的新批次周期、可参与次数和基础周期，供结算、诊断与扩容共用。 */
public record MachineWork(int period, long operationsPerChannel, int basePeriod) {
    /**
     * 根据设备配置取得工作参数。按配方计时的机器须提供配方。
     * 太阳能节点的并行量还需按光照修正，蒸馏塔由各塔的热状态单独结算。
     */
    public static MachineWork of(Machine machine, Spec spec, @Nullable GraphRecipes.Operation operation) {
        return switch (machine.model()) {
            case ITEM ->
                  new MachineWork(MekDevices.itemProcessingPeriod(spec), MekDevices.itemProcessingOperations(spec), 0);
            case PUMP -> new MachineWork(MekDevices.pumpPeriod(spec), MekDevices.pumpOperations(spec), 0);
            case SOLAR -> new MachineWork(1, MekDevices.solarParallelism(spec), 0);
            case IMMEDIATE ->
                  new MachineWork(1, MekDevices.immediateOperations(spec), 0);
            case TOWER -> throw new IllegalArgumentException("Evaporation uses tower work parameters");
            case TIMED, RECIPE_TIMED -> {
                int base = machine.basePeriod(operation);
                yield new MachineWork(MekDevices.progressPeriod(spec, base), MekDevices.progressOperations(spec, base), base);
            }
        };
    }

    /** 将配方中的逐 tick 试剂耗量换算为单次完整加工的预扣量，超出可表示范围时报算术错误。 */
    long inputUnits(Machine machine, Spec spec, GraphRecipes.Operation operation, String port, long units) {
        if (!operation.perTickChemical() || !GraphRecipes.SECOND_IN.equals(port)) return units;
        int base = basePeriod == 0 ? machine.basePeriod(operation) : basePeriod;
        return MekDevices.chemicalCharge(machine.device(), spec, units, period, base);
    }
}
