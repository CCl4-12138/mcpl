package cn.mcpl.client.screen;

import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.line.LineMenu;
import mekanism.api.Upgrade;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import org.jetbrains.annotations.Nullable;

record MachineNodeView(LineMenu menu, int id, MekDevices.Type type) {
    static final int ALL_TIERS = -1;

    record StackInfo(int count, int idle, int upgraded, int minLevel, int maxLevel) {}

    int target() { return LineMenu.GRAPH_TARGET + id; }

    CompoundTag state() {
        return menu.view().getCompound("graph_nodes").getCompound(Integer.toString(id));
    }

    StackInfo stackInfo(int rank, @Nullable Upgrade upgrade) {
        int count = 0;
        int idle = 0;
        int upgraded = 0;
        int minLevel = Integer.MAX_VALUE;
        int maxLevel = 0;
        for (Tag tag : state().getList("groups", Tag.TAG_COMPOUND)) {
            var group = (CompoundTag) tag;
            if (!type.key().equals(group.getString("type")) || rank != ALL_TIERS && group.getInt("tier") != rank) continue;
            int devices = group.getInt("count");
            count += devices;
            idle += group.getInt("idle");
            int level = upgrade == null ? 0 : group.getCompound("effective_upgrades").getInt(upgrade.getSerializedName());
            if (level > 0) {
                upgraded += devices;
                minLevel = Math.min(minLevel, level);
                maxLevel = Math.max(maxLevel, level);
            }
        }
        return new StackInfo(count, idle, upgraded, minLevel == Integer.MAX_VALUE ? 0 : minLevel, maxLevel);
    }
}
