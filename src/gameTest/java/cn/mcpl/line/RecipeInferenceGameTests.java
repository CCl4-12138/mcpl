package cn.mcpl.line;

import static cn.mcpl.line.LineTestFixtures.tickWithFullBattery;
import static cn.mcpl.line.LineTestFixtures.draftNode;
import static cn.mcpl.line.LineTestFixtures.external;
import static cn.mcpl.line.LineTestFixtures.installMachine;
import static cn.mcpl.line.LineTestFixtures.material;
import static cn.mcpl.line.LineTestFixtures.leftItemInput;
import static cn.mcpl.line.menu.LineMenuTestAccess.buildView;
import static cn.mcpl.line.tower.TowerTestAccess.firstTower;

import cn.mcpl.line.menu.LineMenu;
import cn.mcpl.McplMod;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDefinition.RotaryMode;
import cn.mcpl.graph.GraphDraft;
import cn.mcpl.graph.GraphMaterial;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.storage.ItemPlan;
import java.util.List;
import java.util.Set;
import mekanism.api.Action;
import mekanism.api.RelativeSide;
import mekanism.common.registries.MekanismBlocks;
import mekanism.common.registries.MekanismChemicals;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 验证从入口向下游推断配方和物料的过程。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class RecipeInferenceGameTests {
    private RecipeInferenceGameTests() {}

    @GameTest(template = "internal_test")
    public static void fixedOutletDoesNotChooseBetweenConflictingRecipes(GameTestHelper helper) {
        var level = helper.getLevel();
        var manager = level.getRecipeManager();
        var original = List.copyOf(manager.getRecipes());
        var changed = new java.util.ArrayList<>(original);
        var newRecipe = new mekanism.api.recipes.basic.BasicCrushingRecipe(
              mekanism.api.recipes.ingredients.creator.IngredientCreatorAccess.item().from(Items.COBBLESTONE, 1),
              new ItemStack(Items.SAND));
        changed.add(new net.minecraft.world.item.crafting.RecipeHolder<>(ResourceLocation.parse("mcpl:forward_ambiguity_test"), newRecipe));
        var nodes = List.of(
              new GraphDefinition.Node(1, GraphDefinition.Kind.INPUT, "", "minecraft:cobblestone", "", "left", 8, 40),
              draftNode(2, GraphDefinition.Kind.MACHINE, GraphDefinition.Machine.CRUSHING),
              new GraphDefinition.Node(3, GraphDefinition.Kind.OUTPUT, "minecraft:gravel", "", "", "right", 162, 40));
        var links = List.of(new GraphDefinition.Link(1, 2), new GraphDefinition.Link(2, 3));
        try {
            manager.replaceRecipes(changed);
            mekanism.common.recipe.MekanismRecipeType.clearCache();
            try {
                GraphDraft.resolve(level, nodes, links);
                helper.fail("A fixed outlet must not resolve an upstream recipe ambiguity");
            } catch (GraphDraft.Problem issue) {
                helper.assertTrue(issue.node() == 2 && issue.key().equals("mcpl.graph.draft_ambiguous_recipe"), "Expected to select a recipe at the crusher");
            }
            var withLock = List.of(nodes.getFirst(), nodes.get(1).withRecipe("mekanism:crushing/cobblestone_to_gravel"), nodes.getLast());
            helper.assertTrue(GraphDraft.resolve(level, withLock, links).get(1).outputItem().is(Items.GRAVEL),
                  "An explicit recipe lock should resolve the ambiguity");
        } finally {
            manager.replaceRecipes(original);
            mekanism.common.recipe.MekanismRecipeType.clearCache();
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void forwardInferenceResolvesHdpeInputsAndInternalBranches(GameTestHelper helper) {
        var preset = LineBlueprint.builtin("hdpe_pellets").graph();
        var nodes = preset.nodes().stream().map(node -> node.kind() == GraphDefinition.Kind.INPUT ? node
              : node.withRecipe("").withPorts(List.of(), node.face())).toList();
        var inferred = GraphDraft.compile(helper.getLevel(), preset.name(), nodes, preset.links(), preset.energyFaces(), Set.of(), Set.of());
        helper.assertTrue(inferred.nodes().stream().map(GraphDefinition.Node::ports).toList()
              .equals(preset.nodes().stream().map(GraphDefinition.Node::ports).toList()),
              "Two configured inlets should resolve the whole branched HDPE graph");
        var missing = nodes.stream().map(node -> node.kind() == GraphDefinition.Kind.INPUT && node.outputItem().is(Items.BAMBOO)
              ? node.withPorts(List.of(), node.face()) : node).toList();
        var layout = GraphDraft.preview(helper.getLevel(), missing, preset.links(), Set.of(), Set.of());
        helper.assertTrue(layout.nodes().stream().anyMatch(node -> !node.external()
              && node.machine() == GraphDefinition.Machine.SEPARATING && !node.ports().isEmpty())
              && layout.nodes().stream().filter(node -> !node.external() && node.machine() == GraphDefinition.Machine.REACTING)
                    .allMatch(GraphDefinition.Node::waitingForMaterial), "A known branch should preview while the merge waits for material");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void automaticInletsResolveBranchesWithoutRetuningIndependentWork(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var nodes = List.of(
              new GraphDefinition.Node(1, GraphDefinition.Kind.INPUT, "", "minecraft:cobblestone", "", "left", 8, 40),
              new GraphDefinition.Node(2, GraphDefinition.Kind.INPUT, "", "minecraft:cobblestone", "", "back", 8, 110),
              new GraphDefinition.Node(3, GraphDefinition.Kind.MACHINE, "minecraft:cobblestone", "minecraft:gravel", "", "", 86, 40,
                    GraphDefinition.Machine.CRUSHING),
              new GraphDefinition.Node(4, GraphDefinition.Kind.MACHINE, "minecraft:cobblestone", "minecraft:gravel", "", "", 86, 110,
                    GraphDefinition.Machine.CRUSHING),
              new GraphDefinition.Node(5, GraphDefinition.Kind.OUTPUT, "", "", "", "front", 162, 40),
              new GraphDefinition.Node(6, GraphDefinition.Kind.OUTPUT, "", "", "", "right", 162, 75),
              new GraphDefinition.Node(7, GraphDefinition.Kind.OUTPUT, "", "", "", "top", 162, 110));
        var links = List.of(new GraphDefinition.Link(1, 3), new GraphDefinition.Link(2, 4), new GraphDefinition.Link(3, 5),
              new GraphDefinition.Link(3, 6), new GraphDefinition.Link(4, 7));
        var graph = GraphDraft.compile(helper.getLevel(), "Two automatic branches", nodes, links, GraphDefinition.EMPTY.energyFaces(),
              Set.of(1, 2, 5, 6, 7), Set.of());
        line.importBlueprint(LineBlueprint.decode(new LineBlueprint(graph).encode()));
        helper.assertTrue(line.graph.definition.automaticInputs().equals(Set.of(1, 2)), "Both inlets should be automatic");
        for (int id : List.of(3, 4)) {
            helper.assertTrue(line.graph.nodes.get(id).devices().installShared(new ItemStack(Type.CRUSHER.item()), 1, Type.CRUSHER)
                  .equals("mcpl.ok.installed"), "Could not install crusher");
        }
        var left = line.itemPort(RelativeSide.LEFT.getDirection(line.facing()));
        var back = line.itemPort(RelativeSide.BACK.getDirection(line.facing()));
        helper.assertTrue(back.insertItem(0, new ItemStack(Items.COBBLESTONE), false).isEmpty(), "The second inlet rejected its feed");
        tickWithFullBattery(line, helper.getLevel());
        var unrelated = line.graph.nodes.get(4);
        var batch = unrelated.devices().groups().iterator().next().batch();
        helper.assertTrue(batch != null, "The second branch should already be processing");
        var previous = line.graph;
        helper.assertTrue(left.insertItem(0, new ItemStack(Items.GRAVEL), true).isEmpty() && line.graph == previous,
              "A simulated insert should leave all branches untouched");
        helper.assertTrue(left.insertItem(0, new ItemStack(Items.GRAVEL), false).isEmpty()
              && line.graph.nodes.get(5).definition().inputItem().is(Items.SAND)
              && line.graph.nodes.get(6).definition().inputItem().is(Items.SAND), "Both destinations should follow the changed material");
        helper.assertTrue(line.graph.nodes.get(4).machine() == unrelated.machine()
              && unrelated.devices().groups().iterator().next().batch() == batch
              && line.graph.nodes.get(7).definition().inputItem().is(Items.GRAVEL), "Independent in-flight work must stay on its current recipe");

        var merged = List.of(new GraphDefinition.Link(1, 3), new GraphDefinition.Link(2, 3), new GraphDefinition.Link(3, 5));
        var feed = line.graph.definition.nodes().stream().filter(node -> Set.of(1, 2, 3, 5).contains(node.id())).toList();
        try {
            GraphDraft.compile(helper.getLevel(), "Conflicting merge", feed, merged, GraphDefinition.EMPTY.energyFaces(), Set.of(5), Set.of(3, 5));
            helper.fail("Different materials must not share one input pin");
        } catch (GraphDraft.Problem issue) {
            helper.assertTrue(issue.node() == 3 && issue.wire().equals(merged.get(1)), "The conflicting source wire should be reported");
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void unboundEnrichmentAndCrushingWaitForAnActualFeed(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        var copy = new BlockPos(3, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        LineBlockEntity restored = helper.getBlockEntity(copy);
        var level = helper.getLevel();
        var kind = GraphDefinition.Kind.MACHINE;
        var nodes = List.of(GraphDefinition.Node.external(1, GraphDefinition.Kind.INPUT, Medium.ITEM, "left", 10, 40),
              draftNode(2, kind, GraphDefinition.Machine.ENRICHING),
              draftNode(3, kind, GraphDefinition.Machine.CRUSHING),
              GraphDefinition.Node.external(4, GraphDefinition.Kind.OUTPUT, Medium.ITEM, "right", 240, 40));
        var supported = List.of(new GraphDefinition.Link(1, 2), new GraphDefinition.Link(2, 3), new GraphDefinition.Link(3, 4));
        var automatic = Set.of(1, 4);
        var firstWire = GraphDraft.preview(level, nodes, supported.subList(0, 1), automatic, Set.of());
        helper.assertTrue(firstWire.nodes().get(1).waitingForMaterial(), "A short draft inferred a sample enrichment recipe");
        var complete = GraphDraft.compile(level, "Enrichment then crushing", firstWire.nodes(), supported,
              GraphDefinition.EMPTY.energyFaces(), automatic, Set.of(3, 4));
        helper.assertTrue(complete.nodes().stream().allMatch(GraphDefinition.Node::waitingForMaterial),
              "The completed draft must leave all materials open");
        line.importBlueprint(LineBlueprint.decode(new LineBlueprint(complete).encode()));
        for (int id : List.of(2, 3)) {
            var machine = line.graph.nodes.get(id);
            var type = machine.definition().machine().device();
            helper.assertTrue(machine.devices().installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed"),
                  "Could not install a machine with an unbound recipe");
        }
        restored.loadWithComponents(line.saveCustomOnly(level.registryAccess()), level.registryAccess());
        helper.assertTrue(!restored.frozen() && restored.graph.definition.equals(complete)
              && restored.graph.nodes.get(2).devices().count() == 1 && restored.graph.nodes.get(3).devices().count() == 1,
              "Unbound graph or installed equipment did not survive save and reload");

        var andesite = material(Medium.ITEM, "minecraft:andesite");
        var allium = material(Medium.ITEM, "minecraft:allium");
        var manual = new java.util.ArrayList<>(complete.nodes());
        manual.set(0, external(1, true, andesite, "left", 10, 40));
        var specified = GraphDraft.compile(level, complete.name(), manual, supported, complete.energyFaces(), Set.of(4), Set.of(2, 3, 4));
        helper.assertTrue(specified.nodes().get(1).outputItem().is(Items.POLISHED_ANDESITE)
              && specified.nodes().getLast().inputItem().is(Items.ANDESITE), "Specified andesite did not resolve both recipes forward");
        manual.set(0, external(1, true, allium, "left", 10, 40));
        var mismatch = GraphDraft.preview(level, manual, supported, Set.of(4), Set.of(2, 3, 4)).problems();
        helper.assertTrue(mismatch.size() == 2 && mismatch.getFirst().node() == 3 && GraphDefinition.IN.equals(mismatch.getFirst().port())
              && mismatch.getFirst().material().item().is(Items.MAGENTA_DYE) && mismatch.getLast().waitingOnUpstream(),
              "The manual mismatch must point to the crusher input and leave the outlet waiting");

        var inlet = restored.itemPort(RelativeSide.LEFT.getDirection(restored.facing()));
        var outlet = restored.itemPort(RelativeSide.RIGHT.getDirection(restored.facing()));
        helper.assertTrue(inlet.insertItem(0, new ItemStack(Items.ALLIUM), true).is(Items.ALLIUM) && restored.feedProblem() == null,
              "A simulated attempt must leave the graph and diagnostics unchanged");
        helper.assertTrue(inlet.insertItem(0, new ItemStack(Items.ALLIUM), false).is(Items.ALLIUM)
              && restored.feedProblem() != null && restored.feedProblem().node() == 3
              && restored.graph.diagnostics(restored).getCompound("3").getString("feed_port").equals(GraphDefinition.IN)
              && inlet.getStackInSlot(0).isEmpty() && restored.graph.definition.equals(complete),
              "Real incompatible feed must report the crusher input without taking the item or binding a recipe");
        helper.assertTrue(inlet.insertItem(0, new ItemStack(Items.ANDESITE), false).isEmpty() && restored.feedProblem() == null,
              "A compatible feed must commit the selected materials and clear the error");
        restored.battery.add(restored.battery.capacity(), false);
        for (int tick = 0; tick < 425; tick++) restored.graph.tick(restored, level);
        helper.assertTrue(outlet.extractItem(0, 64, false).is(Items.ANDESITE), "Andesite did not travel through the installed machines");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void automaticCombinerWaitsForBothUnboundInputs(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var level = helper.getLevel();
        var nodes = List.of(GraphDefinition.Node.external(1, GraphDefinition.Kind.INPUT, Medium.ITEM, "left", 10, 40),
              GraphDefinition.Node.external(2, GraphDefinition.Kind.INPUT, Medium.ITEM, "back", 10, 80),
              draftNode(3, GraphDefinition.Kind.MACHINE, GraphDefinition.Machine.COMBINING),
              GraphDefinition.Node.external(4, GraphDefinition.Kind.OUTPUT, Medium.ITEM, "right", 240, 40));
        var links = List.of(new GraphDefinition.Link(1, 3), new GraphDefinition.Link(2, GraphDefinition.OUT, 3, GraphRecipes.SECOND_IN),
              new GraphDefinition.Link(3, 4));
        line.replaceGraph(GraphDraft.compile(level, "Unbound combiner", nodes, links, GraphDefinition.EMPTY.energyFaces(), Set.of(1, 2, 4), Set.of()));
        installMachine(helper, line, 3);
        var input = line.itemPort(RelativeSide.LEFT.getDirection(line.facing()));
        var extra = line.itemPort(RelativeSide.BACK.getDirection(line.facing()));
        helper.assertTrue(input.insertItem(0, new ItemStack(Items.FLINT, 3), false).isEmpty()
              && line.graph.nodes.get(3).definition().inputItem().is(Items.FLINT)
              && line.graph.nodes.get(3).execution().recipe().isEmpty() && extra.getStackInSlot(0).isEmpty(),
              "The first input must be accepted without guessing the second input or the result");
        helper.assertTrue(extra.insertItem(0, new ItemStack(Items.DIRT), false).is(Items.DIRT)
              && line.feedProblem() != null && line.feedProblem().node() == 3
              && line.feedProblem().key().equals("mcpl.graph.draft_recipe_combination"),
              "Individually valid ingredients without a common recipe must report a combination mismatch");
        helper.assertTrue(extra.insertItem(0, new ItemStack(Items.BEDROCK), false).is(Items.BEDROCK)
              && line.feedProblem() != null && GraphRecipes.SECOND_IN.equals(line.feedProblem().port()),
              "The incompatible second ingredient must remain outside and mark its own input");
        helper.assertTrue(extra.insertItem(0, new ItemStack(Items.COBBLESTONE), false).isEmpty()
              && line.feedProblem() == null && !line.graph.nodes.get(3).execution().recipe().isEmpty(),
              "A compatible second ingredient did not select the recipe from both actual inputs");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void automaticItemLineSwitchesBetweenNonOreInputs(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var nodes = List.of(
              new GraphDefinition.Node(1, GraphDefinition.Kind.INPUT, "", "minecraft:cobblestone", "", "left", 8, 40),
              new GraphDefinition.Node(2, GraphDefinition.Kind.MACHINE, "minecraft:cobblestone", "minecraft:gravel", "", "", 86, 40,
                    GraphDefinition.Machine.CRUSHING),
              new GraphDefinition.Node(3, GraphDefinition.Kind.OUTPUT, "minecraft:gravel", "", "", "right", 162, 40));
        var graph = new GraphDefinition("Automatic stone crushing", nodes, List.of(new GraphDefinition.Link(1, 2), new GraphDefinition.Link(2, 3)),
              Set.of(RelativeSide.BACK), Set.of(1, 3));
        var blueprint = LineBlueprint.decode(new LineBlueprint(graph).encode());
        helper.assertTrue(blueprint.graph().equals(graph) && blueprint.graph().nodes().getFirst().machine() == null,
              "Automatic inlet or port node type changed across blueprint encoding");
        line.importBlueprint(blueprint);
        var crusher = line.graph.nodes.get(2).devices();
        helper.assertTrue(crusher.installShared(new ItemStack(Type.CRUSHER.item()), 1, Type.CRUSHER).equals("mcpl.ok.installed"),
              "Could not install the crusher");

        var inlet = line.itemPort(RelativeSide.LEFT.getDirection(line.facing()));
        var outlet = line.itemPort(RelativeSide.RIGHT.getDirection(line.facing()));
        helper.assertTrue(inlet.insertItem(0, new ItemStack(Items.GRAVEL), false).isEmpty(),
              "The automatic inlet rejected gravel on a cobblestone configuration");
        int period = MekDevices.itemProcessingPeriod(Type.CRUSHER.spec(0, 0, false, false));
        line.battery.add(line.battery.capacity(), false);
        for (int tick = 0; tick <= period; tick++) line.graph.tick(line, helper.getLevel());
        helper.assertTrue(outlet.extractItem(0, 64, false).is(Items.SAND), "Gravel should produce sand at the same outlet");
        helper.assertTrue(inlet.insertItem(0, new ItemStack(Items.COBBLESTONE), false).isEmpty()
              && line.graph.nodes.get(3).definition().inputItem().is(Items.GRAVEL)
              && line.graph.nodes.get(2).devices() == crusher, "Switching back should preserve the installed crusher and rebind the outlet");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void draftWiresResolveAnUnlockedMachineChain(GameTestHelper helper) {
        var rawIron = new GraphMaterial(GraphMaterial.Medium.ITEM, ResourceLocation.parse("minecraft:raw_iron"));
        var nodes = List.of(external(1, true, rawIron, "left", 10, 40),
              draftNode(2, GraphDefinition.Kind.MACHINE, GraphDefinition.Machine.ENRICHING),
              draftNode(3, GraphDefinition.Kind.MACHINE, GraphDefinition.Machine.SMELTING),
              draftNode(4, GraphDefinition.Kind.OUTPUT, null));
        var links = List.of(new GraphDefinition.Link(1, 2), new GraphDefinition.Link(2, 3), new GraphDefinition.Link(3, 4));
        var resolved = GraphDraft.resolve(helper.getLevel(), nodes, links);
        var graph = new GraphDefinition("Automatic iron processing", resolved, links);
        helper.assertTrue(resolved.get(1).recipe().isEmpty() && resolved.get(2).recipe().isEmpty()
              && resolved.get(3).externalPort().material().item().is(Items.IRON_INGOT),
              "The recipes and outlet should be inferred without recipe locks");
        var origin = new BlockPos(1, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        line.replaceGraph(graph);
        helper.assertTrue(!line.graph.nodes.get(2).execution().recipe().isEmpty()
              && !line.graph.nodes.get(3).execution().recipe().isEmpty(), "Inferred machines must resolve during server validation");
        for (int id : new int[]{2, 3}) {
            var state = line.graph.nodes.get(id);
            var type = state.definition().machine().device();
            helper.assertTrue(state.devices().installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed"),
                  "Could not install " + type);
        }
        helper.assertTrue(leftItemInput(line).insertItem(0, new ItemStack(Items.RAW_IRON, 3), false).isEmpty(), "Could not insert raw iron");
        var output = line.graph.portTank(4);
        for (int tick = 0; tick < 2_000 && output.amount() < 4; tick++) tickWithFullBattery(line, helper.getLevel());
        helper.assertTrue(output.amount() == 4, "The unlocked chain did not produce four iron ingots from three raw iron");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void draftWiresDeferUnknownMaterialsAndReportIncompatibleOnes(GameTestHelper helper) {
        var inlet = draftNode(1, GraphDefinition.Kind.INPUT, null);
        var machine = draftNode(2, GraphDefinition.Kind.MACHINE, GraphDefinition.Machine.ENRICHING);
        var links = List.of(new GraphDefinition.Link(1, 2));
        helper.assertTrue(GraphDraft.resolve(helper.getLevel(), List.of(inlet, machine), links).getLast().waitingForMaterial(),
              "A typed enrichment input should accept a link before material selection");

        var bedrock = new GraphMaterial(GraphMaterial.Medium.ITEM, ResourceLocation.parse("minecraft:bedrock"));
        expectDraftProblem(helper, List.of(external(1, true, bedrock, "left", 10, 40), machine), links, "mcpl.graph.draft_conflict");

        var rawIron = new GraphMaterial(GraphMaterial.Medium.ITEM, ResourceLocation.parse("minecraft:raw_iron"));
        var outlet = external(3, false, rawIron, "right", 160, 40);
        expectDraftProblem(helper, List.of(inlet, outlet), List.of(new GraphDefinition.Link(1, 3)), "mcpl.graph.draft_port_to_port");
        var fluid = GraphDefinition.Node.external(4, GraphDefinition.Kind.INPUT, Medium.FLUID, "left", 10, 40);
        expectDraftProblem(helper, List.of(fluid, machine), List.of(new GraphDefinition.Link(4, 2)), "mcpl.graph.draft_conflict");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void draftDiagnosticsLocateDisconnectedInputAndKeepIndependentBranches(GameTestHelper helper) {
        var kind = GraphDefinition.Kind.MACHINE;
        var level = helper.getLevel();
        var iron = material(Medium.ITEM, "minecraft:deepslate_iron_ore");
        var cobble = material(Medium.ITEM, "minecraft:cobblestone");
        var nodes = List.of(external(1, true, iron, "left", 10, 45),
              draftNode(2, kind, GraphDefinition.Machine.ENRICHING), draftNode(3, kind, GraphDefinition.Machine.SMELTING),
              GraphDefinition.Node.external(4, GraphDefinition.Kind.OUTPUT, Medium.ITEM, "right", 250, 45),
              external(5, true, cobble, "back", 10, 85), draftNode(6, kind, GraphDefinition.Machine.CRUSHING),
              GraphDefinition.Node.external(7, GraphDefinition.Kind.OUTPUT, Medium.ITEM, "top", 250, 85));
        var links = List.of(new GraphDefinition.Link(2, 3), new GraphDefinition.Link(3, 4),
              new GraphDefinition.Link(5, 6), new GraphDefinition.Link(6, 7));
        var preview = GraphDraft.preview(level, nodes, links, Set.of(4, 7), Set.of());
        var issues = preview.problems();
        helper.assertTrue(issues.size() == 3 && issues.getFirst().key().equals("mcpl.graph.draft_missing_input")
              && issues.getFirst().node() == 2 && GraphDefinition.IN.equals(issues.getFirst().port()) && issues.getFirst().wire() == null,
              "The disconnected enrichment input must be the only local problem");
        helper.assertTrue(issues.get(1).node() == 3 && issues.get(2).node() == 4
              && issues.subList(1, 3).stream().allMatch(issue -> issue.waitingOnUpstream() && issue.upstream() == 2),
              "The smelter and outlet must wait for the same root problem");
        helper.assertTrue(preview.nodes().getLast().inputItem().is(Items.GRAVEL), "The independent branch must still resolve");

        var repaired = new java.util.ArrayList<>(links);
        repaired.addFirst(new GraphDefinition.Link(1, 2));
        var ready = GraphDraft.preview(level, nodes, repaired, Set.of(4, 7), Set.of());
        helper.assertTrue(ready.problems().isEmpty() && ready.nodes().get(3).inputItem().is(Items.IRON_INGOT),
              "Reconnecting the feed must clear diagnostics and infer the finished product");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void draftDiagnosticsIdentifyOnlyTheAffectedPortsOfMultipleInputMachines(GameTestHelper helper) {
        var fixture = LineBlueprint.builtin("hdpe_pellets").graph();
        var nodes = new java.util.ArrayList<>(fixture.nodes().stream().map(node -> node.kind() == GraphDefinition.Kind.INPUT ? node
              : node.withRecipe("").withPorts(List.of(), node.face())).toList());
        var level = helper.getLevel();
        var links = new java.util.ArrayList<>(fixture.links());
        links.removeIf(link -> link.to() == 5 && link.toPort().equals(GraphRecipes.SECOND_IN));
        var disconnected = GraphDraft.preview(level, nodes, links, Set.of(8), Set.of());
        var missing = disconnected.problems().stream().filter(issue -> issue.node() == 5).toList();
        helper.assertTrue(missing.size() == 1 && missing.getFirst().key().equals("mcpl.graph.draft_missing_input")
              && GraphRecipes.SECOND_IN.equals(missing.getFirst().port()), "Only the unconnected hydrogen input should be marked");
        helper.assertTrue(disconnected.problems().stream().filter(issue -> issue.node() != 5).allMatch(issue ->
              issue.waitingOnUpstream() && issue.upstream() == 5) && disconnected.problems().stream().anyMatch(issue -> issue.node() == 8),
              "Only downstream work should wait for the reactor, including after the split rejoins");
        helper.assertTrue(disconnected.nodes().get(2).port(GraphRecipes.SECONDARY) != null,
              "The independent electrolysis route to the second reaction still has oxygen");

        var chlorine = material(Medium.CHEMICAL, "mekanism:chlorine");
        int chlorineId = nodes.stream().mapToInt(GraphDefinition.Node::id).max().orElseThrow() + 1;
        nodes.add(external(chlorineId, true, chlorine, "top", 20, 145));
        nodes.add(draftNode(chlorineId + 1, GraphDefinition.Kind.MACHINE, GraphDefinition.Machine.CENTRIFUGING));
        var wrong = new GraphDefinition.Link(chlorineId, GraphDefinition.OUT, 5, GraphRecipes.SECOND_IN);
        var pending = new GraphDefinition.Link(chlorineId + 1, GraphDefinition.OUT, 5, GraphRecipes.SECOND_IN);
        links.addFirst(pending);
        links.add(wrong);
        links.removeIf(link -> link.to() == 5 && link.toPort().equals(GraphRecipes.FLUID_IN));
        var incompatible = GraphDraft.preview(level, nodes, links, Set.of(8), Set.of());
        var local = incompatible.problems().stream().filter(issue -> issue.node() == 5).toList();
        helper.assertTrue(local.size() == 3 && local.stream().anyMatch(issue -> issue.key().equals("mcpl.graph.draft_missing_input")
              && GraphRecipes.FLUID_IN.equals(issue.port())) && local.stream().anyMatch(issue -> issue.key().equals("mcpl.graph.draft_conflict")
                    && GraphRecipes.SECOND_IN.equals(issue.port()) && chlorine.equals(issue.material()) && wrong.equals(issue.wire())),
              "A missing water wire and an incompatible chemical must be attributed separately to their input ports");
        var pendingWireIssues = local.stream().filter(issue -> pending.equals(issue.wire())).toList();
        helper.assertTrue(pendingWireIssues.size() == 1 && pendingWireIssues.getFirst().waitingOnUpstream()
              && pendingWireIssues.getFirst().upstream() == chlorineId + 1,
              "An unresolved wire sharing the chemical port must not inherit the other wire's incompatible material");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void evaporationWiresResolveFromInletOnly(GameTestHelper helper) {
        var water = new GraphMaterial(GraphMaterial.Medium.FLUID, ResourceLocation.parse("minecraft:water"));
        var brine = new GraphMaterial(GraphMaterial.Medium.FLUID, ResourceLocation.parse("mekanism:brine"));
        var lithium = new GraphMaterial(GraphMaterial.Medium.FLUID, ResourceLocation.parse("mekanism:lithium"));
        var inlet = GraphDefinition.Node.external(1, GraphDefinition.Kind.INPUT, Medium.FLUID, "", 70, 40);
        var tower = draftNode(2, GraphDefinition.Kind.MACHINE, GraphDefinition.Machine.EVAPORATING);
        var outlet = GraphDefinition.Node.external(3, GraphDefinition.Kind.OUTPUT, Medium.FLUID, "", 210, 40);
        var wires = List.of(new GraphDefinition.Link(1, 2), new GraphDefinition.Link(2, 3));
        var level = helper.getLevel();
        helper.assertTrue(GraphDraft.resolve(level, List.of(inlet, tower, outlet), wires).stream()
              .allMatch(GraphDefinition.Node::waitingForMaterial), "An unbound tower should preserve typed ports");
        for (var fixed : List.of(brine, lithium)) {
            var pending = GraphDraft.resolve(level, List.of(inlet, tower, external(3, false, fixed, "right", 160, 40)), wires);
            helper.assertTrue(pending.getFirst().waitingForMaterial() && pending.get(1).waitingForMaterial()
                  && pending.getLast().externalPort().material().equals(fixed), "A fixed outlet should not backsolve the tower");
        }
        var byWater = GraphDraft.resolve(level, List.of(external(1, true, water, "left", 10, 40), tower, outlet), wires);
        helper.assertTrue(byWater.getLast().externalPort().material().equals(brine), "Water should resolve downstream to brine");
        var byInput = GraphDraft.resolve(level, List.of(external(1, true, brine, "left", 10, 40), tower, outlet), wires);
        helper.assertTrue(byInput.getLast().externalPort().material().equals(lithium),
              "Specifying brine input should infer lithium output");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void automaticFluidInletSelectsEvaporationRecipe(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var nodes = List.of(GraphDefinition.Node.external(1, GraphDefinition.Kind.INPUT, Medium.FLUID, "", 70, 40),
              draftNode(2, GraphDefinition.Kind.MACHINE, GraphDefinition.Machine.EVAPORATING),
              GraphDefinition.Node.external(3, GraphDefinition.Kind.OUTPUT, Medium.FLUID, "", 210, 40));
        var links = List.of(new GraphDefinition.Link(1, 2), new GraphDefinition.Link(2, 3));
        var level = helper.getLevel();
        var graph = GraphDraft.compile(level, "Automatic evaporation", nodes, links, GraphDefinition.EMPTY.energyFaces(), Set.of(1, 3), Set.of());
        line.replaceGraph(graph);
        helper.assertTrue(line.graph.nodes.get(2).towers().assemble(3, 1, null).equals("mcpl.ok.assembled"),
              "Could not assemble evaporation tower");
        var inlet = line.fluidPort(graph.nodes().getFirst().side().getDirection(line.facing()));
        var outlet = line.fluidPort(graph.nodes().getLast().side().getDirection(line.facing()));
        var brine = material(GraphMaterial.Medium.FLUID, "mekanism:brine");
        var waterStack = new FluidStack(Fluids.WATER, 10_000);
        var brineStack = new FluidStack(brine.fluid(), 10_000);
        var alternate = graph.nodes().getFirst().externalPort().material().equals(brine) ? waterStack : brineStack;
        var result = alternate.is(brine.fluid()) ? material(GraphMaterial.Medium.FLUID, "mekanism:lithium") : brine;
        var simulate = net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.SIMULATE;
        var execute = net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE;
        helper.assertTrue(graph.automaticInputs().equals(Set.of(1)) && graph.automaticPort(3)
              && inlet.isFluidValid(0, alternate) && inlet.fill(alternate, simulate) == 10_000
              && line.graph.definition.equals(graph) && inlet.getFluidInTank(0).isEmpty(), "Fluid simulation must not change the graph");
        helper.assertTrue(inlet.fill(new FluidStack(Fluids.LAVA, 1), execute) == 0, "A tower must reject a fluid with no recipe");
        helper.assertTrue(inlet.fill(alternate, execute) == 10_000 && inlet.getFluidInTank(0).is(alternate.getFluid())
              && line.graph.definition.nodes().getLast().externalPort().material().equals(result), "Actual feed must resolve the tower and outlet");
        var other = alternate.is(brine.fluid()) ? waterStack : brineStack;
        helper.assertTrue(!inlet.isFluidValid(0, other) && inlet.fill(other, execute) == 0, "Stocked input must block a fluid change");
        var inventory = helper.makeMockPlayer(GameType.SURVIVAL).getInventory();
        inventory.setItem(0, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_BLOCK.asItem(), 33));
        inventory.setItem(1, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_CONTROLLER.asItem()));
        inventory.setItem(2, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_VALVE.asItem(), 2));
        var towers = line.graph.nodes.get(2).towers();
        helper.assertTrue(towers.assemble(3, 1, ItemPlan.backpack(inventory)).equals("mcpl.ok.assembled"), "Could not assemble automatic tower");
        var hot = firstTower(towers);
        hot.setTemperature(3_000);
        for (int tick = 0; tick < 8; tick++) line.graph.tick(line, level);
        helper.assertTrue(outlet.drain(1000, execute).is(result.fluid()), "Cached fluid outlet must extract the inferred product");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void automaticFluidInletRetunesBothMachineBranches(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var nodes = List.of(GraphDefinition.Node.external(1, GraphDefinition.Kind.INPUT, Medium.FLUID, "", 10, 40),
              draftNode(2, GraphDefinition.Kind.MACHINE, GraphDefinition.Machine.EVAPORATING),
              GraphDefinition.Node.external(3, GraphDefinition.Kind.OUTPUT, Medium.FLUID, "", 210, 40),
              draftNode(4, GraphDefinition.Kind.MACHINE, GraphDefinition.Machine.SEPARATING),
              GraphDefinition.Node.external(5, GraphDefinition.Kind.OUTPUT, Medium.CHEMICAL, "", 210, 75));
        var links = List.of(new GraphDefinition.Link(1, 2), new GraphDefinition.Link(2, 3),
              new GraphDefinition.Link(1, 4), new GraphDefinition.Link(4, 5));
        var graph = GraphDraft.compile(helper.getLevel(), "Shared fluid inlet", nodes, links,
              GraphDefinition.EMPTY.energyFaces(), Set.of(1, 3, 5), Set.of());
        var known = GraphDraft.knownMaterials(graph.nodes(), links, graph.inferredPorts());
        helper.assertTrue(known.values().stream().allMatch(java.util.Map::isEmpty),
              "Draft materials must remain unresolved across both branches of an automatic inlet");
        line.replaceGraph(graph);
        var brine = material(Medium.FLUID, "mekanism:brine");
        helper.assertTrue(line.graph.nodes.get(2).towers().assemble(3, 1, null).equals("mcpl.ok.assembled"),
              "Could not assemble evaporation tower on the branch");
        installMachine(helper, line, 4);
        var inletNode = graph.nodes().getFirst();
        var inlet = line.fluidPort(inletNode.side().getDirection(line.facing()));
        helper.assertTrue(!inletNode.externalPort().material().known() && inlet.getFluidInTank(0).isEmpty(),
              "The dry inlet must expose only its fluid type");
        var execute = net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE;
        helper.assertTrue(inlet.fill(new FluidStack(Fluids.WATER, 1000), execute) == 1000, "Both branches should accept water");
        var resolved = line.graph.definition;
        var water = material(Medium.FLUID, "minecraft:water");
        helper.assertTrue(resolved.nodes().get(1).port(GraphDefinition.IN).material().equals(water)
              && resolved.nodes().get(3).port(GraphDefinition.IN).material().equals(water)
              && resolved.nodes().get(2).externalPort().material().equals(brine)
              && resolved.nodes().get(4).externalPort().material().equals(material(Medium.CHEMICAL, "mekanism:hydrogen")),
              "Water must retune both branches and their outlets without keeping the representative recipe");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void draftRotaryMaterialsRequireAnInputOrExplicitRecipe(GameTestHelper helper) {
        for (var mode : RotaryMode.values()) {
            var rotary = draftNode(1, GraphDefinition.Kind.MACHINE, GraphDefinition.Machine.ROTARY).withRotaryMode(mode);
            var outlet = GraphDefinition.Node.external(2, GraphDefinition.Kind.OUTPUT, mode.outputMedium, "", 140, 40);
            var links = List.of(new GraphDefinition.Link(1, mode.output, 2, GraphDefinition.IN));
            var graph = GraphDraft.compile(helper.getLevel(), "Unfed rotary", List.of(rotary, outlet), links,
                  GraphDefinition.EMPTY.energyFaces(), Set.of(2), Set.of());
            var known = GraphDraft.knownMaterials(graph.nodes(), links, graph.inferredPorts());
            helper.assertTrue(!graph.nodes().getFirst().ports().isEmpty() && known.get(1).isEmpty() && known.get(2).isEmpty(),
                  "An unfed rotary must have a port layout without claiming a concrete material or supplying downstream labels");
            var ethene = GraphRecipes.choices(helper.getLevel(), GraphDefinition.Machine.ROTARY).stream()
                  .filter(choice -> choice.id().equals("mekanism:rotary/ethene") && choice.ports().getFirst().id().equals(mode.input))
                  .findFirst().orElseThrow();
            var bound = rotary.withPorts(ethene.ports(), "").withRecipe(ethene.id());
            var resolved = GraphDraft.compile(helper.getLevel(), "Bound rotary", List.of(bound, outlet), links,
                  GraphDefinition.EMPTY.energyFaces(), Set.of(2), Set.of());
            known = GraphDraft.knownMaterials(resolved.nodes(), links, resolved.inferredPorts());
            helper.assertTrue(known.get(1).keySet().equals(Set.of(mode.input, mode.output))
                  && known.get(2).get(GraphDefinition.IN).equals(ethene.ports().getLast().material()),
                  "The explicitly bound direction must expose the actual product to its outlet");
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void onlyFedPortsShowMaterialsAcrossAllMachineTypes(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var level = helper.getLevel();
        var inventory = helper.makeMockPlayer(GameType.SURVIVAL).getInventory();
        var menu = LineTestFixtures.openMenu(line, inventory.player);
        for (var type : GraphDefinition.Machine.values()) {
            var choices = GraphRecipes.choices(level, type);
            verifyMachinePortLabels(helper, line, menu, draftNode(1, GraphDefinition.Kind.MACHINE, type), choices);
            if (type == GraphDefinition.Machine.ROTARY) {
                verifyMachinePortLabels(helper, line, menu,
                      draftNode(1, GraphDefinition.Kind.MACHINE, type).withRotaryMode(RotaryMode.CONDENSING), choices);
            }
        }
        helper.succeed();
    }

    private static void verifyMachinePortLabels(GameTestHelper helper, LineBlockEntity line, LineMenu menu,
          GraphDefinition.Node machine, List<GraphRecipes.Choice> choices) {
        var choice = choices.stream().filter(candidate -> candidate.ports().stream()
              .anyMatch(port -> port.id().equals(machine.processingInput()))
              && GraphRecipes.operationIdentity(helper.getLevel(), machine.withPorts(candidate.ports(), "").withRecipe(candidate.id())) != null)
              .findFirst().orElseThrow();
        var configured = machine.withPorts(choice.ports(), "");
        var nodes = new java.util.ArrayList<>(List.of(configured));
        var links = new java.util.ArrayList<GraphDefinition.Link>();
        var automatic = new java.util.HashSet<Integer>();
        var inputs = configured.ports().stream().filter(GraphDefinition.Port::input).toList();
        for (var input : inputs) {
            int id = nodes.size() + 1;
            nodes.add(external(id, true, input.material(), RelativeSide.values()[id - 2].getSerializedName(), 10, 30 + 30 * id));
            links.add(new GraphDefinition.Link(id, GraphDefinition.OUT, machine.id(), input.id()));
            automatic.add(id);
        }
        var output = configured.ports().stream().filter(port -> !port.input()).findFirst().orElseThrow();
        int outlet = nodes.size() + 1;
        nodes.add(external(outlet, false, output.material(), RelativeSide.values()[outlet - 2].getSerializedName(), 225, 40));
        links.add(new GraphDefinition.Link(machine.id(), output.id(), outlet, GraphDefinition.IN));
        automatic.add(outlet);
        String name = machine.machine().name();
        line.replaceGraph(new GraphDefinition(name, nodes, links, GraphDefinition.EMPTY.energyFaces(), automatic));
        var state = buildView(menu).getCompound("graph_nodes");
        helper.assertTrue(state.getCompound("1").getInt("pending_materials") == (1 << configured.ports().size()) - 1
              && state.getCompound(Integer.toString(outlet)).getInt("pending_materials") == 1,
              name + " must hide all sample ports before feeding");
        int known = 0;
        for (int i = 0; i < inputs.size(); i++) {
            line.graph.nodes.get(i + 2).output().restore(1);
            known |= 1 << configured.ports().indexOf(inputs.get(i));
            boolean complete = i == inputs.size() - 1;
            int pending = complete ? 0 : ((1 << configured.ports().size()) - 1) & ~known;
            state = buildView(menu).getCompound("graph_nodes");
            helper.assertTrue(state.getCompound("1").getInt("pending_materials") == pending
                  && state.getCompound(Integer.toString(outlet)).getInt("pending_materials") == (complete ? 0 : 1),
                  name + " exposed an unfed input or hid a known material after feeding " + inputs.get(i).id());
        }
        for (int i = 0; i < inputs.size(); i++) line.graph.nodes.get(i + 2).output().extract(1, false);
    }

    @GameTest(template = "internal_test")
    public static void automaticChemicalInletSwitchesWasherSlurry(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var level = helper.getLevel();
        var water = material(GraphMaterial.Medium.FLUID, "minecraft:water");
        var nodes = List.of(GraphDefinition.Node.external(1, GraphDefinition.Kind.INPUT, Medium.CHEMICAL, "", 70, 40), external(2, true, water, "back", 10, 100),
              draftNode(3, GraphDefinition.Kind.MACHINE, GraphDefinition.Machine.WASHING),
              GraphDefinition.Node.external(4, GraphDefinition.Kind.OUTPUT, Medium.CHEMICAL, "", 280, 40));
        var links = List.of(new GraphDefinition.Link(1, 3), new GraphDefinition.Link(2, GraphDefinition.OUT, 3, GraphRecipes.SECOND_IN),
              new GraphDefinition.Link(3, 4));
        var graph = GraphDraft.compile(level, "Automatic washing", nodes, links, GraphDefinition.EMPTY.energyFaces(), Set.of(1, 4), Set.of());
        line.replaceGraph(graph);
        var inlet = line.chemicalPort(graph.nodes().getFirst().side().getDirection(line.facing()));
        var outlet = line.chemicalPort(graph.nodes().getLast().side().getDirection(line.facing()));
        helper.assertTrue(!graph.nodes().getFirst().externalPort().material().known(), "The chemical inlet picked a sample slurry");
        String metal = "copper";
        var dirty = material(GraphMaterial.Medium.CHEMICAL, "mekanism:dirty_" + metal);
        var clean = material(GraphMaterial.Medium.CHEMICAL, "mekanism:clean_" + metal);
        var feed = new mekanism.api.chemical.ChemicalStack(dirty.chemical(), 20);
        var waste = new mekanism.api.chemical.ChemicalStack(MekanismChemicals.SPENT_NUCLEAR_WASTE, 10);
        var washer = line.graph.nodes.get(3).devices();
        helper.assertTrue(washer.installShared(new ItemStack(Type.WASHER.item()), 1, Type.WASHER).equals("mcpl.ok.installed"),
              "Could not install automatic washer");
        helper.assertTrue(graph.automaticInputs().equals(Set.of(1)) && graph.automaticPort(4)
              && inlet.isValid(0, feed) && inlet.insertChemical(0, feed, Action.SIMULATE).isEmpty()
              && line.graph.definition.equals(graph) && inlet.getChemicalInTank(0).isEmpty(), "Chemical simulation must not change the graph");
        helper.assertTrue(!inlet.isValid(0, waste) && inlet.insertChemical(0, waste, Action.EXECUTE).getAmount() == 10,
              "Automatic inference must reject spent nuclear waste");
        helper.assertTrue(inlet.insertChemical(0, feed, Action.EXECUTE).isEmpty() && inlet.getChemicalInTank(0).is(dirty.chemical())
              && line.graph.nodes.get(3).devices() == washer, "Chemical insertion must change the slurry without replacing the installed device");
        line.fluidPort(RelativeSide.BACK.getDirection(line.facing())).fill(new FluidStack(Fluids.WATER, 10_000),
              net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE);
        line.battery.add(line.battery.capacity(), false);
        for (int tick = 0; tick < 30; tick++) line.graph.tick(line, level);
        helper.assertTrue(outlet.extractChemical(0, 20, Action.EXECUTE).is(clean.chemical()), "Cached chemical outlet must extract the inferred slurry");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void detachedBrineOutletDoesNotBlockSeparatorPreview(GameTestHelper helper) {
        var water = new GraphMaterial(GraphMaterial.Medium.FLUID, ResourceLocation.parse("minecraft:water"));
        var brine = new GraphMaterial(GraphMaterial.Medium.FLUID, ResourceLocation.parse("mekanism:brine"));
        var sodium = new GraphMaterial(GraphMaterial.Medium.CHEMICAL, ResourceLocation.parse("mekanism:sodium"));
        var chlorine = new GraphMaterial(GraphMaterial.Medium.CHEMICAL, ResourceLocation.parse("mekanism:chlorine"));
        var nodes = List.of(external(1, true, water, "left", 10, 40),
              draftNode(2, GraphDefinition.Kind.MACHINE, GraphDefinition.Machine.EVAPORATING),
              external(3, false, brine, "right", 200, 40),
              draftNode(4, GraphDefinition.Kind.MACHINE, GraphDefinition.Machine.SEPARATING));
        var wires = List.of(new GraphDefinition.Link(1, 2), new GraphDefinition.Link(2, 4));
        var inferred = java.util.Set.of(3);
        var reconsider = java.util.Set.of(2, 3, 4);
        var level = helper.getLevel();
        var preview = GraphDraft.preview(level, nodes, wires, inferred, reconsider);
        helper.assertTrue(preview.nodes().get(2).ports().isEmpty(), "A detached inferred outlet must clear its old brine");
        var separator = preview.nodes().getLast();
        helper.assertTrue(separator.port(GraphDefinition.IN).material().equals(brine)
              && separator.port(GraphDefinition.OUT).material().equals(sodium)
              && separator.port(GraphRecipes.SECONDARY).material().equals(chlorine),
              "The connected separator must resolve brine, sodium and chlorine independently");
        expectDraftProblem(helper, preview.nodes(), wires, "mcpl.graph.draft_unconnected_port");
        var connected = List.of(wires.getFirst(), wires.getLast(), new GraphDefinition.Link(2, 3));
        var graph = GraphDraft.compile(level, "Brine processing", preview.nodes(), connected, GraphDefinition.EMPTY.energyFaces(),
              inferred, reconsider);
        helper.assertTrue(graph.nodes().get(2).externalPort().material().equals(brine) && graph.inferredPorts().contains(3),
              "Reconnecting the cleared outlet should infer brine without fixing the material");
        helper.succeed();
    }

    private static void expectDraftProblem(GameTestHelper helper, List<GraphDefinition.Node> nodes, List<GraphDefinition.Link> links, String key) {
        try {
            GraphDraft.resolve(helper.getLevel(), nodes, links);
            helper.fail("Expected draft resolution to report " + key);
        } catch (GraphDraft.Problem problem) {
            helper.assertTrue(problem.key().equals(key), "Unexpected draft resolution error: " + problem.key());
        }
    }
}
