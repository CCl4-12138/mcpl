package cn.mcpl.game;

import net.neoforged.neoforge.common.ModConfigSpec;

public final class McplConfig {
    static final int HARD_NODE_DEVICE_LIMIT = 256;
    static final int HARD_CONTROLLER_DEVICE_LIMIT = 1024;
    static final ModConfigSpec.IntValue NODE_DEVICES;
    static final ModConfigSpec.IntValue CONTROLLER_DEVICES;
    static final ModConfigSpec.BooleanValue EXPAND_TICK_STORAGE;
    public static final ModConfigSpec SPEC;

    static {
        var builder = new ModConfigSpec.Builder();
        builder.push("devices");
        NODE_DEVICES = builder.comment("Maximum number of machines and factories installed in one production node.")
              .defineInRange("maxDevicesPerNode", 64, 1, HARD_NODE_DEVICE_LIMIT);
        CONTROLLER_DEVICES = builder.comment("Maximum equipment slots used across one controller. Large machines use four slots each.")
              .defineInRange("maxDevicesPerController", 256, 1, HARD_CONTROLLER_DEVICE_LIMIT);
        builder.pop();
        builder.push("storage");
        EXPAND_TICK_STORAGE = builder.comment("Expand machine buffers when their native capacity cannot hold one tick of processing work.")
              .define("expandToTickWork", false);
        builder.pop();
        SPEC = builder.build();
    }

    private McplConfig() {}

    static int nodeDeviceLimit() {
        return bounded(NODE_DEVICES, HARD_NODE_DEVICE_LIMIT);
    }

    static int controllerDeviceLimit() {
        return bounded(CONTROLLER_DEVICES, HARD_CONTROLLER_DEVICE_LIMIT);
    }

    static boolean expandTickStorage() {
        return SPEC.isLoaded() ? EXPAND_TICK_STORAGE.getAsBoolean() : EXPAND_TICK_STORAGE.getDefault();
    }

    private static int bounded(ModConfigSpec.IntValue value, int ceiling) {
        return Math.clamp(SPEC.isLoaded() ? value.getAsInt() : value.getDefault(), 1, ceiling);
    }
}
