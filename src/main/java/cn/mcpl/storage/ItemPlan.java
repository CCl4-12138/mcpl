package cn.mcpl.storage;

import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.entity.player.Inventory;
import net.neoforged.neoforge.items.IItemHandlerModifiable;
import net.neoforged.neoforge.items.wrapper.InvWrapper;
import net.neoforged.neoforge.items.wrapper.RangedWrapper;

/** 在背包的副本上预演退回或扣除物品，调用方确认可接受结果后再提交。 */
public final class ItemPlan {
    private final IItemHandlerModifiable inventory;
    private final ItemStack[] stacks;

    public static ItemPlan backpack(Inventory inventory) {
        int size = Inventory.INVENTORY_SIZE;
        return new ItemPlan(new RangedWrapper(new InvWrapper(inventory), 0, size));
    }

    private ItemPlan(IItemHandlerModifiable inventory) {
        this.inventory = inventory;
        stacks = new ItemStack[inventory.getSlots()];
        for (int i = 0; i < stacks.length; i++) stacks[i] = inventory.getStackInSlot(i).copy();
    }

    /** 只消耗与标准物品组件相同的堆叠。数量不足时返回 false，调用方应丢弃这份预演。 */
    public boolean takePlain(Item item, int count) {
        ItemStack plain = new ItemStack(item);
        for (int slot = 0; slot < stacks.length && count > 0; slot++) {
            ItemStack stack = stacks[slot];
            if (!ItemStack.isSameItemSameComponents(plain, stack)) continue;
            int taken = Math.min(count, stack.getCount());
            stack.shrink(taken);
            count -= taken;
        }
        return count == 0;
    }

    public boolean give(ItemStack prototype, int count) {
        return giveAvailable(prototype, count) == 0;
    }

    public int giveUpTo(ItemStack prototype, int count) {
        return count - (int) giveAvailable(prototype, count);
    }

    /** 先合并已有堆叠，再使用空槽。返回预演中放不进背包的数量。 */
    public long giveAvailable(ItemStack prototype, long count) {
        for (int pass = 0; pass < 2 && count > 0; pass++) {
            for (int slot = 0; slot < stacks.length && count > 0; slot++) {
                ItemStack stack = stacks[slot];
                if (pass == 0 ? stack.isEmpty() || !ItemStack.isSameItemSameComponents(stack, prototype) : !stack.isEmpty()) continue;
                int space = Math.min(inventory.getSlotLimit(slot), prototype.getMaxStackSize()) - stack.getCount();
                int inserted = (int) Math.min(count, space);
                if (inserted <= 0) continue;
                stacks[slot] = prototype.copyWithCount(stack.getCount() + inserted);
                count -= inserted;
            }
        }
        return count;
    }

    public void commit() {
        for (int i = 0; i < stacks.length; i++) {
            if (!ItemStack.matches(stacks[i], inventory.getStackInSlot(i))) inventory.setStackInSlot(i, stacks[i]);
        }
    }
}
