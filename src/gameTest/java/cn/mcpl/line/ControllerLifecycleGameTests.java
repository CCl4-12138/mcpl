package cn.mcpl.line;

import static cn.mcpl.line.LineTestFixtures.enrichmentFixture;
import static cn.mcpl.line.LineTestFixtures.external;
import static cn.mcpl.line.LineTestFixtures.graphMachine;
import static cn.mcpl.line.LineTestFixtures.material;
import static cn.mcpl.line.LineTestFixtures.placeGraph;
import static cn.mcpl.line.menu.LineMenuTestAccess.acceptView;
import static cn.mcpl.line.menu.LineMenuTestAccess.applyGraph;
import static cn.mcpl.line.menu.LineMenuTestAccess.buildView;
import static cn.mcpl.line.tower.TowerTestAccess.towerAt;

import cn.mcpl.McplMod;
import cn.mcpl.core.Batch;
import cn.mcpl.core.Work;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.graph.GraphMaterial;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekMachineItems;
import cn.mcpl.machine.TowerAssembly;
import cn.mcpl.network.LinePackets;
import cn.mcpl.persistence.PackedControllerItem;
import com.mojang.serialization.JsonOps;
import io.netty.buffer.Unpooled;
import java.util.List;
import java.util.Set;
import mekanism.api.Upgrade;
import mekanism.api.radiation.IRadiationManager;
import mekanism.common.registries.MekanismBlocks;
import mekanism.common.registries.MekanismItems;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 验证控制器的创建、打包、存档恢复及换图后的状态。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ControllerLifecycleGameTests {
    private ControllerLifecycleGameTests() {}

    @GameTest(template = "internal_test")
    public static void defaultControllerMergesOnlyWhenSafe(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var registries = helper.getLevel().registryAccess();
        var fresh = new ItemStack(McplMod.CONTROLLER_ITEM.get());
        helper.assertTrue(ItemStack.isSameItemSameComponents(fresh, line.brokenDrop(registries)), "New block did not stack");
        line.replaceGraph(enrichmentFixture().graph());
        helper.assertTrue(line.packed(registries).getMaxStackSize() == 1, "Uninstalled graph lost its layout");
        // 模拟运行后清空产线，旧供电游标不能单独阻止空控制器堆叠。
        var saved = line.saveCustomOnly(registries);
        var graph = saved.getCompound("mcpl_state").getCompound("graph");
        graph.putLong("power_node_cursor", 3);
        graph.putLong("power_waiting", 2L << 32);
        line.loadWithComponents(saved, registries);
        assertPackedState(helper, line);
        line.replaceGraph(GraphDefinition.EMPTY);
        helper.assertTrue(line.graphRevision() > 0 && ItemStack.isSameItemSameComponents(fresh, line.packed(registries)),
              "Editing history prevented stacking");

        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var inventory = player.getInventory();
        for (int i = 0; i < Inventory.INVENTORY_SIZE; i++) inventory.setItem(i, new ItemStack(Items.STONE, 64));
        inventory.setItem(9, fresh.copyWithCount(63));
        line.togglePause();
        helper.assertTrue(line.pack(player).equals("mcpl.error.return") && !line.isRemoved() && inventory.getItem(9).getCount() == 63,
              "A configured controller must not merge into a plain stack");
        line.togglePause();
        helper.assertTrue(line.pack(player).equals("mcpl.ok.packed") && inventory.getItem(9).getCount() == 64
              && line.isRemoved(), "Packing should merge into an existing stack without a free slot");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void emptyControllerKeepsNonDefaultState(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var registries = helper.getLevel().registryAccess();
        var original = line.saveCustomOnly(registries);
        line.replaceGraph(new GraphDefinition("Named", List.of(), List.of()));
        assertPackedState(helper, line);
        line.replaceGraph(new GraphDefinition("", List.of(), List.of(), Set.of(mekanism.api.RelativeSide.FRONT)));
        assertPackedState(helper, line);
        line.replaceGraph(GraphDefinition.EMPTY);
        line.toggleRedstone();
        assertPackedState(helper, line);
        line.toggleRedstone();
        line.ejector.toggle(mekanism.common.lib.transmitter.TransmissionType.ITEM);
        assertPackedState(helper, line);
        line.ejector.toggle(mekanism.common.lib.transmitter.TransmissionType.ITEM);
        line.battery.add(1, false);
        assertPackedState(helper, line);

        // 旧版物品仍按原流程加载。只有真正为零的小数余额才允许在下次回收时省略快照。
        for (String fraction : List.of("0.01", "0.00")) {
            var legacy = original.copy();
            legacy.getCompound("mcpl_state").putInt("version", 12);
            legacy.getCompound("mcpl_state").putString("energy_fraction", fraction);
            McplMod.CONTROLLER.get().setPlacedBy(helper.getLevel(), line.getBlockPos(), line.getBlockState(), null,
                  PackedControllerItem.create(legacy, ""));
            helper.assertTrue(!line.frozen(), "Legacy snapshot did not load");
            if (fraction.equals("0.01")) assertPackedState(helper, line);
            else helper.assertTrue(PackedControllerItem.read(line.brokenDrop(registries)) == null, "Zero fraction blocked stacking");
        }
        original.getCompound("mcpl_state").putInt("version", 999);
        line.loadWithComponents(original, registries);
        helper.assertTrue(line.frozen() && original.equals(PackedControllerItem.read(line.packed(registries))), "Frozen data lost");
        assertPackedState(helper, line);
        helper.succeed();
    }

    private static void assertPackedState(GameTestHelper helper, LineBlockEntity line) {
        var registries = helper.getLevel().registryAccess();
        var expected = line.saveCustomOnly(registries);
        for (var item : List.of(line.packed(registries), line.brokenDrop(registries))) {
            helper.assertTrue(item.getMaxStackSize() == 1 && expected.equals(PackedControllerItem.read(item)),
                  "Non-default controller lost state: " + expected);
        }
    }

    @GameTest(template = "internal_test")
    public static void pickaxesSpeedUpMiningWithoutChangingControllerDrops(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        placeGraph(helper, origin, enrichmentFixture());
        LineBlockEntity line = helper.getBlockEntity(origin);
        var level = helper.getLevel();
        var pos = line.getBlockPos();
        var state = line.getBlockState();
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var hand = net.minecraft.world.InteractionHand.MAIN_HAND;
        // 镐只负责加速，不能把空手可回收的控制器改成必须使用特定等级的工具。
        float empty = state.getDestroyProgress(player, level, pos);
        helper.assertTrue(empty > 0 && player.hasCorrectToolForDrops(state), "Bare hands must still recover the controller");
        player.setItemInHand(hand, new ItemStack(Items.WOODEN_PICKAXE));
        float wood = state.getDestroyProgress(player, level, pos);
        player.setItemInHand(hand, new ItemStack(Items.DIAMOND_PICKAXE));
        helper.assertTrue(wood > empty && state.getDestroyProgress(player, level, pos) > wood, "Pickaxe speed ignored");

        var node = line.graph.nodes.get(2);
        node.devices().installShared(new ItemStack(Type.ENRICHER.item(), 2), 2, Type.ENRICHER);
        node.input().insert(21, false);
        helper.assertTrue(level.destroyBlock(pos, true), "Could not break the controller");
        var drops = level.getEntitiesOfClass(ItemEntity.class, new AABB(pos).inflate(0.25));
        helper.assertTrue(drops.size() == 1 && drops.getFirst().getItem().is(McplMod.CONTROLLER_ITEM.get())
              && drops.getFirst().getItem().getCount() == 1, "Expected one packed controller");
        var packed = drops.getFirst().getItem().copy();
        drops.getFirst().discard();
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        LineBlockEntity restored = helper.getBlockEntity(origin);
        McplMod.CONTROLLER.get().setPlacedBy(level, pos, restored.getBlockState(), player, packed);
        helper.assertTrue(restored.deviceCount() == 2 && restored.graph.nodes.get(2).input().amount() == 21,
              "Breaking and replacing lost devices or input");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void currentFormatRejectsOldLayoutsAndSavesFreshController(GameTestHelper helper) {
        var source = new BlockPos(1, 1, 1);
        var target = new BlockPos(3, 1, 1);
        helper.setBlock(source, McplMod.CONTROLLER.get());
        helper.setBlock(target, McplMod.CONTROLLER.get());
        LineBlockEntity empty = helper.getBlockEntity(source);
        LineBlockEntity restored = helper.getBlockEntity(target);

        var registries = helper.getLevel().registryAccess();
        var current = empty.saveCustomOnly(registries);
        helper.assertTrue(current.getCompound("mcpl_state").getInt("version") == 13,
              "A fresh controller should write the new state format");
        var outdated = current.copy();
        outdated.getCompound("mcpl_state").putInt("version", 11);
        restored.loadWithComponents(outdated, registries);
        helper.assertTrue(restored.frozen() && !restored.energyPort(Direction.NORTH).canReceive()
              && outdated.equals(restored.saveCustomOnly(registries)),
              "An outdated controller snapshot should be inactive");
        var player = helper.makeMockPlayer(GameType.CREATIVE);
        var center = restored.getBlockPos().getCenter();
        player.setPos(center.x, center.y, center.z);
        var menu = restored.createMenu(1, player.getInventory(), player);
        helper.assertTrue(menu != null, "Could not open the unreadable controller");
        player.containerMenu = menu;
        long session = buildView(menu).getLong("session");
        String blueprint = LineBlueprint.builtin("fusion_fuel").encode();
        applyGraph(menu, player, new LinePackets.Edit(1, session, 1, restored.graphRevision(), 1, blueprint, Set.of()));
        helper.assertTrue(buildView(menu).getString("result").equals("mcpl.graph.frozen")
              && outdated.equals(restored.saveCustomOnly(registries)),
              "A blueprint request on an unreadable controller must return an error and preserve the snapshot");
        menu.removed(player);
        restored.loadWithComponents(current, registries);
        helper.assertTrue(!restored.frozen() && restored.graph.definition.equals(GraphDefinition.EMPTY)
              && restored.energyPort(Direction.NORTH).canReceive() && current.equals(restored.saveCustomOnly(registries)),
              "Fresh controller did not round-trip with all default power faces");

        try {
            LineBlueprint.decode("""
                  {"version":4,"graph":{"name":"","nodes":[],"links":[],"energy_faces":["back"]}}
                  """);
            helper.fail("Obsolete blueprint version was accepted");
        } catch (IllegalArgumentException expected) {
            // Only current graph blueprints are supported.
        }
        try {
            LineBlueprint.decode("""
                  {"version":5,"graph":{"name":"","nodes":[],"links":[],"energy_face":"back"}}
                  """);
            helper.fail("Obsolete power binding was accepted");
        } catch (IllegalArgumentException expected) {
            // Current blueprints require explicit power faces.
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void freshControllerCraftingAndPorts(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        var world = helper.getLevel();
        var fluid = Capabilities.FluidHandler.BLOCK;
        helper.assertTrue(!line.canRun() && world.getCapability(fluid, line.getBlockPos(), Direction.EAST) == null,
              "A plain controller exposed a configured material port");
        var recipeId = ResourceLocation.fromNamespaceAndPath(McplMod.MOD_ID, McplMod.CONTROLLER_ID);
        var recipe = world.getRecipeManager().byKey(recipeId).orElseThrow();
        helper.assertTrue(recipe.value() instanceof ShapedRecipe, "The controller must use a standard shaped recipe");
        var shaped = (ShapedRecipe) recipe.value();
        var steel = new ItemStack(MekanismItems.STEEL_INGOT.asItem());
        var circuit = new ItemStack(MekanismItems.ADVANCED_CONTROL_CIRCUIT.asItem());
        var casing = new ItemStack(MekanismBlocks.STEEL_CASING.asItem());
        var grid = CraftingInput.of(3, 3, List.of(steel, circuit, steel, circuit, casing, circuit, steel, circuit, steel));
        helper.assertTrue(shaped.matches(grid, world), "Steel, advanced circuits and a casing must craft the controller");
        var wrongGrid = CraftingInput.of(3, 3, List.of(new ItemStack(Items.IRON_INGOT), circuit, steel,
              circuit, casing, circuit, steel, circuit, steel));
        helper.assertTrue(!shaped.matches(wrongGrid, world), "A material outside the steel tag must be rejected");
        var result = shaped.assemble(grid, world.registryAccess());
        helper.assertTrue(ItemStack.matches(result, new ItemStack(McplMod.CONTROLLER_ITEM.get())),
              "Crafting did not produce a blank controller");
        var unlock = world.getServer().getAdvancements().get(ResourceLocation.fromNamespaceAndPath(McplMod.MOD_ID,
              "recipes/redstone/" + McplMod.CONTROLLER_ID));
        helper.assertTrue(unlock != null && unlock.value().rewards().recipes().contains(recipeId),
              "The casing advancement must award the controller recipe");

        line.importBlueprint(LineBlueprint.builtin("fusion_fuel"));
        helper.setBlock(origin, line.getBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.EAST));
        var chemical = mekanism.common.capabilities.Capabilities.CHEMICAL.block();
        helper.assertTrue(world.getCapability(fluid, line.getBlockPos(), Direction.SOUTH) != null
              && world.getCapability(fluid, line.getBlockPos(), Direction.NORTH) == null
              && world.getCapability(chemical, line.getBlockPos(), Direction.EAST) != null
              && world.getCapability(chemical, line.getBlockPos(), Direction.DOWN) != null,
              "Controller ports did not rotate with the face");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void restoredPowerAboveCapacityCannotRecharge(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        placeGraph(helper, origin, enrichmentFixture());
        LineBlockEntity line = helper.getBlockEntity(origin);
        var bay = line.graph.nodes.get(2).devices();
        var type = Type.ENRICHER;
        helper.assertTrue(bay.installShared(new ItemStack(type.item(), 2), 2, type).equals("mcpl.ok.installed"), "Could not install machines");
        var registries = helper.getLevel().registryAccess();
        var saved = line.saveCustomOnly(registries);
        long nominal = line.battery.capacity();
        saved.getCompound("mcpl_state").putLong("energy", nominal + 10_000);
        line.loadWithComponents(saved, registries);
        var port = line.energyPort(Direction.UP);
        helper.assertTrue(!line.frozen() && line.battery.capacity() == nominal && line.battery.stored() == nominal + 10_000
              && port.receiveEnergy(10_000, false) == 0 && line.battery.add(1, false) == 0,
              "Existing energy must remain available to spend without increasing the charge limit");
        helper.assertTrue(line.battery.spend(10_000) && port.receiveEnergy(10_000, true) == 0
              && line.battery.spend(100) && port.receiveEnergy(10_000, false) > 0
              && line.battery.stored() <= nominal && port.receiveEnergy(10_000, true) == 0,
              "Charging after spending the excess must stop at the installed capacity");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void brokenControllerReleasesSpentWaste(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        var level = helper.getLevel();
        var pos = helper.absolutePos(origin);
        LineBlockEntity line = helper.getBlockEntity(origin);
        var waste = new GraphMaterial(GraphMaterial.Medium.CHEMICAL, ResourceLocation.parse("mekanism:spent_nuclear_waste"));
        var water = new GraphMaterial(GraphMaterial.Medium.FLUID, ResourceLocation.parse("minecraft:water"));
        line.replaceGraph(new GraphDefinition("Waste handling", List.of(
              external(1, false, waste, "front", 8, 40), external(2, true, water, "left", 8, 100)), List.of()));
        line.graph.nodes.get(1).input().restore(50);
        line.graph.nodes.get(2).output().restore(37);
        line.togglePause();
        helper.assertTrue(LineRecovery.graphDump(line, 1 << 4, 0, 50).equals("mcpl.error.protected_material"),
              "Dumping a protected graph tank must be rejected");
        var manager = IRadiationManager.INSTANCE;
        double before = manager.getRadiationLevel(level, pos);

        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        helper.assertTrue(line.pack(player).equals("mcpl.ok.packed") && manager.getRadiationLevel(level, pos) == before,
              "Deliberate packing accidentally released radiation");
        var packed = player.getInventory().getItem(0);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        LineBlockEntity restored = helper.getBlockEntity(origin);
        McplMod.CONTROLLER.get().setPlacedBy(level, pos, restored.getBlockState(), null, packed);
        helper.assertTrue(restored.graph.nodes.get(1).input().amount() == 50,
              "Deliberate packing destroyed spent waste");
        var drops = Block.getDrops(restored.getBlockState(), level, pos, restored);
        helper.assertTrue(manager.getRadiationLevel(level, pos) == before, "Evaluating loot released radiation before the block broke");
        helper.assertTrue(level.destroyBlock(pos, true), "Could not destroy the controller");
        boolean radiationEnabled = manager.isRadiationEnabled();
        helper.assertTrue(radiationEnabled ? manager.getRadiationLevel(level, pos) > before : manager.getRadiationLevel(level, pos) == before,
              "Breaking released the wrong radiation for the server setting");

        helper.setBlock(origin, McplMod.CONTROLLER.get());
        LineBlockEntity after = helper.getBlockEntity(origin);
        McplMod.CONTROLLER.get().setPlacedBy(level, pos, after.getBlockState(), null, drops.getFirst());
        helper.assertTrue(after.graph.nodes.get(1).input().amount() == (radiationEnabled ? 0 : 50)
              && after.graph.nodes.get(2).output().amount() == 37,
              "Broken controller duplicated waste or lost unrelated inventory");
        manager.removeRadiationSource(level, pos);
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void forceDeletingNodesReturnsAssetsAndReleasesWasteOnlyOnApply(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        var level = helper.getLevel();
        var pos = line.getBlockPos();
        var enrichment = enrichmentFixture().graph();
        var water = material(Medium.FLUID, "minecraft:water");
        var waste = external(4, false, material(Medium.CHEMICAL, "mekanism:spent_nuclear_waste"), "top", 125, 120);
        var waterPort = external(5, true, water, "left", 28, 135);
        var towerNode = graphMachine(6, GraphDefinition.Machine.EVAPORATING, "mekanism:evaporating/brine", water,
              material(Medium.FLUID, "mekanism:brine"), 125, 165);
        var nodes = new java.util.ArrayList<>(enrichment.nodes());
        nodes.addAll(List.of(waste, waterPort, towerNode));
        line.replaceGraph(new GraphDefinition("Forced removal", nodes, enrichment.links()));
        var machine = line.graph.nodes.get(2);
        var model = Type.ENRICHER;
        var speed = MekanismItems.SPEED_UPGRADE.asItem();
        var installer = MekDevices.factoryInstaller(1);
        helper.assertTrue(machine.devices().installShared(MekMachineItems.withUpgrades(model.spec(2, 0, false, false).withTier(1), 2), 2, model)
              .equals("mcpl.ok.installed") && machine.devices().planNodeAllocation(model, 2, Upgrade.SPEED, 2).equals("mcpl.ok.maintained")
              && machine.devices().deposit(model, Upgrade.SPEED, new ItemStack(speed, 3)) == 3
              && machine.installers().deposit(new ItemStack(installer, 2)) == 2, "Could not prepare equipped factory and upgrades");
        machine.input().insert(10, false);
        machine.output().insert(8, false);
        machine.devices().groups().iterator().next().setBatch(Batch.start(Work.pair(machine.input(), 3, machine.output(), 4), 2, 200, 1));
        helper.assertTrue(machine.input().amount() == 4, "The factory did not hold two unfinished batches");
        var towers = line.graph.nodes.get(6).towers();
        helper.assertTrue(towers.assemble(3, 1, null).equals("mcpl.ok.assembled")
              && towers.attach(1, new ItemStack(Type.HEATER.item())).equals("mcpl.ok.heater"), "Could not prepare evaporation tower");
        towerAt(towers, 1).input().insert(200, false);
        towerAt(towers, 1).output().insert(50, false);
        line.graph.portTank(4).restore(50);
        line.graph.portTank(5).restore(250);
        int selection = waterPort.portSelection(waterPort.externalPort());
        helper.assertTrue(LineRecovery.graphContainer(line, selection, 0, new ItemStack(Items.WATER_BUCKET), ignored -> {}).isEmpty(),
              "Could not prepare the installed water bucket");
        line.battery.add(line.battery.capacity(), false);
        line.togglePause();

        var player = helper.makeMockPlayer(GameType.CREATIVE);
        var center = pos.getCenter();
        player.setPos(center.x, center.y, center.z);
        var backpack = player.getInventory();
        for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) backpack.setItem(slot, new ItemStack(Items.DIRT, 64));
        backpack.setItem(0, new ItemStack(model.item(1), 63));
        backpack.setItem(1, new ItemStack(speed, 61));
        var menu = line.createMenu(2, backpack, player);
        player.containerMenu = menu;
        acceptView(menu, buildView(menu));
        long session = menu.view().getLong("session");
        long revision = line.graphRevision();
        int sequence = 0;
        var withoutInlet = new GraphDefinition("Without inlet", nodes.stream().filter(node -> node.id() != 1).toList(),
              List.of(new GraphDefinition.Link(2, 3)));
        var inletJson = GraphDefinition.CODEC.encodeStart(JsonOps.INSTANCE, withoutInlet).getOrThrow().toString();
        applyGraph(menu, player, new LinePackets.Edit(2, session, ++sequence, revision, 2, inletJson, Set.of(1)));
        var inletPreview = buildView(menu).getCompound("removal_preview");
        helper.assertTrue(inletPreview.getLong("token") > 0 && line.graphRevision() == revision, "Missing inlet preview");
        applyGraph(menu, player, new LinePackets.Edit(2, session, ++sequence, revision, 3, Long.toString(inletPreview.getLong("token")), Set.of()));
        helper.assertTrue(line.graphRevision() > revision && line.graph.nodes.get(2).input() == machine.input() && machine.input().amount() == 4,
              "Removing a mapped inlet removed its surviving machine's stock");
        revision = line.graphRevision();
        var manager = IRadiationManager.INSTANCE;
        double before = manager.getRadiationLevel(level, pos);
        var drops = new AABB(pos).inflate(1);
        var retained = new GraphDefinition("After recovery", List.of(enrichment.nodes().getLast()), List.of());
        var json = GraphDefinition.CODEC.encodeStart(JsonOps.INSTANCE, retained).getOrThrow().toString();
        var beforeEdit = line.saveCustomOnly(level.registryAccess());
        applyGraph(menu, player, new LinePackets.Edit(2, session, ++sequence, revision, 2, json, Set.of(2, 4, 6)));
        helper.assertTrue(line.saveCustomOnly(level.registryAccess()).equals(beforeEdit) && level.getEntitiesOfClass(ItemEntity.class, drops).isEmpty()
              && manager.getRadiationLevel(level, pos) == before && backpack.getItem(0).getCount() == 63,
              "A rejected edit returned or destroyed assets");
        // 同一图版本下先拒绝，再申请预览。旧快照不能把新提交判成失败。
        acceptView(menu, buildView(menu));
        helper.assertTrue(menu.hasEditReply(sequence) && !menu.hasEditReply(sequence + 1)
              && !menu.view().contains("removal_preview"), "A failed edit acknowledged the next request");
        var edit = new LinePackets.Edit(2, session, ++sequence, revision, 2, json, Set.of(2, 4, 5, 6));
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), level.registryAccess());
        try {
            LinePackets.Edit.CODEC.encode(buffer, edit);
            var decoded = LinePackets.Edit.CODEC.decode(buffer);
            helper.assertTrue(decoded.equals(edit) && !buffer.isReadable(), "The packet lost the chosen removal IDs");
            applyGraph(menu, player, decoded);
        } finally {
            buffer.release();
        }
        acceptView(menu, buildView(menu));
        helper.assertTrue(menu.hasEditReply(edit.sequence()) && menu.view().getString("edit_result").equals("mcpl.loss.review"),
              "A valid retry did not receive its own preview");
        var preview = menu.view().getCompound("removal_preview");
        applyGraph(menu, player, edit);
        helper.assertTrue(buildView(menu).getCompound("removal_preview").equals(preview),
              "Replaying a preview invalidated its confirmation token");
        helper.assertTrue(preview.getLong("token") > 0 && preview.toString().contains("mcpl.loss.drop")
              && preview.toString().contains("mcpl.loss.destroy") && preview.toString().contains("mcpl.loss.return")
              && line.saveCustomOnly(level.registryAccess()).equals(beforeEdit) && manager.getRadiationLevel(level, pos) == before
              && level.getEntitiesOfClass(ItemEntity.class, drops).isEmpty(), "Preview modified inventory, storage or radiation");
        applyGraph(menu, player, new LinePackets.Edit(2, session, ++sequence, revision, 4, Long.toString(preview.getLong("token")), Set.of()));
        helper.assertTrue(!buildView(menu).contains("removal_preview") && line.graphRevision() == revision, "Cancel changed the graph");
        applyGraph(menu, player, new LinePackets.Edit(2, session, ++sequence, revision, 2, json, edit.forcedRemovals()));
        long token = buildView(menu).getCompound("removal_preview").getLong("token");
        backpack.setItem(0, new ItemStack(Items.DIRT, 64));
        applyGraph(menu, player, new LinePackets.Edit(2, session, ++sequence, revision, 3, Long.toString(token), Set.of()));
        var refreshed = buildView(menu).getCompound("removal_preview");
        helper.assertTrue(refreshed.getBoolean("changed") && refreshed.getLong("token") != token && line.graphRevision() == revision,
              "Backpack change did not require a new confirmation");
        backpack.setItem(0, new ItemStack(model.item(1), 63));
        applyGraph(menu, player, new LinePackets.Edit(2, session, ++sequence, revision, 2, json, edit.forcedRemovals()));
        var confirm = new LinePackets.Edit(2, session, ++sequence, revision, 3,
              Long.toString(buildView(menu).getCompound("removal_preview").getLong("token")), Set.of());
        applyGraph(menu, player, confirm);
        applyGraph(menu, player, confirm);
        helper.assertTrue(line.graph.definition.equals(retained) && line.containerSlots.isEmpty() && line.graph.portTank(3).amount() == 0
              && line.battery.capacity() == LineBlockEntity.BASE_CAPACITY && line.battery.stored() == LineBlockEntity.BASE_CAPACITY,
              "Forced removal did not clear the selected nodes or shrink their capacity");
        helper.assertTrue(backpack.getItem(0).getCount() == 64 && backpack.getItem(1).getCount() == 64,
              "Returned items did not fill the available backpack space");
        var dropped = level.getEntitiesOfClass(ItemEntity.class, drops);
        var counts = new java.util.HashMap<net.minecraft.world.item.Item, Integer>();
        for (var entity : dropped) counts.merge(entity.getItem().getItem(), entity.getItem().getCount(), Integer::sum);
        helper.assertTrue(counts.getOrDefault(model.item(1), 0) == 1 && counts.getOrDefault(speed, 0) == 4
              && counts.getOrDefault(installer, 0) == 2 && counts.getOrDefault(Items.RAW_IRON, 0) == 10
              && counts.getOrDefault(enrichment.nodes().getLast().externalPort().material().item().getItem(), 0) == 8
              && counts.getOrDefault(Items.WATER_BUCKET, 0) == 1 && counts.getOrDefault(Type.HEATER.item(), 0) == 1,
              "Dropped items did not preserve the exact recovered inventory, upgrades and in-flight item inputs");
        for (var part : TowerAssembly.parts(3, 1)) {
            helper.assertTrue(counts.getOrDefault(part.item(), 0) == part.count(), "The tower did not return all of its components");
        }
        double released = manager.getRadiationLevel(level, pos);
        helper.assertTrue(manager.isRadiationEnabled() ? released > before : released == before, "Spent nuclear waste did not respect Mek's radiation setting");
        applyGraph(menu, player, edit);
        helper.assertTrue(level.getEntitiesOfClass(ItemEntity.class, drops).size() == dropped.size() && manager.getRadiationLevel(level, pos) == released,
              "Replaying the original edit duplicated recovered items or radiation");
        manager.removeRadiationSource(level, pos);
        helper.succeed();
    }
}
