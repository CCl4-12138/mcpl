package cn.mcpl.persistence;

import cn.mcpl.McplMod;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import org.jetbrains.annotations.Nullable;

/** 在控制器物品上写入或读取方块快照，供主动打包和破坏掉落共用。 */
public final class PackedControllerItem {
    private PackedControllerItem() {}

    /** 将快照写入单件控制器物品，产线有名称时写入物品显示名。 */
    public static ItemStack create(CompoundTag snapshot, String lineName) {
        ItemStack stack = new ItemStack(McplMod.CONTROLLER_ITEM.get());
        stack.set(DataComponents.MAX_STACK_SIZE, 1);
        if (!lineName.isBlank()) {
            stack.set(DataComponents.ITEM_NAME, Component.translatable("mcpl.item.configured", Component.literal(lineName)));
        }
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(snapshot));
        return stack;
    }

    /** 返回用于放置恢复的快照副本，无数据时返回 null。 */
    public static @Nullable CompoundTag read(ItemStack stack) {
        var data = stack.get(DataComponents.CUSTOM_DATA);
        return data == null ? null : data.copyTag();
    }
}
