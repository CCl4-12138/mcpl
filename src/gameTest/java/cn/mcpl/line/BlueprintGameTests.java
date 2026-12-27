package cn.mcpl.line;

import static cn.mcpl.line.LineTestFixtures.tickWithFullBattery;
import static cn.mcpl.line.LineTestFixtures.external;
import static cn.mcpl.line.LineTestFixtures.installMachine;
import static cn.mcpl.line.LineTestFixtures.material;
import static cn.mcpl.line.LineTestFixtures.leftItemInput;
import static cn.mcpl.line.LineTestFixtures.placeGraph;
import static cn.mcpl.line.LineTestFixtures.placePullTube;
import static cn.mcpl.line.LineTestFixtures.runInstallerBatch;
import static cn.mcpl.line.tower.TowerTestAccess.firstTower;

import cn.mcpl.McplMod;
import cn.mcpl.core.Batch;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDraft;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.graph.GraphMaterial;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.graph.LinePort;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekMachineItems;
import cn.mcpl.integration.mekanism.SolarConditions;
import cn.mcpl.storage.ItemPlan;
import java.util.List;
import java.util.Set;
import mekanism.api.Action;
import mekanism.api.RelativeSide;
import mekanism.api.Upgrade;
import mekanism.api.chemical.ChemicalStack;
import mekanism.common.lib.transmitter.ConnectionType;
import mekanism.common.lib.transmitter.TransmissionType;
import mekanism.common.registries.MekanismBlocks;
import mekanism.common.registries.MekanismChemicals;
import mekanism.common.registries.MekanismItems;
import mekanism.common.tile.transmitter.TileEntityMechanicalPipe;
import mekanism.generators.common.registries.GeneratorsChemicals;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 验证内置蓝图、导入导出和蓝图中的完整加工链。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class BlueprintGameTests {
    private BlueprintGameTests() {}

    @GameTest(template = "internal_test")
    public static void fusionBlueprintBindsPortsAndDiscardsOnlyNewOxygen(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        placeGraph(helper, origin, "fusion_fuel");
        LineBlockEntity line = helper.getBlockEntity(origin);
        var original = line.graph.definition;
        var oldSide = RelativeSide.LEFT.getDirection(line.facing());
        var oldWater = line.fluidPort(oldSide);
        var separator = line.graph.nodes.get(3);
        helper.assertTrue(separator.devices().installShared(new ItemStack(Type.SEPARATOR.item()), 1, Type.SEPARATOR).equals("mcpl.ok.installed"),
              "Could not install separator");
        line.battery.add(line.battery.capacity(), false);
        var oxygen = separator.tanks().get(GraphRecipes.SECONDARY);
        oxygen.insert(oxygen.capacity(), false);
        line.graph.nodes.get(4).input().insert(Long.MAX_VALUE, false);
        separator.input().insert(100, false);
        line.graph.tick(line, helper.getLevel());
        helper.assertTrue(separator.output().amount() == 0, "A full oxygen tank should block separation");

        var nodes = original.nodes().stream().map(node -> switch (node.id()) {
            case 1 -> node.withPorts(node.ports(), RelativeSide.RIGHT.getSerializedName());
            case 3 -> node.withPorts(node.ports().stream().map(port -> port.id().equals(GraphRecipes.SECONDARY)
                  ? new GraphDefinition.Port(port.id(), false, port.material(), true) : port).toList(), "");
            default -> node;
        }).toList();
        line.replaceGraph(new GraphDefinition(original.name(), nodes, original.links(), original.energyFaces()));
        helper.assertTrue(line.fluidPort(oldSide) == null && line.fluidPort(RelativeSide.RIGHT.getDirection(line.facing())) != null
              && oldWater.fill(new FluidStack(Fluids.WATER, 1000), net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE) == 0,
              "An old water capability remained writable after rebinding");
        long beforeOxygen = oxygen.amount();
        long beforeEnergy = line.battery.stored();
        line.graph.tick(line, helper.getLevel());
        helper.assertTrue(line.battery.stored() < beforeEnergy && separator.output().amount() > 0 && oxygen.amount() == beforeOxygen,
              "Discarding new oxygen did not unblock separation or changed stored oxygen");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void unboundQuintuplingBlueprintSwitchesBothItemPorts(GameTestHelper helper) {
        var preset = LineBlueprint.builtin("ore_5x").graph();
        var draft = preset.nodes().stream().map(node -> node.kind() == GraphDefinition.Kind.INPUT && node.id() != 1
              ? node : node.withRecipe("").withPorts(List.of(), node.face())).toList();
        var graph = GraphDraft.compile(helper.getLevel(), "Unbound quintuple ore", draft, preset.links(), preset.energyFaces(),
              java.util.Set.of(), java.util.Set.of());
        helper.assertTrue(graph.automaticPort(14) && GraphDefinition.downstream(graph.links(), graph.automaticInputs()).size() == 10,
              "The automatic inlet and outlet were not paired through the complete processing chain");
        helper.assertTrue(graph.inferredPorts().equals(Set.of(1, 14)) && graph.nodes().stream().noneMatch(node -> !node.recipe().isEmpty()),
              "The fivefold graph should retain fixed reagents and infer all machine recipes");
        helper.assertTrue(graph.nodes().stream().anyMatch(node -> node.external() && node.externalPort().material().fluid() == Fluids.WATER),
              "The fixed water inlet should use ordinary source water");
        var disconnected = new GraphDefinition(graph.name(), graph.nodes(), preset.links().stream().filter(link -> link.to() != 14).toList(),
              preset.energyFaces(), preset.inferredPorts());
        helper.assertTrue(!disconnected.automaticPort(14) && disconnected.nodes().equals(graph.nodes()),
              "An inactive automatic binding should preserve its typed graph and allow editing");
        var line = loadTestBlueprint(helper, new LineBlueprint(graph));
        var inletFace = graph.nodes().stream().filter(node -> node.id() == 1).findFirst().orElseThrow().side().getDirection(line.facing());
        var outletFace = graph.nodes().stream().filter(node -> node.id() == 14).findFirst().orElseThrow().side().getDirection(line.facing());
        var inlet = line.itemPort(inletFace);
        var outlet = line.itemPort(outletFace);
        var equipment = line.graph.nodes.get(6).devices();
        var gold = new ItemStack(Blocks.GOLD_ORE);
        var iron = new ItemStack(Blocks.DEEPSLATE_IRON_ORE);
        helper.assertTrue(!inlet.isItemValid(0, new ItemStack(Blocks.BEDROCK)) && inlet.insertItem(0, gold, false).isEmpty(),
              "The wildcard inlet should accept compatible items only");
        runOre(helper, line, 5);
        helper.assertTrue(!inlet.insertItem(0, iron, false).isEmpty(), "An outstanding product must hold the current material");
        var goldIngots = outlet.extractItem(0, 64, false);
        helper.assertTrue(goldIngots.is(Items.GOLD_INGOT) && goldIngots.getCount() == 5, "Output did not follow the first ore");
        var before = line.graph;
        helper.assertTrue(inlet.insertItem(0, iron, true).isEmpty() && line.graph == before,
              "Simulating a new ore must preserve the active layout");
        helper.assertTrue(inlet.insertItem(0, iron, false).isEmpty() && line.graph.nodes.get(6).devices() == equipment,
              "The same item capability should switch materials and preserve equipment");
        runOre(helper, line, 5);
        var ironIngots = outlet.extractItem(0, 64, false);
        helper.assertTrue(ironIngots.is(Items.IRON_INGOT) && ironIngots.getCount() == 5, "Output did not follow the next ore");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void fixedOreEditsMatchRecipesAndPreserveWireAndEquipment(GameTestHelper helper) {
        var line = loadTestBlueprint(helper, "ore_3x");
        var original = line.graph.definition;
        var purifier = line.graph.nodes.get(10).devices();
        var originalLinks = original.links();
        var goldOre = new GraphMaterial(GraphMaterial.Medium.ITEM, ResourceLocation.parse("minecraft:gold_ore"));
        var bedrock = new GraphMaterial(GraphMaterial.Medium.ITEM, ResourceLocation.parse("minecraft:bedrock"));
        try {
            constrainOre(helper, original, bedrock);
            helper.fail("Bedrock should block the first recipe");
        } catch (GraphDraft.Problem problem) {
            helper.assertTrue(problem.wire().equals(originalLinks.getFirst()) && problem.node() == 10,
                  "The mismatch should identify the original inlet wire and first unavailable machine");
        }
        var forcedGold = constrainOre(helper, original, goldOre);
        helper.assertTrue(forcedGold.links().equals(originalLinks) && forcedGold.automaticInputs().isEmpty()
              && forcedGold.nodes().getLast().inputItem().is(Items.GOLD_INGOT), "A fixed material should recompile along the existing wires");
        helper.assertTrue(leftItemInput(line).insertItem(0, new ItemStack(Blocks.IRON_ORE), false).isEmpty(), "Could not load the current ore");
        var boundIron = line.graph.definition;
        try {
            line.replaceGraph(forcedGold);
            helper.fail("Changing material with stock should be blocked");
        } catch (GraphDraft.Problem problem) {
            helper.assertTrue(problem.key().equals("mcpl.graph.retune_busy") && line.graph.definition == boundIron,
                  "Blocked reconfiguration should leave the original line intact");
        }
        runOre(helper, line, 3);
        assertIngots(helper, line, Items.IRON_INGOT, 3);
        long oxygen = line.graph.nodes.get(10).tanks().get(GraphRecipes.SECOND_IN).amount();
        line.replaceGraph(forcedGold);
        helper.assertTrue(oxygen > 0 && line.graph.nodes.get(10).devices() == purifier
              && line.graph.nodes.get(10).tanks().get(GraphRecipes.SECOND_IN).amount() == oxygen,
              "Applying the new material lost the purifier or its reagent");
        helper.assertTrue(!leftItemInput(line).insertItem(0, new ItemStack(Blocks.COPPER_ORE), false).isEmpty()
              && leftItemInput(line).insertItem(0, new ItemStack(Blocks.GOLD_ORE), false).isEmpty(), "The fixed inlet accepted the wrong material");
        runOre(helper, line, 3);
        assertIngots(helper, line, Items.GOLD_INGOT, 3);
        var fixedOutput = GraphDraft.compile(helper.getLevel(), original.name(), forcedGold.nodes(), originalLinks, original.energyFaces(),
              java.util.Set.of(1), java.util.Set.of(1));
        line.replaceGraph(fixedOutput);
        helper.assertTrue(fixedOutput.automaticInputs().contains(1) && !fixedOutput.automaticPort(14)
              && !leftItemInput(line).isItemValid(0, new ItemStack(Blocks.IRON_ORE)) && leftItemInput(line).isItemValid(0, new ItemStack(Blocks.GOLD_ORE)),
              "An automatic inlet must honor a fixed output");
        var inferredOutput = GraphDraft.compile(helper.getLevel(), fixedOutput.name(), fixedOutput.nodes(), fixedOutput.links(),
              fixedOutput.energyFaces(), java.util.Set.of(1, 14), java.util.Set.of(14));
        var ops = net.minecraft.nbt.NbtOps.INSTANCE;
        var synced = GraphDefinition.CODEC.parse(ops, GraphDefinition.CODEC.encodeStart(ops, inferredOutput).getOrThrow()).getOrThrow();
        line.replaceGraph(synced);
        helper.assertTrue(line.graph.definition.automaticPort(14)
              && leftItemInput(line).insertItem(0, new ItemStack(Blocks.IRON_ORE), false).isEmpty()
              && line.graph.nodes.get(14).definition().inputItem().is(Items.IRON_INGOT),
              "Clearing the outlet should survive synchronization and follow the next ore");
        helper.succeed();
    }

    private static GraphDefinition constrainOre(GameTestHelper helper, GraphDefinition graph, GraphMaterial ore) {
        var nodes = graph.nodes().stream().map(node -> node.id() == 1
              ? node.withPorts(List.of(new GraphDefinition.Port(GraphDefinition.OUT, false, ore)), node.face()) : node).toList();
        var affected = GraphDefinition.downstream(graph.links(), Set.of(1));
        return GraphDraft.compile(helper.getLevel(), graph.name(), nodes, graph.links(), graph.energyFaces(), java.util.Set.of(14), affected);
    }

    @GameTest(template = "internal_test", timeoutTicks = 220)
    public static void oreTriplingSelectsOreAndHonorsRecipeLocks(GameTestHelper helper) {
        var line = loadTestBlueprint(helper, "ore_3x");
        var initial = line.graph;
        var purifier = initial.nodes.get(10);
        var bay = purifier.devices();
        helper.assertTrue(purifier.definition().waitingForMaterial() && purifier.execution().recipe().isEmpty(),
              "The blueprint must wait for an ore before selecting its recipe");
        var installers = purifier.installers();
        helper.assertTrue(installers.deposit(new ItemStack(MekDevices.factoryInstaller(0))) == 1,
              "The purifier should accept an in-node factory installer");
        runInstallerBatch(installers);
        helper.assertTrue(bay.groups().iterator().next().channels() == 3, "The purifier did not convert to a basic factory");
        var gold = new ItemStack(Blocks.GOLD_ORE);
        helper.assertTrue(leftItemInput(line).insertItem(0, gold, true).isEmpty() && line.graph == initial, "A simulated insertion changed the graph");
        helper.assertTrue(leftItemInput(line).insertItem(0, gold, false).isEmpty() && line.graph.nodes.get(10).devices() == bay
              && line.graph.nodes.get(10).installers() == installers, "Ore switching lost factory equipment");
        runOre(helper, line, 3);
        var copper = new ItemStack(Blocks.COPPER_ORE);
        helper.assertTrue(!leftItemInput(line).insertItem(0, copper, false).isEmpty(), "An output still holding gold must block a material switch");
        assertIngots(helper, line, Items.GOLD_INGOT, 3);

        var graph = line.graph.definition;
        var selected = line.graph.nodes.get(10).execution().recipe();
        line.replaceGraph(new GraphDefinition(graph.name(), graph.nodes().stream().map(node -> node.id() == 10 ? node.withRecipe(selected) : node).toList(),
              graph.links(), graph.energyFaces(), graph.inferredPorts()));
        helper.assertTrue(!leftItemInput(line).insertItem(0, copper, false).isEmpty(), "An incompatible locked recipe must reject a material switch");
        line.replaceGraph(graph);
        helper.assertTrue(leftItemInput(line).insertItem(0, copper, false).isEmpty(), "Unlocking the recipe did not permit a new ore");
        runOre(helper, line, 3);
        assertIngots(helper, line, Items.COPPER_INGOT, 3);
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void oreQuadruplingResolvesRawOreYield(GameTestHelper helper) {
        var line = loadTestBlueprint(helper, "ore_4x");
        helper.assertTrue(leftItemInput(line).insertItem(0, new ItemStack(Blocks.DEEPSLATE_IRON_ORE), false).isEmpty(), "Could not accept a tagged deep ore");
        runOre(helper, line, 4);
        assertIngots(helper, line, Items.IRON_INGOT, 4);
        helper.assertTrue(leftItemInput(line).insertItem(0, new ItemStack(Items.RAW_COPPER, 3), false).isEmpty(), "Could not select the raw copper recipe");
        runOre(helper, line, 8);
        assertIngots(helper, line, Items.COPPER_INGOT, 8);
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void oreQuintuplingRetunesSlurryAndSurvivesReload(GameTestHelper helper) {
        var line = loadTestBlueprint(helper, "ore_5x");
        helper.assertTrue(leftItemInput(line).insertItem(0, new ItemStack(Blocks.GOLD_ORE), false).isEmpty(), "Could not bind gold ore and its slurry");
        var dissolver = line.graph.nodes.get(6);
        var group = dissolver.devices().groups().iterator().next();
        for (int tick = 0; tick < 50 && group.batch() == null; tick++) tickWithFullBattery(line, helper.getLevel());
        helper.assertTrue(group.batch() != null && dissolver.output().reserved() == 1_000, "The gold slurry batch failed to start");
        var copy = new BlockPos(3, 1, 1);
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        LineBlockEntity restored = helper.getBlockEntity(copy);
        var registries = helper.getLevel().registryAccess();
        restored.loadWithComponents(line.saveCustomOnly(registries), registries);
        helper.assertTrue(restored.graph.nodes.get(6).output().reserved() == 1_000
              && restored.graph.nodes.get(6).definition().recipe().isEmpty(), "Reloading lost automatic binding or slurry reservations");
        runOre(helper, restored, 5);
        assertIngots(helper, restored, Items.GOLD_INGOT, 5);
        var washer = restored.graph.nodes.get(7);
        long water = washer.tanks().get(GraphRecipes.SECOND_IN).amount();
        helper.assertTrue(water > 0 && leftItemInput(restored).insertItem(0, new ItemStack(Items.RAW_COPPER, 3), false).isEmpty()
              && restored.graph.nodes.get(7).tanks().get(GraphRecipes.SECOND_IN).amount() == water, "Changing slurry lost the washer water");
        runOre(helper, restored, 10);
        assertIngots(helper, restored, Items.COPPER_INGOT, 10);
        helper.succeed();
    }

    private static LineBlockEntity loadTestBlueprint(GameTestHelper helper, String blueprint) {
        return loadTestBlueprint(helper, LineBlueprint.builtin(blueprint));
    }

    private static LineBlockEntity loadTestBlueprint(GameTestHelper helper, LineBlueprint blueprint) {
        var origin = new BlockPos(1, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        line.importBlueprint(LineBlueprint.decode(blueprint.encode()));
        for (var state : line.graph.nodes.values()) {
            if (state.devices() == null) continue;
            var type = state.definition().machine().device();
            helper.assertTrue(state.devices().installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed"),
                  "Could not install " + type);
        }
        feedOreReagents(line);
        return line;
    }

    private static void feedOreReagents(LineBlockEntity line) {
        for (var port : line.graph.ports) {
            if (port.medium() == TransmissionType.CHEMICAL) {
                var chemical = new mekanism.api.chemical.ChemicalStack(port.chemical(), 20_000);
                var handler = line.chemicalPort(port.face().getDirection(line.facing()));
                handler.insertChemical(0, chemical, Action.EXECUTE);
            } else if (port.medium() == TransmissionType.FLUID) {
                var handler = line.fluidPort(port.face().getDirection(line.facing()));
                handler.fill(new FluidStack(Fluids.WATER, 30_000),
                      net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE);
            }
        }
    }

    private static void runOre(GameTestHelper helper, LineBlockEntity line, int expected) {
        var output = line.graph.portTank(14);
        for (int tick = 0; tick < 6_000 && output.amount() < expected; tick++) {
            feedOreReagents(line);
            tickWithFullBattery(line, helper.getLevel());
        }
        helper.assertTrue(output.amount() == expected, "Expected " + expected + " ingots, got " + output.amount());
    }

    private static void assertIngots(GameTestHelper helper, LineBlockEntity line, net.minecraft.world.item.Item item, int count) {
        var out = line.itemPort(RelativeSide.FRONT.getDirection(line.facing())).extractItem(0, 64, false);
        helper.assertTrue(out.is(item) && out.getCount() == count, "Unexpected ore line output " + out);
    }

    @GameTest(template = "internal_test")
    public static void ethyleneBlueprintResumesAndRoutesBothProducts(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var copy = new BlockPos(3, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(copy);
        var level = helper.getLevel();
        prepareBiomassLine(helper, line, "ethene", 2);
        var crusher = line.graph.nodes.get(4);
        helper.assertTrue(crusher.installers().deposit(new ItemStack(MekDevices.factoryInstaller(0))) == 1,
              "Could not insert the crusher's factory installer");
        runInstallerBatch(crusher.installers());
        helper.assertTrue(crusher.devices().groups().iterator().next().spec().identity().factoryTier() == 1
              && crusher.input().capacity() == 3L * Items.BAMBOO.getDefaultMaxStackSize(), "Could not upgrade the crusher to a three-lane factory");
        var chamber = line.graph.nodes.get(5);
        var group = chamber.devices().groups().iterator().next();
        for (int tick = 0; tick < 600 && group.batch() == null; tick++) tickWithFullBattery(line, level);
        var saved = group.batch();
        helper.assertTrue(saved != null && saved.period() == 100 && saved.stepCost() == MekDevices.stepCost(Type.REACTION_CHAMBER, group.spec())
              && chamber.output().reserved() == 1 && chamber.tanks().get(GraphRecipes.SECONDARY).reserved() == 100,
              "The ethylene reaction must reserve both products and use Mekanism's duration and power");
        var registries = level.registryAccess();
        restored.loadWithComponents(line.saveCustomOnly(registries), registries);
        var reloaded = restored.graph.nodes.get(5);
        var batch = reloaded.devices().groups().iterator().next().batch();
        helper.assertTrue(batch != null && batch.state().equals(saved.state()) && batch.process().inputs().size() == 3
              && reloaded.output().reserved() == 1 && reloaded.tanks().get(GraphRecipes.SECONDARY).reserved() == 100,
              "Reloading lost reaction inputs, progress or one of the output reservations");
        var solidOut = restored.graph.portTank(7);
        solidOut.insert(solidOut.space() - 1, false);
        var ethylene = restored.graph.portTank(6);
        for (int tick = 0; tick < 600 && ethylene.amount() < 200; tick++) tickWithFullBattery(restored, level);
        var gas = restored.chemicalPort(RelativeSide.FRONT.getDirection(restored.facing())).extractChemical(0, 500, Action.EXECUTE);
        var oxygen = restored.chemicalPort(RelativeSide.TOP.getDirection(restored.facing())).extractChemical(0, 500, Action.EXECUTE);
        helper.assertTrue(gas.is(MekanismChemicals.ETHENE) && gas.getAmount() == 200
              && oxygen.is(MekanismChemicals.OXYGEN) && oxygen.getAmount() >= 100
              && solidOut.space() == 0 && solidOut == reloaded.output(),
              "The ethylene line must export oxygen and retain substrate in its shared machine/outlet slot");
        var substratePort = restored.itemPort(RelativeSide.RIGHT.getDirection(restored.facing()));
        var substrate = substratePort.extractItem(0, 1, false);
        tickWithFullBattery(restored, level);
        helper.assertTrue(substrate.is(MekanismItems.SUBSTRATE) && solidOut.space() == 1,
              "The substrate outlet must free space directly in the reaction chamber");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void hdpeBlueprintSharesAtEqualPriority(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        var level = helper.getLevel();
        prepareBiomassLine(helper, line, "hdpe_pellets", 2);
        helper.assertTrue(line.graph.ports.size() == 5 && line.graph.ports.stream().filter(port -> !port.input()).count() == 3,
              "HDPE needs two inputs and independent pellet, oxygen and ethylene outlets");
        var separator = line.graph.nodes.get(3);
        var firstReaction = line.graph.nodes.get(5);
        var condenser = line.graph.nodes.get(6);
        var chamber = line.graph.nodes.get(7);
        var group = chamber.devices().groups().iterator().next();
        var output = line.itemPort(RelativeSide.FRONT.getDirection(line.facing()));
        Batch batch = null;
        for (int tick = 0; tick < 1_000 && output.getStackInSlot(0).getCount() < 2; tick++) {
            tickWithFullBattery(line, level);
            if (batch == null) batch = group.batch();
        }
        helper.assertTrue(batch != null && batch.period() == 60 && batch.process().outputs().size() == 1
              && batch.stepCost() == MekDevices.stepCost(Type.REACTION_CHAMBER, group.spec(), 1_000)
              && batch.process().inputs().get(chamber.input()) == 1L
              && batch.process().inputs().get(chamber.tanks().get(GraphRecipes.FLUID_IN)) == 50L
              && batch.process().inputs().get(chamber.tanks().get(GraphRecipes.SECOND_IN)) == 10L,
              "HDPE must consume one substrate, 50 mB liquid ethylene and 10 mB oxygen with recipe-specific power");

        var pellets = output.extractItem(0, 64, false);
        helper.assertTrue(pellets.is(MekanismItems.HDPE_PELLET) && pellets.getCount() == 2,
              "Two bamboo and water must produce two HDPE pellets through the item outlet");
        long oxygen = separator.tanks().get(GraphRecipes.SECONDARY).amount() + chamber.tanks().get(GraphRecipes.SECOND_IN).amount();
        long ethylene = firstReaction.tanks().get(GraphRecipes.SECONDARY).amount() + condenser.input().amount()
              + condenser.output().amount() + chamber.tanks().get(GraphRecipes.FLUID_IN).amount();
        // 分流出口可能有独立库存，直连时则不能重复计算机器储罐。
        if (line.graph.directPort(10) == null) ethylene += line.graph.portTank(10).amount();
        if (line.graph.directPort(9) == null) oxygen += line.graph.portTank(9).amount();
        helper.assertTrue(ethylene == 100 && oxygen > 0, "Unexpected surplus: ethylene=" + ethylene + ", oxygen=" + oxygen);

        // 持续抽取两个余料口，跨过内部储罐填满的时间，再按整批核对外排量。
        helper.assertTrue(line.graph.portTank(9).amount() > 0 && line.graph.portTank(10).amount() > 0,
              "Both same-priority outlets must receive material before the internal buffers fill");
        installMachine(helper, line, 4);
        var chemicals = line.chemicalPort(RelativeSide.FRONT.getDirection(line.facing()));
        long pelletsOut = 0, oxygenOut = 0, etheneOut = 0;
        for (int tick = 0; tick < 100_000; tick++) {
            line.graph.portTank(1).insert(1000, false);
            line.graph.portTank(2).insert(64, false);
            tickWithFullBattery(line, level);
            var product = output.extractItem(0, 64, false);
            var gas = chemicals.extractChemical(new ChemicalStack(MekanismChemicals.ETHENE, 1000), Action.EXECUTE);
            var surplus = chemicals.extractChemical(new ChemicalStack(MekanismChemicals.OXYGEN, 1000), Action.EXECUTE);
            if (tick >= 80_000) {
                pelletsOut += product.getCount();
                oxygenOut += surplus.getAmount();
                etheneOut += gas.getAmount();
            }
        }
        helper.assertTrue(pelletsOut == 200 && oxygenOut == 8_000 && etheneOut == 10_000,
              "HDPE steady output: pellets=" + pelletsOut + ", oxygen=" + oxygenOut + ", ethene=" + etheneOut);
        helper.succeed();
    }

    private static void prepareBiomassLine(GameTestHelper helper, LineBlockEntity line, String id, int bamboo) {
        var blueprint = LineBlueprint.builtin(id);
        line.importBlueprint(LineBlueprint.decode(blueprint.encode()));
        for (var state : line.graph.nodes.values()) {
            if (state.devices() == null) continue;
            var node = state.definition();
            installMachine(helper, line, node.id());
            var holder = helper.getLevel().getRecipeManager().byKey(ResourceLocation.parse(node.recipe())).orElseThrow();
            helper.assertTrue(GraphRecipes.choices(node.machine(), holder).stream().anyMatch(choice ->
                  choice.ports().equals(node.ports().stream().map(port -> new GraphDefinition.Port(port.id(), port.input(), port.material())).toList())),
                  "Could not select " + node.recipe());
        }
        var water = line.fluidPort(RelativeSide.LEFT.getDirection(line.facing()));
        var items = line.itemPort(RelativeSide.BACK.getDirection(line.facing()));
        helper.assertTrue(water.fill(new FluidStack(Fluids.WATER, 2_000),
              net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE) == 2_000
              && items.insertItem(0, new ItemStack(Items.BAMBOO, bamboo), false).isEmpty(), "The input faces rejected the feedstock");
    }

    @GameTest(template = "internal_test")
    public static void extraNaquadahBlueprintProducesUraniumFuelAndKeepsOsmiumShards(GameTestHelper helper) {
        boolean extra = ModList.get().isLoaded("mekanism_extras");
        helper.assertTrue(LineBlueprint.examples().stream().anyMatch(example -> example.id().equals("naquadah_fuel")) == extra,
              "The Naquadah fuel blueprint must appear only when Extra is loaded");
        if (!extra) {
            helper.succeed();
            return;
        }
        var origin = new BlockPos(1, 1, 1);
        placeGraph(helper, origin, "naquadah_fuel");
        LineBlockEntity line = helper.getBlockEntity(origin);
        var graph = line.graph;
        helper.assertTrue(graph.ports.size() == 6 && graph.ports.stream().filter(LinePort::input).count() == 4,
              "The blueprint must fit four inputs, one fuel output and one byproduct output in one controller");
        for (var node : graph.nodes.values()) {
            if (node.devices() == null) continue;
            var type = node.definition().machine().device();
            helper.assertTrue(node.devices().installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed"),
                  "Could not install " + type + " at node " + node.definition().id());
        }
        var back = line.itemPort(RelativeSide.BACK.getDirection(line.facing()));
        for (var resource : List.of("mekanism_extras:ingot_naquadah", "mekanism:ingot_uranium", "mekanism:dust_osmium")) {
            ItemStack stack = material(Medium.ITEM, resource).item().copyWithCount(64);
            for (int slot = 0; slot < back.getSlots(); slot++) stack = back.insertItem(slot, stack, false);
            helper.assertTrue(stack.isEmpty(), "The shared rear inlet did not accept " + resource);
        }
        var left = RelativeSide.LEFT.getDirection(line.facing());
        var acid = new ChemicalStack(MekanismChemicals.HYDROFLUORIC_ACID, 10_000);
        var chemicalIn = line.chemicalPort(left);
        helper.assertTrue(chemicalIn.insertChemical(0, acid, Action.EXECUTE).isEmpty(), "The acid inlet rejected the feed");
        var level = helper.getLevel();
        for (int tick = 0; tick < 8_000 && (graph.portTank(19).amount() < 200 || graph.portTank(20).amount() < 1); tick++) {
            chemicalIn.insertChemical(0, acid, Action.EXECUTE);
            tickWithFullBattery(line, level);
        }
        var fuel = line.chemicalPort(RelativeSide.FRONT.getDirection(line.facing())).extractChemical(0, 200, Action.EXECUTE);
        var shard = line.itemPort(RelativeSide.RIGHT.getDirection(line.facing())).extractItem(0, 1, false);
        helper.assertTrue(fuel.getAmount() == 200 && fuel.is(material(Medium.CHEMICAL, "mekanism_extras:naquadah_uranium_fuel").chemical())
              && shard.getCount() == 1 && shard.is(material(Medium.ITEM, "mekanism:shard_osmium").item().getItem()),
              "The same line must export Naquadah Uranium Fuel and keep the osmium shard");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void editableBuiltInFissileFuelSurvivesReloadAndReachesOutlet(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var copy = new BlockPos(3, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(copy);
        var level = helper.getLevel();
        var original = LineBlueprint.builtin("fissile_fuel");
        line.importBlueprint(LineBlueprint.decode(original.encode()));
        var graph = line.graph;
        helper.assertTrue(graph.definition.equals(original.graph()) && line.deviceCount() == 0,
              "Import must create an editable blueprint without free devices");
        helper.assertTrue(graph.nodes.get(4).definition().externalPort().material().item().is(Items.COAL),
              "Coal must replace the external sulfur dust inlet");
        int electrolysisHydrogen = graph.definition.links().indexOf(new GraphDefinition.Link(2, 17));
        int coalHydrogen = graph.definition.links().indexOf(new GraphDefinition.Link(16, GraphRecipes.SECONDARY, 17, GraphDefinition.IN));
        helper.assertTrue(electrolysisHydrogen >= 0 && coalHydrogen >= 0, "Both hydrogen sources must feed the same outlet");
        for (var state : graph.nodes.values()) {
            if (state.devices() == null) continue;
            var node = state.definition();
            var type = node.machine().device();
            helper.assertTrue(state.devices().installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed"),
                  "Could not install " + type + " at node " + node.id());
            var holder = level.getRecipeManager().byKey(ResourceLocation.parse(node.recipe())).orElseThrow();
            helper.assertTrue(GraphRecipes.choices(node.machine(), holder).stream().anyMatch(choice -> choice.ports().size() == node.ports().size()),
                  "The recipe chooser could not expose " + node.recipe());
        }
        var feed = line.itemPort(RelativeSide.BACK.getDirection(line.facing()));
        for (int slot = 0; slot < 3; slot++) {
            int id = switch (slot) {
                case 0 -> 4;
                case 1 -> 8;
                default -> 10;
            };
            var item = graph.nodes.get(id).definition().externalPort().material().item();
            helper.assertTrue(feed.insertItem(slot, item, false).isEmpty(), "Shared input rejected " + item);
        }
        var water = line.fluidPort(RelativeSide.LEFT.getDirection(line.facing()));
        helper.assertTrue(water.fill(new FluidStack(Fluids.WATER, 2_000), net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE) == 2_000,
              "Water inlet rejected ordinary water");
        var dissolution = graph.nodes.get(9);
        var group = dissolution.devices().groups().iterator().next();
        boolean sawElectrolysisHydrogen = false;
        boolean sawCoalHydrogen = false;
        for (int tick = 0; tick < 1_000 && group.batch() == null; tick++) {
            line.battery.add(line.battery.capacity(), false);
            graph.tick(line, level);
            sawElectrolysisHydrogen |= graph.average(electrolysisHydrogen) > 0;
            sawCoalHydrogen |= graph.average(coalHydrogen) > 0;
        }
        var reagent = dissolution.tanks().get(GraphRecipes.SECOND_IN);
        helper.assertTrue(group.batch() != null && group.batch().process().inputs().get(reagent) == 100
              && dissolution.output().reserved() == 1_000,
              "Fluorite dissolution must reserve its product and charge a full batch of sulfuric acid");
        helper.assertTrue(sawElectrolysisHydrogen && sawCoalHydrogen && graph.nodes.get(17).input().amount() > 100,
              "The hydrogen outlet must retain gas from electrolysis and coal gasification");
        var savedBatch = group.batch().state();
        var registries = level.registryAccess();
        restored.loadWithComponents(line.saveCustomOnly(registries), registries);
        var reloaded = restored.graph.nodes.get(9);
        var batch = reloaded.devices().groups().iterator().next().batch();
        helper.assertTrue(batch != null && batch.state().equals(savedBatch)
              && batch.process().inputs().get(reloaded.tanks().get(GraphRecipes.SECOND_IN)) == 100L
              && reloaded.output().reserved() == 1_000, "Saved dissolution lost reagent accounting or progress");
        var fuel = restored.graph.portTank(15);
        for (int tick = 0; tick < 1_500 && fuel.amount() < 1_000; tick++) {
            restored.battery.add(restored.battery.capacity(), false);
            restored.graph.tick(restored, level);
        }
        var output = restored.chemicalPort(RelativeSide.FRONT.getDirection(restored.facing()));
        var delivered = output.extractChemical(0, 2_000, Action.EXECUTE);
        helper.assertTrue(delivered.is(MekanismChemicals.FISSILE_FUEL) && delivered.getAmount() == 1_000,
              "Expected 1,000 mB of fissile fuel from one uranium ingot, got " + delivered.getAmount());
        helper.assertTrue(restored.graph.nodes.get(13).input().amount() == 500 && reloaded.output().amount() == 0,
              "The leftover hydrofluoric acid must remain in the infuser inlet");
        var hydrogen = restored.chemicalPort(RelativeSide.RIGHT.getDirection(restored.facing())).extractChemical(0, 10_000, Action.EXECUTE);
        helper.assertTrue(hydrogen.is(MekanismChemicals.HYDROGEN) && hydrogen.getAmount() > 100,
              "The right-side outlet must allow extraction of retained hydrogen after reload");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void editableBuiltInFusionRunsAfterBlueprintRoundTrip(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var copy = new BlockPos(3, 1, 1);
        var controller = McplMod.CONTROLLER.get();
        helper.setBlock(origin, controller.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH));
        helper.setBlock(copy, controller);
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity second = helper.getBlockEntity(copy);
        var level = helper.getLevel();
        line.importBlueprint(LineBlueprint.builtin("fusion_fuel"));
        var original = line.graph.definition;
        var oldWater = line.fluidPort(RelativeSide.LEFT.getDirection(line.facing()));
        var nodes = new java.util.ArrayList<>(original.nodes());
        var d = original.nodes().stream().filter(node -> node.id() == 3).findFirst().orElseThrow().port(GraphDefinition.OUT).material();
        nodes.add(external(11, false, d, "left", 85, 109));
        var inlet = nodes.getFirst();
        nodes.set(0, new GraphDefinition.Node(inlet.id(), inlet.kind(), inlet.ports(), "", "right", inlet.x() + 1, inlet.y()));
        var links = new java.util.ArrayList<>(original.links());
        links.remove(new GraphDefinition.Link(3, 9));
        links.add(new GraphDefinition.Link(3, 11));
        links.add(new GraphDefinition.Link(3, 9));
        line.replaceGraph(new GraphDefinition("Edited D-T", nodes, links));
        helper.assertTrue(oldWater.fill(new FluidStack(Fluids.WATER, 50), net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE) == 0,
              "A stale fluid capability kept access after an edit");
        for (var state : line.graph.nodes.values()) {
            if (state.devices() == null) continue;
            var device = state.definition().machine().device();
            var stack = device == Type.PUMP ? MekMachineItems.withUpgrades(Type.PUMP.spec(0, 0, true, false), 1) : new ItemStack(device.item());
            helper.assertTrue(state.devices().installShared(stack, 1, device).equals("mcpl.ok.installed"), "Could not install " + device);
            if (device == Type.PUMP) state.devices().planNodeAllocation(device, 1, Upgrade.FILTER, 1);
        }
        var supplies = helper.makeMockPlayer(GameType.SURVIVAL).getInventory();
        supplies.setItem(0, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_BLOCK.asItem(), 64));
        supplies.setItem(1, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_BLOCK.asItem(), 2));
        supplies.setItem(2, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_CONTROLLER.asItem(), 2));
        supplies.setItem(3, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_VALVE.asItem(), 4));
        for (int id : new int[]{5, 6}) {
            var bay = line.graph.nodes.get(id).towers();
            helper.assertTrue(bay.assemble(3, 1, ItemPlan.backpack(supplies)).equals("mcpl.ok.assembled"), "Could not build tower in " + id);
            var tower = firstTower(bay);
            helper.assertTrue(bay.attach(tower.id(), new ItemStack(Type.HEATER.item())).equals("mcpl.ok.heater")
                  && bay.power(tower.id(), 5_000).equals("mcpl.ok.power"), "Could not configure heater");
        }
        second.importBlueprint(LineBlueprint.decode(new LineBlueprint(line.graph.definition).encode()));
        helper.assertTrue(second.graph.definition.equals(line.graph.definition)
              && second.deviceCount() == 0 && second.graph.towerCount() == 0, "Blueprint did not preserve just the edited configuration");

        level.setDayTime(6000);
        level.updateSkyBrightness();
        level.setWeatherParameters(6000, 0, false, false);
        Direction waterSide = RelativeSide.RIGHT.getDirection(line.facing());
        Direction fuelSide = RelativeSide.FRONT.getDirection(line.facing());
        Direction deuteriumSide = RelativeSide.LEFT.getDirection(line.facing());
        var pipePosition = origin.relative(waterSide);
        helper.setBlock(pipePosition, MekanismBlocks.BASIC_MECHANICAL_PIPE.get());
        TileEntityMechanicalPipe pipe = helper.getBlockEntity(pipePosition);
        var fuelTube = placePullTube(helper, origin.relative(fuelSide), fuelSide.getOpposite());
        var dTube = placePullTube(helper, origin.relative(deuteriumSide), deuteriumSide.getOpposite());
        var power = line.energyPort(RelativeSide.BACK.getDirection(line.facing()));
        helper.onEachTick(() -> {
            power.receiveEnergy(60_000, false);
            pipe.getTransmitter().takeFluid(new FluidStack(Fluids.WATER, 10_000), Action.EXECUTE);
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(pipe.getTransmitter().getConnectionType(waterSide.getOpposite()) != ConnectionType.NONE, "Water pipe did not connect");
            helper.assertTrue(fuelTube.getTransmitter().getBufferWithFallback().is(GeneratorsChemicals.FUSION_FUEL)
                  && dTube.getTransmitter().getBufferWithFallback().is(GeneratorsChemicals.DEUTERIUM),
                  "Waiting for D-T and deuterium from separately connected tubes. Solar="
                        + SolarConditions.measure(level, line.getBlockPos()).rate() + " fuel=" + line.graph.nodes.get(10).input().amount()
                        + " water=" + line.graph.nodes.get(1).output().amount());
            var registries = level.registryAccess();
            var packed = line.packed(registries);
            McplMod.CONTROLLER.get().setPlacedBy(level, second.getBlockPos(), second.getBlockState(), null, packed);
            helper.assertTrue(!second.frozen() && second.graph.save().equals(line.graph.save())
                  && second.battery.stored() == line.battery.stored(),
                  "Packing the live D-T graph lost working equipment, thermal state, inventory or batch progress");
        });
    }

    @GameTest(template = "internal_test")
    public static void allBuiltinBlueprintsRoundTripThroughImportAndControllerSave(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var copy = new BlockPos(3, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(copy);
        var registries = helper.getLevel().registryAccess();
        var ids = LineBlueprint.examples().stream().map(LineBlueprint.Example::id).toList();
        for (String id : ids) {
            var builtin = LineBlueprint.builtin(id).graph();
            var exported = new LineBlueprint(builtin).encode();
            var imported = LineBlueprint.decode(exported);
            helper.assertTrue(imported.graph().equals(builtin), "Blueprint settings changed during export: " + id);
            line.importBlueprint(imported);
            restored.loadWithComponents(line.saveCustomOnly(registries), registries);
            helper.assertTrue(!restored.frozen() && restored.graph.definition.equals(builtin)
                  && restored.deviceCount() == 0 && restored.battery.stored() == 0, "Blueprint changed after saving: " + id);
            helper.assertTrue(builtin.nodes().stream().flatMap(node -> node.ports().stream()).noneMatch(port -> port.discard() || port.overflow()),
                  "The built-in blueprint must keep byproducts: " + id);
            if (id.startsWith("ore_")) {
                helper.assertTrue(builtin.automaticInputs().equals(Set.of(1)) && builtin.automaticPort(14),
                      "The ore input and output must still support automatic switching: " + id);
            }
            line.replaceGraph(GraphDefinition.EMPTY);
        }
        helper.succeed();
    }
}
