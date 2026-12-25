package cn.mcpl.line;

import static cn.mcpl.line.menu.LineMenuTestAccess.buildView;
import static cn.mcpl.line.menu.LineMenuTestAccess.command;

import cn.mcpl.McplMod;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.integration.mekanism.MekMachineItems;
import cn.mcpl.line.blueprint.BalancedBlueprint;
import cn.mcpl.line.blueprint.BalancedBlueprint.Group;
import cn.mcpl.line.menu.LineMenu;
import cn.mcpl.network.LinePackets;
import java.util.List;
import mekanism.api.Upgrade;
import mekanism.common.attachments.containers.energy.AttachedEnergy;
import mekanism.common.attachments.containers.item.AttachedItems;
import mekanism.common.registries.MekanismDataComponents;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 验证分批装机按真实库存续装，拒绝不安全设备和过期请求。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class EquipmentLoaderGameTests {
    private EquipmentLoaderGameTests() {}

    @GameTest(template = "internal_test")
    public static void loadMoreThanOneInventory(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var types = List.of(Type.SEPARATOR, Type.CRUSHER, Type.REACTION_CHAMBER);
        line.importTarget(new BalancedBlueprint(LineBlueprint.builtin("ethene").graph(), List.of(
              new Group(3, types.get(0).spec(8, 8, false, false), 64),
              new Group(4, types.get(1).spec(8, 8, false, false), 64),
              new Group(5, types.get(2).spec(8, 8, false, false), 64)), List.of()), true);
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var inventory = player.getInventory();
        var speed = MekDevices.upgradeItems().get(Upgrade.SPEED);
        var energy = MekDevices.upgradeItems().get(Upgrade.ENERGY);
        for (int i = 0; i < 3; i++) inventory.setItem(i, new ItemStack(types.get(i).item(), 64));
        for (int i = 3; i < 36; i++) inventory.setItem(i, new ItemStack(i < 27 ? speed : energy, 64));
        EquipmentLoader.load(line, player);
        helper.assertTrue(inventory.isEmpty() && line.deviceSlotsUsed() == 192
              && line.graph.nodes.get(4).devices().held(Type.CRUSHER, Upgrade.ENERGY) == 64, "First batch or node order incorrect");
        var registries = helper.getLevel().registryAccess();
        line.loadWithComponents(line.saveWithFullMetadata(registries), registries);
        line.graph.nodes.get(4).devices().deposit(Type.CRUSHER, Upgrade.ENERGY, new ItemStack(energy, 7));
        for (int i = 0; i < 16; i++) inventory.setItem(i, new ItemStack(energy, 64));
        EquipmentLoader.load(line, player);
        EquipmentLoader.load(line, player);
        helper.assertTrue(inventory.getItem(14).getCount() == 7 && inventory.getItem(15).getCount() == 64
              && inventory.countItem(energy) == 71, "Repeated load ignored manual stock or slot order");
        for (int i = 0; i < 3; i++) {
            var bay = line.graph.nodes.get(i + 3).devices();
            helper.assertTrue(bay.withdrawable(types.get(i), Upgrade.SPEED) == 512
                  && bay.withdrawable(types.get(i), Upgrade.ENERGY) == 512, "Unexpected upgrade activation or shortage");
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void loadSafeDevicesOnce(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var type = Type.ENRICHER;
        var spec = type.spec(2, 0, false, false);
        line.importTarget(new BalancedBlueprint(LineTestFixtures.enrichmentFixture().graph(), List.of(
              new Group(2, spec, 1), new Group(2, type.spec(1, 0, false, false), 1),
              new Group(2, spec.withTier(1), 1)), List.of()), true);
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var center = line.getBlockPos().getCenter();
        player.setPos(center.x, center.y, center.z);
        var inv = player.getInventory();
        var bad = new ItemStack(type.item());
        bad.set(MekanismDataComponents.ATTACHED_ITEMS, new AttachedItems(List.of(new ItemStack(Items.RAW_IRON))));
        inv.setItem(0, bad);
        var good = MekMachineItems.withUpgrades(spec, 1);
        good.set(MekanismDataComponents.ATTACHED_ENERGY, new AttachedEnergy(List.of(123L)));
        inv.setItem(1, good);
        inv.setItem(2, new ItemStack(type.item(), 4));
        inv.setItem(3, new ItemStack(type.item(1), 2));
        inv.setItem(4, new ItemStack(MekDevices.upgradeItems().get(Upgrade.SPEED), 10));
        var menu = line.createMenu(1, inv, player);
        player.containerMenu = menu;
        long session = buildView(menu).getLong("session");
        long revision = line.graphRevision();
        command(menu, player, new LinePackets.Command(1, session, 1, LineMenu.LOAD_TARGET, 0, 0, 0, revision - 1));
        helper.assertTrue(line.deviceSlotsUsed() == 0, "Stale request installed equipment");
        var packet = new LinePackets.Command(1, session, 2, LineMenu.LOAD_TARGET, 0, 0, 0, revision);
        command(menu, player, packet);
        var bay = line.graph.nodes.get(2).devices();
        helper.assertTrue(!bad.isEmpty() && inv.getItem(1).isEmpty() && inv.getItem(2).getCount() == 3
              && inv.getItem(3).getCount() == 1 && inv.getItem(4).getCount() == 7 && bay.count() == 3
              && bay.held(type, Upgrade.SPEED) == 5 && line.battery.stored() == 123, "Machine admission or upgrade accounting failed");
        bay.withdraw(type, Upgrade.SPEED, 1);
        command(menu, player, packet);
        helper.assertTrue(bay.held(type, Upgrade.SPEED) == 4, "Replay consumed another item");
        helper.succeed();
    }
}
