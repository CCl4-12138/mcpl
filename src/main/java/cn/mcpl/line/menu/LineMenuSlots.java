package cn.mcpl.line.menu;

import cn.mcpl.network.LinePackets;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.Slot;
import org.jetbrains.annotations.Nullable;

/** 定义菜单中的背包槽位，并处理控制器未接收物品时的背包内快捷移动。 */
final class LineMenuSlots {
    private LineMenuSlots() {}

    static void addPlayerSlots(Inventory inventory, Consumer<Slot> add, BooleanSupplier visible) {
        for (int row = 0; row < 3; row++) {
            for (int column = 0; column < 9; column++) {
                add.accept(playerSlot(inventory, 9 + row * 9 + column, 9 + column * 18, 149 + row * 18, visible));
            }
        }
        for (int column = 0; column < 9; column++) {
            add.accept(playerSlot(inventory, column, 9 + column * 18, 207, visible));
        }
    }

    /** Slot 的坐标不可变。客户端切页时仅重建显示槽，保留背包索引和网络槽号。 */
    static void positionPlayerSlots(LineMenu menu, int firstX, BooleanSupplier visible) {
        if (menu.slots.getFirst().x == firstX) return;
        for (int i = 0; LineMenu.isPlayerSlot(i); i++) {
            Slot old = menu.slots.get(i);
            Slot slot = playerSlot((Inventory) old.container, old.getContainerSlot(), firstX + i % 9 * 18, old.y, visible);
            slot.index = old.index;
            menu.slots.set(i, slot);
        }
    }

    private static Slot playerSlot(Inventory inventory, int index, int x, int y, BooleanSupplier visible) {
        return new Slot(inventory, index, x, y) {
            @Override public boolean isActive() { return visible.getAsBoolean(); }
        };
    }

    /** 请求设备、物料等对应的存取操作；只在背包内移动时让菜单保留上一条反馈。 */
    static @Nullable LineMenu.Feedback quickMove(LineMenu menu, LineMenu.ServerAccess server, Player player,
          LinePackets.Command packet, int options) {
        int index = packet.action() == LineMenu.DASHBOARD_MOVE ? packet.target() : options;
        if (!LineMenu.isPlayerSlot(index)) return null;
        Slot source = menu.slots.get(index);
        if (!source.hasItem()) return null;
        if (server.frozen() || packet.revision() != server.revision()) {
            menu.quickMoveStack(player, index);
            return null;
        }
        int before = source.getItem().getCount();
        var feedback = server.quickMove(menu, player, packet, source);
        if (before == source.getItem().getCount() && feedback.key().isEmpty()) menu.quickMoveStack(player, index);
        return feedback;
    }
}
