package cn.mcpl.line;

import static cn.mcpl.line.LineTestFixtures.draftNode;
import static cn.mcpl.line.LineTestFixtures.external;
import static cn.mcpl.line.LineTestFixtures.graphMachine;
import static cn.mcpl.line.LineTestFixtures.installMachine;
import static cn.mcpl.line.LineTestFixtures.material;
import static cn.mcpl.line.LineTestFixtures.placeGraph;
import static cn.mcpl.line.menu.LineMenuTestAccess.acceptView;
import static cn.mcpl.line.menu.LineMenuTestAccess.buildView;
import static cn.mcpl.line.menu.LineMenuTestAccess.command;
import static cn.mcpl.line.tower.TowerTestAccess.putTower;
import static cn.mcpl.line.tower.TowerTestAccess.towerAt;

import cn.mcpl.line.tower.TowerTestAccess.TowerFixture;
import cn.mcpl.line.menu.LineMenu;
import cn.mcpl.McplMod;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDraft;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.integration.mekanism.MekMachineItems;
import cn.mcpl.network.LinePackets;
import cn.mcpl.storage.ItemPlan;
import io.netty.buffer.Unpooled;
import java.util.List;
import java.util.Set;
import mekanism.api.Action;
import mekanism.api.chemical.ChemicalStack;
import mekanism.common.registries.MekanismBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 验证主界面和节点储罐的容器供料、装填及排空。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class TankContainerGameTests {
    private TankContainerGameTests() {}

    /** 模拟附属物品暂时从注册表消失，验证主界面及节点的输入、输出槽都能无损冻结和重放。 */
    @GameTest(template = "internal_test")
    public static void unreadableContainersPreserveController(GameTestHelper helper) {
        var level = helper.getLevel();
        var registries = level.registryAccess();
        var origin = new BlockPos(1, 1, 1);
        placeGraph(helper, origin, "ethene");
        LineBlockEntity line = helper.getBlockEntity(origin);
        installMachine(helper, line, 3);
        line.battery.add(8_000, false);
        var inlet = line.graph.nodes.get(1).definition();
        var separator = line.graph.nodes.get(3).definition();
        var outlet = line.graph.nodes.get(8).definition();
        var water = new TankContainerSlots.Slot(inlet.portSelection(inlet.externalPort()), 0);
        line.containerSlots.install(water, new ItemStack(Items.WATER_BUCKET));
        var valid = line.saveWithoutMetadata(registries);
        var pos = new BlockPos(2, 1, 1);
        for (int selection : List.of(water.selection(), separator.portSelection(separator.port(GraphDefinition.IN)),
              separator.portSelection(separator.port(GraphDefinition.OUT)), outlet.portSelection(outlet.externalPort()))) {
            var missing = valid.copy();
            var slots = missing.getCompound("mcpl_state").getCompound("feed_containers");
            var record = slots.getCompound(water.key()).copy();
            record.putString("id", "mcpl:missing_test_container");
            slots.put(Integer.toString(selection), record);
            helper.setBlock(pos, Blocks.AIR);
            helper.setBlock(pos, McplMod.CONTROLLER.get());
            LineBlockEntity copy = helper.getBlockEntity(pos);
            copy.loadWithComponents(missing.copy(), registries);
            LineBlockEntity.tick(level, copy.getBlockPos(), copy.getBlockState(), copy);
            helper.assertTrue(copy.frozen() && !copy.capabilitiesAvailable() && copy.containerSlots.isEmpty()
                  && copy.saveWithoutMetadata(registries).equals(missing), "Unreadable container lost at " + selection);
            var packed = copy.packed(registries);
            helper.setBlock(pos, Blocks.AIR);
            helper.setBlock(pos, McplMod.CONTROLLER.get());
            copy = helper.getBlockEntity(pos);
            McplMod.CONTROLLER.get().setPlacedBy(level, copy.getBlockPos(), copy.getBlockState(), null, packed);
            helper.assertTrue(copy.frozen() && copy.saveWithoutMetadata(registries).equals(missing),
                  "Packed controller lost its frozen data");
            copy.loadWithComponents(valid.copy(), registries);
            helper.assertTrue(!copy.frozen() && copy.capabilitiesAvailable() && copy.containerSlots.stack(water).is(Items.WATER_BUCKET)
                  && copy.saveWithoutMetadata(registries).equals(valid), "Valid snapshot did not restore");
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void localTankOperationsWorkOnHeldContainers(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        placeGraph(helper, origin, "fusion_fuel");
        LineBlockEntity line = helper.getBlockEntity(origin);
        var tank = line.graph.nodes.get(1).output();
        tank.restore(2_500);
        var cursor = new java.util.concurrent.atomic.AtomicReference<>(new ItemStack(Items.BUCKET));
        int water = 1 << 4;
        helper.assertTrue(LineRecovery.graphDump(line, water, 0, 2_500).equals("mcpl.error.pause_required"), "Running tank was dumped");
        line.togglePause();
        helper.assertTrue(LineRecovery.graphDrain(line, water, 0, cursor.get(), cursor::set).equals("mcpl.ok.drained")
              && cursor.get().is(Items.WATER_BUCKET) && tank.amount() == 1_500,
              "Water was not placed in the held container");
        helper.assertTrue(LineRecovery.graphDump(line, water, 0, 2_500).equals("mcpl.error.selection")
              && LineRecovery.graphDump(line, water, 0, 1_500).equals("mcpl.ok.dumped") && tank.amount() == 0,
              "Tank dump ignored the confirmed quantity");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void containersFeedOnlyMatchingInputTanks(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        placeGraph(helper, pos, "fusion_fuel");
        LineBlockEntity line = helper.getBlockEntity(pos);
        var world = helper.getLevel();
        line.replaceGraph(new GraphDefinition("Container feed", line.graph.definition.nodes(), List.of(new GraphDefinition.Link(1, 2))));
        installMachine(helper, line, 2);
        installMachine(helper, line, 9);
        var inlet = line.graph.nodes.get(1).definition();
        int water = inlet.portSelection(inlet.externalPort());
        var waterSlot = new TankContainerSlots.Slot(water, 0);
        var tank = line.graph.portTank(1);
        var cursor = new java.util.concurrent.atomic.AtomicReference<>(new ItemStack(Items.WATER_BUCKET));
        tank.insert(tank.space() - 500, false);
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var center = line.getBlockPos().getCenter();
        player.setPos(center.x, center.y, center.z);
        var menu = line.createMenu(1, player.getInventory(), player);
        player.containerMenu = menu;
        acceptView(menu, buildView(menu));
        player.getInventory().setItem(9, cursor.get());
        command(menu, player, menu.request(LineMenu.DASHBOARD_MOVE, 0, 0, 0));
        helper.assertTrue(player.getInventory().getItem(9).isEmpty() && menu.getCarried().isEmpty()
              && line.containerSlots.stack(waterSlot).is(Items.WATER_BUCKET), "The main menu did not quick-install the bucket");
        player.getInventory().setItem(9, new ItemStack(Items.LAVA_BUCKET));
        command(menu, player, menu.request(LineMenu.DASHBOARD_MOVE, 0, 0, 0));
        helper.assertTrue(player.getInventory().getItem(9).isEmpty() && player.getInventory().getItem(0).is(Items.LAVA_BUCKET)
              && line.containerSlots.stack(waterSlot).is(Items.WATER_BUCKET), "Quick move replaced the occupied slot or lost the lava bucket");
        LineBlockEntity.tick(world, line.getBlockPos(), line.getBlockState(), line);
        helper.assertTrue(tank.space() == 500 && line.containerSlots.stack(waterSlot).is(Items.WATER_BUCKET), "A full bucket was partly emptied into a small gap");
        tank.extract(tank.amount(), false);
        line.togglePause();
        LineBlockEntity.tick(world, line.getBlockPos(), line.getBlockState(), line);
        helper.assertTrue(tank.amount() == 0 && line.containerSlots.stack(waterSlot).is(Items.WATER_BUCKET), "The paused line drained the bucket");
        line.togglePause();
        LineBlockEntity.tick(world, line.getBlockPos(), line.getBlockState(), line);
        helper.assertTrue(tank.amount() == 1_000 && line.containerSlots.stack(waterSlot).is(Items.BUCKET), "The empty bucket did not stay in the supply slot");
        helper.assertTrue(LineRecovery.graphContainer(line, water, 0, ItemStack.EMPTY, cursor::set).isEmpty() && cursor.get().is(Items.BUCKET),
              "An empty bucket could not be picked up");
        tank.extract(tank.amount(), false);
        cursor.set(new ItemStack(Items.LAVA_BUCKET));
        helper.assertTrue(LineRecovery.graphContainer(line, water, 0, cursor.get(), cursor::set).equals("mcpl.error.feed_container")
              && cursor.get().is(Items.LAVA_BUCKET) && tank.amount() == 0, "The fixed water inlet accepted lava");

        var infuser = line.graph.nodes.get(9);
        var port = infuser.definition().port(GraphDefinition.IN);
        var chemical = new ChemicalStack(port.material().chemical(), 1_000);
        var container = new ItemStack(MekanismBlocks.BASIC_CHEMICAL_TANK.asItem());
        var capability = mekanism.common.capabilities.Capabilities.CHEMICAL.item();
        helper.assertTrue(container.getCapability(capability).insertChemical(chemical, Action.EXECUTE).isEmpty(), "Could not prepare the chemical tank");
        var input = infuser.tanks().get(port.id());
        input.insert(input.space() - 350, false);
        long initial = input.amount();
        int selection = infuser.definition().portSelection(port);
        var chemicalSlot = new TankContainerSlots.Slot(selection, 0);
        helper.assertTrue(LineRecovery.graphContainer(line, selection, 0, container, cursor::set).isEmpty() && cursor.get().isEmpty(),
              "The chemical tank could not be installed");
        LineBlockEntity.tick(world, line.getBlockPos(), line.getBlockState(), line);
        helper.assertTrue(input.amount() == initial + 350 && line.containerSlots.stack(chemicalSlot).getCapability(capability).getChemicalInTank(0).getAmount() == 650,
              "The machine input and held tank did not settle the same chemical quantity");
        input.extract(650, false);
        LineBlockEntity.tick(world, line.getBlockPos(), line.getBlockState(), line);
        helper.assertTrue(input.amount() == initial + 350 && line.containerSlots.stack(chemicalSlot).getCapability(capability).getChemicalInTank(0).isEmpty(),
              "The chemical tank did not resume feeding after space became available");
        helper.assertTrue(LineRecovery.graphContainer(line, selection, 0, ItemStack.EMPTY, cursor::set).isEmpty() && cursor.get().is(container.getItem()),
              "The empty chemical tank did not remain retrievable");
        helper.assertTrue(LineRecovery.graphContainer(line, infuser.definition().portSelection(infuser.definition().port(GraphDefinition.OUT)),
              0, new ItemStack(Items.BUCKET), cursor::set).equals("mcpl.error.output_container"), "A chemical output accepted a fluid bucket");

        var automaticPos = new BlockPos(2, 1, 1);
        helper.setBlock(automaticPos, McplMod.CONTROLLER.get());
        LineBlockEntity automatic = helper.getBlockEntity(automaticPos);
        var nodes = List.of(GraphDefinition.Node.external(1, GraphDefinition.Kind.INPUT, Medium.FLUID, "", 70, 40),
              draftNode(2, GraphDefinition.Kind.MACHINE, GraphDefinition.Machine.EVAPORATING));
        var graph = GraphDraft.compile(helper.getLevel(), "Automatic container feed", nodes, List.of(new GraphDefinition.Link(1, 2)),
              GraphDefinition.EMPTY.energyFaces(), Set.of(1), Set.of());
        automatic.replaceGraph(graph);
        helper.assertTrue(automatic.graph.nodes.get(2).towers().assemble(3, 1, null).equals("mcpl.ok.assembled"),
              "Could not assemble automatic container feed tower");
        var automaticPort = graph.nodes().getFirst();
        helper.assertTrue(LineRecovery.graphContainer(automatic, automaticPort.portSelection(automaticPort.externalPort()), 0,
              new ItemStack(Items.WATER_BUCKET), cursor::set).isEmpty() && cursor.get().isEmpty(), "The automatic inlet did not accept the bucket");
        LineBlockEntity.tick(world, automatic.getBlockPos(), automatic.getBlockState(), automatic);
        helper.assertTrue(automatic.graph.nodes.get(1).definition().externalPort().material().fluid() == Fluids.WATER,
              "A filled container did not trigger forward recipe matching through the automatic inlet");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void installedSinksSupplyOnlyWaterAndSurvivePacking(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        var copy = new BlockPos(2, 1, 1);
        for (String sinkId : List.of("just_sink:sink", "cookingforblockheads:white_sink")) {
            var id = ResourceLocation.parse(sinkId);
            if (!ModList.get().isLoaded(id.getNamespace())) continue;
            helper.setBlock(pos, Blocks.AIR);
            placeGraph(helper, pos, "fusion_fuel");
            LineBlockEntity line = helper.getBlockEntity(pos);
            var world = helper.getLevel();
            var inlet = line.graph.nodes.get(1).definition();
            var tower = line.graph.nodes.get(5).definition();
            var other = line.graph.nodes.get(3).definition();
            helper.assertTrue(line.graph.nodes.get(5).towers().assemble(3, 1, null).equals("mcpl.ok.assembled"),
                  "Could not assemble the sink's receiving tower");
            int selection = sinkId.startsWith("just_sink") ? inlet.portSelection(inlet.externalPort()) : tower.portSelection(tower.port(GraphDefinition.IN));
            var slot = new TankContainerSlots.Slot(selection, 0);
            var sink = net.minecraft.core.registries.BuiltInRegistries.ITEM.get(id);
            var player = helper.makeMockPlayer(GameType.SURVIVAL);
            var center = line.getBlockPos().getCenter();
            player.setPos(center.x, center.y, center.z);
            var menu = line.createMenu(1, player.getInventory(), player);
            player.containerMenu = menu;
            acceptView(menu, buildView(menu));
            player.getInventory().setItem(9, new ItemStack(sink, 2));
            command(menu, player, menu.request(LineMenu.DASHBOARD_MOVE, 0, 0, 0));
            var mainSlot = new TankContainerSlots.Slot(inlet.portSelection(inlet.externalPort()), 0);
            helper.assertTrue(player.getInventory().getItem(9).getCount() == 1 && line.containerSlots.stack(mainSlot).is(sink)
                  && menu.getCarried().isEmpty(), "Shift-click did not deposit exactly one sink: " + sinkId);
            helper.assertTrue(line.containerSlots.remove(mainSlot).is(sink), "Could not remove the quick-installed sink");
            menu.removed(player);
            var cursor = new java.util.concurrent.atomic.AtomicReference<>(new ItemStack(sink, 2));
            helper.assertTrue(!cursor.get().isEmpty() && LineRecovery.graphContainer(line, other.portSelection(other.port(GraphDefinition.IN)),
                  0, cursor.get(), cursor::set).equals("mcpl.error.water_source_port"), "Sink could not be resolved or accepted a heavy water tank: " + sinkId);
            helper.assertTrue(LineRecovery.graphContainer(line, selection, 0, cursor.get(), cursor::set).isEmpty()
                  && cursor.get().getCount() == 1 && line.containerSlots.stack(slot).is(sink), "Sink was not installed: " + sinkId);
            try {
                line.replaceGraph(GraphDefinition.EMPTY);
                helper.fail("An edit removed an installed sink");
            } catch (GraphDraft.Problem issue) {
                helper.assertTrue(issue.key().equals("mcpl.graph.draft_remove_tank_container"), "Edit reported the wrong failure");
            }
            helper.setBlock(copy, McplMod.CONTROLLER.get());
            LineBlockEntity restored = helper.getBlockEntity(copy);
            restored.loadWithComponents(line.packed(world.registryAccess()).get(DataComponents.CUSTOM_DATA).copyTag(), world.registryAccess());
            var tank = restored.graph.nodes.get(5).input();
            restored.togglePause();
            LineBlockEntity.tick(world, restored.getBlockPos(), restored.getBlockState(), restored);
            helper.assertTrue(tank.amount() == 0, "A paused line produced water");
            restored.togglePause();
            LineBlockEntity.tick(world, restored.getBlockPos(), restored.getBlockState(), restored);
            helper.assertTrue(tank.amount() > 0, "The packed sink did not supply water after restoration: " + sinkId);
            helper.assertTrue(LineRecovery.graphContainer(restored, selection, 0, ItemStack.EMPTY, cursor::set).isEmpty()
                  && cursor.get().is(sink) && restored.containerSlots.stack(slot).isEmpty(), "Installed sink could not be recovered");
            tank.extract(tank.amount(), false);
            LineBlockEntity.tick(world, restored.getBlockPos(), restored.getBlockState(), restored);
            helper.assertTrue(tank.amount() == 0, "Water was generated after the sink was removed");
            helper.setBlock(copy, Blocks.AIR);
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void singleTowerFeedContainerStaysWithItsTankAfterPacking(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        var copy = new BlockPos(2, 1, 1);
        placeGraph(helper, pos, "fusion_fuel");
        LineBlockEntity line = helper.getBlockEntity(pos);
        var world = helper.getLevel();
        var node = line.graph.nodes.get(5);
        putTower(node.towers(), new TowerFixture(1, 3, 1_000, 10_000, 10_000));
        int selection = node.definition().portSelection(node.definition().port(GraphDefinition.IN));
        var cursor = new java.util.concurrent.atomic.AtomicReference<>(new ItemStack(Items.WATER_BUCKET));
        helper.assertTrue(LineRecovery.graphContainer(line, selection, 1, cursor.get(), cursor::set).isEmpty() && cursor.get().isEmpty(),
              "Could not install a bucket in the individual tower");
        var inventory = helper.makeMockPlayer(GameType.SURVIVAL).getInventory();
        helper.assertTrue(node.towers().dismantle(1, ItemPlan.backpack(inventory), true).equals("mcpl.error.tank_slot_occupied"),
              "Force dismantle could discard the installed bucket");
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        LineBlockEntity restored = helper.getBlockEntity(copy);
        restored.loadWithComponents(line.packed(world.registryAccess()).get(DataComponents.CUSTOM_DATA).copyTag(), world.registryAccess());
        LineBlockEntity.tick(world, restored.getBlockPos(), restored.getBlockState(), restored);
        var restoredNode = restored.graph.nodes.get(5);
        var slot = new TankContainerSlots.Slot(selection, 1);
        helper.assertTrue(restoredNode.input().amount() == 1_000 && towerAt(restoredNode.towers(), 1).input().amount() == 1_000
              && restored.containerSlots.stack(slot).is(Items.BUCKET), "Packed tower feed did not go to its own tank or keep the drained bucket");
        var tower = towerAt(node.towers(), 1);
        helper.assertTrue(node.towers().attach(tower.id(), new ItemStack(Type.HEATER.item())).equals("mcpl.ok.heater")
              && node.towers().power(tower.id(), 7_120).equals("mcpl.ok.power"), "Could not prepare a configured heater");
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var center = line.getBlockPos().getCenter();
        player.setPos(center.x, center.y, center.z);
        var menu = line.createMenu(1, player.getInventory(), player);
        player.containerMenu = menu;
        acceptView(menu, buildView(menu));
        int target = LineMenu.GRAPH_TARGET + node.definition().id();
        var backpack = player.getInventory();
        for (int i = 0; i < Inventory.INVENTORY_SIZE; i++) backpack.setItem(i, new ItemStack(Items.DIRT, 64));
        command(menu, player, menu.request(LineMenu.DETACH, target, tower.id(), LineMenu.TO_BACKPACK));
        helper.assertTrue(tower.hasHeater() && tower.power() == 7_120 && buildView(menu).getString("result").equals("mcpl.error.backpack"),
              "A full backpack should leave the tower heater and its configuration attached");
        backpack.clearContent();
        command(menu, player, menu.request(LineMenu.GRAPH_CONTAINER, selection, tower.id(), LineMenu.TO_BACKPACK));
        helper.assertTrue(menu.getCarried().isEmpty() && line.containerSlots.stack(slot).isEmpty()
              && backpack.countItem(Items.WATER_BUCKET) == 1, "Shift-click should recover the individual tower's supply container");
        command(menu, player, menu.request(LineMenu.DETACH, target, tower.id(), LineMenu.TO_BACKPACK));
        helper.assertTrue(menu.getCarried().isEmpty() && !tower.hasHeater()
              && MekMachineItems.read(backpack.getItem(1)).power() == 7_120, "Shift-click did not recover the configured heater into the backpack");
        command(menu, player, menu.request(LineMenu.NODE_MOVE, target, tower.id(), 28));
        helper.assertTrue(tower.hasHeater() && tower.power() == 7_120 && backpack.getItem(1).isEmpty(),
              "A quick move from the backpack should install the heater in the selected tower and preserve its power setting");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void outputSlotsFillBucketsAndChemicalTanks(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var world = helper.getLevel();
        var outlet = external(1, false, material(Medium.FLUID, "minecraft:water"), "front", 160, 100);
        var infuser = LineBlueprint.builtin("fusion_fuel").graph().nodes().stream().filter(node -> node.id() == 9).findFirst().orElseThrow();
        line.replaceGraph(new GraphDefinition("Collect output", List.of(outlet, infuser), List.of()));
        installMachine(helper, line, 9);
        int water = outlet.portSelection(outlet.externalPort());
        var bucketSlot = new TankContainerSlots.Slot(water, 0);
        var tank = line.graph.portTank(1);

        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var center = line.getBlockPos().getCenter();
        player.setPos(center.x, center.y, center.z);
        var menu = line.createMenu(1, player.getInventory(), player);
        player.containerMenu = menu;
        acceptView(menu, buildView(menu));
        menu.setCarried(new ItemStack(Items.BUCKET, 2));
        command(menu, player, menu.request(LineMenu.GRAPH_CONTAINER, water, 0, 0));
        helper.assertTrue(menu.getCarried().getCount() == 1 && line.containerSlots.stack(bucketSlot).is(Items.BUCKET),
              "The outlet did not hold one empty bucket before producing water");
        tank.restore(999);
        LineBlockEntity.tick(world, line.getBlockPos(), line.getBlockState(), line);
        helper.assertTrue(tank.amount() == 999 && line.containerSlots.stack(bucketSlot).is(Items.BUCKET), "A bucket filled before reaching 1000 mB");
        tank.restore(1_500);
        line.togglePause();
        LineBlockEntity.tick(world, line.getBlockPos(), line.getBlockState(), line);
        helper.assertTrue(tank.amount() == 1_500 && line.containerSlots.stack(bucketSlot).is(Items.BUCKET), "A paused line filled its output bucket");
        line.togglePause();
        LineBlockEntity.tick(world, line.getBlockPos(), line.getBlockState(), line);
        LineBlockEntity.tick(world, line.getBlockPos(), line.getBlockState(), line);
        helper.assertTrue(tank.amount() == 500 && line.containerSlots.stack(bucketSlot).is(Items.WATER_BUCKET), "The full bucket did not stop collecting water");

        var output = infuser.port(GraphDefinition.OUT);
        int chemicalSelection = infuser.portSelection(output);
        var chemicalSlot = new TankContainerSlots.Slot(chemicalSelection, 0);
        var chemicalTank = line.graph.nodes.get(infuser.id()).output();
        var container = new ItemStack(MekanismBlocks.BASIC_CHEMICAL_TANK.asItem());
        var capability = mekanism.common.capabilities.Capabilities.CHEMICAL.item();
        long capacity = container.getCapability(capability).getChemicalTankCapacity(0);
        var cursor = new java.util.concurrent.atomic.AtomicReference<>(container);
        helper.assertTrue(LineRecovery.graphContainer(line, chemicalSelection, 0, cursor.get(), cursor::set).isEmpty() && cursor.get().isEmpty(),
              "The machine output did not accept an empty chemical tank");
        chemicalTank.insert(300, false);
        LineBlockEntity.tick(world, line.getBlockPos(), line.getBlockState(), line);
        var first = line.containerSlots.stack(chemicalSlot).getCapability(capability).getChemicalInTank(0);
        helper.assertTrue(first.is(output.material().chemical()) && first.getAmount() == 300 && chemicalTank.amount() == 0,
              "The machine product did not enter the chemical tank");
        long remaining = capacity - 300 + 123;
        for (int tick = 0; tick < 128 && (remaining > 0 || chemicalTank.amount() > 123); tick++) {
            remaining -= chemicalTank.insert(remaining, false);
            LineBlockEntity.tick(world, line.getBlockPos(), line.getBlockState(), line);
        }
        LineBlockEntity.tick(world, line.getBlockPos(), line.getBlockState(), line);
        helper.assertTrue(chemicalTank.amount() == 123 && line.containerSlots.stack(chemicalSlot).getCapability(capability).getChemicalInTank(0).getAmount() == capacity,
              "A full chemical tank must leave 123 mB in the machine, found " + chemicalTank.amount());

        var packedPos = new BlockPos(2, 1, 1);
        helper.setBlock(packedPos, McplMod.CONTROLLER.get());
        LineBlockEntity restored = helper.getBlockEntity(packedPos);
        restored.loadWithComponents(line.packed(world.registryAccess()).get(DataComponents.CUSTOM_DATA).copyTag(), world.registryAccess());
        helper.assertTrue(LineRecovery.graphContainer(restored, water, 0, ItemStack.EMPTY, cursor::set).isEmpty() && cursor.get().is(Items.WATER_BUCKET),
              "The outlet bucket did not survive packing and restore to the cursor");
        helper.assertTrue(LineRecovery.graphContainer(restored, chemicalSelection, 0, ItemStack.EMPTY, cursor::set).isEmpty()
              && cursor.get().getCapability(capability).getChemicalInTank(0).getAmount() == capacity, "The filled chemical tank did not survive packing");
        var fluidContainer = new ItemStack(MekanismBlocks.BASIC_FLUID_TANK.asItem());
        helper.assertTrue(LineRecovery.graphContainer(restored, water, 0, fluidContainer, cursor::set).isEmpty(), "The outlet rejected an empty fluid tank");
        LineBlockEntity.tick(world, restored.getBlockPos(), restored.getBlockState(), restored);
        var collected = restored.containerSlots.stack(bucketSlot).getCapability(Capabilities.FluidHandler.ITEM).getFluidInTank(0);
        helper.assertTrue(collected.is(Fluids.WATER) && collected.getAmount() == 500 && restored.graph.portTank(1).amount() == 0,
              "A fluid tank did not collect the 500 mB left by the bucket");
        menu.setCarried(ItemStack.EMPTY);
        var backpack = player.getInventory();
        for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) backpack.setItem(slot, new ItemStack(Items.DIRT, 64));
        command(menu, player, menu.request(LineMenu.GRAPH_CONTAINER, water, 0, LineMenu.TO_BACKPACK));
        helper.assertTrue(line.containerSlots.stack(bucketSlot).is(Items.WATER_BUCKET)
              && buildView(menu).getString("result").equals("mcpl.error.backpack"), "A full backpack should leave the filled output bucket in its slot");
        backpack.clearContent();
        menu.setCarried(new ItemStack(Items.STICK));
        command(menu, player, menu.request(LineMenu.GRAPH_CONTAINER, water, 0, LineMenu.TO_BACKPACK));
        helper.assertTrue(menu.getCarried().is(Items.STICK) && line.containerSlots.stack(bucketSlot).is(Items.WATER_BUCKET),
              "Shift-click with an occupied cursor should not insert or withdraw a container");
        menu.setCarried(ItemStack.EMPTY);
        command(menu, player, menu.request(LineMenu.GRAPH_CONTAINER, water, 0, LineMenu.TO_BACKPACK));
        command(menu, player, menu.request(LineMenu.GRAPH_CONTAINER, chemicalSelection, 0, LineMenu.TO_BACKPACK));
        helper.assertTrue(menu.getCarried().isEmpty() && line.containerSlots.stack(bucketSlot).isEmpty() && line.containerSlots.stack(chemicalSlot).isEmpty()
              && backpack.getItem(0).is(Items.WATER_BUCKET) && backpack.getItem(1).getCapability(capability).getChemicalInTank(0).getAmount() == capacity,
              "Both filled output containers should reach the backpack with their original contents");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void machineContainerFillsBeforeTransferringToTheDownstreamMachine(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        placeGraph(helper, pos, "fusion_fuel");
        LineBlockEntity line = helper.getBlockEntity(pos);
        var separator = line.graph.nodes.get(3);
        var infuser = line.graph.nodes.get(9);
        installMachine(helper, line, 3);
        helper.assertTrue(infuser.devices().installShared(new ItemStack(Type.INFUSER.item()), 1, Type.INFUSER).equals("mcpl.ok.installed"),
              "Could not install the downstream infuser");
        var port = separator.definition().port(GraphDefinition.OUT);
        int selection = separator.definition().portSelection(port);
        var slot = new TankContainerSlots.Slot(selection, 0);
        var container = new ItemStack(MekanismBlocks.BASIC_CHEMICAL_TANK.asItem());
        helper.assertTrue(LineRecovery.graphContainer(line, selection, 0, container, ignored -> {}).isEmpty(), "Could not install the output tank");
        infuser.tanks().get(GraphRecipes.SECOND_IN).insert(50, false);
        separator.output().insert(50, false);
        LineBlockEntity.tick(helper.getLevel(), line.getBlockPos(), line.getBlockState(), line);
        long received = infuser.input().amount();
        long packaged = line.containerSlots.stack(slot).getCapability(mekanism.common.capabilities.Capabilities.CHEMICAL.item()).getChemicalInTank(0).getAmount();
        helper.assertTrue(received == 0 && packaged == 50 && separator.output().amount() == 0,
              "The machine container did not receive the product first");
        LineRecovery.graphContainer(line, selection, 0, ItemStack.EMPTY, ignored -> {});
        separator.output().insert(50, false);
        LineBlockEntity.tick(helper.getLevel(), line.getBlockPos(), line.getBlockState(), line);
        helper.assertTrue(infuser.input().amount() == 50, "The downstream link did not resume after taking the container");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void machineBucketAccumulatesProductBeforeSendingSurplusToOutlets(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        var pump = LineBlueprint.builtin("fusion_fuel").graph().nodes().get(1);
        var product = pump.port(GraphDefinition.OUT);
        var outlet = external(3, false, product.material(), "front", 160, 100);
        var second = external(4, false, product.material(), "back", 180, 120);
        var simulate = net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.SIMULATE;
        var execute = net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE;
        for (boolean direct : new boolean[]{true, false}) {
            helper.setBlock(pos, Blocks.AIR);
            helper.setBlock(pos, McplMod.CONTROLLER.get());
            LineBlockEntity line = helper.getBlockEntity(pos);
            var nodes = direct ? List.of(pump, outlet) : List.of(pump, outlet, second);
            var links = direct ? List.of(new GraphDefinition.Link(2, 3)) : List.of(new GraphDefinition.Link(2, 3), new GraphDefinition.Link(2, 4));
            line.replaceGraph(new GraphDefinition("Bucket priority", nodes, links));
            installMachine(helper, line, pump.id());
            int selection = pump.portSelection(product);
            int outletSelection = outlet.portSelection(outlet.externalPort());
            var slot = new TankContainerSlots.Slot(selection, 0);
            var outletPipe = line.fluidPort(outlet.side().getDirection(line.facing()));
            var output = line.graph.nodes.get(pump.id()).output();
            helper.assertTrue((line.graph.directPort(outlet.id()) != null) == direct, "Did not create the intended outlet layout");
            if (direct) {
                helper.assertTrue(LineRecovery.graphContainer(line, outletSelection, 0, new ItemStack(Items.BUCKET), ignored -> {}).isEmpty(),
                      "Could not install the outlet bucket before the machine bucket");
            }
            helper.assertTrue(LineRecovery.graphContainer(line, selection, 0, new ItemStack(Items.BUCKET), ignored -> {}).isEmpty(),
                  "Could not install the machine bucket");
            output.insert(400, false);
            LineBlockEntity.tick(helper.getLevel(), line.getBlockPos(), line.getBlockState(), line);
            helper.assertTrue(output.amount() == 400 && line.containerSlots.stack(slot).is(Items.BUCKET)
                  && outletPipe.drain(2_000, simulate).isEmpty() && outletPipe.drain(2_000, execute).isEmpty(),
                  "A graph link or pipe took stock from a waiting bucket");
            output.insert(850, false);
            LineBlockEntity.tick(helper.getLevel(), line.getBlockPos(), line.getBlockState(), line);
            helper.assertTrue(line.containerSlots.stack(slot).is(product.material().fluid().getBucket()),
                  "The machine bucket did not fill before the outlet");
            if (direct) {
                var outletSlot = new TankContainerSlots.Slot(outletSelection, 0);
                helper.assertTrue(line.containerSlots.stack(outletSlot).is(Items.BUCKET) && output.amount() == 250,
                      "The shared outlet bucket filled ahead of the machine bucket");
                LineRecovery.graphContainer(line, outletSelection, 0, ItemStack.EMPTY, ignored -> {});
                helper.assertTrue(outletPipe.drain(2_000, execute).getAmount() == 250, "The surplus did not become available to the pipe");
            } else {
                helper.assertTrue(output.amount() == 0 && line.graph.portTank(outlet.id()).amount() + line.graph.portTank(second.id()).amount() == 250,
                      "The graph did not send precisely the surplus to the buffered outlets");
            }
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void dumpCommandTargetsOnlyTheConfirmedTank(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var water = material(Medium.FLUID, "minecraft:water");
        var brine = material(Medium.FLUID, "mekanism:brine");
        var oxygen = material(Medium.CHEMICAL, "mekanism:oxygen");
        var waste = material(Medium.CHEMICAL, "mekanism:spent_nuclear_waste");
        var towerNode = graphMachine(1, GraphDefinition.Machine.EVAPORATING, "mekanism:evaporating/brine", water, brine, 85, 40);
        var outlet = external(2, false, oxygen, "front", 160, 40);
        var protectedOutlet = external(3, false, waste, "right", 160, 90);
        line.replaceGraph(new GraphDefinition("Tank dump", List.of(towerNode, outlet, protectedOutlet), List.of()));
        line.togglePause();
        var towers = line.graph.nodes.get(1);
        var first = new TowerFixture(1, 3, 1_000, 10_000, Integer.MAX_VALUE);
        var second = new TowerFixture(2, 3, 1_000, 10_000, Integer.MAX_VALUE);
        putTower(towers.towers(), first);
        putTower(towers.towers(), second);
        first.input().insert(21, false);
        first.output().insert(55, false);
        second.output().insert(80, false);
        var oxygenTank = line.graph.nodes.get(2).input();
        oxygenTank.restore(450);
        var wasteTank = line.graph.nodes.get(3).input();
        wasteTank.restore(99);

        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var center = line.getBlockPos().getCenter();
        player.setPos(center.x, center.y, center.z);
        var menu = line.createMenu(1, player.getInventory(), player);
        player.containerMenu = menu;
        acceptView(menu, buildView(menu));
        int target = towerNode.portSelection(towerNode.port(GraphDefinition.OUT));
        command(menu, player, menu.request(LineMenu.GRAPH_DUMP, target, 1, 55));
        helper.assertTrue(first.output().amount() == 0 && second.output().amount() == 80 && first.input().amount() == 21,
              "Single tower dump affected other tanks");

        var chemistry = menu.request(LineMenu.GRAPH_DUMP, outlet.portSelection(outlet.externalPort()), 0, 450);
        command(menu, player, new LinePackets.Command(chemistry.menu(), chemistry.session(), chemistry.sequence(),
              chemistry.action(), chemistry.target(), chemistry.amount(), chemistry.options(), chemistry.revision() - 1));
        helper.assertTrue(oxygenTank.amount() == 450, "A stale graph revision could dump a chemical outlet");
        command(menu, player, chemistry);
        command(menu, player, menu.request(LineMenu.GRAPH_DUMP, protectedOutlet.portSelection(protectedOutlet.externalPort()), 0, 99));
        helper.assertTrue(oxygenTank.amount() == 0 && wasteTank.amount() == 99 && oxygen.canDump() && !waste.canDump(),
              "Chemical dump or waste protection did not match the UI");

        first.output().insert(1_500_000_000, false);
        second.output().insert(1_500_000_000, false);
        long all = towers.output().amount();
        helper.assertTrue(all > Integer.MAX_VALUE, "The fixture did not exceed the old message limit");
        var request = menu.request(LineMenu.GRAPH_DUMP, target, 0, all);
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
        try {
            LinePackets.Command.CODEC.encode(buf, request);
            var decoded = LinePackets.Command.CODEC.decode(buf);
            helper.assertTrue(decoded.equals(request), "Large dump confirmation did not survive packet encoding");
            command(menu, player, decoded);
        } finally {
            buf.release();
        }
        helper.assertTrue(first.output().amount() == 0 && second.output().amount() == 0 && first.input().amount() == 21 && wasteTank.amount() == 99,
              "Aggregate tower dump did not empty only the product tanks");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void dumpingReactionByproductKeepsTheInFlightBatch(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var reactor = LineBlueprint.builtin("hdpe_pellets").graph().nodes().stream().filter(node -> node.id() == 5).findFirst().orElseThrow();
        line.replaceGraph(new GraphDefinition("Reaction dump", List.of(reactor), List.of()));
        var machine = line.graph.nodes.get(5);
        var type = Type.REACTION_CHAMBER;
        helper.assertTrue(machine.devices().installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed"),
              "Could not install the reaction chamber");
        var operation = GraphRecipes.resolve(helper.getLevel(), reactor);
        operation.inputs().forEach((port, quantity) -> machine.tanks().get(port).insert(quantity, false));
        long produced = operation.outputs().get(GraphRecipes.SECONDARY);
        var ethene = machine.tanks().get(GraphRecipes.SECONDARY);
        ethene.insert(70, false);
        line.battery.add(line.battery.capacity(), false);
        line.graph.tick(line, helper.getLevel());
        var group = machine.devices().groups().iterator().next();
        var batch = group.batch();
        helper.assertTrue(batch != null && batch.remaining() == 1 && ethene.amount() == 70 && ethene.reserved() == produced,
              "Reaction did not start with a reserved chemical output");

        line.togglePause();
        var progress = batch.state();
        int selection = reactor.portSelection(reactor.port(GraphRecipes.SECONDARY));
        helper.assertTrue(LineRecovery.graphDump(line, selection, 0, 70).equals("mcpl.ok.dumped"),
              "Could not dump the existing reaction byproduct");
        line.graph.tick(line, helper.getLevel());
        helper.assertTrue(group.batch() == batch && batch.state().equals(progress) && ethene.amount() == 0 && ethene.reserved() == produced,
              "Dumping stock changed the paused batch or released its reservation");
        line.togglePause();
        for (int tick = 0; tick <= batch.period(); tick++) line.graph.tick(line, helper.getLevel());
        helper.assertTrue(group.batch() == null && ethene.amount() == produced && ethene.reserved() == 0
              && machine.output().amount() == operation.outputs().get(GraphDefinition.OUT),
              "The resumed batch did not settle both of its outputs exactly once");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void dashboardAndTankQuickMoveKeepContainerDestinationsIndependent(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        var water = material(Medium.FLUID, "minecraft:water");
        var supply = external(3, true, water, "left", 8, 30);
        var first = external(2, false, water, "front", 100, 30);
        var second = external(5, false, water, "right", 200, 30);
        placeGraph(helper, pos, new LineBlueprint(new GraphDefinition("Container order", List.of(second, supply, first), List.of())));
        LineBlockEntity line = helper.getBlockEntity(pos);
        var supplySlot = new TankContainerSlots.Slot(supply.portSelection(supply.externalPort()), 0);
        var firstSlot = new TankContainerSlots.Slot(first.portSelection(first.externalPort()), 0);
        var secondSlot = new TankContainerSlots.Slot(second.portSelection(second.externalPort()), 0);
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var center = line.getBlockPos().getCenter();
        player.setPos(center.x, center.y, center.z);
        var backpack = player.getInventory();
        var menu = line.createMenu(1, backpack, player);
        player.containerMenu = menu;
        acceptView(menu, buildView(menu));
        backpack.setItem(9, new ItemStack(Items.WATER_BUCKET));
        command(menu, player, menu.request(LineMenu.DASHBOARD_MOVE, 0, 0, 0));
        backpack.setItem(9, new ItemStack(Items.BUCKET));
        command(menu, player, menu.request(LineMenu.DASHBOARD_MOVE, 0, 0, 0));
        helper.assertTrue(line.containerSlots.stack(supplySlot).is(Items.WATER_BUCKET) && line.containerSlots.stack(firstSlot).is(Items.BUCKET)
              && line.containerSlots.stack(secondSlot).isEmpty(), "The lower-ID output should get the bucket, independent of list order");
        backpack.setItem(9, new ItemStack(Items.BUCKET, 2));
        command(menu, player, menu.request(LineMenu.TANK_MOVE, firstSlot.selection(), 0, 0));
        helper.assertTrue(line.containerSlots.stack(secondSlot).isEmpty() && backpack.getItem(0).getCount() == 2,
              "An occupied tank popup must not redirect the stack to a different line slot");
        var stale = menu.request(LineMenu.TANK_MOVE, secondSlot.selection(), 0, 27);
        line.portStorageChanged();
        command(menu, player, stale);
        helper.assertTrue(line.containerSlots.stack(secondSlot).isEmpty() && backpack.getItem(0).getCount() == 2,
              "An outdated tank revision must leave both the shown slot and the backpack untouched");
        acceptView(menu, buildView(menu));
        command(menu, player, menu.request(LineMenu.TANK_MOVE, secondSlot.selection(), 0, 27));
        helper.assertTrue(line.containerSlots.stack(firstSlot).is(Items.BUCKET) && line.containerSlots.stack(secondSlot).is(Items.BUCKET)
              && backpack.getItem(0).getCount() == 1 && menu.getCarried().isEmpty(), "The selected popup should receive one bucket from the hotbar");
        helper.succeed();
    }
}
