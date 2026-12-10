package cn.mcpl.machine;

import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import java.util.Collection;
import java.util.EnumMap;
import mekanism.api.Upgrade;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;

/** Stores the unassigned items. Effective allocations are owned by the device groups. */
public final class UpgradePool {
    public static final int MAX_HELD = 4096;
    private final EnumMap<Type, EnumMap<Upgrade, Integer>> free = new EnumMap<>(Type.class);

    public UpgradePool(Collection<Type> types) {
        for (Type type : types) free.put(type, new EnumMap<>(Upgrade.class));
    }

    public int available(Type type, Upgrade upgrade) {
        return free.get(type).getOrDefault(upgrade, 0);
    }

    public void change(Type type, Upgrade upgrade, int delta) {
        int count = available(type, upgrade) + delta;
        if (count < 0 || count > MAX_HELD || !type.supports(upgrade)) throw new IllegalArgumentException("Invalid upgrade pool balance");
        if (count == 0) free.get(type).remove(upgrade);
        else free.get(type).put(upgrade, count);
    }

    public static int delta(Spec from, Spec to, Upgrade upgrade, int count) {
        return (count(to, upgrade) - count(from, upgrade)) * count;
    }

    public static int count(Spec spec, Upgrade upgrade) {
        return switch (upgrade) {
            case SPEED -> spec.speed();
            case ENERGY -> spec.energy();
            case CHEMICAL -> spec.chemical();
            case FILTER -> spec.filter() ? 1 : 0;
            case MUFFLING -> spec.muffling() ? 1 : 0;
            default -> {
                if (upgrade == MekDevices.empoweredSpeed()) yield spec.empoweredSpeed();
                if (upgrade == MekDevices.empoweredEnergy()) yield spec.empoweredEnergy();
                if (MekDevices.isStackingUpgrade(upgrade)) yield spec.stack();
                yield MekDevices.isMembraneUpgrade(upgrade) && spec.membrane() ? 1 : 0;
            }
        };
    }

    public CompoundTag save() {
        CompoundTag data = new CompoundTag();
        free.forEach((type, available) -> {
            if (!available.isEmpty()) {
                CompoundTag node = new CompoundTag();
                available.forEach((upgrade, count) -> node.putInt(upgrade.getSerializedName(), count));
                data.put(type.key(), node);
            }
        });
        return data;
    }

    public void load(CompoundTag data) {
        free.values().forEach(EnumMap::clear);
        for (String key : data.getAllKeys()) {
            Type type = MekDevices.type(key);
            if (!free.containsKey(type) || !data.contains(key, Tag.TAG_COMPOUND)) throw new IllegalArgumentException("Invalid upgrade pool node");
            CompoundTag node = data.getCompound(key);
            int entries = 0;
            for (Upgrade upgrade : Upgrade.values()) {
                String name = upgrade.getSerializedName();
                if (!node.contains(name)) continue;
                int count = node.getInt(name);
                if (!node.contains(name, Tag.TAG_INT) || count <= 0) throw new IllegalArgumentException("Invalid upgrade pool item count");
                change(type, upgrade, count);
                entries++;
            }
            if (entries != node.size()) throw new IllegalArgumentException("Unknown upgrade in pool");
        }
    }
}
