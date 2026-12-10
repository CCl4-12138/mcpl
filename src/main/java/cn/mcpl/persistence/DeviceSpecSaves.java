package cn.mcpl.persistence;

import cn.mcpl.core.DeviceGroup.Spec;
import net.minecraft.nbt.CompoundTag;

/** 读写设备配置的既有存档字段，供机器组、加热器和菜单快照共用。 */
public final class DeviceSpecSaves {
    private DeviceSpecSaves() {}

    public static CompoundTag write(Spec spec) {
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
        if (spec.tier() != 0) tag.putInt("tier", spec.tier());
        return tag;
    }

    public static Spec read(CompoundTag tag) {
        return new Spec(tag.getString("type"), tag.getInt("speed"), tag.getInt("energy"),
              tag.getBoolean("filter"), tag.getBoolean("quiet"), tag.getInt("tier"), tag.getInt("chemical"), tag.getInt("stack"),
              tag.getBoolean("membrane"), tag.getInt("empowered_speed"), tag.getInt("empowered_energy"));
    }
}
