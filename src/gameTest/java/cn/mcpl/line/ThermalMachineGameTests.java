package cn.mcpl.line;

import static cn.mcpl.line.LineTestFixtures.draftNode;
import static cn.mcpl.line.LineTestFixtures.external;
import static cn.mcpl.line.LineTestFixtures.graphMachine;
import static cn.mcpl.line.LineTestFixtures.material;
import static cn.mcpl.line.LineTestFixtures.placeGraph;
import static cn.mcpl.line.menu.LineMenuTestAccess.buildView;
import static cn.mcpl.line.tower.TowerTestAccess.firstTower;
import static cn.mcpl.line.tower.TowerTestAccess.putTower;

import cn.mcpl.McplMod;
import cn.mcpl.core.Batch;
import cn.mcpl.core.DeviceIdentity;
import cn.mcpl.core.Work;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDraft;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.graph.GraphMaterial;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekMachineItems;
import cn.mcpl.line.tower.TowerTestAccess.TowerFixture;
import cn.mcpl.machine.TowerAssembly;
import cn.mcpl.machine.UpgradeTarget;
import cn.mcpl.persistence.DeviceSpecSaves;
import cn.mcpl.storage.ItemPlan;
import java.util.List;
import java.util.Set;
import mekanism.api.RelativeSide;
import mekanism.api.Upgrade;
import mekanism.common.registries.MekanismBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 验证蒸馏塔、加热器、太阳能节点和泵的运行。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ThermalMachineGameTests {
    private ThermalMachineGameTests() {}

    @GameTest(template = "internal_test")
    public static void pumpDistinguishesMissingDeviceAndFilter(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var water = material(GraphMaterial.Medium.FLUID, "minecraft:water");
        var heavy = material(GraphMaterial.Medium.FLUID, "mekanism:heavy_water");
        var pump = graphMachine(2, GraphDefinition.Machine.PUMP, GraphRecipes.FILTERED_PUMP.toString(), water, heavy, 80, 40);
        line.replaceGraph(new GraphDefinition("Pump status", List.of(external(1, true, water, "left", 10, 40), pump),
              List.of(new GraphDefinition.Link(1, 2))));
        line.graph.tick(line, helper.getLevel());
        helper.assertTrue(line.graph.diagnostics(line).getCompound("2").getString("reason").equals("machine"),
              "An empty pump node should request a machine first");
        line.graph.nodes.get(2).devices().installShared(new ItemStack(Type.PUMP.item()), 1, Type.PUMP);
        line.graph.tick(line, helper.getLevel());
        helper.assertTrue(line.graph.diagnostics(line).getCompound("2").getString("reason").equals("filter"),
              "An installed pump should request the missing filter");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void graphTowerOutputStaysInTowerUntilDownstreamCanReceive(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        var water = material(GraphMaterial.Medium.FLUID, "minecraft:water");
        var brine = material(GraphMaterial.Medium.FLUID, "mekanism:brine");
        var lithium = material(GraphMaterial.Medium.FLUID, "mekanism:lithium");
        var nodes = List.of(external(1, true, water, "left", 10, 40),
              graphMachine(2, GraphDefinition.Machine.EVAPORATING, "mekanism:evaporating/brine", water, brine, 85, 40),
              graphMachine(3, GraphDefinition.Machine.EVAPORATING, "mekanism:evaporating/lithium", brine, lithium, 160, 40));
        line.replaceGraph(new GraphDefinition("Tower buffers", nodes, List.of(new GraphDefinition.Link(1, 2), new GraphDefinition.Link(2, 3))));
        var graph = line.graph;
        var upper = graph.nodes.get(2);
        var lower = graph.nodes.get(3);
        helper.assertTrue(upper.output().capacity() == 0 && upper.output().insert(1, false) == 0,
              "The tower node must not have a separate product buffer");
        var inventory = helper.makeMockPlayer(GameType.SURVIVAL).getInventory();
        inventory.setItem(0, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_BLOCK.asItem(), 64));
        inventory.setItem(1, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_BLOCK.asItem(), 2));
        inventory.setItem(2, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_CONTROLLER.asItem(), 2));
        inventory.setItem(3, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_VALVE.asItem(), 4));
        helper.assertTrue(upper.towers().assemble(3, 1, ItemPlan.backpack(inventory)).equals("mcpl.ok.assembled"), "Could not assemble upstream tower");
        var hot = firstTower(upper.towers());
        hot.setTemperature(3_000);
        graph.nodes.get(1).output().insert(100_000, false);
        var level = helper.getLevel();
        graph.tick(line, level);
        graph.tick(line, level);
        long held = upper.output().amount();
        helper.assertTrue(held > 0 && hot.output().amount() == held && upper.output().capacity() == hot.output().capacity()
              && lower.input().amount() == 0 && graph.moved(1) == 0,
              "Brine must stay in the producing tower while the next tower is missing");

        helper.assertTrue(lower.towers().assemble(3, 1, ItemPlan.backpack(inventory)).equals("mcpl.ok.assembled"), "Could not assemble downstream tower");
        var cold = firstTower(lower.towers());
        cold.setTemperature(295);
        graph.tick(line, level);
        helper.assertTrue(graph.moved(1) == held && lower.input().amount() == held,
              "Assembling the destination must allow the stored brine to transfer without losing it");
        lower.input().insert(lower.input().space(), false);
        held = upper.output().amount();
        graph.tick(line, level);
        helper.assertTrue(cold.input().amount() == cold.input().capacity() && lower.input().insert(1, true) == 0
              && graph.moved(1) == 0 && upper.output().amount() > held && hot.output().amount() == upper.output().amount(),
              "A full downstream buffer must stop transfer while upstream production fills the tower tank");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void graphTowerTransfersRedistributeByFreeSpace(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        var water = material(GraphMaterial.Medium.FLUID, "minecraft:water");
        var brine = material(GraphMaterial.Medium.FLUID, "mekanism:brine");
        var nodes = List.of(graphMachine(1, GraphDefinition.Machine.EVAPORATING, "mekanism:evaporating/brine", water, brine, 85, 40),
              external(2, false, brine, "left", 160, 40), external(3, false, brine, "right", 160, 80));
        line.replaceGraph(new GraphDefinition("Split tower output", nodes, List.of(new GraphDefinition.Link(1, 2), new GraphDefinition.Link(1, 3))));
        var graph = line.graph;
        var source = graph.nodes.get(1);
        for (int id = 1; id <= 2; id++) {
            var tower = new TowerFixture(id, 3, 1_000, 50_000, 50_000);
            tower.setTemperature(295);
            tower.output().insert(50_000, false);
            putTower(source.towers(), tower);
        }
        helper.assertTrue(source.output().extract(10_000, true) == 10_000 && source.output().amount() == 100_000,
              "Simulating aggregate extraction must not touch either tower");
        var almostFull = graph.nodes.get(2).input();
        almostFull.insert(almostFull.capacity() - 20_000, false);
        source.input().insert(90_000, false);
        graph.tick(line, helper.getLevel());
        helper.assertTrue(graph.moved(0) == 20_000 && graph.moved(1) == 80_000
              && almostFull.space() == 0 && graph.nodes.get(3).input().amount() == 80_000 && source.output().amount() == 0,
              "The unblocked output must receive the remaining stock in the same tick");
        helper.assertTrue(source.input().amount() == 90_000 && source.input().space() == 10_000 && source.towers().ids().stream()
              .allMatch(id -> source.towers().tank(id, true).amount() == 45_000), "Both towers must receive their share of the full feed batch");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void directPortsShareTowerStorageThroughMenuAndReload(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        var copy = new BlockPos(3, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        LineBlockEntity restored = helper.getBlockEntity(copy);
        var water = material(Medium.FLUID, "minecraft:water");
        var brine = material(Medium.FLUID, "mekanism:brine");
        var tower = graphMachine(2, GraphDefinition.Machine.EVAPORATING, "mekanism:evaporating/brine", water, brine, 85, 40);
        var inlet = external(1, true, water, "left", 10, 40);
        var outlet = external(3, false, brine, "right", 160, 40);
        line.replaceGraph(new GraphDefinition("Direct tanks", List.of(inlet, tower, outlet),
              List.of(new GraphDefinition.Link(1, 2), new GraphDefinition.Link(2, 3))));
        line.togglePause();
        var node = line.graph.nodes.get(2);
        var first = new TowerFixture(1, 3, 1_000, 10_000, 10_000);
        var second = new TowerFixture(2, 3, 1_000, 10_000, 10_000);
        putTower(node.towers(), first);
        putTower(node.towers(), second);
        var fluidIn = line.fluidPort(RelativeSide.LEFT.getDirection(line.facing()));
        var fluidOut = line.fluidPort(RelativeSide.RIGHT.getDirection(line.facing()));
        var execute = net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE;
        var simulate = net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.SIMULATE;
        var feed = new FluidStack(Fluids.WATER, 15_000);
        helper.assertTrue(fluidIn.getTankCapacity(0) == 20_000 && fluidIn.fill(feed, simulate) == 15_000
              && node.input().amount() == 0 && fluidIn.fill(feed, execute) == 15_000 && node.input().amount() == 15_000,
              "A direct fluid port must follow the live capacity and simulate without mutating the machine");
        first.output().insert(1_500, false);
        second.output().insert(2_500, false);
        second.input().insert(3_000, false);
        helper.assertTrue(fluidIn.fill(feed, simulate) == 2_000 && node.input().amount() == 18_000,
              "The direct inlet must share capacity with the individual tower tanks");
        helper.assertTrue(fluidOut.getTankCapacity(0) == 20_000 && fluidOut.drain(2_000, simulate).getAmount() == 2_000
              && node.output().amount() == 4_000, "The direct outlet must expose the physical tower tanks");
        line.graph.tick(line, helper.getLevel());
        helper.assertTrue(line.graph.moved(0) == 15_000 && line.graph.moved(1) == 0, "Simulation polluted the measured port flow");

        var saved = line.saveCustomOnly(helper.getLevel().registryAccess());
        var stored = saved.getCompound("mcpl_state").getCompound("graph").getCompound("nodes");
        helper.assertTrue(stored.getCompound("1").getLong("amount") == 0 && stored.getCompound("3").getLong("amount") == 0,
              "A direct port must never save a copy of the machine stock");
        restored.loadWithComponents(saved, helper.getLevel().registryAccess());
        var menu = LineTestFixtures.openMenu(restored, helper.makeMockPlayer(GameType.SURVIVAL));
        var view = buildView(menu).getCompound("graph_nodes");
        helper.assertTrue(!restored.frozen() && view.getCompound("1").getLong(GraphDefinition.OUT) == 18_000
              && view.getCompound("3").getLong(GraphDefinition.IN) == 4_000
              && view.getCompound("3").getInt("direct_machine") == 2, "Reloaded dashboard and node stock disagree");
        var restoredOutlet = restored.fluidPort(RelativeSide.RIGHT.getDirection(restored.facing()));
        helper.assertTrue(restoredOutlet.drain(2_000, execute).getAmount() == 2_000
              && restored.graph.nodes.get(2).output().amount() == 2_000, "The real extraction did not drain the node tanks");
        helper.assertTrue(LineRecovery.graphDump(restored, outlet.portSelection(outlet.externalPort()), 0, 2_000).equals("mcpl.ok.dumped")
              && restoredOutlet.drain(1, simulate).isEmpty(), "Dump through the dashboard must clear the same stock");
        restored.graph.tick(restored, helper.getLevel());
        helper.assertTrue(restored.graph.moved(1) == 2_000, "Only the real extraction should count on the direct outlet link");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void graphTowerOutputPersistsInPhysicalTanks(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var copy = new BlockPos(3, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(copy);
        var water = material(GraphMaterial.Medium.FLUID, "minecraft:water");
        var brine = material(GraphMaterial.Medium.FLUID, "mekanism:brine");
        var node = graphMachine(1, GraphDefinition.Machine.EVAPORATING, "mekanism:evaporating/brine", water, brine, 85, 40);
        line.replaceGraph(new GraphDefinition("Tower output", List.of(node), List.of()));
        var tower = new TowerFixture(1, 3, 1_000, 10_000, 10_000);
        tower.setTemperature(295);
        tower.output().insert(2_000, false);
        putTower(line.graph.nodes.get(1).towers(), tower);
        var registries = helper.getLevel().registryAccess();
        var snapshot = line.saveCustomOnly(registries);
        var inventory = snapshot.getCompound("mcpl_state").getCompound("graph").getCompound("nodes").getCompound("1").getCompound("inventory");
        helper.assertTrue(!inventory.contains("output"), "New production must be saved only in the tower instead of being duplicated");
        restored.loadWithComponents(snapshot, registries);
        var found = restored.graph.nodes.get(1);
        var output = found.output();
        helper.assertTrue(firstTower(found.towers()).output().amount() == 2_000
              && output.amount() == 2_000 && output.capacity() == 10_000,
              "The node outlet must reflect the restored physical tank");
        restored.togglePause();
        helper.assertTrue(LineRecovery.graphDump(restored, 17, 0, 2_000).equals("mcpl.ok.dumped") && output.amount() == 0,
              "Aggregate recovery must act on the physical tank");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void graphPumpAndTowersKeepIndependentOperations(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var copy = new BlockPos(3, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(copy);
        var water = material(GraphMaterial.Medium.FLUID, "minecraft:water");
        var heavy = material(GraphMaterial.Medium.FLUID, "mekanism:heavy_water");
        var brine = material(GraphMaterial.Medium.FLUID, "mekanism:brine");
        var nodes = java.util.List.of(
              external(1, true, water, "left", 10, 40),
              graphMachine(2, GraphDefinition.Machine.PUMP, GraphRecipes.FILTERED_PUMP.toString(), water, heavy, 80, 40),
              graphMachine(3, GraphDefinition.Machine.EVAPORATING, "mekanism:evaporating/brine", water, brine, 80, 70),
              graphMachine(4, GraphDefinition.Machine.EVAPORATING, "mekanism:evaporating/brine", water, brine, 80, 100));
        var links = java.util.List.of(new GraphDefinition.Link(1, 2), new GraphDefinition.Link(1, 3), new GraphDefinition.Link(1, 4));
        line.replaceGraph(new GraphDefinition("Parallel pumps and towers", nodes, links));
        var graph = line.graph;
        var pump = graph.nodes.get(2).devices();
        helper.assertTrue(pump.installShared(MekMachineItems.withUpgrades(Type.PUMP.spec(0, 0, true, false), 1), 1, Type.PUMP).equals("mcpl.ok.installed"),
              "A filtered electric pump could not be installed in its graph node");
        pump.planNodeAllocation(Type.PUMP, 1, Upgrade.FILTER, 1);
        helper.assertTrue(pump.groups().iterator().next().spec().filter(), "The shared filter upgrade was not allocated to its pump");
        var inventory = helper.makeMockPlayer(GameType.SURVIVAL).getInventory();
        inventory.setItem(0, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_BLOCK.asItem(), 64));
        inventory.setItem(1, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_BLOCK.asItem(), 2));
        inventory.setItem(2, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_CONTROLLER.asItem(), 2));
        inventory.setItem(3, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_VALVE.asItem(), 4));
        var warmBay = graph.nodes.get(3).towers();
        var coldBay = graph.nodes.get(4).towers();
        helper.assertTrue(warmBay.assemble(3, 1, ItemPlan.backpack(inventory)).equals("mcpl.ok.assembled")
              && coldBay.assemble(3, 1, ItemPlan.backpack(inventory)).equals("mcpl.ok.assembled"),
              "Separate nodes did not assemble towers independently");
        var warm = firstTower(warmBay);
        var cold = firstTower(coldBay);
        warm.setTemperature(305);
        cold.setTemperature(295);
        helper.assertTrue(coldBay.attach(cold.id(), new ItemStack(Type.HEATER.item())).equals("mcpl.ok.heater"), "Heater could not be installed");
        // 比环境冷的塔体不抵扣加热器余热。自然冷却只改变估值，不要求玩家再次确认。
        var reviewer = helper.makeMockPlayer(GameType.SURVIVAL);
        var baseline = cold.heaterHeat();
        cold.setTemperature(1);
        cold.setHeaterHeat(baseline + 500);
        var hot = new cn.mcpl.line.recovery.ForcedNodeRemoval(reviewer);
        hot.collect(graph.nodes.get(4));
        var lines = hot.preview(1, 1, false).toString();
        helper.assertTrue(lines.contains("mcpl.loss.heat") && lines.contains("500"), "Missing heater loss");
        cold.setHeaterHeat(baseline);
        var cooled = new cn.mcpl.line.recovery.ForcedNodeRemoval(reviewer);
        cooled.collect(graph.nodes.get(4));
        helper.assertTrue(!cooled.preview(2, 1, false).toString().contains("mcpl.loss.heat") && hot.sameImpact(cooled),
              "Cooling invalidated the removal or reported negative heat");
        cold.setTemperature(295);
        warm.setTemperature(600);
        cooled.collect(graph.nodes.get(3));
        helper.assertTrue(cooled.preview(3, 2, false).toString().contains("mcpl.loss.heat"), "Missing tower loss");
        warm.setTemperature(305);
        line.battery.add(1_000, false);
        graph.nodes.get(1).output().insert(6_000, false);
        graph.tick(line, helper.getLevel());
        helper.assertTrue(graph.moved(0) == 1_000 && graph.moved(1) == 2_500 && graph.moved(2) == 2_500
              && pump.groups().iterator().next().batch() != null && warm.hasBatch() && !cold.hasBatch() && cold.supplied() > 0,
              "Water, heat, power or work was shared incorrectly");
        var packed = Block.getDrops(line.getBlockState(), helper.getLevel(), line.getBlockPos(), line).getFirst();
        McplMod.CONTROLLER.get().setPlacedBy(helper.getLevel(), restored.getBlockPos(), restored.getBlockState(), null, packed);
        var warmCopy = firstTower(restored.graph.nodes.get(3).towers());
        var coldCopy = firstTower(restored.graph.nodes.get(4).towers());
        helper.assertTrue(warmCopy.heat() == warm.heat() && coldCopy.heaterHeat() == cold.heaterHeat() && warmCopy.hasBatch()
              && !coldCopy.hasBatch() && restored.graph.nodes.get(2).output().reserved() > 0,
              "Packing lost heat or reserved work across independently installed nodes");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void heavyWaterPumpsUseButDoNotConsumeTankWater(GameTestHelper helper) {
        var pos = new BlockPos(1, 2, 1);
        var copy = new BlockPos(3, 2, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        LineBlockEntity restored = helper.getBlockEntity(copy);
        var level = helper.getLevel();
        var water = material(Medium.FLUID, "minecraft:water");
        var heavy = material(Medium.FLUID, "mekanism:heavy_water");
        var inlet = external(1, true, water, "left", 10, 40);
        var pump = graphMachine(2, GraphDefinition.Machine.PUMP, GraphRecipes.FILTERED_PUMP.toString(), water, heavy, 80, 40);
        var outlet = GraphDefinition.Node.external(3, GraphDefinition.Kind.OUTPUT, Medium.FLUID, "right", 160, 40);
        var definition = GraphDraft.compile(level, "Tank-fed pump", List.of(inlet, pump, outlet),
              List.of(new GraphDefinition.Link(1, 2), new GraphDefinition.Link(2, 3)),
              GraphDefinition.EMPTY.energyFaces(), Set.of(3), Set.of());
        helper.assertTrue(definition.nodes().getLast().externalPort().material().equals(heavy), "The pump must infer heavy water at its outlet");
        line.replaceGraph(definition);
        var graph = line.graph;
        var node = graph.nodes.get(2);
        var spec = Type.PUMP.spec(0, 0, true, false);
        helper.assertTrue(graph.portTank(1) == node.input() && graph.portTank(3) == node.output(),
              "The pump must expose its own input and output tanks through the controller");
        helper.assertTrue(node.devices().installShared(MekMachineItems.withUpgrades(spec, 2), 2, Type.PUMP).equals("mcpl.ok.installed"),
              "Could not place two pumps");
        node.devices().planNodeAllocation(Type.PUMP, 2, Upgrade.FILTER, 1);
        var group = node.devices().groups().iterator().next();
        line.battery.add(line.battery.capacity(), false);
        helper.setBlock(pos.below(), Blocks.WATER);
        graph.tick(line, level);
        helper.assertTrue(group.batch() == null && node.processor().reason().equals("input"), "World water must not supply an empty tank");
        helper.setBlock(pos.below(), Blocks.STONE);
        var fluidIn = line.fluidPort(RelativeSide.LEFT.getDirection(line.facing()));
        var execute = net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE;
        helper.assertTrue(fluidIn.fill(new FluidStack(Fluids.WATER, 1), execute) == 1, "The controller inlet must accept the pump's water");
        graph.tick(line, level);
        long product = 2L * MekDevices.pumpHeavyWaterAmount(spec);
        helper.assertTrue(group.batch() != null && node.output().reserved() == product && node.input().amount() == 1,
              "Two pumps should both start with one shared, reusable mB of water");
        node.input().extract(1, false);
        var batch = group.batch().state();
        long stored = line.battery.stored();
        graph.tick(line, level);
        helper.assertTrue(group.batch().state().equals(batch) && line.battery.stored() == stored,
              "Draining the pump tank must pause an in-flight batch without consuming power");
        fluidIn.fill(new FluidStack(Fluids.WATER, 1), execute);
        var registries = level.registryAccess();
        restored.loadWithComponents(line.saveCustomOnly(registries), registries);
        restored.battery.add(restored.battery.capacity(), false);
        int period = MekDevices.pumpPeriod(spec);
        for (int tick = 1; tick < period * 2; tick++) restored.graph.tick(restored, level);
        helper.assertTrue(restored.graph.portTank(1).amount() == 1 && restored.graph.portTank(3).amount() == 2 * product,
              "The restored pump must complete repeated batches without consuming tank water or checking world blocks");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void advancedPumpUsesNativeYieldAndOptionalMembrane(GameTestHelper helper) {
        var level = helper.getLevel();
        var variant = DeviceIdentity.ADVANCED_PUMP;
        var choices = GraphRecipes.choices(level, GraphDefinition.Machine.PUMP);
        var membraneRecipes = choices.stream().filter(choice -> GraphRecipes.isMembranePumpRecipe(choice.id())).toList();
        var membrane = MekDevices.upgradeItems().keySet().stream().filter(MekDevices::isMembraneUpgrade).findFirst();
        boolean installed = ModList.get().isLoaded("mekanism_extras");
        helper.assertTrue(Type.PUMP.available(variant) == installed && membraneRecipes.size() == (installed ? 2 : 0) && membrane.isPresent() == installed,
              "The advanced pump, membrane upgrade, and both recipes must be available only with Extras");
        if (!installed) {
            helper.succeed();
            return;
        }
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var water = material(Medium.FLUID, "minecraft:water");
        var heavy = material(Medium.FLUID, "mekanism:heavy_water");
        var standard = Type.PUMP.spec(0, 0, true, false);
        var advanced = standard.withIdentity(variant);
        line.replaceGraph(new GraphDefinition("Mixed pumps", List.of(external(1, true, water, "left", 10, 40),
              graphMachine(2, GraphDefinition.Machine.PUMP, GraphRecipes.FILTERED_PUMP.toString(), water, heavy, 80, 40)),
              List.of(new GraphDefinition.Link(1, 2))));
        var pump = line.graph.nodes.get(2);
        for (var spec : List.of(standard, advanced)) {
            helper.assertTrue(pump.devices().installShared(MekMachineItems.withUpgrades(spec, 1), 1, Type.PUMP).equals("mcpl.ok.installed"),
                  "The standard and advanced pump must both fit inside the same node");
        }
        pump.devices().planNodeAllocation(Type.PUMP, 2, Upgrade.FILTER, 1);
        pump.input().insert(2_000, false);
        line.battery.add(line.battery.capacity(), false);
        for (int tick = 0; tick < MekDevices.pumpPeriod(advanced); tick++) line.graph.tick(line, level);
        helper.assertTrue(pump.input().capacity() == 2_000 && pump.input().amount() == 2_000 && pump.output().capacity() == 10_010_000
              && pump.output().amount() == MekDevices.pumpHeavyWaterAmount(standard) + MekDevices.pumpHeavyWaterAmount(advanced),
              "Mixed pumps must contribute their own native yield and output capacity");

        var upgrade = membrane.orElseThrow();
        checkMembraneConversion(helper, upgrade, GraphRecipes.MEMBRANE_PUMP,
              material(Medium.FLUID, "mekanism_extras:naquadah_hexafluoride"), material(Medium.FLUID, "mekanism_extras:rich_naquadah_fuel"));
        checkMembraneConversion(helper, upgrade, GraphRecipes.URANIUM_MEMBRANE_PUMP,
              material(Medium.FLUID, "mekanism:uranium_hexafluoride"), material(Medium.FLUID, "mekanism_extras:rich_uranium_fuel"));
        helper.succeed();
    }

    private static void checkMembraneConversion(GameTestHelper helper, Upgrade upgrade, ResourceLocation recipe, GraphMaterial input,
          GraphMaterial output) {
        var level = helper.getLevel();
        var copy = new BlockPos(3, 1, 1);
        helper.setBlock(copy, Blocks.AIR);
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        LineBlockEntity restored = helper.getBlockEntity(copy);
        var nodes = List.of(external(1, true, input, "left", 10, 40),
              draftNode(2, GraphDefinition.Kind.MACHINE, GraphDefinition.Machine.PUMP),
              GraphDefinition.Node.external(3, GraphDefinition.Kind.OUTPUT, Medium.FLUID, "", 210, 40));
        var links = List.of(new GraphDefinition.Link(1, 2), new GraphDefinition.Link(2, 3));
        restored.replaceGraph(GraphDraft.compile(level, "Ionic membrane", nodes, links, GraphDefinition.EMPTY.energyFaces(), Set.of(3), Set.of()));
        var conversion = restored.graph.nodes.get(2);
        helper.assertTrue(conversion.execution().recipe().equals(recipe.toString())
              && restored.graph.nodes.get(3).definition().externalPort().material().equals(output), "The inlet must infer the correct membrane recipe and fuel");
        var variant = DeviceIdentity.ADVANCED_PUMP;
        var bare = Type.PUMP.spec(0, 0, false, false).withIdentity(variant);
        var fitted = MekDevices.withUpgrade(bare, upgrade, 1);
        helper.assertTrue(MekMachineItems.read(MekMachineItems.withUpgrades(fitted, 1)).spec().equals(fitted), "A membrane-equipped item must be normalized correctly");
        helper.assertTrue(conversion.devices().installShared(MekMachineItems.withUpgrades(fitted, 1), 1, Type.PUMP).equals("mcpl.ok.installed"),
              "Could not install the advanced pump with its membrane");
        restored.battery.add(restored.battery.capacity(), false);
        helper.assertTrue(conversion.input().capacity() == 1_000 && conversion.input().insert(1_050, false) == 1_000,
              "An advanced pump must store exactly one bucket of feed");
        restored.graph.tick(restored, level);
        helper.assertTrue(conversion.input().amount() == 1_000, "A membrane in the shared stock must not start the conversion");
        conversion.devices().planNodeAllocation(Type.PUMP, 1, upgrade, 1);
        for (int tick = 0; tick < MekDevices.pumpPeriod(bare); tick++) restored.graph.tick(restored, level);
        helper.assertTrue(conversion.input().amount() == 0 && conversion.output().amount() == 1_000
              && DeviceSpecSaves.read(DeviceSpecSaves.write(fitted)).equals(fitted),
              "A fitted pump must consume one bucket of feed and produce one bucket of fuel");
        var reinforcedSpeed = MekDevices.empoweredSpeed();
        var reinforcedEnergy = MekDevices.empoweredEnergy();
        if (reinforcedSpeed != null && Type.PUMP.supports(variant, reinforcedSpeed) && Type.PUMP.supports(variant, reinforcedEnergy)) {
            var targets = List.of(new UpgradeTarget(Upgrade.SPEED, 1, Upgrade.SPEED.getMax()),
                  new UpgradeTarget(Upgrade.ENERGY, 1, Upgrade.ENERGY.getMax()), new UpgradeTarget(reinforcedSpeed, 1, reinforcedSpeed.getMax()),
                  new UpgradeTarget(reinforcedEnergy, 1, reinforcedEnergy.getMax()));
            var devices = conversion.devices();
            for (var target : targets) {
                helper.assertTrue(devices.deposit(Type.PUMP, target.upgrade(), new ItemStack(MekDevices.upgradeItems().get(target.upgrade()), target.level()))
                      == target.level(), "Could not fund upgraded membrane processing");
            }
            helper.assertTrue(devices.planNodeAllocations(Type.PUMP, targets).equals("mcpl.ok.maintained"), "Could not activate all pump upgrades");
            conversion.input().insert(1_000, false);
            restored.battery.add(restored.battery.capacity(), false);
            restored.graph.tick(restored, level);
            helper.assertTrue(conversion.input().amount() == 0 && conversion.output().amount() == 2_000,
                  "Empowered Speed must preserve the ionic membrane conversion ratio");
        }
    }

    @GameTest(template = "internal_test", timeoutTicks = 60)
    public static void towerBackpackTransactions(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        placeGraph(helper, origin, "fusion_fuel");
        LineBlockEntity line = helper.getBlockEntity(origin);
        var towers = line.graph.nodes.get(5).towers();
        var inventory = helper.makeMockPlayer(GameType.SURVIVAL).getInventory();
        var parts = TowerAssembly.parts(3, 1);
        inventory.setItem(0, new ItemStack(parts.get(0).item(), 40));
        inventory.setItem(1, new ItemStack(parts.get(1).item()));
        helper.assertTrue(towers.assemble(3, 1, ItemPlan.backpack(inventory)).equals("mcpl.error.parts")
              && inventory.getItem(0).getCount() == 40 && inventory.getItem(1).getCount() == 1 && towers.count() == 0,
              "Missing one part must not consume any materials");
        inventory.setItem(2, new ItemStack(parts.get(2).item(), 2));
        helper.assertTrue(towers.assemble(3, 1, ItemPlan.backpack(inventory)).equals("mcpl.ok.assembled")
              && inventory.getItem(0).getCount() == 7 && inventory.getItem(1).isEmpty() && inventory.getItem(2).isEmpty(),
              "Assembly did not consume exactly the backpack parts");
        var tower = firstTower(towers);
        helper.assertTrue(towers.attach(tower.id(), new ItemStack(Type.PUMP.item())).equals("mcpl.error.machine") && !tower.hasHeater(),
              "A pump was accepted into the heater slot");
        helper.assertTrue(towers.attach(tower.id(), new ItemStack(Type.HEATER.item())).equals("mcpl.ok.heater")
              && towers.power(tower.id(), 7_120).equals("mcpl.ok.power"), "Tower heater configuration failed");
        var removed = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        helper.assertTrue(towers.detach(tower.id(), removed::set, null).equals("mcpl.ok.removed") && !tower.hasHeater()
              && MekMachineItems.read(removed.get()).power() == 7_120, "Detached heater lost its configured power");
        tower.output().insert(1, false);
        helper.assertTrue(towers.dismantle(tower.id(), ItemPlan.backpack(inventory), false).equals("mcpl.error.tower_full"),
              "A nonempty tower was dismantled");
        tower.input().insert(12, false);
        tower.setBatch(Batch.start(Work.pair(tower.input(), 10, tower.output(), 1), 1, 10, 0));
        helper.assertTrue(tower.hasBatch(), "Could not seed a pending tower batch");
        for (int i = 0; i < net.minecraft.world.entity.player.Inventory.INVENTORY_SIZE; i++) inventory.setItem(i, new ItemStack(Items.COBBLESTONE, 64));
        helper.assertTrue(towers.dismantle(tower.id(), ItemPlan.backpack(inventory), true).equals("mcpl.error.backpack")
              && towers.ids().contains(tower.id()) && tower.output().amount() == 1 && tower.output().reserved() == 1,
              "Full inventory caused a tower or its contents to be lost");
        inventory.clearContent();
        helper.assertTrue(towers.dismantle(tower.id(), ItemPlan.backpack(inventory), true).equals("mcpl.ok.force_dismantled")
              && inventory.countItem(parts.get(0).item()) == 33 && inventory.countItem(parts.get(1).item()) == 1
              && inventory.countItem(parts.get(2).item()) == 2 && towers.count() == 0 && tower.output().reserved() == 0,
              "Force dismantling did not return all parts or release the batch reservation");
        helper.assertTrue(towers.assembleHeated(3, 1, ItemPlan.backpack(inventory), 500).equals("mcpl.error.parts")
              && towers.count() == 0 && inventory.countItem(parts.get(0).item()) == 33, "Missing heater consumed tower parts");
        inventory.add(new ItemStack(Type.HEATER.item()));
        helper.assertTrue(towers.assembleHeated(3, 1, ItemPlan.backpack(inventory), 500).equals("mcpl.ok.assembled")
              && towers.snapshot().getCompound(0).getLong("power") == 500, "Heated assembly failed");
        towers.powerAll(7120, true);
        var saved = towers.save();
        towers.load(saved);
        helper.assertTrue(towers.defaultPower() == 7120 && towers.snapshot().getCompound(0).getLong("power") == 7120,
              "Heater default lost on reload");
        for (int i = 0; i < net.minecraft.world.entity.player.Inventory.INVENTORY_SIZE; i++) inventory.setItem(i, new ItemStack(Items.COBBLESTONE, 64));
        helper.assertTrue(towers.returnAll(ItemPlan.backpack(inventory)).equals("mcpl.error.backpack")
              && firstTower(towers).hasHeater(), "A failed return removed a heater");
        inventory.clearContent();
        helper.assertTrue(towers.returnAll(ItemPlan.backpack(inventory)).equals("mcpl.ok.removed")
              && inventory.countItem(Type.HEATER.item()) == 1 && !firstTower(towers).hasHeater(), "Batch heater return failed");
        helper.assertTrue(towers.attach(firstTower(towers).id(), new ItemStack(Type.HEATER.item())).equals("mcpl.ok.heater")
              && towers.snapshot().getCompound(0).getLong("power") == 7120, "New heater did not inherit power");
        helper.succeed();
    }
}
