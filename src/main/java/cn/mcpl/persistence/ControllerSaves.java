package cn.mcpl.persistence;

import java.math.BigDecimal;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import org.jetbrains.annotations.Nullable;

/** 读写控制器的存档外层，产线图、容器和弹出设置由各自模块管理。 */
public final class ControllerSaves {
    private static final String STATE_KEY = "mcpl_state";
    private static final int STATE_VERSION = 13;
    private static final String ENERGY_KEY = "energy";
    private static final String GRAPH_KEY = "graph";

    private ControllerSaves() {}

    /** 携带控制器自身字段和各模块的存档数据，供方块实体恢复实际状态。 */
    public record State(long storedEnergy, BigDecimal energyFraction, boolean paused, boolean redstoneControl,
                       long graphRevision, CompoundTag autoEject, CompoundTag graph, CompoundTag containers, String equipmentTarget) {}

    /** 读取原始存档标签，缺失时返回 null，由调用方保留初始状态。 */
    public static @Nullable CompoundTag payload(CompoundTag snapshot) {
        return snapshot.contains(STATE_KEY) ? snapshot.getCompound(STATE_KEY) : null;
    }

    /** 校验版本和电量字段，返回待恢复的数据。校验失败时由控制器处理冻结。 */
    public static State read(CompoundTag state) {
        int version = state.getInt("version");
        if ((version != 12 && version != STATE_VERSION) || !state.contains(GRAPH_KEY, Tag.TAG_COMPOUND)) {
            throw new IllegalArgumentException("Unsupported controller state format");
        }
        long stored = state.getLong(ENERGY_KEY);
        if (stored < 0) throw new IllegalArgumentException("Negative controller energy");
        var fraction = new BigDecimal(state.getString("energy_fraction"));
        if (fraction.signum() < 0 || fraction.compareTo(BigDecimal.ONE) >= 0) throw new IllegalArgumentException("Invalid fractional energy");

        return new State(stored, fraction, state.getBoolean("paused"), state.getBoolean("redstone"),
              Math.max(0, state.getLong("graph_revision")), state.getCompound("auto_eject"),
              version == 12 ? migrateGraph12(state.getCompound(GRAPH_KEY)) : state.getCompound(GRAPH_KEY),
              state.getCompound("feed_containers"), state.getString("equipment_target"));
    }

    /** 仅迁移旧图副本中的三处设备配置。若附属缺失或数据无效，冻结时仍可原样写回旧图。 */
    private static CompoundTag migrateGraph12(CompoundTag original) {
        var graph = original.copy();
        var nodes = graph.getCompound("nodes");
        for (String key : nodes.getAllKeys()) {
            var node = nodes.getCompound(key);
            migrateGroups(node.getCompound("devices"));
            var processor = node.getCompound("processor");
            migrateGroups(processor.getCompound("devices"));
            for (var entry : processor.getCompound("towers").getList("towers", Tag.TAG_COMPOUND)) {
                var tower = (CompoundTag) entry;
                if (tower.contains("heater")) DeviceSpecSaves.migrate12(tower.getCompound("heater"));
            }
        }
        return graph;
    }

    private static void migrateGroups(CompoundTag devices) {
        for (var entry : devices.getList("groups", Tag.TAG_COMPOUND)) {
            DeviceSpecSaves.migrate12((CompoundTag) entry);
        }
    }

    /** 将当前状态写入方块快照，空容器槽沿用省略字段的存档格式。 */
    public static void write(CompoundTag snapshot, State data) {
        var state = new CompoundTag();
        state.putInt("version", STATE_VERSION);
        state.putLong(ENERGY_KEY, data.storedEnergy());
        state.putString("energy_fraction", data.energyFraction().toPlainString());
        state.putBoolean("paused", data.paused());
        state.putBoolean("redstone", data.redstoneControl());
        state.put("auto_eject", data.autoEject());
        // 旧存档没有此可选字段。只保存目标，不保存容易随手动装拆失效的进度。
        if (!data.equipmentTarget().isEmpty()) state.putString("equipment_target", data.equipmentTarget());
        state.put(GRAPH_KEY, data.graph());
        if (!data.containers().isEmpty()) state.put("feed_containers", data.containers());
        state.putLong("graph_revision", data.graphRevision());
        snapshot.put(STATE_KEY, state);
    }

    /** 冻结状态按原始标签写回，避免覆盖恢复失败的数据。 */
    public static void writeFrozen(CompoundTag snapshot, CompoundTag original) {
        snapshot.put(STATE_KEY, original.copy());
    }

    /** 取得已生成快照中的图数据，供破坏掉落流程调整该快照的库存。 */
    public static CompoundTag graphPayload(CompoundTag snapshot) {
        return snapshot.getCompound(STATE_KEY).getCompound(GRAPH_KEY);
    }
}
