package cn.mcpl.integration.mekanism;

import cn.mcpl.core.DeviceGroup.Spec;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import mekanism.api.Upgrade;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.fml.ModList;

/** Reads the optional addon's effective runtime settings and models its machine-specific overrides. */
final class MekEmpowered {
    static final String ID = "mekanism_empowered_unleashed";
    static final boolean LOADED = ModList.get().isLoaded(ID);
    private static final ResourceLocation INSERTER_CONFIG = ResourceLocation.fromNamespaceAndPath(ID, "inserter_config");

    private MekEmpowered() {}

    static Upgrade speed() { return LOADED ? Api.SPEED : null; }
    static Upgrade energy() { return LOADED ? Api.ENERGY : null; }

    static boolean isInserterConfig(DataComponentType<?> component) {
        return LOADED && INSERTER_CONFIG.equals(BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(component));
    }

    static int effectiveSpeed(Spec spec) { return spec.speed() == Upgrade.SPEED.getMax() ? spec.empoweredSpeed() : 0; }
    static int effectiveEnergy(Spec spec) { return spec.energy() == Upgrade.ENERGY.getMax() ? spec.empoweredEnergy() : 0; }

    static double speedMultiplier(Spec spec) {
        int level = effectiveSpeed(spec);
        return level == 0 ? 1 : Math.pow(value(Api.MULTIPLIER), level / (double) speed().getMax());
    }

    static double energyMultiplier(Spec spec) {
        int level = effectiveEnergy(spec);
        return level == 0 ? 1 : Math.pow(value(Api.MULTIPLIER), level / (double) energy().getMax());
    }

    static double ordinaryEnergyOffset(int speed, int energy) {
        return value(Api.ORDINARY_OFFSET) * Math.min(energy, Math.max(Upgrade.ENERGY.getMax(), speed));
    }

    static double stepCostMultiplier(Spec spec) {
        int speed = effectiveSpeed(spec);
        if (speed == 0) return 1;
        int maximum = speed().getMax();
        double offset = value(Api.EMPOWERED_OFFSET) * Math.min(effectiveEnergy(spec), Math.max(maximum, speed));
        return Math.pow(value(Api.MULTIPLIER), (2 * speed - offset) / maximum);
    }

    static long operationBaseline(Spec spec) {
        if (spec.speed() == 0) return 1;
        // 1.0.10's published bytecode replaces the baseline with its weighted limit.
        double progress = Math.min(1, spec.speed() / 32.0) * 0.75 + Math.min(1, effectiveSpeed(spec) / 32.0) * 0.25;
        return Math.max(1, (long) (Integer.MAX_VALUE / 2.0 * progress / (4 * Math.max(1, spec.speed()))));
    }

    static double largeEnergyCost(Spec spec, double cost, long tankCapacity, long operations) {
        double offset = value(Api.ORDINARY_OFFSET) * spec.energy() + value(Api.EMPOWERED_OFFSET) * effectiveEnergy(spec);
        double progress = Math.min(1, offset / (2 * Upgrade.ENERGY.getMax()));
        long portion = Math.max(1, Math.min(tankCapacity, operations));
        double cap = Math.max(1, Math.floor((double) Integer.MAX_VALUE / portion * (1 - progress)));
        return Math.max(1, Math.min(cost, cap));
    }

    static int pumpExtraOperations() {
        try {
            return (int) Api.PUMP_LIMIT.invokeExact();
        } catch (Throwable error) {
            throw new IllegalStateException("Cannot read the Empowered Unleashed pump limit", error);
        }
    }

    private static double value(MethodHandle setting) {
        try {
            return (double) setting.invokeExact();
        } catch (Throwable error) {
            throw new IllegalStateException("Cannot read Empowered Unleashed configuration", error);
        }
    }

    private static final class Api {
        private static final Upgrade SPEED = upgrade("getEMPOWERED_SPEED");
        private static final Upgrade ENERGY = upgrade("getEMPOWERED_ENERGY");
        private static final Object UTILS = utils();
        private static final MethodHandle MULTIPLIER = setting("empoweredMultiplierBase", double.class);
        private static final MethodHandle ORDINARY_OFFSET = setting("vanillaEnergyOffsetRate", double.class);
        private static final MethodHandle EMPOWERED_OFFSET = setting("empoweredEnergyOffsetRate", double.class);
        private static final MethodHandle PUMP_LIMIT = setting("maxOperationsPerTick", int.class);

        private static Upgrade upgrade(String method) {
            try {
                var api = Class.forName("dev.lapis256.mekanism_empowered.api.MekEmpUpgrade");
                return (Upgrade) api.getMethod(method).invoke(null);
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("Cannot read Empowered Unleashed upgrade " + method, error);
            }
        }

        private static Object utils() {
            try {
                return Class.forName("dev.lapis256.mekanism_empowered.unleashed.UnleashedUtils").getField("INSTANCE").get(null);
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("Cannot read Empowered Unleashed settings", error);
            }
        }

        private static MethodHandle setting(String name, Class<?> result) {
            try {
                return MethodHandles.publicLookup().findVirtual(UTILS.getClass(), name, MethodType.methodType(result)).bindTo(UTILS);
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("Cannot read Empowered Unleashed setting " + name, error);
            }
        }
    }
}
