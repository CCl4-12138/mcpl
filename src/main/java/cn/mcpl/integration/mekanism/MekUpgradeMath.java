package cn.mcpl.integration.mekanism;

import cn.mcpl.core.DeviceGroup.Spec;
import mekanism.api.Upgrade;
import mekanism.common.config.MekanismConfig;
import net.neoforged.fml.ModList;

/** Upgrade curves shared by device admission, production and diagnostics. */
final class MekUpgradeMath {
    private static final boolean UNLEASHED = ModList.get().isLoaded("mekanism_unleashed");
    private static final int VANILLA_UPGRADE_COUNT = 8;

    private MekUpgradeMath() {}

    static boolean unleashed() { return UNLEASHED || MekEmpowered.LOADED; }

    static double ticks(Spec spec, int baseTicks) {
        double ticks = baseTicks * Math.pow(multiplier(), -fraction(spec.speed(), Upgrade.SPEED));
        return MekEmpowered.LOADED ? ticks / MekEmpowered.speedMultiplier(spec) : ticks;
    }

    static long progressOperations(Spec spec, int baseTicks, int batchSize) {
        double rate = unleashed() ? Math.floor(1 / ticks(spec, baseTicks))
              : Math.pow(multiplier(), fraction(spec.speed(), Upgrade.SPEED)) / baseTicks;
        return (long) (Math.max(1, rate) * batchSize);
    }

    static long capacity(long base, Spec spec) {
        if (base == 0) return 0;
        double capacity = base * Math.pow(multiplier(), fraction(spec.energy(), Upgrade.ENERGY));
        return checkedEnergy(MekEmpowered.LOADED ? capacity * MekEmpowered.energyMultiplier(spec) : capacity);
    }

    static long stepCost(long base, Spec spec) {
        if (base == 0) return 0;
        double energy = MekEmpowered.LOADED ? MekEmpowered.ordinaryEnergyOffset(spec.speed(), spec.energy())
              : UNLEASHED ? Math.min(spec.energy(), Math.max(VANILLA_UPGRADE_COUNT, spec.speed())) : spec.energy();
        double cost = base * Math.pow(multiplier(), 2 * fraction(spec.speed(), Upgrade.SPEED) - fraction(energy, Upgrade.ENERGY));
        if (MekEmpowered.LOADED) return checkedEnergy(Math.ceil(cost * MekEmpowered.stepCostMultiplier(spec)));
        return checkedEnergy(UNLEASHED ? cost : Math.ceil(cost));
    }

    static double multiplier() { return MekanismConfig.general.maxUpgradeMultiplier.get(); }

    private static double fraction(double level, Upgrade upgrade) {
        return level / (unleashed() ? VANILLA_UPGRADE_COUNT : upgrade.getMax());
    }

    static long checkedEnergy(double value) {
        if (!Double.isFinite(value) || value < 0 || value >= Long.MAX_VALUE) throw new ArithmeticException("Mek value exceeds long range");
        return (long) value;
    }
}
