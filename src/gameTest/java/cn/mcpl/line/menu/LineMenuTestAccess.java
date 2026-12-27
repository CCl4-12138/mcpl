package cn.mcpl.line.menu;

import cn.mcpl.machine.UpgradeTarget;
import cn.mcpl.network.LinePackets;
import cn.mcpl.network.ProductionPackets;
import java.util.List;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.player.Player;

/** 让服务端 GameTest 直接驱动菜单的收包与快照逻辑，保留生产方法的包内访问。 */
public final class LineMenuTestAccess {
    private LineMenuTestAccess() {}

    public static void acceptView(LineMenu menu, CompoundTag view) { menu.acceptView(view); }
    public static CompoundTag buildView(LineMenu menu) { return menu.buildView(); }
    public static ProductionPackets.Reply calculate(LineMenu menu, Player player, ProductionPackets.Request packet) {
        return menu.calculate(player, packet);
    }
    public static void command(LineMenu menu, Player player, LinePackets.Command packet) { menu.command(player, packet); }
    public static void applyGraph(LineMenu menu, Player player, LinePackets.Edit packet) { menu.applyGraph(player, packet); }
    public static void applyDebugFill(LineMenu menu, Player player, LinePackets.DebugFill packet) { menu.applyDebugFill(player, packet); }
    public static void applyUpgrades(LineMenu menu, Player player, LinePackets.UpgradePlan packet) { menu.applyUpgrades(player, packet); }
    public static LinePackets.UpgradePlan upgradeRequest(LineMenu menu, int node, List<UpgradeTarget> targets) {
        return menu.upgradeRequest(node, targets);
    }
}
