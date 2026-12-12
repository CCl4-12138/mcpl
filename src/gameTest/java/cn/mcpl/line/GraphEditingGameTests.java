package cn.mcpl.line;

import static cn.mcpl.line.LineTestFixtures.RAW_IRON_ENRICHMENT;
import static cn.mcpl.line.LineTestFixtures.draftNode;
import static cn.mcpl.line.LineTestFixtures.enrichmentFixture;
import static cn.mcpl.line.LineTestFixtures.external;
import static cn.mcpl.line.LineTestFixtures.installMachine;
import static cn.mcpl.line.LineTestFixtures.material;
import static cn.mcpl.line.LineTestFixtures.placeGraph;

import cn.mcpl.McplMod;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDefinition.RotaryMode;
import cn.mcpl.graph.GraphDraft;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import com.mojang.serialization.JsonOps;
import java.util.List;
import java.util.Set;
import mekanism.api.Action;
import mekanism.api.RelativeSide;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 验证产线图编辑、节点变更和换图时的库存保护。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class GraphEditingGameTests {
    private GraphEditingGameTests() {}

    @GameTest(template = "internal_test")
    public static void editableGraphKeepsTwoMachineInventoriesAndBatches(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var target = new BlockPos(3, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        helper.setBlock(target, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(target);
        var nodes = java.util.List.of(
              new GraphDefinition.Node(1, GraphDefinition.Kind.INPUT, "", "minecraft:raw_iron", "", RelativeSide.LEFT.getSerializedName(), 8, 40),
              new GraphDefinition.Node(2, GraphDefinition.Kind.MACHINE, "minecraft:raw_iron", "mekanism:dust_iron",
                    RAW_IRON_ENRICHMENT, "", 83, 40, GraphDefinition.Machine.ENRICHING),
              new GraphDefinition.Node(3, GraphDefinition.Kind.OUTPUT, "mekanism:dust_iron", "", "", RelativeSide.RIGHT.getSerializedName(), 162, 40),
              new GraphDefinition.Node(4, GraphDefinition.Kind.INPUT, "", "minecraft:raw_iron", "", RelativeSide.TOP.getSerializedName(), 8, 86),
              new GraphDefinition.Node(5, GraphDefinition.Kind.MACHINE, "minecraft:raw_iron", "mekanism:dust_iron",
                    RAW_IRON_ENRICHMENT, "", 83, 86, GraphDefinition.Machine.ENRICHING),
              new GraphDefinition.Node(6, GraphDefinition.Kind.OUTPUT, "mekanism:dust_iron", "", "", RelativeSide.BOTTOM.getSerializedName(), 162, 86));
        var definition = new GraphDefinition("Parallel test", nodes, java.util.List.of(
              new GraphDefinition.Link(1, 2), new GraphDefinition.Link(2, 3),
              new GraphDefinition.Link(4, 5), new GraphDefinition.Link(5, 6)));
        line.replaceGraph(definition);
        var first = line.graph.nodes.get(2);
        var second = line.graph.nodes.get(5);
        var type = Type.ENRICHER;
        var level = helper.getLevel();
        var inlet = line.itemPort(RelativeSide.LEFT.getDirection(line.facing()));
        helper.assertTrue(inlet.insertItem(0, new ItemStack(Items.RAW_IRON, 3), false).getCount() == 3,
              "An empty enrichment node admitted material");
        installMachine(helper, line, 2);
        inlet.insertItem(0, new ItemStack(Items.RAW_IRON, 3), false);
        line.graph.tick(line, level);
        helper.assertTrue(line.graph.portTank(1) == first.input() && first.input().amount() == 3 && line.graph.moved(0) == 3,
              "A direct inlet should hold its feed in the enrichment node once a machine supplies capacity");
        helper.assertTrue(second.devices().installShared(new ItemStack(type.item(1)), 1, type).equals("mcpl.ok.installed"),
              "Two enrichment nodes did not accept independent machines");
        line.battery.add(line.deviceCapacity(), false);
        line.itemPort(RelativeSide.TOP.getDirection(line.facing())).insertItem(0, new ItemStack(Items.RAW_IRON, 9), false);
        line.graph.tick(line, level);
        helper.assertTrue(first.output().reserved() == 4 && second.output().reserved() == 12,
              "Each recipe must reserve outputs from its own input and device lanes");
        String blueprint = new LineBlueprint(line.graph.definition).encode();
        restored.importBlueprint(LineBlueprint.decode(blueprint));
        helper.assertTrue(restored.graph.definition.equals(definition) && restored.deviceCount() == 0
              && restored.battery.stored() == 0 && restored.graph.nodes.get(2).output().reserved() == 0,
              "An imported blueprint carried assets");
        try {
            restored.importBlueprint(LineBlueprint.decode(blueprint));
            helper.fail("Import replaced a configured controller");
        } catch (IllegalArgumentException expected) {
            helper.assertTrue(restored.graph.definition.equals(definition), "Rejected import changed the graph");
        }
        var packed = Block.getDrops(line.getBlockState(), level, line.getBlockPos(), line).getFirst();
        McplMod.CONTROLLER.get().setPlacedBy(level, restored.getBlockPos(), restored.getBlockState(), null, packed);
        helper.assertTrue(!restored.frozen() && restored.graph.definition.equals(definition), "Saved graph could not be restored");
        helper.assertTrue(restored.graph.nodes.get(2).output().reserved() == 4 && restored.deviceCount() == 2
              && restored.graph.nodes.get(5).output().reserved() == 12, "Machine reservations crossed during restore");
        var active = restored.graph.nodes.get(2);
        restored.replaceGraph(new GraphDefinition("Renamed", nodes, definition.links()));
        helper.assertTrue(restored.graph.nodes.get(2).machine() == active.machine() && active.output().reserved() == 4,
              "Renaming the graph replaced a live machine");
        try {
            restored.replaceGraph(GraphDefinition.EMPTY);
            helper.fail("Graph edit discarded installed machines");
        } catch (IllegalArgumentException expected) {
            helper.assertTrue(restored.graph.nodes.get(2).machine() == active.machine(), "Rejected edit changed the active graph");
        }
        for (int tick = 0; tick < 220; tick++) restored.graph.tick(restored, level);
        helper.assertTrue(restored.graph.portTank(3).amount() == 4 && restored.graph.portTank(6).amount() == 12,
              "The graph did not deliver each machine's output to its own port");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void graphEditorKeepsStockThroughRejectedAndValidSideChanges(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        line.importBlueprint(LineBlueprint.builtin("ethene"));
        var original = line.graph;
        installMachine(helper, line, 3);
        long revision = line.graphRevision();
        var water = original.nodes.get(1).output();
        water.insert(500, false);
        var left = RelativeSide.LEFT.getDirection(line.facing());
        var originalInlet = line.fluidPort(left);
        var nodes = original.definition.nodes().stream().map(node -> node.id() == 1
              ? node.withPorts(node.ports(), RelativeSide.TOP.getSerializedName()) : node).toList();
        var edited = new GraphDefinition("Edited ethylene", nodes, original.definition.links(), original.definition.energyFaces());
        var encoded = GraphDefinition.CODEC.encodeStart(JsonOps.INSTANCE, edited).getOrThrow();
        var invalid = encoded.deepCopy().getAsJsonObject();
        invalid.getAsJsonArray("nodes").get(2).getAsJsonObject().addProperty("recipe", "mcpl:missing_recipe");
        try {
            line.replaceGraph(GraphDefinition.CODEC.parse(JsonOps.INSTANCE, invalid).getOrThrow());
            helper.fail("A graph with an unavailable recipe must not be accepted");
        } catch (IllegalArgumentException expected) {
            helper.assertTrue(line.graph == original && line.graphRevision() == revision && water.amount() == 500,
                  "Rejected edits must leave the graph, revision and material stock intact");
        }
        line.replaceGraph(GraphDefinition.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow());
        var top = RelativeSide.TOP.getDirection(line.facing());
        var currentInlet = line.fluidPort(top);
        helper.assertTrue(line.graphRevision() == revision + 1 && line.graph.definition.equals(edited)
              && line.graph.portTank(1).amount() == 500 && line.fluidPort(left) == null
              && currentInlet != null && currentInlet.getFluidInTank(0).getAmount() == 500,
              "A valid side change must move the fluid capability and retain the port's inventory");
        var incoming = new FluidStack(Fluids.WATER, 250);
        var execute = net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE;
        helper.assertTrue(originalInlet.fill(incoming, execute) == 0 && currentInlet.fill(incoming, execute) == 250
              && line.graph.portTank(1).amount() == 750, "A stale pipe connection must not accept water after the port moves");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void graphEditorEnforcesTopologyAndMaterialPortLimits(GameTestHelper helper) {
        var blueprint = LineBlueprint.builtin("ethene").graph();
        var water = blueprint.nodes().getFirst().externalPort().material();
        var newPort = new GraphDefinition.Port(GraphDefinition.OUT, false, water);
        var nodes = new java.util.ArrayList<>(blueprint.nodes());
        nodes.add(new GraphDefinition.Node(9, GraphDefinition.Kind.INPUT, List.of(newPort), "", "top", 12, 130));
        nodes.add(external(10, true, material(Medium.ITEM, "minecraft:raw_gold"), "back", 12, 163));
        nodes.add(external(11, true, material(Medium.ITEM, "minecraft:raw_iron"), "back", 74, 163));
        var eightPorts = new GraphDefinition("Eight material ports", nodes, blueprint.links());
        helper.assertTrue(eightPorts.materialPorts().size() == 8 && eightPorts.energyPorts().size() == 6,
              "A fluid inlet and chemical outlet may share a face, and power faces do not count toward the material limit");
        nodes.add(new GraphDefinition.Node(12, GraphDefinition.Kind.INPUT, List.of(newPort), "", "bottom", 12, 184));
        expectInvalidGraph(helper, nodes, blueprint.links(), "Too many external ports");
        nodes.removeLast();
        nodes.set(nodes.size() - 3, nodes.get(nodes.size() - 3).withPorts(List.of(newPort), "left"));
        expectInvalidGraph(helper, nodes, blueprint.links(), "Conflicting FLUID ports");

        var repeated = new java.util.ArrayList<>(blueprint.links());
        repeated.add(repeated.getFirst());
        expectInvalidGraph(helper, blueprint.nodes(), repeated, "Invalid link");
        var first = new GraphDefinition.Node(1, GraphDefinition.Kind.MACHINE, "minecraft:raw_iron", "minecraft:raw_iron", "", "", 8, 40, GraphDefinition.Machine.ENRICHING);
        var second = new GraphDefinition.Node(2, GraphDefinition.Kind.MACHINE, "minecraft:raw_iron", "minecraft:raw_iron", "", "", 85, 40, GraphDefinition.Machine.ENRICHING);
        expectInvalidGraph(helper, List.of(first, second), List.of(new GraphDefinition.Link(1, 2), new GraphDefinition.Link(2, 1)),
              "Production graph contains a cycle");
        helper.succeed();
    }

    private static void expectInvalidGraph(GameTestHelper helper, List<GraphDefinition.Node> nodes, List<GraphDefinition.Link> links,
          String error) {
        try {
            new GraphDefinition("Invalid edit", nodes, links);
            helper.fail("Expected a rejected edit: " + error);
        } catch (IllegalArgumentException expected) {
            helper.assertTrue(expected.getMessage().startsWith(error), "Unexpected edit error: " + expected.getMessage());
        }
    }

    @GameTest(template = "internal_test")
    public static void externalPortsRequireAnInterveningMachine(GameTestHelper helper) {
        for (var material : List.of(material(Medium.ITEM, "minecraft:bamboo"), material(Medium.FLUID, "minecraft:water"),
              material(Medium.CHEMICAL, "mekanism:oxygen"))) {
            var nodes = List.of(external(1, true, material, "left", 10, 30), external(2, false, material, "right", 100, 30));
            var links = List.of(new GraphDefinition.Link(1, 2));
            try {
                GraphDraft.compile(helper.getLevel(), "Direct ports", nodes, links, GraphDefinition.EMPTY.energyFaces(), Set.of(), Set.of());
                helper.fail("Direct external links must be rejected");
            } catch (GraphDraft.Problem problem) {
                helper.assertTrue(problem.key().equals("mcpl.graph.draft_port_to_port") && problem.node() == 2,
                      "The rejection did not identify the direct outlet");
            }
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void rotaryModeSwitchKeepsBothDirectionsAndRoutesOnlyTheActivePair(GameTestHelper helper) {
        var level = helper.getLevel();
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var fluid = material(Medium.FLUID, "mekanism:lithium");
        var chemical = material(Medium.CHEMICAL, "mekanism:lithium");
        var evaporation = RotaryMode.EVAPORATING;
        var condensation = RotaryMode.CONDENSING;
        var rotary = draftNode(3, GraphDefinition.Kind.MACHINE, GraphDefinition.Machine.ROTARY);
        var fluidOutlet = GraphDefinition.Node.external(4, GraphDefinition.Kind.OUTPUT, Medium.FLUID, "right", 215, 50);
        var gasOutlet = GraphDefinition.Node.external(5, GraphDefinition.Kind.OUTPUT, Medium.CHEMICAL, "right", 215, 100);
        var nodes = List.of(external(1, true, fluid, "left", 10, 50), external(2, true, chemical, "left", 10, 100), rotary, fluidOutlet, gasOutlet);
        var links = List.of(
              new GraphDefinition.Link(1, GraphDefinition.OUT, 3, evaporation.input),
              new GraphDefinition.Link(2, GraphDefinition.OUT, 3, condensation.input),
              new GraphDefinition.Link(3, condensation.output, 4, GraphDefinition.IN),
              new GraphDefinition.Link(3, evaporation.output, 5, GraphDefinition.IN));
        var draft = GraphDraft.compile(level, "Rotary modes", nodes, links, GraphDefinition.EMPTY.energyFaces(), Set.of(4, 5), Set.of());
        line.importBlueprint(LineBlueprint.decode(new LineBlueprint(draft).encode()));
        var bay = line.graph.nodes.get(3).devices();
        helper.assertTrue(bay.installShared(new ItemStack(Type.ROTARY.item()), 1, Type.ROTARY).equals("mcpl.ok.installed"),
              "Could not install rotary fixture");
        line.battery.add(line.battery.capacity(), false);
        var inputSide = RelativeSide.LEFT.getDirection(line.facing());
        var outputSide = RelativeSide.RIGHT.getDirection(line.facing());
        var fluidInput = line.fluidPort(inputSide);
        var chemicalInput = line.chemicalPort(inputSide);
        var execute = net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE;
        helper.assertTrue(line.itemPort(inputSide) == null && fluidInput.fill(new FluidStack(fluid.fluid(), 4), execute) == 4
              && chemicalInput.insertChemical(0, new mekanism.api.chemical.ChemicalStack(chemical.chemical(), 3), Action.EXECUTE).isEmpty(),
              "Each inlet must expose exactly its selected medium, even on a shared face");
        line.graph.tick(line, level);
        helper.assertTrue(line.setRotaryMode(3, condensation.ordinal()).equals("mcpl.error.rotary_busy"), "A stocked rotary must reject switching");
        for (int tick = 0; tick < 8; tick++) line.graph.tick(line, level);
        helper.assertTrue(line.graph.nodes.get(2).output().amount() == 3
              && line.chemicalPort(outputSide).extractChemical(0, 8, Action.EXECUTE).getAmount() == 4
              && line.fluidPort(outputSide).drain(8, execute).isEmpty(), "Evaporation must leave the condensation connections inactive");
        helper.assertTrue(line.setRotaryMode(3, condensation.ordinal()).isEmpty() && line.graph.definition.links().equals(links)
              && line.graph.nodes.get(3).devices() == bay, "Switching must preserve the four connections and installed machine");
        for (int tick = 0; tick < 8; tick++) line.graph.tick(line, level);
        helper.assertTrue(line.fluidPort(outputSide).drain(8, execute).getAmount() == 3
              && line.chemicalPort(outputSide).extractChemical(0, 8, Action.EXECUTE).isEmpty(), "Condensation must route fluid to its own outlet");
        helper.assertTrue(LineBlueprint.decode(new LineBlueprint(line.graph.definition).encode()).graph().nodes().get(2).rotaryMode() == condensation,
              "The selected direction must survive a blueprint round trip");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void linkPrioritiesRoundTripAndKeepUniqueEndpoints(GameTestHelper helper) {
        var preset = enrichmentFixture().graph();
        var first = preset.links().getFirst();
        var second = preset.links().getLast();
        helper.assertTrue(first.priority() == 0 && second.priority() == 0, "An omitted priority must default to zero");
        helper.assertTrue(preset.nodes().stream().allMatch(n -> n.powerPriority() == 0), "Default power rank must be zero");
        var ranked = preset.nodes().stream().map(n -> n.external() ? n : n.withPowerPriority(-42)).toList();
        var graph = new GraphDefinition(preset.name(), ranked, List.of(first.withPriority(10), second.withPriority(-1)),
              preset.energyFaces(), preset.inferredPorts());
        var imported = LineBlueprint.decode(new LineBlueprint(graph).encode());
        helper.assertTrue(imported.graph().equals(graph), "The blueprint lost signed priorities");

        var pos = new BlockPos(1, 1, 1);
        var copy = new BlockPos(3, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        LineBlockEntity restored = helper.getBlockEntity(copy);
        line.importBlueprint(imported);
        var level = helper.getLevel();
        restored.loadWithComponents(line.saveCustomOnly(level.registryAccess()), level.registryAccess());
        helper.assertTrue(restored.graph.definition.equals(graph), "The controller save lost link priorities");
        var packed = line.packed(level.registryAccess());
        McplMod.CONTROLLER.get().setPlacedBy(level, restored.getBlockPos(), restored.getBlockState(), null, packed);
        helper.assertTrue(restored.graph.definition.equals(graph), "The packed controller lost link priorities");

        expectInvalidGraph(helper, preset.nodes(), List.of(first, first.withPriority(10), second), "Invalid link");
        var json = GraphDefinition.CODEC.encodeStart(JsonOps.INSTANCE, graph).getOrThrow().getAsJsonObject();
        var link = json.getAsJsonArray("links").get(0).getAsJsonObject();
        for (Number invalid : List.of(1.5, -1_000, 1_000)) {
            link.addProperty("priority", invalid);
            helper.assertTrue(GraphDefinition.CODEC.parse(JsonOps.INSTANCE, json).error().isPresent(), "Invalid priority decoded: " + invalid);
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void changingOnlyLinkPrioritiesKeepsStockAndInFlightWork(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        placeGraph(helper, pos, enrichmentFixture());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var graph = line.graph;
        var recipe = graph.nodes.get(2);
        var type = Type.ENRICHER;
        helper.assertTrue(recipe.devices().installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed"),
              "Could not install the test machine");
        recipe.input().insert(10, false);
        line.battery.add(line.battery.capacity(), false);
        graph.tick(line, helper.getLevel());
        var group = recipe.devices().groups().iterator().next();
        var batch = group.batch();
        long stock = recipe.input().amount();
        long reservation = recipe.output().reserved();
        helper.assertTrue(batch != null && reservation > 0, "The fixture must have reserved work");

        var definition = graph.definition;
        var links = List.of(definition.links().getFirst().withPriority(8), definition.links().getLast().withPriority(-5));
        var ranked = definition.nodes().stream().map(n -> n.external() ? n : n.withPowerPriority(17)).toList();
        line.replaceGraph(new GraphDefinition(definition.name(), ranked, links, definition.energyFaces(), definition.inferredPorts()));
        helper.assertTrue(line.graph.nodes.get(2).definition().powerPriority() == 17, "Power priority not applied");
        var retained = line.graph.nodes.get(2);
        helper.assertTrue(line.graph.definition.links().equals(links) && retained.devices() == recipe.devices()
              && group.batch() == batch && retained.input().amount() == stock && retained.output().reserved() == reservation,
              "Applying link priorities must keep the installed machine, input stock and reserved work");
        var outlet = line.graph.portTank(3);
        for (int tick = 0; tick <= batch.period(); tick++) line.graph.tick(line, helper.getLevel());
        helper.assertTrue(outlet.amount() == reservation, "The existing batch must settle through the updated link");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void clearLineRejectsStockAndAllowsAnotherBlueprint(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        line.importBlueprint(enrichmentFixture());
        var original = line.graph;
        var revision = line.graphRevision();
        var input = line.graph.nodes.get(1).output();
        input.restore(1);
        try {
            line.replaceGraph(GraphDefinition.EMPTY);
            helper.fail("Clearing a stocked line should be rejected");
        } catch (GraphDraft.Problem busy) {
            helper.assertTrue(busy.key().equals("mcpl.graph.clear_busy") && busy.node() == 1 && line.graph == original
                  && line.graphRevision() == revision && input.amount() == 1, "The refusal must preserve the entire current line");
        }
        input.extract(1, false);
        line.replaceGraph(GraphDefinition.EMPTY);
        helper.assertTrue(line.graph.definition.nodes().isEmpty() && line.graph.definition.links().isEmpty(),
              "The cleared controller still has a graph");
        line.importBlueprint(LineBlueprint.builtin("ore_5x"));
        helper.assertTrue(line.graph.definition.automaticPort(14), "The empty controller could not load a new blueprint");
        helper.succeed();
    }
}
