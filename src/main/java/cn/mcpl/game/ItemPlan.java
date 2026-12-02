package cn.mcpl.game;

import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.entity.player.Inventory;
import net.neoforged.neoforge.items.IItemHandlerModifiable;
import net.neoforged.neoforge.items.wrapper.InvWrapper;
import net.neoforged.neoforge.items.wrapper.RangedWrapper;

/** Works on isolated copies. The caller commits only after every operation succeeds. */
final class ItemPlan {
    private final IItemHandlerModifiable inventory;
    private final ItemStack[] stacks;
    private final int inputs;
    private final int firstReturn;

    ItemPlan(IItemHandlerModifiable inventory) {
        this(inventory, DeviceBay.INPUTS);
    }

    ItemPlan(IItemHandlerModifiable inventory, int inputs) {
        this(inventory, inputs, inputs);
    }

    static ItemPlan backpack(Inventory inventory) {
        int size = Inventory.INVENTORY_SIZE;
        return new ItemPlan(new RangedWrapper(new InvWrapper(inventory), 0, size), size, 0);
    }

    private ItemPlan(IItemHandlerModifiable inventory, int inputs, int firstReturn) {
        this.inventory = inventory;
        this.inputs = inputs;
        this.firstReturn = firstReturn;
        stacks = new ItemStack[inventory.getSlots()];
        for (int i = 0; i < stacks.length; i++) stacks[i] = inventory.getStackInSlot(i).copy();
    }

    ItemStack stack(int index) { return stacks[index]; }
    void set(int index, ItemStack stack) { stacks[index] = stack; }

    boolean take(int slot, int count) {
        ItemStack stack = stacks[slot];
        if (count <= 0 || stack.getCount() < count) return false;
        stack.shrink(count);
        return true;
    }

    boolean takePlain(Item item, int count) {
        ItemStack plain = new ItemStack(item);
        for (int slot = 0; slot < inputs && count > 0; slot++) {
            ItemStack stack = stacks[slot];
            if (!ItemStack.isSameItemSameComponents(plain, stack)) continue;
            int taken = Math.min(count, stack.getCount());
            stack.shrink(taken);
            count -= taken;
        }
        return count == 0;
    }

    boolean give(ItemStack prototype, int count) {
        for (int pass = 0; pass < 2 && count > 0; pass++) {
            for (int slot = firstReturn; slot < stacks.length && count > 0; slot++) {
                ItemStack stack = stacks[slot];
                if (pass == 0 ? stack.isEmpty() || !ItemStack.isSameItemSameComponents(stack, prototype) : !stack.isEmpty()) continue;
                int space = Math.min(inventory.getSlotLimit(slot), prototype.getMaxStackSize()) - stack.getCount();
                int inserted = Math.min(count, space);
                if (inserted <= 0) continue;
                stacks[slot] = prototype.copyWithCount(stack.getCount() + inserted);
                count -= inserted;
            }
        }
        return count == 0;
    }

    void commit() {
        for (int i = 0; i < stacks.length; i++) {
            if (!ItemStack.matches(stacks[i], inventory.getStackInSlot(i))) inventory.setStackInSlot(i, stacks[i]);
        }
    }
}
