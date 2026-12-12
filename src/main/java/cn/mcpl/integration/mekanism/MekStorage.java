package cn.mcpl.integration.mekanism;

import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import mekanism.common.tile.machine.TileEntityAntiprotonicNucleosynthesizer;
import mekanism.common.tile.machine.TileEntityChemicalCrystallizer;
import mekanism.common.tile.machine.TileEntityChemicalDissolutionChamber;
import mekanism.common.tile.machine.TileEntityChemicalInfuser;
import mekanism.common.tile.machine.TileEntityChemicalOxidizer;
import mekanism.common.tile.machine.TileEntityChemicalWasher;
import mekanism.common.tile.machine.TileEntityElectricPump;
import mekanism.common.tile.machine.TileEntityElectrolyticSeparator;
import mekanism.common.tile.machine.TileEntityIsotopicCentrifuge;
import mekanism.common.tile.machine.TileEntityMetallurgicInfuser;
import mekanism.common.tile.machine.TileEntityPaintingMachine;
import mekanism.common.tile.machine.TileEntityPigmentExtractor;
import mekanism.common.tile.machine.TileEntityPigmentMixer;
import mekanism.common.tile.machine.TileEntityPressurizedReactionChamber;
import mekanism.common.tile.machine.TileEntityRotaryCondensentrator;
import mekanism.common.tile.machine.TileEntitySolarNeutronActivator;
import mekanism.common.tile.prefab.TileEntityAdvancedElectricMachine;
import net.neoforged.neoforge.fluids.FluidType;

/** 统一计算单台设备的物品槽和储罐容量，节点按安装台数汇总。 */
public final class MekStorage {
    private static final int ADVANCED_FACTORY_TANK = 10 * FluidType.BUCKET_VOLUME;
    private static final int EXTRA_TANK_MULTIPLIER = 256;

    private MekStorage() {}

    public static long items(Type type, Spec spec, boolean input, boolean secondary, int stackSize) {
        long slots = type == Type.COMBINER && secondary ? 1 : spec.identity().channels();
        long limit = stackSize;
        if (extraFactory(spec) && (type != Type.PAINTER || input)) {
            // Extras 四档高阶工厂每个加工槽依次容纳 8、16、32、64 组。
            limit *= 8L << (spec.identity().factoryTier() - 5);
        }
        return slots * limit;
    }

    public static long tank(Type type, Spec spec, boolean fluid, boolean input) {
        if (spec.large()) return MekDevices.largeTankCapacity(type, input);
        if (type == Type.PUMP) {
            if (input) return FluidType.BUCKET_VOLUME;
            return spec.advancedPump() ? 10_000L * FluidType.BUCKET_VOLUME : TileEntityElectricPump.MAX_FLUID;
        }
        if (spec.identity().factoryTier() != 0) return factoryTank(type, spec, fluid, input);
        return switch (type) {
            case SEPARATOR -> fluid ? TileEntityElectrolyticSeparator.MAX_FLUID : TileEntityElectrolyticSeparator.MAX_GAS;
            case ROTARY -> TileEntityRotaryCondensentrator.CAPACITY;
            case ACTIVATOR -> TileEntitySolarNeutronActivator.MAX_GAS;
            case INFUSER -> TileEntityChemicalInfuser.MAX_GAS;
            case OXIDIZER -> TileEntityChemicalOxidizer.MAX_GAS;
            case DISSOLUTION -> TileEntityChemicalDissolutionChamber.MAX_CHEMICAL;
            case CENTRIFUGE -> TileEntityIsotopicCentrifuge.MAX_GAS;
            case REACTION_CHAMBER -> fluid ? TileEntityPressurizedReactionChamber.MAX_FLUID : TileEntityPressurizedReactionChamber.MAX_GAS;
            case PURIFIER, INJECTOR, COMPRESSOR -> TileEntityAdvancedElectricMachine.MAX_GAS;
            case WASHER -> fluid ? TileEntityChemicalWasher.MAX_FLUID : TileEntityChemicalWasher.MAX_SLURRY;
            case CRYSTALLIZER -> TileEntityChemicalCrystallizer.MAX_CHEMICAL;
            case METALLURGIC_INFUSER -> TileEntityMetallurgicInfuser.MAX_INFUSE;
            case PIGMENT_EXTRACTOR -> TileEntityPigmentExtractor.MAX_PIGMENT;
            case PIGMENT_MIXER -> input ? TileEntityPigmentMixer.MAX_INPUT_PIGMENT : TileEntityPigmentMixer.MAX_OUTPUT_PIGMENT;
            case PAINTER -> TileEntityPaintingMachine.MAX_PIGMENT;
            case NUCLEOSYNTHESIZER -> TileEntityAntiprotonicNucleosynthesizer.MAX_GAS;
            default -> throw new IllegalArgumentException("No material tank on " + type);
        };
    }

    // 工厂有的罐由所有通道共享，有的按通道独立扩容，不能直接乘普通机容量。
    private static long factoryTank(Type type, Spec spec, boolean fluid, boolean input) {
        long channels = spec.identity().channels();
        boolean extras = extraFactory(spec);
        long shared = ADVANCED_FACTORY_TANK * channels;
        long extraShared = shared * (extras ? EXTRA_TANK_MULTIPLIER : 1);
        return switch (type) {
            case PURIFIER, INJECTOR, COMPRESSOR -> TileEntityAdvancedElectricMachine.MAX_GAS * channels
                  * (extras ? EXTRA_TANK_MULTIPLIER : 1);
            case METALLURGIC_INFUSER -> TileEntityMetallurgicInfuser.MAX_INFUSE * channels
                  * (extras ? EXTRA_TANK_MULTIPLIER : 1);
            case PAINTER -> extraShared;
            case REACTION_CHAMBER -> extras && !input ? shared * channels : extraShared;
            case WASHER -> fluid && extras ? extraShared : shared * channels;
            case CENTRIFUGE, CRYSTALLIZER -> shared * channels;
            case OXIDIZER, PIGMENT_EXTRACTOR -> shared * channels * (extras ? channels : 1);
            case DISSOLUTION -> input ? extraShared : shared * channels * (extras ? channels : 1);
            default -> throw new IllegalArgumentException("No material tank on factory " + type);
        };
    }

    private static boolean extraFactory(Spec spec) {
        return spec.identity().factoryTier() >= 5;
    }
}
