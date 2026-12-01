package cn.mcpl.game;

import cn.mcpl.McplMod;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

public final class LineMenu extends AbstractContainerMenu {
    @Nullable final LineBlockEntity line;
    private final ContainerData view;

    public LineMenu(int id, Inventory inventory) { this(id, inventory, null); }

    public LineMenu(int id, Inventory inventory, @Nullable LineBlockEntity line) {
        super(McplMod.LINE_MENU.get(), id);
        this.line = line;
        view = line == null ? new SimpleContainerData(18) : new ContainerData() {
            @Override public int get(int index) {
                if (index == 16) return line.paused() ? 1 : 0;
                if (index == 17) return line.redstoneControl() ? 1 : 0;
                long number = switch (index / 4) {
                    case 0 -> line.water.amount();
                    case 1 -> line.battery.stored();
                    case 2 -> line.fuel.amount();
                    default -> line.oxygen.amount();
                };
                return (int) ((number >>> ((index % 4) * 16)) & 0xffff);
            }
            @Override public void set(int index, int value) {}
            @Override public int getCount() { return 18; }
        };
        addDataSlots(view);
    }

    public long value(int field) {
        long result = 0;
        for (int word = 0; word < 4; word++) result |= (long) (view.get(field * 4 + word) & 0xffff) << (word * 16);
        return result;
    }

    public boolean paused() { return view.get(16) != 0; }
    public boolean redstoneControl() { return view.get(17) != 0; }
    @Override public boolean stillValid(Player player) { return line == null || line.contains(player); }
    @Override public ItemStack quickMoveStack(Player player, int index) { return ItemStack.EMPTY; }

    @Override public boolean clickMenuButton(Player player, int button) {
        if (line == null || !stillValid(player)) return false;
        if (button == 0) line.togglePause();
        else if (button == 1) line.toggleRedstone();
        else return false;
        return true;
    }
}
