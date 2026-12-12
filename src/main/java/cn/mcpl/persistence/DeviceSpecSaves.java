package cn.mcpl.persistence;

import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.core.DeviceIdentity;
import cn.mcpl.core.DeviceSlot;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;

/** 读写设备配置的既有存档字段，供机器组、加热器和菜单快照共用。 */
public final class DeviceSpecSaves {
    private DeviceSpecSaves() {}

    public static CompoundTag write(Spec spec) {
        var tag = commonFields(spec);
        writeIdentity(tag, spec.identity());
        return tag;
    }

    /** 菜单继续使用原有槽编号，不把持久化结构变化传播给客户端。 */
    public static CompoundTag menuEntry(Spec spec) {
        var tag = commonFields(spec);
        int slot = DeviceSlot.encode(spec.identity());
        if (slot != 0) tag.putInt("tier", slot);
        return tag;
    }

    private static CompoundTag commonFields(Spec spec) {
        CompoundTag tag = new CompoundTag();
        tag.putString("type", spec.type());
        tag.putInt("speed", spec.speed());
        tag.putInt("energy", spec.energy());
        if (spec.chemical() != 0) tag.putInt("chemical", spec.chemical());
        if (spec.stack() != 0) tag.putInt("stack", spec.stack());
        if (spec.membrane()) tag.putBoolean("membrane", true);
        if (spec.empoweredSpeed() != 0) tag.putInt("empowered_speed", spec.empoweredSpeed());
        if (spec.empoweredEnergy() != 0) tag.putInt("empowered_energy", spec.empoweredEnergy());
        tag.putBoolean("filter", spec.filter());
        tag.putBoolean("quiet", spec.muffling());
        return tag;
    }

    private static void writeIdentity(CompoundTag tag, DeviceIdentity identity) {
        tag.putString("variant", identity.variant().key());
        tag.putInt("factory_tier", identity.factoryTier());
    }

    /** 仅处理设备配置副本。旧版普通设备省略了 tier 字段。 */
    static void migrate12(CompoundTag tag) {
        if ((tag.contains("tier") && !tag.contains("tier", Tag.TAG_INT)) || tag.contains("variant") || tag.contains("factory_tier")) {
            throw new IllegalArgumentException("Invalid format 12 device");
        }
        var identity = DeviceSlot.decode(tag.getInt("tier"));
        if (identity == null) throw new IllegalArgumentException("Unknown format 12 device slot");
        tag.remove("tier");
        writeIdentity(tag, identity);
    }

    /** 菜单继续用槽编号表示变体，转换时不修改收到的组快照。 */
    public static Spec menuSpec(CompoundTag entry) {
        CompoundTag copy = entry.copy();
        migrate12(copy);
        return read(copy);
    }

    public static Spec read(CompoundTag tag) {
        if (tag.contains("tier") || !tag.contains("factory_tier", Tag.TAG_INT)) {
            throw new IllegalArgumentException("Invalid device fields");
        }
        var variant = DeviceIdentity.Variant.fromKey(tag.getString("variant"));
        var identity = new DeviceIdentity(variant, tag.getInt("factory_tier"));
        return new Spec(tag.getString("type"), tag.getInt("speed"), tag.getInt("energy"),
              tag.getBoolean("filter"), tag.getBoolean("quiet"), identity, tag.getInt("chemical"), tag.getInt("stack"),
              tag.getBoolean("membrane"), tag.getInt("empowered_speed"), tag.getInt("empowered_energy"));
    }
}
