package cn.mcpl.line;

import static cn.mcpl.line.LineTestFixtures.enrichmentFixture;
import static cn.mcpl.line.LineTestFixtures.external;
import static cn.mcpl.line.LineTestFixtures.installMachine;
import static cn.mcpl.line.LineTestFixtures.material;
import static cn.mcpl.line.LineTestFixtures.placeGraph;
import static cn.mcpl.line.menu.LineMenuTestAccess.acceptView;
import static cn.mcpl.line.menu.LineMenuTestAccess.buildView;
import static cn.mcpl.line.menu.LineMenuTestAccess.command;

import cn.mcpl.line.menu.LineMenu;
import cn.mcpl.McplMod;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.integration.mekanism.MekDevices;
import com.mojang.authlib.GameProfile;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import mekanism.api.RelativeSide;
import mekanism.api.Upgrade;
import mekanism.common.registries.MekanismBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 验证菜单操作、库存交互和客户端请求在服务端的处理。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class LineMenuGameTests {
    private LineMenuGameTests() {}

    @GameTest(template = "internal_test")
    public static void controllerMenuOnlyMovesItemsBetweenPlayerSlots(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        placeGraph(helper, pos, enrichmentFixture());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var player = helper.makeMockPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var inventory = player.getInventory();
        var menu = LineTestFixtures.openMenu(line, inventory.player);
        helper.assertTrue(menu.slots.size() == net.minecraft.world.entity.player.Inventory.INVENTORY_SIZE
              && menu.slots.stream().allMatch(slot -> slot.container == inventory), "Controller still exposes hidden inventory slots");
        inventory.setItem(9, new ItemStack(Items.RAW_IRON, 4));
        helper.assertTrue(menu.quickMoveStack(player, 0).getCount() == 4 && inventory.getItem(9).isEmpty()
              && inventory.getItem(0).getCount() == 4, "Quick move did not transfer from the main inventory to the hotbar");
        helper.assertTrue(menu.quickMoveStack(player, 27).getCount() == 4 && inventory.getItem(0).isEmpty()
              && inventory.getItem(9).getCount() == 4, "Quick move did not transfer from the hotbar to the main inventory");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void controllerAllowsOnlyOnePlayerMenuAtATime(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var otherPosition = new BlockPos(3, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        helper.setBlock(otherPosition, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity other = helper.getBlockEntity(otherPosition);
        line.importBlueprint(LineBlueprint.builtin("ethene"));
        installMachine(helper, line, 3);
        var level = helper.getLevel();
        var first = new ServerPlayer(level.getServer(), level, new GameProfile(UUID.randomUUID(), "mcpl_menu_test"),
              ClientInformation.createDefault());
        var second = helper.makeMockPlayer(GameType.SURVIVAL);
        var center = line.getBlockPos().getCenter();
        first.setPos(center.x, center.y, center.z);
        second.setPos(center.x, center.y, center.z);

        var firstMenu = line.createMenu(1, first.getInventory(), first);
        helper.assertTrue(firstMenu != null, "The first player must open the controller");
        first.containerMenu = firstMenu;
        helper.assertTrue(firstMenu.stillValid(first) && !firstMenu.stillValid(second)
              && line.createMenu(1, second.getInventory(), second) == null,
              "The active menu must permit the owner and deny the other player");
        var otherMenu = other.createMenu(2, second.getInventory(), second);
        helper.assertTrue(otherMenu != null, "Another controller must remain available");
        second.containerMenu = otherMenu;
        helper.assertTrue(otherMenu.stillValid(second), "Different controllers must allow simultaneous use");
        otherMenu.removed(second);
        second.containerMenu = second.inventoryMenu;
        var water = line.fluidPort(RelativeSide.LEFT.getDirection(line.facing()));
        helper.assertTrue(water.fill(new FluidStack(Fluids.WATER, 500),
              net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE) == 500,
              "An open menu must not block pipe input");

        firstMenu.removed(first);
        first.containerMenu = first.inventoryMenu;
        var secondMenu = line.createMenu(3, second.getInventory(), second);
        helper.assertTrue(secondMenu != null, "Closing the first menu must let the next player in");
        second.containerMenu = secondMenu;
        firstMenu.removed(first);
        helper.assertTrue(secondMenu.stillValid(second), "A delayed close must not release another player's menu");

        second.setPos(center.x + 9, center.y, center.z);
        helper.assertTrue(!secondMenu.stillValid(second), "Walking out of range must invalidate the menu");
        var reopened = line.createMenu(4, first.getInventory(), first);
        helper.assertTrue(reopened != null, "An out-of-range menu must not block opening the controller");
        first.containerMenu = reopened;
        second.setPos(center.x, center.y, center.z);
        helper.assertTrue(!secondMenu.stillValid(second), "Returning to range must not reclaim a replaced menu");
        first.disconnect();
        helper.assertTrue(!reopened.stillValid(first) && line.createMenu(5, second.getInventory(), second) != null,
              "Disconnection must invalidate the old menu and allow another player in");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void graphItemQuickMovePreservesCursorAndOverflow(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        placeGraph(helper, pos, enrichmentFixture());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var node = line.graph.nodes.get(2);
        var definition = node.definition();
        var type = definition.machine().device();
        helper.assertTrue(node.devices().installShared(new ItemStack(type.item(), 3), 3, type).equals("mcpl.ok.installed"),
              "Three machines should provide room for multiple stacks");
        line.togglePause();
        var input = node.input();
        var output = node.output();
        helper.assertTrue(input.insert(130, false) == 130 && output.insert(65, false) == 65, "Could not stock the node");

        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var center = line.getBlockPos().getCenter();
        player.setPos(center.x, center.y, center.z);
        var inventory = player.getInventory();
        for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) inventory.setItem(slot, new ItemStack(Items.DIRT, 64));
        inventory.setItem(0, new ItemStack(Items.RAW_IRON, 60));
        inventory.setItem(1, ItemStack.EMPTY);
        var menu = line.createMenu(1, inventory, player);
        player.containerMenu = menu;
        acceptView(menu, buildView(menu));
        int machineInput = definition.portSelection(definition.port(GraphDefinition.IN));
        int machineOutput = definition.portSelection(definition.port(GraphDefinition.OUT));
        command(menu, player, menu.request(LineMenu.GRAPH_ITEM, machineInput, 0, LineMenu.TO_BACKPACK));
        helper.assertTrue(menu.getCarried().isEmpty() && inventory.countItem(Items.RAW_IRON) == 128 && input.amount() == 62,
              "Shift-click should merge a partial stack and fill a free slot");
        command(menu, player, menu.request(LineMenu.GRAPH_ITEM, machineInput, 0, LineMenu.TO_BACKPACK));
        helper.assertTrue(input.amount() == 62 && buildView(menu).getString("result").equals("mcpl.error.backpack"),
              "A full inventory should leave the buffer untouched and report the reason");
        command(menu, player, menu.request(LineMenu.GRAPH_ITEM, machineInput, 0, 0));
        helper.assertTrue(menu.getCarried().is(Items.RAW_IRON) && menu.getCarried().getCount() == 62 && input.amount() == 0,
              "An ordinary click should still put a stack on the cursor");
        command(menu, player, menu.request(LineMenu.GRAPH_ITEM, machineOutput, 0, LineMenu.TO_BACKPACK));
        helper.assertTrue(menu.getCarried().getCount() == 62 && output.amount() == 65,
              "A Shift-click with an occupied cursor should keep both stacks intact");

        inventory.clearContent();
        menu.setCarried(ItemStack.EMPTY);
        var outlet = line.graph.nodes.get(3).definition();
        helper.assertTrue(line.graph.portTank(outlet.id()) == output, "The controller outlet should share the machine buffer");
        command(menu, player, menu.request(LineMenu.GRAPH_ITEM, outlet.portSelection(outlet.externalPort()), 0, LineMenu.TO_BACKPACK));
        var dust = outlet.externalPort().material().item().getItem();
        helper.assertTrue(menu.getCarried().isEmpty() && output.amount() == 0 && inventory.countItem(dust) == 65,
              "Shift-clicking a controller outlet should move the shared stock to inventory once");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void dashboardQuickMoveFillsFixedInputsBeforeAutomaticInputs(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        var gravel = material(Medium.ITEM, "minecraft:gravel");
        var nodes = List.of(external(6, true, gravel, "right", 8, 100),
              new GraphDefinition.Node(7, GraphDefinition.Kind.MACHINE, "minecraft:gravel", "minecraft:sand", "", "", 90, 100, GraphDefinition.Machine.CRUSHING),
              external(1, true, material(Medium.ITEM, "minecraft:cobblestone"), "left", 8, 20),
              new GraphDefinition.Node(2, GraphDefinition.Kind.MACHINE, "minecraft:cobblestone", "minecraft:gravel", "", "", 90, 20, GraphDefinition.Machine.CRUSHING),
              external(4, true, gravel, "front", 8, 60),
              new GraphDefinition.Node(5, GraphDefinition.Kind.MACHINE, "minecraft:gravel", "minecraft:sand", "", "", 90, 60, GraphDefinition.Machine.CRUSHING));
        var links = List.of(new GraphDefinition.Link(6, 7), new GraphDefinition.Link(1, 2), new GraphDefinition.Link(4, 5));
        placeGraph(helper, pos, new LineBlueprint(new GraphDefinition("Ordered input", nodes, links, Set.of(RelativeSide.BACK), Set.of(1))));
        LineBlockEntity line = helper.getBlockEntity(pos);
        for (int id : new int[]{2, 5, 7}) installMachine(helper, line, id);
        line.togglePause();
        var first = line.graph.portTank(4);
        var second = line.graph.portTank(6);
        first.insert(first.space() - 1, false);
        second.insert(second.space() - 2, false);
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var center = line.getBlockPos().getCenter();
        player.setPos(center.x, center.y, center.z);
        var backpack = player.getInventory();
        var menu = line.createMenu(1, backpack, player);
        player.containerMenu = menu;
        acceptView(menu, buildView(menu));
        backpack.setItem(9, new ItemStack(Items.GRAVEL, 2));
        command(menu, player, menu.request(LineMenu.DASHBOARD_MOVE, 0, 0, 0));
        helper.assertTrue(first.space() == 0 && second.space() == 1 && backpack.getItem(9).isEmpty()
              && line.graph.nodes.get(1).definition().externalPort().material().item().is(Items.COBBLESTONE),
              "Fixed inputs must be filled in ID order ahead of the lower-ID automatic inlet");
        backpack.setItem(9, new ItemStack(Items.GRAVEL, 4));
        command(menu, player, menu.request(LineMenu.DASHBOARD_MOVE, 0, 0, 0));
        helper.assertTrue(backpack.getItem(9).isEmpty() && menu.getCarried().isEmpty() && line.graph.portTank(6).space() == 0
              && line.graph.portTank(1).amount() == 3 && line.graph.nodes.get(1).definition().externalPort().material().item().is(Items.GRAVEL),
              "Remaining gravel should switch the automatic inlet and fill its buffer");
        acceptView(menu, buildView(menu));
        backpack.setItem(9, new ItemStack(Items.GRAVEL, 64));
        command(menu, player, menu.request(LineMenu.DASHBOARD_MOVE, 0, 0, 0));
        helper.assertTrue(line.graph.portTank(1).space() == 0 && backpack.getItem(9).getCount() == 3 && backpack.getItem(0).isEmpty(),
              "A partial quick move must leave its remainder in the original backpack slot");
        backpack.setItem(9, new ItemStack(Items.BEDROCK));
        command(menu, player, menu.request(LineMenu.DASHBOARD_MOVE, 0, 0, 0));
        helper.assertTrue(backpack.getItem(9).isEmpty() && backpack.getItem(0).is(Items.BEDROCK) && line.feedProblem() == null,
              "Unrelated items should use the normal backpack move without reporting a failed production feed");
        helper.succeed();
    }

    /** 从主界面取出再经节点放回，两个入口必须共享同一份库存。 */
    @GameTest(template = "internal_test")
    public static void rightClickSplitsStockAndDepositsOne(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        placeGraph(helper, pos, "ethene");
        LineBlockEntity line = helper.getBlockEntity(pos);
        var node = line.graph.nodes.get(4);
        var type = node.definition().machine().device();
        var bay = node.devices();
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var menu = LineTestFixtures.openMenu(line, player);
        acceptView(menu, buildView(menu));
        int target = LineMenu.GRAPH_TARGET + 4;
        int right = LineMenu.SLOT_RIGHT;
        menu.setCarried(new ItemStack(type.item(), 5));
        command(menu, player, menu.request(LineMenu.NODE_INSTALL, target, 1, -1));
        helper.assertTrue(bay.count() == 1 && menu.getCarried().getCount() == 4, "Install one machine");
        command(menu, player, menu.request(LineMenu.NODE_INSTALL, target, 0, -1));
        var inlet = line.graph.nodes.get(2).definition();
        int external = inlet.portSelection(inlet.externalPort());
        int internal = node.definition().portSelection(node.definition().port(GraphDefinition.IN));
        node.input().insert(129, false);
        var take = menu.request(LineMenu.GRAPH_ITEM, external, 0, right);
        command(menu, player, take);
        command(menu, player, take);
        helper.assertTrue(menu.getCarried().getCount() == 64 && node.input().amount() == 65, "Limit to one stack after halving");
        command(menu, player, menu.request(LineMenu.GRAPH_ITEM, internal, 0, right));
        helper.assertTrue(menu.getCarried().getCount() == 63 && node.input().amount() == 66, "Deposit one");
        command(menu, player, menu.request(LineMenu.GRAPH_ITEM, internal, 0, 0));
        node.input().extract(124, false);
        command(menu, player, menu.request(LineMenu.GRAPH_ITEM, internal, 0, right));
        helper.assertTrue(menu.getCarried().getCount() == 3 && node.input().amount() == 2, "Odd buffer");
        command(menu, player, menu.request(LineMenu.GRAPH_ITEM, external, 0, 0));
        for (boolean pool : new boolean[]{true, false}) {
            int kind = pool ? Upgrade.SPEED.ordinal() : 0;
            int put = pool ? LineMenu.POOL_DEPOSIT : LineMenu.FACTORY_DEPOSIT;
            int get = pool ? LineMenu.POOL_WITHDRAW : LineMenu.FACTORY_WITHDRAW;
            var item = pool ? MekDevices.upgradeItems().get(Upgrade.SPEED) : MekDevices.factoryInstaller(2);
            menu.setCarried(new ItemStack(item, 5));
            command(menu, player, menu.request(put, target, kind, right));
            helper.assertTrue(menu.getCarried().getCount() == 4, "Single deposit " + item);
            command(menu, player, menu.request(put, target, kind, -1));
            command(menu, player, menu.request(get, target, kind, right));
            int left = pool ? bay.withdrawable(type, Upgrade.SPEED) : node.installers().stock();
            helper.assertTrue(menu.getCarried().is(item) && menu.getCarried().getCount() == 3 && left == 2, "Split " + item);
            command(menu, player, menu.request(put, target, kind, -1));
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void rightClickTowerHeatersPreservesOverflow(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        placeGraph(helper, pos, "fusion_fuel");
        LineBlockEntity line = helper.getBlockEntity(pos);
        var towers = line.graph.nodes.get(5).towers();
        towers.assemble(3, 3, null);
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var menu = LineTestFixtures.openMenu(line, player);
        acceptView(menu, buildView(menu));
        int target = LineMenu.GRAPH_TARGET + 5;
        var heater = MekDevices.Type.HEATER.item();
        menu.setCarried(new ItemStack(heater, 3));
        command(menu, player, menu.request(LineMenu.HEAT_FILL, target, 1, 0));
        helper.assertTrue(menu.getCarried().getCount() == 2, "Attach one");
        command(menu, player, menu.request(LineMenu.HEAT_FILL, target, 3, 0));
        var bag = player.getInventory();
        for (int i = 0; i < Inventory.INVENTORY_SIZE; i++) bag.setItem(i, new ItemStack(Items.DIRT, 64));
        command(menu, player, menu.request(LineMenu.HEAT_RETURN, target, 0, LineMenu.SLOT_RIGHT));
        helper.assertTrue(towers.ids().stream().filter(towers::hasHeater).count() == 3, "No partial removal");
        bag.clearContent();
        command(menu, player, menu.request(LineMenu.HEAT_RETURN, target, 0, LineMenu.SLOT_RIGHT));
        helper.assertTrue(towers.ids().stream().filter(towers::hasHeater).count() == 1 && bag.countItem(heater) == 2, "Return two heaters");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void installedStockQuickMovesOnlyWhatFits(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        placeGraph(helper, pos, "ethene");
        LineBlockEntity line = helper.getBlockEntity(pos);
        var node = line.graph.nodes.get(4);
        var type = node.definition().machine().device();
        var bay = node.devices();
        var machine = type.item();
        var installer = MekDevices.factoryInstaller(2);
        var speed = MekDevices.upgradeItems().get(Upgrade.SPEED);
        helper.assertTrue(bay.installShared(new ItemStack(machine, 5), 5, type).equals("mcpl.ok.installed")
              && bay.deposit(type, Upgrade.SPEED, new ItemStack(speed, 4)) == 4
              && node.installers().deposit(new ItemStack(installer, 4)) == 4, "Could not prepare equipment and loose upgrades");
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var center = line.getBlockPos().getCenter();
        player.setPos(center.x, center.y, center.z);
        var backpack = player.getInventory();
        var menu = line.createMenu(1, backpack, player);
        player.containerMenu = menu;
        acceptView(menu, buildView(menu));
        for (int i = 0; i < Inventory.INVENTORY_SIZE; i++) backpack.setItem(i, new ItemStack(Items.DIRT, 64));
        backpack.setItem(0, new ItemStack(machine, 62));
        backpack.setItem(1, new ItemStack(installer, 63));
        backpack.setItem(2, new ItemStack(speed, 63));
        int target = LineMenu.GRAPH_TARGET + node.definition().id();
        long fullInput = node.input().capacity();
        helper.assertTrue(fullInput > 0 && node.input().insert(fullInput, false) == fullInput,
              "Could not fill the buffer before checking rollback");
        command(menu, player, menu.request(LineMenu.STACK_REMOVE, target, 5, LineMenu.REMOVE_TO_BACKPACK));
        helper.assertTrue(buildView(menu).getString("result").equals("mcpl.error.remove_buffer") && menu.getCarried().isEmpty()
              && backpack.getItem(0).getCount() == 62 && bay.count() == 5 && node.input().amount() == fullInput,
              "A buffer refusal must leave the backpack and node unchanged even if two machines fit in the backpack");
        node.input().extract(fullInput, false);
        command(menu, player, menu.request(LineMenu.STACK_REMOVE, target, 5, LineMenu.REMOVE_TO_BACKPACK));
        helper.assertTrue(menu.getCarried().isEmpty() && backpack.countItem(machine) == 64 && bay.count() == 3,
              "Shift-click should move two machines into the existing stack and leave three installed");
        command(menu, player, menu.request(LineMenu.STACK_REMOVE, target, 3, LineMenu.REMOVE_TO_BACKPACK));
        helper.assertTrue(bay.count() == 3 && buildView(menu).getString("result").equals("mcpl.error.backpack"),
              "A full backpack must not remove machines");
        command(menu, player, menu.request(LineMenu.STACK_REMOVE, target, 3, LineMenu.REMOVE_HALF));
        helper.assertTrue(menu.getCarried().is(machine) && menu.getCarried().getCount() == 2 && bay.count() == 1,
              "Right-click should still take the rounded-up half to the cursor");
        menu.setCarried(ItemStack.EMPTY);
        command(menu, player, menu.request(LineMenu.FACTORY_WITHDRAW, target, 0, LineMenu.TO_BACKPACK));
        command(menu, player, menu.request(LineMenu.POOL_WITHDRAW, target, Upgrade.SPEED.ordinal(), LineMenu.TO_BACKPACK));
        helper.assertTrue(menu.getCarried().isEmpty() && backpack.countItem(installer) == 64 && node.installers().stock() == 3
              && backpack.countItem(speed) == 64 && bay.withdrawable(type, Upgrade.SPEED) == 3,
              "Installer and pending upgrade quick moves should both transfer the one item that fits");
        backpack.setItem(9, new ItemStack(machine, 2));
        command(menu, player, menu.request(LineMenu.NODE_MOVE, target, 0, 0));
        backpack.setItem(9, new ItemStack(installer));
        command(menu, player, menu.request(LineMenu.NODE_MOVE, target, 0, 0));
        backpack.setItem(9, new ItemStack(speed));
        command(menu, player, menu.request(LineMenu.NODE_MOVE, target, 0, 0));
        backpack.setItem(9, new ItemStack(Items.BAMBOO, 3));
        command(menu, player, menu.request(LineMenu.NODE_MOVE, target, 0, 0));
        helper.assertTrue(menu.getCarried().isEmpty() && backpack.getItem(9).isEmpty() && bay.count() == 3 && node.installers().stock() == 4
              && bay.withdrawable(type, Upgrade.SPEED) == 4 && node.input().amount() == 3 && node.output().amount() == 0,
              "The node quick move should route devices, installers, upgrades and ingredients to separate stores");
        var reactor = line.graph.nodes.get(5).definition();
        int reactorTarget = LineMenu.GRAPH_TARGET + reactor.id();
        backpack.setItem(9, new ItemStack(Items.WATER_BUCKET));
        command(menu, player, menu.request(LineMenu.NODE_MOVE, reactorTarget, 0, 0));
        var chemicalTank = MekanismBlocks.BASIC_CHEMICAL_TANK.asItem();
        backpack.setItem(9, new ItemStack(chemicalTank));
        command(menu, player, menu.request(LineMenu.NODE_MOVE, reactorTarget, 0, 0));
        var fluidSupply = new TankContainerSlots.Slot(reactor.portSelection(reactor.port("fluid_input")), 0);
        var chemicalOutput = new TankContainerSlots.Slot(reactor.portSelection(reactor.port(GraphRecipes.SECONDARY)), 0);
        helper.assertTrue(backpack.getItem(9).isEmpty() && line.containerSlots.stack(fluidSupply).is(Items.WATER_BUCKET)
              && line.containerSlots.stack(chemicalOutput).is(chemicalTank), "Filled and empty containers should reach the matching node slots");
        helper.succeed();
    }
}
