package cn.mcpl.line;

import cn.mcpl.line.processing.GraphCapacity;
import static cn.mcpl.line.LineTestFixtures.RAW_IRON_ENRICHMENT;
import static cn.mcpl.line.LineTestFixtures.draftNode;
import static cn.mcpl.line.LineTestFixtures.enrichmentFixture;
import static cn.mcpl.line.LineTestFixtures.external;
import static cn.mcpl.line.LineTestFixtures.graphMachine;
import static cn.mcpl.line.LineTestFixtures.material;
import static cn.mcpl.line.LineTestFixtures.placeGraph;
import static cn.mcpl.line.LineTestFixtures.runInstallerBatch;
import static cn.mcpl.line.menu.LineMenuTestAccess.acceptView;
import static cn.mcpl.line.menu.LineMenuTestAccess.buildView;
import static cn.mcpl.line.menu.LineMenuTestAccess.command;

import cn.mcpl.McplMod;
import cn.mcpl.core.Batch;
import cn.mcpl.core.DeviceIdentity;
import cn.mcpl.core.Work;
import cn.mcpl.graph.GraphDefinition.RotaryMode;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDraft;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.graph.GraphMaterial;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekMachineItems;
import cn.mcpl.line.menu.LineMenu;
import java.util.List;
import java.util.Set;
import mekanism.api.Action;
import mekanism.api.RelativeSide;
import mekanism.api.Upgrade;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 验证机器配方执行和配方重载后的加工行为。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class MachineRecipeGameTests {
    private MachineRecipeGameTests() {}

    @GameTest(template = "internal_test")
    public static void recipeReplacementKeepsInFlightBatchAndAppliesOnlyToNewWork(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        placeGraph(helper, pos, enrichmentFixture());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var world = helper.getLevel();
        var graph = line.graph;
        var node = graph.nodes.get(2);
        var type = Type.ENRICHER;
        helper.assertTrue(node.devices().installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed"),
              "Could not install the reload fixture");
        node.input().insert(10, false);
        line.battery.add(line.battery.capacity(), false);
        graph.tick(line, world);
        var group = node.devices().groups().iterator().next();
        var oldBatch = group.batch();
        helper.assertTrue(oldBatch != null && oldBatch.process().inputs().get(node.input()) == 3
              && node.output().reserved() == 4, "The original recipe should be in progress");

        var manager = world.getRecipeManager();
        var recipes = List.copyOf(manager.getRecipes());
        var id = ResourceLocation.parse(RAW_IRON_ENRICHMENT);
        var remaining = new java.util.ArrayList<>(recipes);
        helper.assertTrue(remaining.removeIf(holder -> holder.id().equals(id)), "Could not find original recipe");
        var ingredient = mekanism.api.recipes.ingredients.creator.IngredientCreatorAccess.item().from(Items.RAW_IRON, 2);
        var replacement = new mekanism.api.recipes.basic.BasicEnrichingRecipe(ingredient, node.definition().outputItem().copyWithCount(5));
        try {
            manager.replaceRecipes(remaining);
            graph.tick(line, world);
            var active = line.graph.diagnostics(line).getCompound("2");
            helper.assertTrue(active.getString("reason").equals("running") && active.getString("next").equals("recipe"),
                  "Removed recipe must not hide an advancing snapshot batch");
            for (int tick = 0; tick < oldBatch.period(); tick++) graph.tick(line, world);
            helper.assertTrue(group.batch() == null && node.input().amount() == 7 && graph.portTank(3).amount() == 4,
                  "The removed recipe should finish its reserved batch while new work waits");
            helper.assertTrue(line.graph.diagnostics(line).getCompound("2").getString("reason").equals("recipe"),
                  "Missing recipe was not visible");
            remaining.add(new net.minecraft.world.item.crafting.RecipeHolder<>(id, replacement));
            manager.replaceRecipes(remaining);
            graph.tick(line, world);
            helper.assertTrue(group.batch() != null && node.input().amount() == 5 && node.output().reserved() == 5
                  && graph.portTank(3).amount() == 4, "The fresh batch did not use the new recipe quantities");
        } finally {
            manager.replaceRecipes(recipes);
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void graphChemicalMachinesRespectByproductPowerAndSun(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        var level = helper.getLevel();
        level.setDayTime(6000);
        level.setWeatherParameters(6000, 0, false, false);
        var heavy = material(GraphMaterial.Medium.FLUID, "mekanism:heavy_water");
        var liquid = material(GraphMaterial.Medium.FLUID, "mekanism:lithium");
        var lithium = material(GraphMaterial.Medium.CHEMICAL, "mekanism:lithium");
        var d = material(GraphMaterial.Medium.CHEMICAL, "mekanismgenerators:deuterium");
        var t = material(GraphMaterial.Medium.CHEMICAL, "mekanismgenerators:tritium");
        var oxygen = material(GraphMaterial.Medium.CHEMICAL, "mekanism:oxygen");
        var fuel = material(GraphMaterial.Medium.CHEMICAL, "mekanismgenerators:fusion_fuel");
        var separate = new GraphDefinition.Node(1, GraphDefinition.Kind.MACHINE, java.util.List.of(
              new GraphDefinition.Port(GraphDefinition.IN, true, heavy), new GraphDefinition.Port(GraphDefinition.OUT, false, d),
              new GraphDefinition.Port(GraphRecipes.SECONDARY, false, oxygen)), "mekanismgenerators:separator/heavy_water", "", 8, 40, GraphDefinition.Machine.SEPARATING);
        var infusion = new GraphDefinition.Node(4, GraphDefinition.Kind.MACHINE, java.util.List.of(
              new GraphDefinition.Port(GraphDefinition.IN, true, d), new GraphDefinition.Port(GraphRecipes.SECOND_IN, true, t),
              new GraphDefinition.Port(GraphDefinition.OUT, false, fuel)), "mekanismgenerators:chemical_infusing/fusion_fuel", "", 162, 40, GraphDefinition.Machine.INFUSING);
        var nodes = new java.util.ArrayList<>(java.util.List.of(separate,
              graphMachine(2, GraphDefinition.Machine.ROTARY, "mekanism:rotary/lithium", liquid, lithium, 8, 75),
              graphMachine(3, GraphDefinition.Machine.ACTIVATING, "mekanismgenerators:activating/tritium", lithium, t, 85, 75), infusion,
              external(5, false, fuel, "front", 242, 40)));
        var links = java.util.List.of(new GraphDefinition.Link(1, 4), new GraphDefinition.Link(2, RotaryMode.EVAPORATING.output, 3, GraphDefinition.IN),
              new GraphDefinition.Link(3, GraphDefinition.OUT, 4, GraphRecipes.SECOND_IN), new GraphDefinition.Link(4, 5));
        line.replaceGraph(new GraphDefinition("Chemical nodes", nodes, links));
        for (var node : line.graph.nodes.values()) {
            if (node.devices() == null) continue;
            var type = node.definition().machine().device();
            helper.assertTrue(node.devices().installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed"), "Failed to install " + type);
        }
        var separator = line.graph.nodes.get(1);
        separator.input().insert(128, false);
        var secondary = separator.tanks().get(GraphRecipes.SECONDARY);
        secondary.insert(secondary.capacity(), false);
        line.graph.nodes.get(2).input().insert(128, false);
        line.battery.add(line.deviceCapacity(), false);
        var activator = line.graph.nodes.get(3);
        var solarGroup = activator.devices().groups().iterator().next();
        // Use a one-operation batch with one effective tick already recorded.
        activator.input().insert(1, false);
        solarGroup.setBatch(Batch.start(Work.pair(activator.input(), 1, activator.output(), 1), 1, 2, 0));
        solarGroup.batch().advance(1, 2);
        level.setDayTime(18000);
        level.updateSkyBrightness();
        line.graph.tick(line, level);
        level.setDayTime(6000);
        level.updateSkyBrightness();
        helper.assertTrue(separator.output().amount() == 0, "A full oxygen tank did not stop electrolysis");
        helper.assertTrue(solarGroup.batch() != null && activator.output().amount() == 0, "The night cycle advanced a solar batch");
        var ports = new java.util.ArrayList<>(separate.ports());
        ports.set(2, new GraphDefinition.Port(GraphRecipes.SECONDARY, false, oxygen, true));
        nodes.set(0, new GraphDefinition.Node(separate.id(), separate.kind(), ports, separate.recipe(), "", separate.x(), separate.y(), separate.machine()));
        line.replaceGraph(new GraphDefinition("Chemical nodes", nodes, links));
        for (int tick = 0; tick < 12; tick++) line.graph.tick(line, level);
        helper.assertTrue(line.graph.portTank(5).amount() > 0 && solarGroup.batch() == null
              && secondary.amount() == secondary.capacity(), "Expected D-T production with unchanged stored oxygen after unblocking");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void osmiumCompressorUsesWholeCycleChemicalChargeWithSpeedUpgrade(GameTestHelper helper) {
        runChemicalFactory(helper, GraphDefinition.Machine.COMPRESSING, Items.GLOWSTONE_DUST,
              "mekanism:osmium", "mekanism:ingot_refined_glowstone", 200);
    }

    @GameTest(template = "internal_test")
    public static void metallurgicInfuserUsesPerOperationChemicalCharge(GameTestHelper helper) {
        runChemicalFactory(helper, GraphDefinition.Machine.METALLURGIC_INFUSING, Items.CLAY_BALL,
              "mekanism:bio", "minecraft:slime_ball", 10);
    }

    private static void runChemicalFactory(GameTestHelper helper, GraphDefinition.Machine machine, net.minecraft.world.item.Item input,
          String chemicalId, String resultId, int charge) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var level = helper.getLevel();
        var solid = new GraphMaterial(Medium.ITEM, net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(input));
        var chemical = material(Medium.CHEMICAL, chemicalId);
        var result = material(Medium.ITEM, resultId);
        var nodes = List.of(external(1, true, solid, "left", 10, 45), external(2, true, chemical, "back", 10, 90),
              draftNode(3, GraphDefinition.Kind.MACHINE, machine),
              GraphDefinition.Node.external(4, GraphDefinition.Kind.OUTPUT, Medium.ITEM, "right", 225, 45));
        var wires = List.of(new GraphDefinition.Link(1, 3), new GraphDefinition.Link(2, GraphDefinition.OUT, 3, GraphRecipes.SECOND_IN),
              new GraphDefinition.Link(3, 4));
        var graph = GraphDraft.compile(level, "Chemical factory", nodes, wires, GraphDefinition.EMPTY.energyFaces(), Set.of(4), Set.of());
        helper.assertTrue(graph.nodes().getLast().externalPort().material().equals(result), "The native recipe did not resolve through both inlet ports");
        line.importBlueprint(LineBlueprint.decode(new LineBlueprint(graph).encode()));
        var type = machine.device();
        var state = line.graph.nodes.get(3);
        var speed = type.spec(1, 0, false, false);
        helper.assertTrue(state.devices().installShared(MekMachineItems.withUpgrades(speed, 1), 1, type).equals("mcpl.ok.installed")
              && state.devices().planNodeAllocation(type, 1, Upgrade.SPEED, 1).equals("mcpl.ok.maintained")
              && state.installers().deposit(new ItemStack(MekDevices.factoryInstaller(0))) == 1,
              "Native machine must accept a basic factory installer");
        runInstallerBatch(state.installers());
        var factory = state.devices().groups().iterator().next();
        helper.assertTrue(factory.channels() == 3 && factory.spec().speed() == 1 && !type.supports(Upgrade.CHEMICAL),
              "Factory conversion must preserve speed and obey the native upgrade types");
        var intake = line.itemPort(RelativeSide.LEFT.getDirection(line.facing()));
        var gas = line.chemicalPort(RelativeSide.BACK.getDirection(line.facing()));
        var outlet = line.itemPort(RelativeSide.RIGHT.getDirection(line.facing()));
        var feed = new mekanism.api.chemical.ChemicalStack(chemical.chemical(), 3L * charge);
        helper.assertTrue(intake.insertItem(0, new ItemStack(input, 3), false).isEmpty() && gas.insertChemical(0, feed, Action.EXECUTE).isEmpty(),
              "The configured inlets must accept both native ingredients");
        line.battery.add(line.battery.capacity(), false);
        line.graph.tick(line, level);
        helper.assertTrue(factory.batch() != null && factory.batch().participants() == 3
              && factory.batch().process().inputs().get(state.tanks().get(GraphRecipes.SECOND_IN)) == charge,
              "Each factory lane must reserve exactly its full-cycle native chemical charge");
        int period = factory.batch().period();
        var status = line.graph.diagnostics(line).getCompound(Integer.toString(state.definition().id()));
        helper.assertTrue(status.getString("reason").equals("running") && status.getString("next").equals("input"),
              "A paid chemical batch must run even after using the last reagent");
        for (int tick = 0; tick <= period; tick++) line.graph.tick(line, level);
        var product = outlet.extractItem(0, 64, false);
        helper.assertTrue(product.getCount() == 3 && ItemStack.isSameItemSameComponents(product, result.item())
              && state.tanks().get(GraphRecipes.SECOND_IN).amount() == 0, "Expected exactly three products with all reagent accounted for");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void combinerKeepsBothItemInputsIndependent(GameTestHelper helper) {
        var level = helper.getLevel();
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var main = material(Medium.ITEM, "minecraft:flint");
        var extra = material(Medium.ITEM, "minecraft:cobblestone");
        var machine = GraphDefinition.Machine.COMBINING;
        var nodes = List.of(external(1, true, main, "left", 10, 45), external(2, true, extra, "left", 10, 90),
              draftNode(3, GraphDefinition.Kind.MACHINE, machine),
              GraphDefinition.Node.external(4, GraphDefinition.Kind.OUTPUT, Medium.ITEM, "right", 225, 45));
        var wires = List.of(new GraphDefinition.Link(1, 3), new GraphDefinition.Link(2, GraphDefinition.OUT, 3, GraphRecipes.SECOND_IN),
              new GraphDefinition.Link(3, 4));
        var graph = GraphDraft.compile(level, "Combiner", nodes, wires, GraphDefinition.EMPTY.energyFaces(), Set.of(4), Set.of());
        line.importBlueprint(LineBlueprint.decode(new LineBlueprint(graph).encode()));
        var state = line.graph.nodes.get(3);
        var type = machine.device();
        helper.assertTrue(state.devices().installShared(new ItemStack(type.item(1)), 1, type).equals("mcpl.ok.installed"),
              "Could not install a native combining factory");

        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var center = line.getBlockPos().getCenter();
        player.setPos(center.x, center.y, center.z);
        var menu = line.createMenu(1, player.getInventory(), player);
        player.containerMenu = menu;
        acceptView(menu, buildView(menu));
        var mainSlot = state.definition().port(GraphDefinition.IN);
        var extraSlot = state.definition().port(GraphRecipes.SECOND_IN);
        var mainStore = state.tanks().get(mainSlot.id());
        var extraStore = state.tanks().get(extraSlot.id());
        menu.setCarried(new ItemStack(Items.FLINT, 3));
        command(menu, player, menu.request(LineMenu.GRAPH_ITEM, state.definition().portSelection(extraSlot), 0, 0));
        helper.assertTrue(menu.getCarried().getCount() == 3 && extraStore.amount() == 0,
              "The extra slot must reject the main slot's item");
        command(menu, player, menu.request(LineMenu.GRAPH_ITEM, state.definition().portSelection(mainSlot), 0, 0));
        helper.assertTrue(menu.getCarried().isEmpty() && mainStore.amount() == 3 && extraStore.amount() == 0,
              "The main slot must fill only its own buffer");
        line.battery.add(line.battery.capacity(), false);
        line.graph.tick(line, level);
        var group = state.devices().groups().iterator().next();
        helper.assertTrue(group.batch() == null && mainStore.amount() == 3, "A combiner must wait for its second ingredient");
        var intake = line.itemPort(RelativeSide.LEFT.getDirection(line.facing()));
        var cobble = new ItemStack(Items.COBBLESTONE, 3);
        int target = java.util.stream.IntStream.range(0, intake.getSlots()).filter(slot -> intake.isItemValid(slot, cobble)).findFirst().orElseThrow();
        helper.assertTrue(intake.insertItem(target, cobble, false).isEmpty(), "The shared face must accept the second ingredient");
        line.graph.tick(line, level);
        helper.assertTrue(group.batch() != null && group.batch().participants() == 3
              && group.batch().process().inputs().keySet().equals(Set.of(mainStore, extraStore)),
              "All three lanes must reserve from both independent buffers");

        var copy = new BlockPos(3, 1, 1);
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        LineBlockEntity restored = helper.getBlockEntity(copy);
        restored.loadWithComponents(line.saveCustomOnly(level.registryAccess()), level.registryAccess());
        helper.assertTrue(!restored.frozen(), "The two-port batch must load from saved data");
        for (int tick = 0; tick <= group.batch().period(); tick++) restored.graph.tick(restored, level);
        var result = restored.itemPort(RelativeSide.RIGHT.getDirection(restored.facing())).extractItem(0, 64, false);
        helper.assertTrue(result.is(Items.GRAVEL) && result.getCount() == 3 && mainStore != extraStore,
              "Both restored ingredient reservations must produce exactly three gravel");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void sawingFactoryKeepsFixedOutputsSeparateAndRestoresTheirReservations(GameTestHelper helper) {
        var level = helper.getLevel();
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var input = material(Medium.ITEM, "minecraft:bookshelf");
        var planks = material(Medium.ITEM, "minecraft:oak_planks");
        var books = material(Medium.ITEM, "minecraft:book");
        var machine = GraphDefinition.Machine.SAWING;
        var nodes = List.of(external(1, true, input, "left", 10, 45), draftNode(2, GraphDefinition.Kind.MACHINE, machine),
              external(3, false, planks, "right", 225, 45), external(4, false, books, "back", 225, 90));
        var wires = List.of(new GraphDefinition.Link(1, 2), new GraphDefinition.Link(2, 3),
              new GraphDefinition.Link(2, GraphRecipes.SECONDARY, 4, GraphDefinition.IN));
        var graph = GraphDraft.compile(level, "Sawing bookshelves", nodes, wires, GraphDefinition.EMPTY.energyFaces(), Set.of(), Set.of());
        line.importBlueprint(LineBlueprint.decode(new LineBlueprint(graph).encode()));
        var type = machine.device();
        var state = line.graph.nodes.get(2);
        helper.assertTrue(state.devices().installShared(new ItemStack(type.item(1)), 1, type).equals("mcpl.ok.installed"),
              "Precision sawmill node must accept a native sawing factory");
        var primary = state.output();
        var secondary = state.tanks().get(GraphRecipes.SECONDARY);
        var externalSecondary = line.graph.nodes.get(4).input();
        helper.assertTrue(primary != secondary, "The primary and secondary products must have independent buffers");
        secondary.insert(secondary.capacity(), false);
        externalSecondary.insert(externalSecondary.capacity(), false);
        var inlet = line.itemPort(RelativeSide.LEFT.getDirection(line.facing()));
        helper.assertTrue(inlet.insertItem(0, new ItemStack(Items.BOOKSHELF, 9), false).isEmpty(), "Could not insert the native sawmill input");
        line.battery.add(line.battery.capacity(), false);
        long stored = line.battery.stored();
        line.graph.tick(line, level);
        var group = state.devices().groups().iterator().next();
        helper.assertTrue(group.batch() == null && state.input().amount() == 9 && line.battery.stored() == stored,
              "A full secondary output must block the sawmill without consuming materials or energy");
        secondary.extract(secondary.amount(), false);
        externalSecondary.extract(externalSecondary.amount(), false);
        line.graph.tick(line, level);
        helper.assertTrue(group.batch() != null && group.batch().participants() == 3 && primary.reserved() == 18 && secondary.reserved() == 9,
              "All lanes must reserve both fixed outputs");
        var rates = GraphCapacity.estimates(line.getLevel(), state);
        helper.assertTrue(rates.get(GraphRecipes.SECONDARY).rate() == rates.get(GraphDefinition.OUT).rate() * 0.5,
              "The secondary output rate must match the fixed recipe yield");

        var copy = new BlockPos(3, 1, 1);
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        LineBlockEntity restored = helper.getBlockEntity(copy);
        restored.loadWithComponents(line.saveCustomOnly(level.registryAccess()), level.registryAccess());
        helper.assertTrue(!restored.frozen(), "Could not restore in-progress sawmill");
        var restoredState = restored.graph.nodes.get(2);
        var restoredSecondary = restoredState.tanks().get(GraphRecipes.SECONDARY);
        var resumed = restoredState.devices().groups().iterator().next().batch();
        helper.assertTrue(resumed != null && restoredState.output().reserved() == 18 && restoredSecondary.reserved() == 9,
              "Reloading must preserve both output reservations");
        for (int tick = 0; tick <= resumed.period() * 4 + 2; tick++) restored.graph.tick(restored, level);
        var main = restored.itemPort(RelativeSide.RIGHT.getDirection(restored.facing())).extractItem(0, 64, false);
        var extra = restored.itemPort(RelativeSide.BACK.getDirection(restored.facing())).extractItem(0, 64, false);
        helper.assertTrue(main.is(Items.OAK_PLANKS) && main.getCount() == 54
              && extra.is(Items.BOOK) && extra.getCount() == 27 && restoredSecondary.reserved() == 0,
              "Every completed bookshelf must yield six planks and three books");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void sawmillSupportsRecipesWithoutBonusAndWithGuaranteedBonus(GameTestHelper helper) {
        var level = helper.getLevel();
        var machine = GraphDefinition.Machine.SAWING;
        var choices = GraphRecipes.choices(level, machine);
        for (var recipe : List.of("mekanism:sawing/bamboo_block", "mekanism:sawing/bookshelf")) {
            var choice = choices.stream().filter(option -> option.id().equals(recipe)).findFirst().orElseThrow();
            var node = draftNode(1, GraphDefinition.Kind.MACHINE, machine).withPorts(choice.ports(), "").withRecipe(recipe);
            var operation = GraphRecipes.resolve(level, node);
            helper.assertTrue(operation != null, "These built-in sawmill recipes have fixed outputs");
            var expected = recipe.endsWith("bookshelf") ? java.util.Map.of(GraphDefinition.OUT, 6L, GraphRecipes.SECONDARY, 3L)
                  : java.util.Map.of(GraphDefinition.OUT, 9L);
            helper.assertTrue(operation.outputs().equals(expected), "Wrong output shape or amount for " + recipe);
        }
        var chanceRecipe = mekanism.common.recipe.MekanismRecipeType.SAWING.getRecipes(level).stream()
              .filter(holder -> holder.value().test(new ItemStack(Items.OAK_BUTTON)) && holder.value().getSecondaryChance() == 0.25)
              .findFirst().orElseThrow();
        helper.assertTrue(GraphRecipes.choices(machine, chanceRecipe).isEmpty()
              && choices.stream().noneMatch(choice -> choice.id().equals(chanceRecipe.id().toString())),
              "Neither the recipe picker nor JEI transfer may use the chance recipe");
        var dust = material(Medium.ITEM, "mekanism:sawdust");
        var old = draftNode(1, GraphDefinition.Kind.MACHINE, machine).withPorts(List.of(
              new GraphDefinition.Port(GraphDefinition.IN, true, material(Medium.ITEM, "minecraft:oak_button")),
              new GraphDefinition.Port(GraphDefinition.OUT, false, dust),
              new GraphDefinition.Port(GraphRecipes.SECONDARY, false, dust)), "").withRecipe(chanceRecipe.id().toString());
        helper.assertTrue(GraphRecipes.resolve(level, old) == null, "A directly bound chance recipe must not start work");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void pigmentLineExtractsMixesAndPaintsWithReversedReagents(GameTestHelper helper) {
        var level = helper.getLevel();
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var white = material(Medium.CHEMICAL, "mekanism:white");
        var nodes = List.of(external(1, true, material(Medium.ITEM, "minecraft:red_banner"), "left", 10, 45),
              external(2, true, white, "back", 10, 95), external(3, true, material(Medium.ITEM, "minecraft:white_wool"), "left", 10, 145),
              draftNode(4, GraphDefinition.Kind.MACHINE, GraphDefinition.Machine.PIGMENT_EXTRACTING),
              draftNode(5, GraphDefinition.Kind.MACHINE, GraphDefinition.Machine.PIGMENT_MIXING),
              draftNode(6, GraphDefinition.Kind.MACHINE, GraphDefinition.Machine.PAINTING),
              GraphDefinition.Node.external(7, GraphDefinition.Kind.OUTPUT, Medium.ITEM, "right", 250, 100));
        var wires = List.of(new GraphDefinition.Link(1, 4), new GraphDefinition.Link(2, 5),
              new GraphDefinition.Link(4, GraphDefinition.OUT, 5, GraphRecipes.SECOND_IN),
              new GraphDefinition.Link(3, 6), new GraphDefinition.Link(5, GraphDefinition.OUT, 6, GraphRecipes.SECOND_IN),
              new GraphDefinition.Link(6, 7));
        var graph = GraphDraft.compile(level, "Pigment line", nodes, wires, GraphDefinition.EMPTY.energyFaces(), Set.of(7), Set.of());
        helper.assertTrue(graph.nodes().getLast().externalPort().material().item().is(Items.PINK_WOOL),
              "Pigment must propagate through the reverse mixer inputs and select the native painting recipe");
        line.importBlueprint(LineBlueprint.decode(new LineBlueprint(graph).encode()));
        for (int id = 4; id <= 6; id++) {
            var state = line.graph.nodes.get(id);
            var type = state.definition().machine().device();
            boolean factory = type != Type.PIGMENT_MIXER && ModList.get().isLoaded("mekmm");
            helper.assertTrue(state.devices().installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed")
                  && type.supportsFactories() == factory && type.supports(Upgrade.SPEED) && !type.supports(Upgrade.CHEMICAL),
                  "Pigment nodes must use the native device and upgrade support");
        }
        var intake = line.itemPort(RelativeSide.LEFT.getDirection(line.facing()));
        helper.assertTrue(intake.insertItem(0, new ItemStack(Items.RED_BANNER, 2), false).isEmpty()
              && intake.insertItem(1, new ItemStack(Items.WHITE_WOOL), false).isEmpty(), "The shared item face rejected pigment ingredients");
        var chemical = line.chemicalPort(RelativeSide.BACK.getDirection(line.facing()));
        helper.assertTrue(chemical.insertChemical(0, new mekanism.api.chemical.ChemicalStack(white.chemical(), 128), Action.EXECUTE).isEmpty(),
              "The white pigment inlet rejected its reagent");
        line.battery.add(line.battery.capacity(), false);
        for (int tick = 0; tick < 600; tick++) line.graph.tick(line, level);
        var product = line.itemPort(RelativeSide.RIGHT.getDirection(line.facing())).extractItem(0, 64, false);
        helper.assertTrue(product.is(Items.PINK_WOOL) && product.getCount() == 1 && chemical.getChemicalInTank(0).isEmpty()
              && line.graph.nodes.get(5).input().amount() == 0 && line.graph.nodes.get(6).tanks().get(GraphRecipes.SECOND_IN).amount() == 0,
              "The complete pigment line must convert exactly 256 mB of mixed pigment into one pink wool");

        var represented = GraphRecipes.choices(level, GraphDefinition.Machine.PAINTING).stream()
              .map(GraphRecipes.Choice::id).collect(java.util.stream.Collectors.toSet());
        helper.assertTrue(mekanism.common.recipe.MekanismRecipeType.PAINTING.getRecipes(level).stream()
              .filter(holder -> !holder.value().isIncomplete()).allMatch(holder -> represented.contains(holder.id().toString())),
              "The editor must enumerate every complete native painting recipe");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void nucleosynthesizerUsesRecipeDurationAndResumesAfterPowerLoss(GameTestHelper helper) {
        verifyNucleosynthesis(helper, DeviceIdentity.BASE, 1);
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void largeNucleosynthesizerRunsParallelSynthesisAndRestoresTheBatch(GameTestHelper helper) {
        if (Type.NUCLEOSYNTHESIZER.available(DeviceIdentity.LARGE)) {
            verifyNucleosynthesis(helper, DeviceIdentity.LARGE, 2);
        }
        helper.succeed();
    }

    private static void verifyNucleosynthesis(GameTestHelper helper, DeviceIdentity tier, int operations) {
        var level = helper.getLevel();
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var antimatter = material(Medium.CHEMICAL, "mekanism:antimatter");
        var machine = GraphDefinition.Machine.NUCLEOSYNTHESIZING;
        var nodes = List.of(external(1, true, material(Medium.ITEM, "minecraft:coal"), "left", 10, 45),
              external(2, true, antimatter, "back", 10, 95),
              draftNode(3, GraphDefinition.Kind.MACHINE, machine),
              GraphDefinition.Node.external(4, GraphDefinition.Kind.OUTPUT, Medium.ITEM, "right", 225, 45));
        var wires = List.of(new GraphDefinition.Link(1, 3), new GraphDefinition.Link(2, GraphDefinition.OUT, 3, GraphRecipes.SECOND_IN),
              new GraphDefinition.Link(3, 4));
        var graph = GraphDraft.compile(level, "Nucleosynthesis", nodes, wires, GraphDefinition.EMPTY.energyFaces(), Set.of(4), Set.of());
        helper.assertTrue(graph.nodes().getLast().externalPort().material().item().is(Items.DIAMOND), "Coal and antimatter must infer diamond synthesis");
        line.importBlueprint(LineBlueprint.decode(new LineBlueprint(graph).encode()));
        var node = line.graph.nodes.get(3);
        var type = machine.device();
        helper.assertTrue(node.devices().installShared(new ItemStack(type.item(tier)), 1, type).equals("mcpl.ok.installed")
              && !type.supportsFactories() && !type.supports(Upgrade.SPEED) && !type.supports(Upgrade.ENERGY)
              && type.supports(Upgrade.MUFFLING), "The synthesis node must obey its native muffling-only upgrade support");
        var feed = line.itemPort(RelativeSide.LEFT.getDirection(line.facing()));
        var gas = line.chemicalPort(RelativeSide.BACK.getDirection(line.facing()));
        helper.assertTrue(feed.insertItem(0, new ItemStack(Items.COAL, 2), false).isEmpty()
              && gas.insertChemical(0, new mekanism.api.chemical.ChemicalStack(antimatter.chemical(), 8), Action.EXECUTE).isEmpty(),
              "The native input item and antimatter must be accepted");
        var group = node.devices().groups().iterator().next();
        line.graph.tick(line, level);
        helper.assertTrue(group.batch() == null && node.input().amount() == 2
              && node.tanks().get(GraphRecipes.SECOND_IN).amount() == 8, "Power starvation must leave both inputs intact");
        long cost = MekDevices.stepCost(type, group.spec());
        line.battery.add(cost * 4 * operations, false);
        for (int tick = 0; tick < 7; tick++) line.graph.tick(line, level);
        var batch = group.batch();
        helper.assertTrue(batch != null && batch.period() == 1_000 && batch.stepCost() == cost && line.battery.stored() == 0
              && batch.state().buckets().equals(java.util.Map.of(4, operations)) && node.output().amount() == 0,
              "The diamond batch must take the declared 1000 ticks and pause after exactly four paid steps per operation");

        var copy = new BlockPos(3, 1, 1);
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        LineBlockEntity restored = helper.getBlockEntity(copy);
        restored.loadWithComponents(line.saveCustomOnly(level.registryAccess()), level.registryAccess());
        helper.assertTrue(!restored.frozen(), "The interrupted synthesis must restore");
        var resumed = restored.graph.nodes.get(3);
        restored.battery.add(cost * 996 * operations, false);
        for (int tick = 0; tick < 996; tick++) restored.graph.tick(restored, level);
        restored.graph.tick(restored, level);
        var result = restored.itemPort(RelativeSide.RIGHT.getDirection(restored.facing())).extractItem(0, 64, false);
        helper.assertTrue(result.is(Items.DIAMOND) && result.getCount() == operations && resumed.input().amount() == 2 - operations
              && resumed.tanks().get(GraphRecipes.SECOND_IN).amount() == 8 - 4 * operations && restored.battery.stored() == 0,
              "Only the resumed operations should complete, with exactly four mB antimatter and 1000 paid steps per operation");
    }
}
