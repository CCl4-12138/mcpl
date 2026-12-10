package cn.mcpl.line;

import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.graph.GraphDefinition.Machine;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.integration.mekanism.MekDevices;
import mekanism.common.tile.machine.TileEntityChemicalCrystallizer;
import mekanism.common.tile.machine.TileEntityChemicalDissolutionChamber;
import mekanism.common.tile.machine.TileEntityChemicalOxidizer;
import mekanism.common.tile.machine.TileEntityCombiner;
import mekanism.common.tile.machine.TileEntityMetallurgicInfuser;
import mekanism.common.tile.machine.TileEntityPaintingMachine;
import mekanism.common.tile.machine.TileEntityPigmentExtractor;
import mekanism.common.tile.machine.TileEntityPrecisionSawmill;
import mekanism.common.tile.prefab.TileEntityAdvancedElectricMachine;
import org.jetbrains.annotations.Nullable;

/** 描述单通道的新批次周期、可参与次数和基础周期，供结算、诊断与扩容共用。 */
record MachineWork(int period, long operationsPerChannel, int basePeriod) {
    /**
     * 根据设备配置取得工作参数。按配方计时的机器须提供配方。
     * 太阳能节点的并行量还需按光照修正，蒸馏塔由各塔的热状态单独结算。
     */
    static MachineWork of(Machine machine, Spec spec, @Nullable GraphRecipes.Operation operation) {
        return switch (machine) {
            case ENRICHING, CRUSHING, SMELTING ->
                  new MachineWork(MekDevices.itemProcessingPeriod(spec), MekDevices.itemProcessingOperations(spec), 0);
            case PUMP -> new MachineWork(MekDevices.pumpPeriod(spec), MekDevices.pumpOperations(spec), 0);
            case ACTIVATING -> new MachineWork(1, MekDevices.solarParallelism(spec), 0);
            case SEPARATING, ROTARY, INFUSING, CENTRIFUGING, WASHING, PIGMENT_MIXING ->
                  new MachineWork(1, MekDevices.immediateOperations(spec), 0);
            case EVAPORATING -> throw new IllegalArgumentException("Evaporation uses tower work parameters");
            default -> {
                int base = basePeriod(machine, operation);
                yield new MachineWork(MekDevices.progressPeriod(spec, base), MekDevices.progressOperations(spec, base), base);
            }
        };
    }

    /** 将配方中的逐 tick 试剂耗量换算为单次完整加工的预扣量，超出可表示范围时报算术错误。 */
    long inputUnits(Machine machine, Spec spec, GraphRecipes.Operation operation, String port, long units) {
        if (!operation.perTickChemical() || !GraphRecipes.SECOND_IN.equals(port)) return units;
        int base = basePeriod == 0 ? basePeriod(machine, operation) : basePeriod;
        return MekDevices.chemicalCharge(machine.device(), spec, units, period, base);
    }

    private static int basePeriod(Machine machine, GraphRecipes.Operation operation) {
        return switch (machine) {
            case OXIDIZING -> TileEntityChemicalOxidizer.BASE_TICKS_REQUIRED;
            case DISSOLVING -> TileEntityChemicalDissolutionChamber.BASE_TICKS_REQUIRED;
            case PURIFYING, INJECTING, COMPRESSING -> TileEntityAdvancedElectricMachine.BASE_TICKS_REQUIRED;
            case METALLURGIC_INFUSING -> TileEntityMetallurgicInfuser.BASE_TICKS_REQUIRED;
            case COMBINING -> TileEntityCombiner.BASE_TICKS_REQUIRED;
            case SAWING -> TileEntityPrecisionSawmill.BASE_TICKS_REQUIRED;
            case PIGMENT_EXTRACTING -> TileEntityPigmentExtractor.BASE_TICKS_REQUIRED;
            case PAINTING -> TileEntityPaintingMachine.BASE_TICKS_REQUIRED;
            case CRYSTALLIZING -> TileEntityChemicalCrystallizer.BASE_TICKS_REQUIRED;
            default -> operation.duration();
        };
    }
}
