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
import cn.mcpl.line.blueprint.EquipmentChecklist;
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

    /** 满电续装只允许使用目标实际分配的容量，重复点击不得重复扣机或充电。 */
    @GameTest(template = "internal_test")
    public static void chargedBlueprintResume(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        var type = Type.ENRICHER;
        var charged = type.spec(0, 8, false, false);
        var bare = type.spec(0, 0, false, false);
        for (boolean fits : List.of(false, true)) {
            helper.setBlock(pos, net.minecraft.world.level.block.Blocks.AIR);
            helper.setBlock(pos, McplMod.CONTROLLER.get());
            LineBlockEntity line = helper.getBlockEntity(pos);
            var groups = fits ? List.of(new Group(2, charged, 2))
                  : List.of(new Group(2, charged, 1), new Group(2, bare, 1));
            line.importTarget(new BalancedBlueprint(LineTestFixtures.enrichmentFixture().graph(), groups, List.of()), true);
            var bay = line.graph.nodes.get(2).devices();
            bay.installShared(MekMachineItems.withUpgrades(charged, 1), 1, type);
            bay.planNodeAllocation(type, 1, Upgrade.ENERGY, 8);
            long full = line.battery.capacity();
            line.battery.add(full, false);
            var player = helper.makeMockPlayer(GameType.SURVIVAL);
            var stack = MekMachineItems.withUpgrades(charged, 1);
            stack.set(MekanismDataComponents.ATTACHED_ENERGY, new AttachedEnergy(List.of(type.capacity(charged))));
            player.getInventory().setItem(0, stack.copy());
            EquipmentLoader.load(line, player);
            EquipmentLoader.load(line, player);
            int count = fits ? 2 : 1;
            helper.assertTrue(bay.count() == count && bay.allocated(type, Upgrade.ENERGY) == 8 * count
                  && bay.held(type, Upgrade.ENERGY) == 8 * count && line.battery.stored() == line.battery.capacity()
                  && line.battery.stored() == full + (fits ? type.capacity(charged) : 0)
                  && (fits ? player.getInventory().isEmpty() : ItemStack.matches(stack, player.getInventory().getItem(0))),
                  "Charged resume violated target or conservation, fits=" + fits);
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void zeroDeviceTargetReportsExcess(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var plan = new BalancedBlueprint(LineTestFixtures.enrichmentFixture().graph(), List.of(), List.of());
        line.importTarget(plan, true);
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var bay = line.graph.nodes.get(2).devices();
        bay.installShared(new ItemStack(Type.ENRICHER.item()), 1, Type.ENRICHER);
        var result = EquipmentLoader.load(line, player);
        var menu = LineTestFixtures.openMenu(line, player);
        var stage = EquipmentChecklist.calculate(plan, buildView(menu).getCompound("graph_nodes")).stages().getFirst();
        helper.assertTrue(stage.excess() && bay.count() == 1 && player.getInventory().isEmpty()
              && result.detail().equals(net.minecraft.network.chat.Component.translatable("mcpl.plan.conflict")),
              "Zero target must report extra equipment without removing it");
        menu.removed(player);
        helper.succeed();
    }

    /** 同节点异高、同高不同功率、跨节点均应保留多余散件，不受背包顺序影响。 */
    @GameTest(template = "internal_test")
    public static void matchHeatersBeforeSpendingLooseUpgrades(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        var quiet = Type.HEATER.spec(0, 0, false, true);
        var plain = Type.HEATER.spec(0, 0, false, false);
        var muffling = MekDevices.upgradeItems().get(Upgrade.MUFFLING);
        for (int mode = 0; mode < 3; mode++) {
            for (int slot = 0; slot <= 1; slot++) {
                helper.setBlock(pos, net.minecraft.world.level.block.Blocks.AIR);
                helper.setBlock(pos, McplMod.CONTROLLER.get());
                LineBlockEntity line = helper.getBlockEntity(pos);
                int other = mode == 2 ? 6 : 5;
                var first = new BalancedBlueprint.Tower(mode == 1 ? 3 : 4,
                      java.util.Optional.of(new BalancedBlueprint.Heater(quiet, 100)));
                var second = new BalancedBlueprint.Tower(3, java.util.Optional.of(new BalancedBlueprint.Heater(plain, 200)));
                var banks = other == 5 ? List.of(new BalancedBlueprint.TowerBank(5, 500, List.of(first, second)))
                      : List.of(new BalancedBlueprint.TowerBank(5, 500, List.of(first)), new BalancedBlueprint.TowerBank(6, 500, List.of(second)));
                var plan = new BalancedBlueprint(LineBlueprint.builtin("fusion_fuel").graph(), List.of(), banks);
                line.importTarget(plan, true);
                var towers = line.graph.nodes.get(5).towers();
                towers.assemble(first.height(), 1, null);
                line.graph.nodes.get(other).towers().assemble(3, 1, null);
                var player = helper.makeMockPlayer(GameType.SURVIVAL);
                var inv = player.getInventory();
                var charged = MekMachineItems.heater(quiet, 50);
                charged.set(MekanismDataComponents.ATTACHED_ENERGY, new AttachedEnergy(List.of(123L)));
                inv.setItem(slot, charged);
                inv.setItem(1 - slot, new ItemStack(Type.HEATER.item()));
                inv.setItem(2, new ItemStack(muffling));
                EquipmentLoader.load(line, player);
                EquipmentLoader.load(line, player);
                helper.assertTrue(inv.getItem(0).isEmpty() && inv.getItem(1).isEmpty() && inv.countItem(muffling) == 1
                      && line.battery.stored() == 123 && towers.blueprintTarget(5).units().contains(first)
                      && line.graph.nodes.get(other).towers().blueprintTarget(other).units().contains(second),
                      "Heater order or repeated load changed inventory or power: " + mode + "/" + slot);
                var menu = LineTestFixtures.openMenu(line, player);
                towers.powerAll(42, false);
                towers.power(1, 100);
                if (other == 5) towers.power(2, 200);
                var stage = EquipmentChecklist.calculate(plan, buildView(menu).getCompound("graph_nodes")).stages().stream()
                      .filter(s -> s.node() == 5).findFirst().orElseThrow();
                helper.assertTrue(stage.defaultMismatch() && stage.matched() == stage.required(), "Default power mismatch masked");
                EquipmentLoader.load(line, player);
                helper.assertTrue(towers.defaultPower() == 500 && inv.countItem(muffling) == 1, "Failed to restore default power");
                menu.removed(player);
            }
        }
        helper.succeed();
    }

    /** 手动装好高档组后，只提供低档组所需的物资；重载和重复装机都不能额外扣件。 */
    @GameTest(template = "internal_test")
    public static void resumePartialUpgradeCoverage(GameTestHelper helper) {
        var type = Type.ENRICHER;
        var pos = new BlockPos(1, 1, 1);
        for (int high : List.of(1, 8)) {
            int low = high == 1 ? 0 : 1;
            int tier = high == 1 ? 0 : 1;
            helper.setBlock(pos, net.minecraft.world.level.block.Blocks.AIR);
            helper.setBlock(pos, McplMod.CONTROLLER.get());
            LineBlockEntity line = helper.getBlockEntity(pos);
            var first = type.spec(high, 0, false, false);
            var second = type.spec(low, 0, false, false).withTier(tier);
            var plan = new BalancedBlueprint(LineTestFixtures.enrichmentFixture().graph(),
                  List.of(new Group(2, first, 1), new Group(2, second, 1)), List.of());
            line.importTarget(plan, true);
            var bay = line.graph.nodes.get(2).devices();
            bay.installShared(MekMachineItems.withUpgrades(first, 1), 1, type);
            bay.planNodeAllocation(type, 1, Upgrade.SPEED, high);
            helper.assertTrue(bay.allocated(type, Upgrade.SPEED) == high && bay.installShared(new ItemStack(type.item(tier)), 1, type)
                  .equals("mcpl.error.install_upgrade_shortage"), "Manual placement must still inherit upgrades");
            var registries = helper.getLevel().registryAccess();
            line.loadWithComponents(line.saveWithFullMetadata(registries), registries);
            var player = helper.makeMockPlayer(GameType.SURVIVAL);
            var inventory = player.getInventory();
            inventory.setItem(0, new ItemStack(type.item(tier)));
            if (low > 0) inventory.setItem(1, new ItemStack(MekDevices.upgradeItems().get(Upgrade.SPEED), low));
            EquipmentLoader.load(line, player);
            helper.assertTrue(inventory.isEmpty() && line.exportBalancedBlueprint().groups().size() == 2
                  && line.exportBalancedBlueprint().groups().containsAll(plan.groups()), "Wrong partial coverage " + high);
            inventory.setItem(0, new ItemStack(type.item(tier)));
            EquipmentLoader.load(line, player);
            helper.assertTrue(inventory.getItem(0).getCount() == 1 && line.deviceSlotsUsed() == 2, "Repeated load took an extra device");
        }
        helper.succeed();
    }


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
        helper.assertTrue(line.graph.nodes.get(3).devices().allocated(Type.SEPARATOR, Upgrade.SPEED) == 512
              && line.graph.nodes.get(4).devices().allocated(Type.CRUSHER, Upgrade.SPEED) == 0,
              "Incomplete node applied a partial loadout or blocked its neighbor");
        for (int i = 0; i < 16; i++) inventory.setItem(i, new ItemStack(energy, 64));
        EquipmentLoader.load(line, player);
        EquipmentLoader.load(line, player);
        helper.assertTrue(inventory.getItem(14).getCount() == 7 && inventory.getItem(15).getCount() == 64
              && inventory.countItem(energy) == 71, "Repeated load ignored manual stock or slot order");
        for (int i = 0; i < 3; i++) {
            var bay = line.graph.nodes.get(i + 3).devices();
            helper.assertTrue(bay.allocated(types.get(i), Upgrade.SPEED) == 512
                  && bay.allocated(types.get(i), Upgrade.ENERGY) == 512, "Target upgrades not applied");
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void resumeTowerConstruction(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        LineTestFixtures.placeGraph(helper, pos, LineBlueprint.builtin("fusion_fuel"));
        LineBlockEntity source = helper.getBlockEntity(pos);
        var original = source.graph.nodes.values().stream().filter(n -> n.towers() != null).findFirst().orElseThrow();
        var towers = original.towers();
        towers.assemble(4, 1, null);
        towers.assemble(3, 1, null);
        towers.attach(1, MekMachineItems.heater(Type.HEATER.spec(0, 0, false, true), 100));
        towers.attach(2, new ItemStack(Type.HEATER.item()));
        towers.powerAll(500, true);
        towers.power(1, 700);
        towers.power(2, 0);
        var plan = source.exportBalancedBlueprint();
        var copy = new BlockPos(3, 1, 1);
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(copy);
        line.importTarget(plan, true);
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var inv = player.getInventory();
        int node = original.definition().id();
        var bank = line.graph.nodes.get(node).towers();
        for (int height : List.of(3, 4)) {
            for (var part : cn.mcpl.machine.TowerAssembly.parts(height, 1)) inv.add(new ItemStack(part.item(), part.count()));
            EquipmentLoader.load(line, player);
            helper.assertTrue(inv.isEmpty() && bank.count() == height - 2, "Incomplete tower consumed parts or blocked smaller tower");
        }
        inv.setItem(0, new ItemStack(Type.HEATER.item(), 3));
        inv.setItem(1, new ItemStack(MekDevices.upgradeItems().get(Upgrade.MUFFLING)));
        EquipmentLoader.load(line, player);
        bank.powerAll(42, false);
        EquipmentLoader.load(line, player);
        var actual = bank.blueprintTarget(node);
        helper.assertTrue(actual.defaultPower() == 500 && actual.units().size() == 2 && actual.units().containsAll(towers.blueprintTarget(node).units())
              && inv.getItem(1).isEmpty() && inv.getItem(0).getCount() == 1, "Tower power, default or repeated heater consumption incorrect");
        bank.assemble(3, 1, null);
        bank.powerAll(99, true);
        EquipmentLoader.load(line, player);
        helper.assertTrue(bank.count() == 3 && bank.defaultPower() == 99 && inv.getItem(0).getCount() == 1, "Conflicting bank was overwritten");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void blueprintProtectsChargedAndConflictingNodes(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var type = Type.ENRICHER;
        line.importTarget(new BalancedBlueprint(LineTestFixtures.enrichmentFixture().graph(),
              List.of(new Group(2, type.spec(1, 0, false, false), 1)), List.of()), true);
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var inv = player.getInventory();
        var bay = line.graph.nodes.get(2).devices();
        bay.installShared(new ItemStack(type.item(1)), 1, type);
        inv.setItem(0, new ItemStack(type.item()));
        inv.setItem(1, new ItemStack(MekDevices.upgradeItems().get(Upgrade.SPEED)));
        EquipmentLoader.load(line, player);
        helper.assertTrue(bay.count() == 1 && !inv.getItem(0).isEmpty() && !inv.getItem(1).isEmpty(), "Conflict consumed materials");
        bay.forceStack(type, cn.mcpl.core.DeviceIdentity.standard(1), 1, ignored -> {});
        bay.installShared(new ItemStack(type.item()), 1, type);
        bay.deposit(type, Upgrade.ENERGY, new ItemStack(MekDevices.upgradeItems().get(Upgrade.ENERGY)));
        bay.planNodeAllocation(type, 1, Upgrade.ENERGY, 1);
        long full = line.battery.capacity();
        line.battery.add(full, false);
        EquipmentLoader.load(line, player);
        helper.assertTrue(line.battery.stored() == full && bay.allocated(type, Upgrade.ENERGY) == 1
              && bay.withdrawable(type, Upgrade.SPEED) == 1, "Blueprint destroyed excess energy or applied a partial change");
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
        helper.assertTrue(line.exportBalancedBlueprint().groups().size() == 3 && bay.allocated(type, Upgrade.SPEED) == 5,
              "Mixed factory and per-machine assignments were flattened");
        bay.returnUpgrades(false);
        bay.withdraw(type, Upgrade.SPEED, 1);
        command(menu, player, packet);
        helper.assertTrue(bay.held(type, Upgrade.SPEED) == 4, "Replay consumed another item");
        helper.succeed();
    }
}
