package cn.mcpl.line;

import cn.mcpl.McplMod;
import cn.mcpl.config.McplConfig;
import cn.mcpl.core.Batch;
import cn.mcpl.core.DeviceGroup;
import cn.mcpl.core.Work;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDefinition.RotaryMode;
import cn.mcpl.graph.GraphDraft;
import cn.mcpl.graph.GraphMaterial;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.graph.LinePort;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.machine.TowerAssembly;
import cn.mcpl.machine.UpgradeTarget;
import cn.mcpl.storage.ChemicalDisposal;
import cn.mcpl.storage.ChemicalStore;
import cn.mcpl.storage.ItemPlan;
import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.serialization.JsonOps;
import io.netty.buffer.Unpooled;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import mekanism.api.Action;
import mekanism.api.RelativeSide;
import mekanism.api.Upgrade;
import mekanism.api.chemical.ChemicalStack;
import mekanism.api.radiation.IRadiationManager;
import mekanism.api.security.SecurityMode;
import mekanism.common.attachments.containers.item.AttachedItems;
import mekanism.common.lib.transmitter.ConnectionType;
import mekanism.common.lib.transmitter.TransmissionType;
import mekanism.common.recipe.MekanismRecipeType;
import mekanism.common.registries.MekanismBlocks;
import mekanism.common.registries.MekanismChemicals;
import mekanism.common.registries.MekanismDataComponents;
import mekanism.common.registries.MekanismItems;
import mekanism.common.tile.factory.TileEntityFactory;
import mekanism.common.tile.base.TileEntityMekanism;
import mekanism.common.tile.prefab.TileEntityElectricMachine;
import mekanism.common.tile.transmitter.TileEntityLogisticalTransporter;
import mekanism.common.tile.transmitter.TileEntityMechanicalPipe;
import mekanism.common.tile.transmitter.TileEntityPressurizedTube;
import mekanism.common.util.ChemicalUtil;
import mekanism.common.util.MekanismUtils;
import mekanism.generators.common.registries.GeneratorsChemicals;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.common.ModConfigSpec;

@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ProductionLineGameTests {
    private static final String RAW_IRON_ENRICHMENT = "mekanism:processing/iron/dust/from_raw_ore";
    private static final ModConfigSpec.IntValue NODE_DEVICES = McplConfig.SPEC.getValues().get(List.of("devices", "maxDevicesPerNode"));
    private static final ModConfigSpec.IntValue CONTROLLER_DEVICES = McplConfig.SPEC.getValues().get(List.of("devices", "maxDevicesPerController"));
    private static final ModConfigSpec.BooleanValue EXPAND_TICK_STORAGE = McplConfig.SPEC.getValues().get(List.of("storage", "expandToTickWork"));
    private ProductionLineGameTests() {}

    private static void placeGraph(GameTestHelper helper, BlockPos position, String blueprint) {
        placeGraph(helper, position, LineBlueprint.builtin(blueprint));
    }

    private static void placeGraph(GameTestHelper helper, BlockPos position, LineBlueprint blueprint) {
        helper.setBlock(position, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(position);
        line.importBlueprint(blueprint);
    }

    private static LineBlueprint enrichmentFixture() {
        var raw = material(Medium.ITEM, "minecraft:raw_iron");
        var dust = material(Medium.ITEM, "mekanism:dust_iron");
        return new LineBlueprint(new GraphDefinition("Iron enrichment", List.of(
              external(1, true, raw, "left", 28, 82),
              graphMachine(2, GraphDefinition.Machine.ENRICHING, RAW_IRON_ENRICHMENT, raw, dust, 126, 82),
              external(3, false, dust, "right", 224, 82)),
              List.of(new GraphDefinition.Link(1, 2), new GraphDefinition.Link(2, 3))));
    }

    @GameTest(template = "internal_test")
    public static void debugCommandFillsOnlyEmptyNodesWhenEnabled(GameTestHelper helper) throws CommandSyntaxException {
        var origin = new BlockPos(1, 1, 1);
        placeGraph(helper, origin, "fusion_fuel");
        LineBlockEntity line = helper.getBlockEntity(origin);
        var level = helper.getLevel();
        var server = level.getServer();
        var player = new ServerPlayer(server, level, new GameProfile(UUID.randomUUID(), "mcpl_debug_test"),
              ClientInformation.createDefault());
        var other = new ServerPlayer(server, level, new GameProfile(UUID.randomUUID(), "mcpl_debug_other"),
              ClientInformation.createDefault());
        var center = line.getBlockPos().getCenter();
        player.setPos(center.x, center.y, center.z);
        var source = player.createCommandSourceStack().withPermission(2).withSuppressedOutput();
        var otherSource = other.createCommandSourceStack().withPermission(2).withSuppressedOutput();
        var commands = server.getCommands().getDispatcher();
        var pos = line.getBlockPos();
        String fill = "mcpl debug fill " + pos.getX() + " " + pos.getY() + " " + pos.getZ();

        try {
            commands.execute("mcpl debug on", source.withPermission(0));
            helper.fail("A player without operator permission enabled debug mode");
        } catch (CommandSyntaxException expected) {
            helper.assertTrue(commands.execute("mcpl debug", source) == 0, "Debug mode must be off initially");
        }
        commands.execute("mcpl debug on", source);
        helper.assertTrue(commands.execute("mcpl debug", otherSource) == 0, "Debug mode leaked to another operator");
        try {
            commands.execute(fill, otherSource);
            helper.fail("An operator with debug mode off installed devices");
        } catch (CommandSyntaxException expected) {
            helper.assertTrue(line.deviceCount() == 0 && line.graph.towerCount() == 0, "Rejected fill changed the controller");
        }
        try {
            commands.execute(fill + " 2 " + (MekDevices.upgradeLimit(Upgrade.SPEED) + 1), source);
            helper.fail("Fill accepted an upgrade above the configured limit");
        } catch (CommandSyntaxException expected) {
            helper.assertTrue(line.deviceCount() == 0, "Invalid upgrade settings installed machines");
        }

        var menu = line.createMenu(1, player.getInventory(), player);
        helper.assertTrue(menu != null, "Could not open controller for the command guard test");
        player.containerMenu = menu;
        try {
            commands.execute(fill, source);
            helper.fail("Fill edited a controller with an open menu");
        } catch (CommandSyntaxException expected) {
            helper.assertTrue(line.deviceCount() == 0, "Fill changed a controller that was in use");
        }
        line.closeMenu(menu);
        var pump = line.graph.nodes.get(2).devices();
        int added = commands.execute(fill + " 2 1 1", source);
        helper.assertTrue(added == 14 && line.deviceCount() == 10 && line.graph.towerCount() == 4,
              "Fill did not populate every D-T machine and tower node");
        helper.assertTrue(pump.allocated(Type.PUMP, Upgrade.SPEED) == 2 && pump.allocated(Type.PUMP, Upgrade.ENERGY) == 2
              && pump.allocated(Type.PUMP, Upgrade.FILTER) == 2, "The pump did not receive speed, energy, and filtration upgrades");
        var tower = line.graph.nodes.get(5).towers().towers.firstEntry().getValue();
        helper.assertTrue(tower.height == TowerAssembly.MAX_HEIGHT && tower.heater != null && tower.power > 0,
              "The debug tower was not built and configured for heating");
        helper.assertTrue(commands.execute(fill + " 4", source) == 0 && pump.count() == 2
              && pump.allocated(Type.PUMP, Upgrade.SPEED) == 2, "A repeat fill modified an equipped node");

        commands.execute("mcpl debug off", source);
        try {
            commands.execute(fill, source);
            helper.fail("Fill remained available after disabling debug mode");
        } catch (CommandSyntaxException expected) {
            helper.succeed();
        }
    }

    @GameTest(template = "internal_test")
    public static void debugMenuChecksServerPermissionAndFillsCurrentController(GameTestHelper helper) throws CommandSyntaxException {
        var origin = new BlockPos(1, 1, 1);
        placeGraph(helper, origin, "fusion_fuel");
        LineBlockEntity line = helper.getBlockEntity(origin);
        var graph = line.graph.definition;
        var nodes = new java.util.ArrayList<>(graph.nodes());
        nodes.add(graphMachine(11, GraphDefinition.Machine.ENRICHING, RAW_IRON_ENRICHMENT,
              material(Medium.ITEM, "minecraft:raw_iron"), material(Medium.ITEM, "mekanism:dust_iron"), 85, 100));
        line.replaceGraph(new GraphDefinition(graph.name(), nodes, graph.links(), graph.energyFaces()));
        var level = helper.getLevel();
        var player = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "mcpl_debug_gui")) {
            @Override protected int getPermissionLevel() { return 2; }
        };
        var center = line.getBlockPos().getCenter();
        player.setPos(center.x, center.y, center.z);
        var menu = line.createMenu(1, player.getInventory(), player);
        helper.assertTrue(menu != null, "Could not open the debug test menu");
        player.containerMenu = menu;
        menu.acceptView(menu.buildView());
        helper.assertTrue(!menu.view().getBoolean("debug_enabled"), "The initial menu exposed debug controls");
        var plain = new LineDebugCommands.Loadout(2, 1, 1);
        menu.applyDebugFill(player, menu.debugFillRequest(plain));
        helper.assertTrue(line.deviceCount() == 0 && line.graph.towerCount() == 0, "The menu filled without debug mode");

        var source = player.createCommandSourceStack().withSuppressedOutput();
        var commands = level.getServer().getCommands().getDispatcher();
        commands.execute("mcpl debug on", source);
        menu.acceptView(menu.buildView());
        helper.assertTrue(menu.view().getBoolean("debug_enabled")
              && menu.view().getInt("debug_speed_limit") == MekDevices.upgradeLimit(Upgrade.SPEED),
              "The menu did not sync debug mode and its upgrade limit");
        var stale = menu.debugFillRequest(plain);
        menu.applyDebugFill(player, new LinePackets.DebugFill(stale.menu(), stale.session(), stale.sequence(), stale.revision() - 1, stale.loadout()));
        helper.assertTrue(line.deviceCount() == 0, "A stale debug request changed the controller");

        int factory = Type.ENRICHER.tierCount() - 1;
        boolean large = Type.SEPARATOR.available(DeviceGroup.LARGE_VARIANT);
        var empoweredSpeed = MekDevices.empoweredSpeed();
        var empoweredEnergy = MekDevices.empoweredEnergy();
        int reinforcedSpeed = empoweredSpeed == null ? 0 : Math.min(2, MekDevices.upgradeLimit(empoweredSpeed));
        int reinforcedEnergy = empoweredEnergy == null ? 0 : Math.min(3, MekDevices.upgradeLimit(empoweredEnergy));
        helper.assertTrue(menu.view().getInt("debug_factory_limit") >= factory && menu.view().getBoolean("debug_large") == large
              && (menu.view().getInt("debug_empowered_speed_limit") > 0) == (empoweredSpeed != null)
              && (menu.view().getInt("debug_empowered_energy_limit") > 0) == (empoweredEnergy != null),
              "The menu did not report the equipment or upgrade options for this profile");
        var unavailable = new LineDebugCommands.Loadout(2, factory, large, 1, 1, menu.view().getInt("debug_empowered_speed_limit") + 1, 0);
        menu.applyDebugFill(player, menu.debugFillRequest(unavailable));
        helper.assertTrue(line.deviceCount() == 0, "An unavailable empowered upgrade changed the controller");

        var request = menu.debugFillRequest(new LineDebugCommands.Loadout(2, factory, large, 1, 1, reinforcedSpeed, reinforcedEnergy));
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), level.registryAccess());
        try {
            LinePackets.DebugFill.CODEC.encode(buffer, request);
            var decoded = LinePackets.DebugFill.CODEC.decode(buffer);
            helper.assertTrue(decoded.equals(request) && !buffer.isReadable(), "The debug packet lost options during encoding");
            menu.applyDebugFill(player, decoded);
        } finally {
            buffer.release();
        }
        var view = menu.buildView();
        var reply = view.getCompound("debug_reply");
        var feedback = ComponentSerialization.CODEC.listOf().parse(NbtOps.INSTANCE, reply.get("messages")).getOrThrow();
        var pump = line.graph.nodes.get(2).devices().groups().iterator().next().spec();
        var enricher = line.graph.nodes.get(11).devices().groups().iterator().next().spec();
        var separator = line.graph.nodes.get(3).devices().groups().iterator().next().spec();
        helper.assertTrue(reply.getInt("sequence") == request.sequence() && feedback.size() == 1
              && line.deviceCount() == 12 && line.graph.towerCount() == 4 && pump.tier() == 0 && pump.filter()
              && enricher.tier() == factory && separator.large() == large && (!large || line.deviceSlotsUsed() >= 18),
              "The menu did not install the requested tier, large device and standard fallback together");
        for (var spec : List.of(pump, enricher, separator)) {
            var type = MekDevices.type(spec.type());
            int expectedSpeed = reinforcedSpeed > 0 && type.supports(spec.tier(), empoweredSpeed) ? reinforcedSpeed : 0;
            int expectedEnergy = reinforcedEnergy > 0 && type.supports(spec.tier(), empoweredEnergy) ? reinforcedEnergy : 0;
            helper.assertTrue(spec.empoweredSpeed() == expectedSpeed && spec.empoweredEnergy() == expectedEnergy
                  && spec.speed() == (expectedSpeed > 0 ? Upgrade.SPEED.getMax() : 1)
                  && spec.energy() == (expectedEnergy > 0 ? Upgrade.ENERGY.getMax() : 1),
                  "The loadout did not apply the native empowered prerequisites on " + type);
        }

        commands.execute("mcpl debug off", source);
        var blocked = menu.debugFillRequest(new LineDebugCommands.Loadout(6, 2, 2));
        menu.applyDebugFill(player, blocked);
        view = menu.buildView();
        reply = view.getCompound("debug_reply");
        feedback = ComponentSerialization.CODEC.listOf().parse(NbtOps.INSTANCE, reply.get("messages")).getOrThrow();
        helper.assertTrue(!view.getBoolean("debug_enabled") && reply.getInt("sequence") == blocked.sequence()
              && feedback.getFirst().getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents message
              && message.getKey().equals("mcpl.debug.required"), "The server accepted a menu request after debug mode was disabled");
        menu.removed(player);
        helper.succeed();
    }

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
        biomassTick(line, helper.getLevel());
        var unrelated = line.graph.nodes.get(4);
        var batch = unrelated.devices().groups().iterator().next().batch;
        helper.assertTrue(batch != null, "The second branch should already be processing");
        var previous = line.graph;
        helper.assertTrue(left.insertItem(0, new ItemStack(Items.GRAVEL), true).isEmpty() && line.graph == previous,
              "A simulated insert should leave all branches untouched");
        helper.assertTrue(left.insertItem(0, new ItemStack(Items.GRAVEL), false).isEmpty()
              && line.graph.nodes.get(5).definition().inputItem().is(Items.SAND)
              && line.graph.nodes.get(6).definition().inputItem().is(Items.SAND), "Both destinations should follow the changed material");
        helper.assertTrue(line.graph.nodes.get(4).machine() == unrelated.machine()
              && unrelated.devices().groups().iterator().next().batch == batch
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
              && GraphDiagnostics.snapshot(restored).getCompound("3").getString("feed_port").equals(GraphDefinition.IN)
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
    public static void transportFeedsInternalMachinesBeforeExportingSurplus(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var preset = LineBlueprint.builtin("fusion_fuel").graph();
        var pump = preset.nodes().get(1);
        var separator = preset.nodes().get(2);
        var nodes = List.of(pump, separator, external(4, false, pump.port(GraphDefinition.OUT).material(), "front", 235, 130));
        var links = List.of(new GraphDefinition.Link(2, 4).withPriority(-1), new GraphDefinition.Link(2, 3));
        line.replaceGraph(new GraphDefinition("Internal priority", nodes, links));
        var graph = line.graph;
        var source = graph.nodes.get(2).output();
        var consumer = graph.nodes.get(3);
        var outlet = graph.nodes.get(4).input();
        installMachine(helper, line, 2);
        installMachine(helper, line, 3);
        long needed = GraphCapacity.estimates(line, consumer).get(GraphDefinition.IN).batchStock;
        helper.assertTrue(needed > 0, "Expected a positive requirement for an electrolyzer batch");
        source.insert(needed + 6, false);
        graph.tick(line, helper.getLevel());
        helper.assertTrue(graph.moved(0) == 6 && graph.moved(1) == needed && source.amount() == 0 && outlet.amount() == 6,
              "An outlet listed first must only receive stock left after the installed consumer has enough for its next batch");

        outlet.insert(outlet.space(), false);
        source.insert(4, false);
        graph.tick(line, helper.getLevel());
        helper.assertTrue(source.amount() == 0 && consumer.input().amount() == needed + 4,
              "A full outlet should leave the internal buffer available for surplus");
        consumer.input().insert(consumer.input().space(), false);
        source.insert(4, false);
        graph.tick(line, helper.getLevel());
        helper.assertTrue(source.amount() == 4 && graph.moved(0) == 0 && graph.moved(1) == 0,
              "Backpressure from both destinations should keep all stock in the source");
        consumer.input().extract(consumer.input().amount(), false);
        outlet.extract(outlet.amount(), false);
        line.replaceGraph(new GraphDefinition("Export priority", nodes, List.of(links.getFirst().withPriority(10), links.getLast())));
        line.graph.tick(line, helper.getLevel());
        helper.assertTrue(line.graph.moved(0) == 4 && line.graph.moved(1) == 0,
              "A higher-priority outlet must be able to take precedence over an internal machine");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void sharedWaterUsesBatchPriorityAndRotatesIntermittentFeeds(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var level = helper.getLevel();
        var preset = LineBlueprint.builtin("hdpe_pellets").graph();
        var separator = preset.nodes().get(2);
        var other = new GraphDefinition.Node(4, separator.kind(), separator.ports(), separator.recipe(), "", 90, 115, separator.machine());
        var nodes = List.of(preset.nodes().getFirst(), separator, other);
        var links = List.of(new GraphDefinition.Link(1, 3), new GraphDefinition.Link(1, 4));
        line.replaceGraph(new GraphDefinition("Water split", nodes, links));
        var first = line.graph.nodes.get(3);
        var second = line.graph.nodes.get(4);
        for (var node : List.of(first, second)) {
            var type = Type.SEPARATOR;
            helper.assertTrue(node.devices().installShared(new ItemStack(type.item(), 2), 2, type).equals("mcpl.ok.installed"),
                  "Could not install both water consumers");
        }
        var inlet = line.graph.nodes.get(1).output();
        helper.assertTrue(line.graph.portTank(1) == inlet && inlet.capacity() == 96_000,
              "The shared water inlet should scale with both consumers");
        for (int i = 0; i < 4; i++) {
            inlet.insert(1, false);
            line.graph.tick(line, level);
            helper.assertTrue(line.graph.moved(i % 2) == 1, "Intermittent inflow should rotate between equal priorities");
            line.graph.tick(line, level);
        }
        helper.assertTrue(first.input().amount() == 2 && second.input().amount() == 2, "The single-unit feeds were not shared evenly");
        first.input().extract(2, false);
        second.input().extract(2, false);
        long batch = GraphCapacity.estimates(line, second).get(GraphDefinition.IN).batchStock;
        line.replaceGraph(new GraphDefinition("Water priority", nodes, List.of(links.getFirst(), links.getLast().withPriority(10))));
        inlet = line.graph.portTank(1);
        inlet.insert(batch + 1, false);
        line.graph.tick(line, level);
        helper.assertTrue(line.graph.moved(0) == 1 && line.graph.moved(1) == batch,
              "A preferred branch must take its batch before the other branch and leave any excess available");
        second.input().insert(second.input().space(), false);
        inlet.insert(batch, false);
        line.graph.tick(line, level);
        helper.assertTrue(line.graph.moved(0) == batch && line.graph.moved(1) == 0, "A full preferred branch must release its share");
        second.input().extract(second.input().amount(), false);
        inlet.insert(batch, false);
        line.graph.tick(line, level);
        helper.assertTrue(line.graph.moved(0) == 0 && line.graph.moved(1) == batch, "The preferred branch never recovered after draining");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void transportSharesNarrowInputAmongActiveSources(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var preset = enrichmentFixture().graph();
        var nodes = new java.util.ArrayList<>(preset.nodes());
        nodes.add(new GraphDefinition.Node(4, GraphDefinition.Kind.INPUT, "", "minecraft:raw_iron", "", "front", 12, 110));
        nodes.add(new GraphDefinition.Node(5, GraphDefinition.Kind.INPUT, "", "minecraft:raw_iron", "", "top", 12, 140));
        var links = List.of(new GraphDefinition.Link(1, 2), new GraphDefinition.Link(5, 2),
              new GraphDefinition.Link(4, 2), new GraphDefinition.Link(2, 3));
        line.replaceGraph(new GraphDefinition("Competing feeds", nodes, links));
        var graph = line.graph;
        var target = graph.nodes.get(2);
        var type = Type.ENRICHER;
        helper.assertTrue(target.devices().installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed"),
              "Could not install the competing-input fixture");
        for (int id : new int[]{1, 4, 5}) graph.nodes.get(id).output().insert(20, false);
        target.input().insert(target.input().capacity(), false);
        long[] totals = new long[3];
        for (int tick = 0; tick < 9; tick++) {
            target.input().extract(1, false);
            graph.tick(line, helper.getLevel());
            for (int link = 0; link < totals.length; link++) totals[link] += graph.moved(link);
        }
        helper.assertTrue(java.util.Arrays.equals(totals, new long[]{3, 3, 3}), "Each active source should win three turns");
        graph.nodes.get(5).output().extract(Long.MAX_VALUE, false);
        java.util.Arrays.fill(totals, 0);
        for (int tick = 0; tick < 6; tick++) {
            target.input().extract(1, false);
            graph.tick(line, helper.getLevel());
            for (int link = 0; link < totals.length; link++) totals[link] += graph.moved(link);
        }
        helper.assertTrue(java.util.Arrays.equals(totals, new long[]{3, 0, 3}), "An empty source must not bias the remaining sources");
        line.replaceGraph(new GraphDefinition("Preferred source", nodes, List.of(links.getFirst(), links.get(1),
              links.get(2).withPriority(10), links.getLast())));
        target.input().extract(1, false);
        line.graph.tick(line, helper.getLevel());
        helper.assertTrue(line.graph.moved(0) == 0 && line.graph.moved(2) == 1, "The preferred source must win the shared input slot");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void transportConservesWaterAcrossCombinedBranches(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var water = material(Medium.FLUID, "minecraft:water");
        var separator = LineBlueprint.builtin("ethene").graph().nodes().get(2);
        var nodes = List.of(external(1, true, water, "left", 10, 40), external(2, true, water, "back", 10, 90),
              separator, new GraphDefinition.Node(4, separator.kind(), separator.ports(), separator.recipe(), "", 160, 90, separator.machine()));
        var links = List.of(new GraphDefinition.Link(1, 3).withPriority(10), new GraphDefinition.Link(2, 3),
              new GraphDefinition.Link(1, 4), new GraphDefinition.Link(2, 4));
        line.replaceGraph(new GraphDefinition("Combined water branches", nodes, links));
        installMachine(helper, line, 3);
        installMachine(helper, line, 4);
        var graph = line.graph;
        var first = graph.nodes.get(1).output();
        var second = graph.nodes.get(2).output();
        var preferred = graph.nodes.get(3).input();
        var other = graph.nodes.get(4).input();
        preferred.insert(preferred.capacity() - 40, false);
        other.insert(other.capacity() - 120, false);
        first.insert(100, false);
        second.insert(60, false);
        graph.tick(line, helper.getLevel());
        helper.assertTrue(graph.moved(0) == 40 && graph.moved(1) == 0 && graph.moved(2) == 60 && graph.moved(3) == 60
              && first.amount() == 0 && second.amount() == 0 && preferred.space() == 0 && other.space() == 0,
              "Full preferred branch did not route remaining water through both equal-priority links");

        first.insert(25, false);
        second.insert(15, false);
        graph.tick(line, helper.getLevel());
        helper.assertTrue(first.amount() == 25 && second.amount() == 15 && graph.moved(2) == 0 && graph.moved(3) == 0,
              "Full outlets consumed or reported water that never moved");
        other.extract(30, false);
        graph.tick(line, helper.getLevel());
        helper.assertTrue(graph.moved(2) == 15 && graph.moved(3) == 15 && first.amount() == 10 && second.amount() == 0 && other.space() == 0,
              "Reopened outlet did not fairly divide the available space");
        helper.succeed();
    }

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
        var oldBatch = group.batch;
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
            for (int tick = 0; tick <= oldBatch.period(); tick++) graph.tick(line, world);
            helper.assertTrue(group.batch == null && node.input().amount() == 7 && graph.portTank(3).amount() == 4,
                  "The removed recipe should finish its reserved batch while new work waits");
            helper.assertTrue(GraphDiagnostics.snapshot(line).getCompound("2").getString("reason").equals("recipe"),
                  "Missing recipe was not visible");
            remaining.add(new net.minecraft.world.item.crafting.RecipeHolder<>(id, replacement));
            manager.replaceRecipes(remaining);
            graph.tick(line, world);
            helper.assertTrue(group.batch != null && node.input().amount() == 5 && node.output().reserved() == 5
                  && graph.portTank(3).amount() == 4, "The fresh batch did not use the new recipe quantities");
        } finally {
            manager.replaceRecipes(recipes);
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void profileFullGraphAndMenu(GameTestHelper helper) {
        withDeviceLimits(64, McplConfig.HARD_CONTROLLER_DEVICE_LIMIT, () -> profileMaximumGraph(helper));
    }

    private static void profileMaximumGraph(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var template = enrichmentFixture().graph();
        var inlet = template.nodes().get(0);
        var machine = template.nodes().get(1);
        var outlet = template.nodes().get(2);
        var nodes = new java.util.ArrayList<GraphDefinition.Node>();
        var links = new java.util.ArrayList<GraphDefinition.Link>();
        for (int port = 0; port < 3; port++) {
            nodes.add(new GraphDefinition.Node(port + 1, inlet.kind(), inlet.ports(), "", RelativeSide.values()[port].getSerializedName(), 8, 40 + port * 32));
            nodes.add(new GraphDefinition.Node(port + 4, outlet.kind(), outlet.ports(), "", RelativeSide.values()[port + 3].getSerializedName(), 248, 40 + port * 32));
        }
        for (int id = 7; id <= GraphDefinition.MAX_NODES; id++) {
            nodes.add(new GraphDefinition.Node(id, machine.kind(), machine.ports(), machine.recipe(), "",
                  60 + (id - 7) % 3 * 62, 36 + (id - 7) / 3 * 29, machine.machine()));
            int priority = (id - 7) % 5 - 2;
            links.add(new GraphDefinition.Link(1 + id % 3, id).withPriority(priority));
            links.add(new GraphDefinition.Link(id, 4 + id % 3));
            if (id < 19) links.add(new GraphDefinition.Link(1 + (id + 1) % 3, id).withPriority(-priority));
        }
        helper.assertTrue(nodes.size() == GraphDefinition.MAX_NODES && links.size() == GraphDefinition.MAX_LINKS, "Fixture does not reach graph limits");
        line.replaceGraph(new GraphDefinition("Full graph profile", nodes, links));
        var type = Type.ENRICHER;
        for (int id = 7; id <= GraphDefinition.MAX_NODES; id++) {
            int nodesLeft = GraphDefinition.MAX_NODES - id + 1;
            int count = Math.ceilDiv(line.deviceSlotsRemaining(), nodesLeft);
            helper.assertTrue(line.graph.nodes.get(id).devices().installShared(new ItemStack(type.item(4), count), count, type)
                  .equals("mcpl.ok.installed"), "Could not install full factory fleet");
        }
        helper.assertTrue(line.deviceCount() == McplConfig.HARD_CONTROLLER_DEVICE_LIMIT, "Fixture does not reach the hard device limit");
        var world = helper.getLevel();
        var player = helper.makeMockPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var menu = new LineMenu(1, player.getInventory(), line);
        var workTimes = new long[200];
        var menuTimes = new long[40];
        int viewBytes = 0;
        int maxDelta = 0;
        long sumDelta = 0;
        var previous = new CompoundTag();
        long products = 0;
        var bytes = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), world.registryAccess());
        try {
            for (int tick = -40; tick < workTimes.length; tick++) {
                for (int port = 1; port <= 3; port++) line.graph.nodes.get(port).output().insert(512, false);
                for (int port = 4; port <= 6; port++) products += line.graph.nodes.get(port).input().extract(512, false);
                line.battery.add(line.battery.capacity(), false);
                long start = System.nanoTime();
                line.graph.tick(line, world);
                if (tick < 0) continue;
                workTimes[tick] = System.nanoTime() - start;
                if (tick % 5 == 0) {
                    start = System.nanoTime();
                    var view = menu.buildView();
                    bytes.clear();
                    var update = LinePackets.View.update(1, previous, view);
                    LinePackets.View.CODEC.encode(bytes, update);
                    menuTimes[tick / 5] = System.nanoTime() - start;
                    if (update.delta()) {
                        maxDelta = Math.max(maxDelta, bytes.readableBytes());
                        sumDelta += bytes.readableBytes();
                    }
                    helper.assertTrue(LinePackets.View.CODEC.decode(bytes).resolve(previous).equals(view), "Menu payload did not round-trip");
                    previous = view;
                    bytes.clear();
                    LinePackets.View.CODEC.encode(bytes, new LinePackets.View(1, false, view));
                    viewBytes = Math.max(viewBytes, bytes.readableBytes());
                }
            }
            helper.assertTrue(maxDelta > 0 && maxDelta < viewBytes, "Active menu still sends the complete graph for small updates");
            var packed = line.packed(world.registryAccess());
            bytes.clear();
            ItemStack.STREAM_CODEC.encode(bytes, packed);
            int packedBytes = bytes.readableBytes();
            var unpacked = ItemStack.STREAM_CODEC.decode(bytes);
            helper.assertTrue(products > 0, "The full fixture did not produce output");
            helper.assertTrue(line.graph.nodes.values().stream().filter(node -> node.devices() != null)
                  .anyMatch(node -> node.devices().groups().stream().anyMatch(group -> group.batch != null)),
                  "The full fixture has no in-progress batch at pack time");
            var packedData = packed.get(DataComponents.CUSTOM_DATA);
            var unpackedData = unpacked.get(DataComponents.CUSTOM_DATA);
            helper.assertTrue(unpacked.is(McplMod.CONTROLLER_ITEM.get()) && unpacked.getCount() == 1
                  && unpackedData != null && unpackedData.copyTag().equals(packedData.copyTag()),
                  "Packed controller state did not round-trip through the inventory stream codec");
            var restoredPos = new BlockPos(3, 1, 1);
            helper.setBlock(restoredPos, McplMod.CONTROLLER.get());
            LineBlockEntity restored = helper.getBlockEntity(restoredPos);
            restored.loadWithComponents(unpackedData.copyTag(), world.registryAccess());
            helper.assertTrue(!restored.frozen() && restored.deviceCount() == McplConfig.HARD_CONTROLLER_DEVICE_LIMIT
                  && restored.graph.save().equals(line.graph.save()), "The maximum-size controller could not be restored");
            java.util.Arrays.sort(workTimes);
            java.util.Arrays.sort(menuTimes);
            com.mojang.logging.LogUtils.getLogger().info(
                  "MCPL full graph profile: outputs={}, tick_p95_us={}, view_p95_us={}, max_view_bytes={}, max_delta_bytes={}, mean_delta_bytes={}, packed_bytes={}",
                  products, workTimes[189] / 1_000, menuTimes[37] / 1_000, viewBytes, maxDelta, sumDelta / (menuTimes.length - 1), packedBytes);
        } finally {
            bytes.release();
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void flowDiagnosticsSeparateProductionDemandTransferAndExtraction(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        placeGraph(helper, pos, enrichmentFixture());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var graph = line.graph;
        var node = graph.nodes.get(2);
        var spec = Type.ENRICHER.spec(0, 0, false, false).withTier(1);
        helper.assertTrue(node.devices().installShared(new ItemStack(Type.ENRICHER.item(1)), 1, Type.ENRICHER)
              .equals("mcpl.ok.installed"), "Could not install diagnostic fixture");
        graph.tick(line, helper.getLevel());
        var view = GraphDiagnostics.snapshot(line);
        var machine = view.getCompound("2");
        long inputRate = Math.round(300.0 * 3 / MekDevices.itemProcessingPeriod(spec));
        long outputRate = Math.round(300.0 * 4 / MekDevices.itemProcessingPeriod(spec));
        helper.assertTrue(machine.getString("reason").equals("input")
              && machine.getCompound("ports").getCompound("input").getLong("nominal") == inputRate
              && machine.getCompound("ports").getCompound("output").getLong("nominal") == outputRate
              && view.getCompound("1").getCompound("ports").getCompound("output").getLong("demand") == inputRate,
              "Nominal production and consumption must remain visible when upstream stock is missing");

        var input = line.itemPort(RelativeSide.LEFT.getDirection(line.facing()));
        helper.assertTrue(input.insertItem(0, new ItemStack(Items.RAW_IRON, 6), false).isEmpty(), "Could not feed the direct inlet");
        graph.tick(line, helper.getLevel());
        helper.assertTrue(graph.moved(0) == 6 && graph.average(0) > 0
              && GraphDiagnostics.snapshot(line).getCompound("2").getString("reason").equals("power"),
              "Actual input transport and insufficient power were not recorded");

        var outlet = graph.portTank(3);
        outlet.insert(outlet.capacity(), false);
        view = GraphDiagnostics.snapshot(line);
        helper.assertTrue(view.getCompound("3").getString("reason").equals("extraction")
              && view.getCompound("3").getLong("extracted") == 0, "A full outlet should ask for external extraction");
        var handler = line.itemPort(RelativeSide.RIGHT.getDirection(line.facing()));
        handler.extractItem(0, 8, true);
        graph.tick(line, helper.getLevel());
        helper.assertTrue(graph.extractionRate(3) == 0, "Simulated extraction affected diagnostics");
        helper.assertTrue(handler.extractItem(0, 8, false).getCount() == 8, "Could not execute outlet extraction");
        graph.tick(line, helper.getLevel());
        helper.assertTrue(graph.extractionRate(3) == 40 && graph.moved(1) == 8,
              "Eight extracted items should contribute 0.40 items/t to the moving average and to the outlet link");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void instantaneousPowerReportsActualDebitsPerNode(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var recipe = enrichmentFixture().graph();
        var evaporation = LineBlueprint.builtin("fusion_fuel").graph().nodes().stream()
              .filter(node -> node.id() == 5).findFirst().orElseThrow();
        var nodes = new java.util.ArrayList<>(recipe.nodes());
        nodes.add(evaporation);
        line.replaceGraph(new GraphDefinition("Power metering", nodes, recipe.links()));
        var graph = line.graph;
        var enrichment = graph.nodes.get(2);
        var model = Type.ENRICHER;
        helper.assertTrue(enrichment.devices().installShared(new ItemStack(model.item()), 1, model).equals("mcpl.ok.installed")
              && enrichment.devices().installShared(new ItemStack(model.item(1)), 1, model).equals("mcpl.ok.installed"),
              "Could not install both enrichment groups");
        enrichment.input().insert(12, false);
        long machineUsage = enrichment.devices().groups().stream()
              .mapToLong(group -> group.channels() * MekDevices.stepCost(model, group.spec())).sum();
        var towers = graph.nodes.get(5).towers();
        var first = new TowerBay.Tower(1, 3, 1_000, 10_000, 10_000);
        var second = new TowerBay.Tower(2, 3, 1_000, 10_000, 10_000);
        towers.towers.put(first.id, first);
        towers.towers.put(second.id, second);
        helper.assertTrue(towers.attach(first.id, new ItemStack(Type.HEATER.item())).equals("mcpl.ok.heater")
              && towers.attach(second.id, new ItemStack(Type.HEATER.item())).equals("mcpl.ok.heater")
              && towers.power(first.id, 1_000).equals("mcpl.ok.power") && towers.power(second.id, 2_000).equals("mcpl.ok.power"),
              "Could not set up both tower heaters");

        var menu = new LineMenu(1, helper.makeMockPlayer(GameType.SURVIVAL).getInventory(), line);
        var previous = menu.buildView();
        line.battery.add(1_000_000, false);
        long before = line.battery.stored();
        graph.tick(line, helper.getLevel());
        var view = menu.buildView();
        var meters = view.getCompound("graph_nodes");
        long heaterUsage = first.supplied + second.supplied;
        helper.assertTrue(heaterUsage == 3_000 && meters.getCompound("5").getLong("energy_used") == heaterUsage
              && meters.getCompound("2").getLong("energy_used") == machineUsage
              && view.getLong("energy_used") == machineUsage + heaterUsage && view.getLong("energy_used") == before - line.battery.stored(),
              "The displayed total must equal actual battery debits grouped by node");
        helper.assertTrue(LinePackets.View.update(1, previous, view).resolve(previous).equals(view),
              "The menu update must synchronize both power readings");

        line.togglePause();
        var paused = menu.buildView();
        helper.assertTrue(paused.getLong("energy_used") == 0 && paused.getCompound("graph_nodes").getCompound("2").getLong("energy_used") == 0,
              "Pausing must immediately clear the displayed draw");
        graph.tick(line, helper.getLevel());
        line.togglePause();
        line.battery.spend(line.battery.stored());
        graph.tick(line, helper.getLevel());
        helper.assertTrue(graph.totalEnergyUsed() == 0 && graph.energyUsed(2) == 0 && graph.energyUsed(5) == 0,
              "Power requests with an empty battery must produce a zero reading");
        helper.succeed();
    }

    @GameTest(template = "internal_test", timeoutTicks = 180)
    public static void automaticEjectionHonorsMediaAndReservesOutletContainers(GameTestHelper helper) {
        var origin = new BlockPos(2, 1, 2);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        var world = helper.getLevel();
        var item = external(1, false, material(Medium.ITEM, "minecraft:iron_ingot"), "front", 90, 48);
        var brine = material(Medium.FLUID, "mekanism:brine");
        var fluid = external(2, false, brine, "left", 90, 90);
        var chemical = external(3, false, material(Medium.CHEMICAL, "mekanism:oxygen"), "right", 90, 130);
        var tower = graphMachine(4, GraphDefinition.Machine.EVAPORATING, "mekanism:evaporating/brine",
              material(Medium.FLUID, "minecraft:water"), brine, 40, 90);
        var template = LineBlueprint.builtin("ethene").graph().nodes().get(2);
        var separator = new GraphDefinition.Node(5, template.kind(), template.ports(), template.recipe(), "", 40, 130, template.machine());
        line.replaceGraph(new GraphDefinition("Active outlets", List.of(item, fluid, chemical, tower, separator), List.of(
              new GraphDefinition.Link(4, 2), new GraphDefinition.Link(5, GraphRecipes.SECONDARY, 3, GraphDefinition.IN))));
        installMachine(helper, line, 5);
        var towers = line.graph.nodes.get(4).towers();
        helper.assertTrue(towers.assemble(3, 1, null).equals("mcpl.ok.assembled"), "Could not assemble the outlet's source tower");
        var product = towers.towers.firstEntry().getValue().output;
        var itemSide = RelativeSide.FRONT.getDirection(line.facing());
        var fluidSide = RelativeSide.LEFT.getDirection(line.facing());
        var chemicalSide = RelativeSide.RIGHT.getDirection(line.facing());
        var itemPos = origin.relative(itemSide);
        var pipePos = origin.relative(fluidSide);
        var tubePos = origin.relative(chemicalSide);
        helper.setBlock(itemPos, Blocks.CHEST);
        helper.setBlock(pipePos, MekanismBlocks.BASIC_MECHANICAL_PIPE.get());
        helper.setBlock(tubePos, MekanismBlocks.BASIC_PRESSURIZED_TUBE.get());
        ChestBlockEntity chest = helper.getBlockEntity(itemPos);
        TileEntityMechanicalPipe pipe = helper.getBlockEntity(pipePos);
        TileEntityPressurizedTube tube = helper.getBlockEntity(tubePos);
        for (int slot = 1; slot < chest.getContainerSize(); slot++) chest.setItem(slot, new ItemStack(Items.DIRT, 64));
        chest.setItem(0, new ItemStack(Items.IRON_INGOT, 63));
        var items = line.graph.portTank(1);
        var water = line.graph.portTank(2);
        var oxygen = line.graph.portTank(3);
        items.restore(129);
        product.insert(600, false);
        oxygen.insert(1_234, false);
        int waterSelection = fluid.portSelection(fluid.externalPort());
        helper.assertTrue(LineRecovery.graphContainer(line, waterSelection, 0, new ItemStack(Items.BUCKET), ignored -> {}).isEmpty(),
              "Could not install a collection bucket on the fluid outlet");
        helper.runAfterDelay(5, () -> {
            helper.assertTrue(items.amount() == 129 && water.amount() == 600 && oxygen.amount() == 1_234,
                  "A new controller ejected output with switches off");
            var player = helper.makeMockPlayer(GameType.SURVIVAL);
            var center = line.getBlockPos().getCenter();
            player.setPos(center.x, center.y, center.z);
            var menu = line.createMenu(1, player.getInventory(), player);
            player.containerMenu = menu;
            menu.acceptView(menu.buildView());
            menu.command(player, menu.request(LineMenu.TOGGLE_EJECT, 0, 0, TransmissionType.ITEM.ordinal()));
            helper.assertTrue(menu.buildView().getCompound("auto_eject").getBoolean(TransmissionType.ITEM.getTransmission()),
                  "The side-window toggle did not synchronize");
            menu.removed(player);
            LineBlockEntity.tick(world, line.getBlockPos(), line.getBlockState(), line);
            helper.assertTrue(items.amount() == 128 && chest.getItem(0).getCount() == 64
                  && water.amount() == 600 && oxygen.amount() == 1_234, "Item eject lost rejected items or enabled another medium");
            line.toggleEjector(TransmissionType.CHEMICAL.ordinal());
            line.toggleEjector(TransmissionType.FLUID.ordinal());
            line.togglePause();

            helper.runAfterDelay(5, () -> {
                helper.assertTrue(water.amount() == 600 && oxygen.amount() == 1_234 && items.amount() == 128,
                      "The paused controller ejected output");
                line.togglePause();
                helper.runAfterDelay(5, () -> {
                    helper.assertTrue(water.amount() == 600 && pipe.getTransmitter().getBufferWithFallback().isEmpty()
                          && oxygen.amount() == 0 && tube.getTransmitter().getBufferWithFallback().getAmount() == 1_234,
                          "A waiting bucket lost its water or the normal pressurized tube could not receive oxygen");
                    product.insert(950, false);
                    helper.setBlock(itemPos, MekanismBlocks.ULTIMATE_LOGISTICAL_TRANSPORTER.get());
                    var destination = itemPos.relative(itemSide);
                    helper.setBlock(destination, Blocks.CHEST);
                    ChestBlockEntity receiving = helper.getBlockEntity(destination);
                    helper.succeedWhen(() -> {
                        helper.assertTrue(water.amount() == 0 && pipe.getTransmitter().getBufferWithFallback().getAmount() == 550
                              && line.containerSlots.stack(new TankContainerSlots.Slot(waterSelection, 0)).is(brine.fluid().getBucket()),
                              "The normal mechanical pipe did not receive exactly the water left after filling the bucket");
                        helper.assertTrue(items.amount() == 0 && receiving.countItem(Items.IRON_INGOT) == 128,
                              "The normal logistical transporter did not deliver the active item output");
                        var copy = new BlockPos(2, 1, 4);
                        helper.setBlock(copy, McplMod.CONTROLLER.get());
                        LineBlockEntity restored = helper.getBlockEntity(copy);
                        restored.loadWithComponents(line.packed(world.registryAccess()).get(DataComponents.CUSTOM_DATA).copyTag(), world.registryAccess());
                        helper.assertTrue(!restored.frozen() && restored.ejector.save().equals(line.ejector.save()),
                              "Packing the controller lost its eject settings");
                    });
                });
            });
        });
    }

    @GameTest(template = "internal_test")
    public static void flowDiagnosticsIdentifyTheBlockedByproductAndMissingSunlight(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        placeGraph(helper, pos, "fusion_fuel");
        LineBlockEntity line = helper.getBlockEntity(pos);
        var graph = line.graph;
        var separator = graph.nodes.get(3);
        var activator = graph.nodes.get(8);
        helper.assertTrue(separator.devices().installShared(new ItemStack(Type.SEPARATOR.item()), 1, Type.SEPARATOR)
              .equals("mcpl.ok.installed") && activator.devices().installShared(new ItemStack(Type.ACTIVATOR.item()), 1, Type.ACTIVATOR)
              .equals("mcpl.ok.installed"), "Could not install diagnostic machines");

        var oxygen = separator.tanks().get(GraphRecipes.SECONDARY);
        var outlet = graph.nodes.get(4).input();
        oxygen.insert(oxygen.capacity(), false);
        outlet.insert(outlet.capacity(), false);
        separator.input().insert(100, false);
        activator.input().insert(100, false);
        var world = helper.getLevel();
        long time = world.getDayTime();
        try {
            world.setDayTime(18000);
            world.updateSkyBrightness();
            graph.tick(line, world);
            var view = GraphDiagnostics.snapshot(line);
            var state = view.getCompound("3").getCompound("ports");
            helper.assertTrue(state.getCompound(GraphRecipes.SECONDARY).getBoolean("blocked")
                  && !state.getCompound(GraphDefinition.OUT).getBoolean("blocked"),
                  "The oxygen byproduct was not distinguished from the main product");
            helper.assertTrue(view.getCompound("8").getString("reason").equals("sun")
                  && view.getCompound("8").getCompound("ports").getCompound("output").getLong("nominal") == 0,
                  "Night should explain the inactive solar node and zero current output capacity");
        } finally {
            world.setDayTime(time);
            world.updateSkyBrightness();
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
        menu.acceptView(menu.buildView());
        player.getInventory().setItem(9, cursor.get());
        menu.command(player, menu.request(LineMenu.DASHBOARD_MOVE, 0, 0, 0));
        helper.assertTrue(player.getInventory().getItem(9).isEmpty() && menu.getCarried().isEmpty()
              && line.containerSlots.stack(waterSlot).is(Items.WATER_BUCKET), "The main menu did not quick-install the bucket");
        player.getInventory().setItem(9, new ItemStack(Items.LAVA_BUCKET));
        menu.command(player, menu.request(LineMenu.DASHBOARD_MOVE, 0, 0, 0));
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
            menu.acceptView(menu.buildView());
            player.getInventory().setItem(9, new ItemStack(sink, 2));
            menu.command(player, menu.request(LineMenu.DASHBOARD_MOVE, 0, 0, 0));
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
        node.towers().towers.put(1, new TowerBay.Tower(1, 3, 1_000, 10_000, 10_000));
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
        helper.assertTrue(restoredNode.input().amount() == 1_000 && restoredNode.towers().towers.get(1).input.amount() == 1_000
              && restored.containerSlots.stack(slot).is(Items.BUCKET), "Packed tower feed did not go to its own tank or keep the drained bucket");
        var tower = node.towers().towers.get(1);
        helper.assertTrue(node.towers().attach(tower.id, new ItemStack(Type.HEATER.item())).equals("mcpl.ok.heater")
              && node.towers().power(tower.id, 7_120).equals("mcpl.ok.power"), "Could not prepare a configured heater");
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var center = line.getBlockPos().getCenter();
        player.setPos(center.x, center.y, center.z);
        var menu = line.createMenu(1, player.getInventory(), player);
        player.containerMenu = menu;
        menu.acceptView(menu.buildView());
        int target = LineMenu.GRAPH_TARGET + node.definition().id();
        var backpack = player.getInventory();
        for (int i = 0; i < Inventory.INVENTORY_SIZE; i++) backpack.setItem(i, new ItemStack(Items.DIRT, 64));
        menu.command(player, menu.request(LineMenu.DETACH, target, tower.id, LineMenu.TO_BACKPACK));
        helper.assertTrue(tower.heater != null && tower.power == 7_120 && menu.buildView().getString("result").equals("mcpl.error.backpack"),
              "A full backpack should leave the tower heater and its configuration attached");
        backpack.clearContent();
        menu.command(player, menu.request(LineMenu.GRAPH_CONTAINER, selection, tower.id, LineMenu.TO_BACKPACK));
        helper.assertTrue(menu.getCarried().isEmpty() && line.containerSlots.stack(slot).isEmpty()
              && backpack.countItem(Items.WATER_BUCKET) == 1, "Shift-click should recover the individual tower's supply container");
        menu.command(player, menu.request(LineMenu.DETACH, target, tower.id, LineMenu.TO_BACKPACK));
        helper.assertTrue(menu.getCarried().isEmpty() && tower.heater == null
              && MekDevices.read(backpack.getItem(1)).power() == 7_120, "Shift-click did not recover the configured heater into the backpack");
        menu.command(player, menu.request(LineMenu.NODE_MOVE, target, tower.id, 28));
        helper.assertTrue(tower.heater != null && tower.power == 7_120 && backpack.getItem(1).isEmpty(),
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
        menu.acceptView(menu.buildView());
        menu.setCarried(new ItemStack(Items.BUCKET, 2));
        menu.command(player, menu.request(LineMenu.GRAPH_CONTAINER, water, 0, 0));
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
        menu.command(player, menu.request(LineMenu.GRAPH_CONTAINER, water, 0, LineMenu.TO_BACKPACK));
        helper.assertTrue(line.containerSlots.stack(bucketSlot).is(Items.WATER_BUCKET)
              && menu.buildView().getString("result").equals("mcpl.error.backpack"), "A full backpack should leave the filled output bucket in its slot");
        backpack.clearContent();
        menu.setCarried(new ItemStack(Items.STICK));
        menu.command(player, menu.request(LineMenu.GRAPH_CONTAINER, water, 0, LineMenu.TO_BACKPACK));
        helper.assertTrue(menu.getCarried().is(Items.STICK) && line.containerSlots.stack(bucketSlot).is(Items.WATER_BUCKET),
              "Shift-click with an occupied cursor should not insert or withdraw a container");
        menu.setCarried(ItemStack.EMPTY);
        menu.command(player, menu.request(LineMenu.GRAPH_CONTAINER, water, 0, LineMenu.TO_BACKPACK));
        menu.command(player, menu.request(LineMenu.GRAPH_CONTAINER, chemicalSelection, 0, LineMenu.TO_BACKPACK));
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
        var first = new TowerBay.Tower(1, 3, 1_000, 10_000, Integer.MAX_VALUE);
        var second = new TowerBay.Tower(2, 3, 1_000, 10_000, Integer.MAX_VALUE);
        towers.towers().towers.put(1, first);
        towers.towers().towers.put(2, second);
        first.input.insert(21, false);
        first.output.insert(55, false);
        second.output.insert(80, false);
        var oxygenTank = line.graph.nodes.get(2).input();
        oxygenTank.restore(450);
        var wasteTank = line.graph.nodes.get(3).input();
        wasteTank.restore(99);

        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var center = line.getBlockPos().getCenter();
        player.setPos(center.x, center.y, center.z);
        var menu = line.createMenu(1, player.getInventory(), player);
        player.containerMenu = menu;
        menu.acceptView(menu.buildView());
        int target = towerNode.portSelection(towerNode.port(GraphDefinition.OUT));
        menu.command(player, menu.request(LineMenu.GRAPH_DUMP, target, 1, 55));
        helper.assertTrue(first.output.amount() == 0 && second.output.amount() == 80 && first.input.amount() == 21,
              "Single tower dump affected other tanks");

        var chemistry = menu.request(LineMenu.GRAPH_DUMP, outlet.portSelection(outlet.externalPort()), 0, 450);
        menu.command(player, new LinePackets.Command(chemistry.menu(), chemistry.session(), chemistry.sequence(),
              chemistry.action(), chemistry.target(), chemistry.amount(), chemistry.options(), chemistry.revision() - 1));
        helper.assertTrue(oxygenTank.amount() == 450, "A stale graph revision could dump a chemical outlet");
        menu.command(player, chemistry);
        menu.command(player, menu.request(LineMenu.GRAPH_DUMP, protectedOutlet.portSelection(protectedOutlet.externalPort()), 0, 99));
        helper.assertTrue(oxygenTank.amount() == 0 && wasteTank.amount() == 99 && oxygen.canDump() && !waste.canDump(),
              "Chemical dump or waste protection did not match the UI");

        first.output.insert(1_500_000_000, false);
        second.output.insert(1_500_000_000, false);
        long all = towers.output().amount();
        helper.assertTrue(all > Integer.MAX_VALUE, "The fixture did not exceed the old message limit");
        var request = menu.request(LineMenu.GRAPH_DUMP, target, 0, all);
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
        try {
            LinePackets.Command.CODEC.encode(buf, request);
            var decoded = LinePackets.Command.CODEC.decode(buf);
            helper.assertTrue(decoded.equals(request), "Large dump confirmation did not survive packet encoding");
            menu.command(player, decoded);
        } finally {
            buf.release();
        }
        helper.assertTrue(first.output.amount() == 0 && second.output.amount() == 0 && first.input.amount() == 21 && wasteTank.amount() == 99,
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
        var batch = group.batch;
        helper.assertTrue(batch != null && batch.remaining() == 1 && ethene.amount() == 70 && ethene.reserved() == produced,
              "Reaction did not start with a reserved chemical output");

        line.togglePause();
        var progress = batch.state();
        int selection = reactor.portSelection(reactor.port(GraphRecipes.SECONDARY));
        helper.assertTrue(LineRecovery.graphDump(line, selection, 0, 70).equals("mcpl.ok.dumped"),
              "Could not dump the existing reaction byproduct");
        line.graph.tick(line, helper.getLevel());
        helper.assertTrue(group.batch == batch && batch.state().equals(progress) && ethene.amount() == 0 && ethene.reserved() == produced,
              "Dumping stock changed the paused batch or released its reservation");
        line.togglePause();
        for (int tick = 0; tick <= batch.period(); tick++) line.graph.tick(line, helper.getLevel());
        helper.assertTrue(group.batch == null && ethene.amount() == produced && ethene.reserved() == 0
              && machine.output().amount() == operation.outputs().get(GraphDefinition.OUT),
              "The resumed batch did not settle both of its outputs exactly once");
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
        helper.assertTrue(current.getCompound("mcpl_state").getInt("version") == 12,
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
        long session = menu.buildView().getLong("session");
        String blueprint = LineBlueprint.builtin("fusion_fuel").encode();
        menu.applyGraph(player, new LinePackets.Edit(1, session, restored.graphRevision(), 1, blueprint, Set.of()));
        helper.assertTrue(menu.buildView().getString("result").equals("mcpl.graph.frozen")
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
    public static void controllerMenuOnlyMovesItemsBetweenPlayerSlots(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        placeGraph(helper, pos, enrichmentFixture());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var player = helper.makeMockPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var inventory = player.getInventory();
        var menu = new LineMenu(1, inventory, line);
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

    @GameTest(template = "internal_test", timeoutTicks = 60)
    public static void currentPortsAndTubeExtraction(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var copy = new BlockPos(3, 1, 1);
        placeGraph(helper, origin, "fusion_fuel");
        helper.setBlock(copy, McplMod.CONTROLLER.get().defaultBlockState()
              .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH));
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(copy);
        line.graph.nodes.get(1).output().restore(7_001);
        line.graph.nodes.get(10).input().restore(918);
        line.graph.nodes.get(4).input().restore(459);
        line.togglePause();
        var level = helper.getLevel();
        var packed = line.packed(level.registryAccess());
        McplMod.CONTROLLER.get().setPlacedBy(level, restored.getBlockPos(), restored.getBlockState(), null, packed);
        helper.assertTrue(!restored.frozen() && restored.paused() && restored.graph.nodes.get(1).output().amount() == 7_001,
              "Current controller state did not survive packing");
        var fuelTube = placePullTube(helper, copy.north(), Direction.SOUTH);
        var oxygenTube = placePullTube(helper, copy.below(), Direction.UP);
        helper.succeedWhen(() -> {
            var fuel = fuelTube.getTransmitter().getBufferWithFallback();
            var oxygen = oxygenTube.getTransmitter().getBufferWithFallback();
            helper.assertTrue(fuel.is(GeneratorsChemicals.FUSION_FUEL) && fuel.getAmount() > 0
                  && oxygen.is(MekanismChemicals.OXYGEN) && oxygen.getAmount() > 0,
                  "The Mek tubes must pull the corresponding chemical from each output face");
            helper.assertTrue(fuel.getAmount() + restored.graph.nodes.get(10).input().amount() == 918
                  && oxygen.getAmount() + restored.graph.nodes.get(4).input().amount() == 459,
                  "Chemical extraction did not conserve saved port contents");
        });
    }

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
        var first = line.graph.nodes.get(2).machine();
        var second = line.graph.nodes.get(5).machine();
        var type = Type.ENRICHER;
        var level = helper.getLevel();
        var inlet = line.itemPort(RelativeSide.LEFT.getDirection(line.facing()));
        helper.assertTrue(inlet.insertItem(0, new ItemStack(Items.RAW_IRON, 3), false).getCount() == 3,
              "An empty enrichment node admitted material");
        installMachine(helper, line, 2);
        inlet.insertItem(0, new ItemStack(Items.RAW_IRON, 3), false);
        line.graph.tick(line, level);
        helper.assertTrue(line.graph.portTank(1) == first.input && first.input.amount() == 3 && line.graph.moved(0) == 3,
              "A direct inlet should hold its feed in the enrichment node once a machine supplies capacity");
        helper.assertTrue(second.devices.installShared(new ItemStack(type.item(1)), 1, type).equals("mcpl.ok.installed"),
              "Two enrichment nodes did not accept independent machines");
        line.battery.add(line.deviceCapacity(), false);
        line.itemPort(RelativeSide.TOP.getDirection(line.facing())).insertItem(0, new ItemStack(Items.RAW_IRON, 9), false);
        line.graph.tick(line, level);
        helper.assertTrue(first.output.reserved() == 4 && second.output.reserved() == 12,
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
        helper.assertTrue(restored.graph.nodes.get(2).machine().output.reserved() == 4 && restored.deviceCount() == 2
              && restored.graph.nodes.get(5).machine().output.reserved() == 12, "Machine reservations crossed during restore");
        var active = restored.graph.nodes.get(2).machine();
        restored.replaceGraph(new GraphDefinition("Renamed", nodes, definition.links()));
        helper.assertTrue(restored.graph.nodes.get(2).machine() == active && active.output.reserved() == 4,
              "Renaming the graph replaced a live machine");
        try {
            restored.replaceGraph(GraphDefinition.EMPTY);
            helper.fail("Graph edit discarded installed machines");
        } catch (IllegalArgumentException expected) {
            helper.assertTrue(restored.graph.nodes.get(2).machine() == active, "Rejected edit changed the active graph");
        }
        for (int tick = 0; tick < 220; tick++) restored.graph.tick(restored, level);
        helper.assertTrue(restored.graph.portTank(3).amount() == 4 && restored.graph.portTank(6).amount() == 12,
              "The graph did not deliver each machine's output to its own port");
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
    public static void graphRoutesTypedPortsAndLoadsExplicitBlueprint(GameTestHelper helper) {
        helper.assertTrue(LineBlueprint.examples().stream().noneMatch(example -> example.id().equals("enrichment")),
              "The enrichment fixture must not appear in the built-in blueprint list");
        var position = new BlockPos(1, 1, 1);
        helper.setBlock(position, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(position);
        var enrichment = enrichmentFixture().graph();
        helper.assertTrue(enrichment.links().stream().allMatch(link -> link.fromPort().equals(GraphDefinition.OUT)
              && link.toPort().equals(GraphDefinition.IN)), "The enrichment blueprint must use named ports");
        var preset = LineBlueprint.builtin("fusion_fuel").graph();
        var pump = preset.nodes().get(1);
        var activator = preset.nodes().get(7);
        var heavyWater = pump.port(GraphDefinition.OUT).material();
        var lithium = activator.port(GraphDefinition.IN).material();
        var tritium = activator.port(GraphDefinition.OUT).material();
        var definition = new GraphDefinition("Typed ports", List.of(preset.nodes().getFirst(), pump, activator,
              external(3, false, heavyWater, "right", 162, 40), external(4, true, lithium, "left", 8, 86),
              external(5, false, tritium, "right", 162, 86)), List.of(new GraphDefinition.Link(1, 2), new GraphDefinition.Link(2, 3),
                    new GraphDefinition.Link(4, 8), new GraphDefinition.Link(8, 5)));
        line.replaceGraph(definition);
        installMachine(helper, line, 2);
        installMachine(helper, line, 8);
        var left = RelativeSide.LEFT.getDirection(line.facing());
        var right = RelativeSide.RIGHT.getDirection(line.facing());
        var fluidIn = line.fluidPort(left);
        var chemicalIn = line.chemicalPort(left);
        var fluidAction = net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE;
        helper.assertTrue(fluidIn.fill(new FluidStack(Fluids.WATER, 1_250), fluidAction) == 1_000
              && chemicalIn.insertChemical(0, new ChemicalStack(lithium.chemical(), 40), Action.EXECUTE).isEmpty()
              && line.graph.nodes.get(2).input().amount() == 1_000 && line.graph.nodes.get(8).input().amount() == 40,
              "Two media could not enter the same face");
        line.graph.nodes.get(2).output().insert(1_250, false);
        line.graph.nodes.get(8).output().insert(40, false);
        helper.assertTrue(line.fluidPort(right).drain(2_000, fluidAction).getAmount() == 1_250
              && line.chemicalPort(right).extractChemical(0, 80, Action.EXECUTE).getAmount() == 40,
              "Typed graph did not expose each output to its matching capability");
        try {
            new GraphDefinition("Invalid", definition.nodes(), List.of(new GraphDefinition.Link(1, 8)));
            helper.fail("Cross-medium link was accepted");
        } catch (IllegalArgumentException expected) {
            helper.succeed();
        }
    }

    @GameTest(template = "internal_test")
    public static void sharedChemicalAndItemFaceKeepsInputsAndOutputsSeparate(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var preset = LineBlueprint.builtin("ethene").graph();
        var hydrogen = material(Medium.CHEMICAL, "mekanism:hydrogen");
        var oxygen = material(Medium.CHEMICAL, "mekanism:oxygen");
        var ethylene = material(Medium.CHEMICAL, "mekanism:ethene");
        var nodes = new java.util.ArrayList<>(preset.nodes().stream().map(node -> switch (node.id()) {
            case 2, 6, 7, 8 -> node.withPorts(node.ports(), "left");
            default -> node;
        }).toList());
        nodes.add(external(9, true, hydrogen, "left", 10, 115));
        var links = new java.util.ArrayList<>(preset.links());
        links.add(new GraphDefinition.Link(9, GraphDefinition.OUT, 5, GraphRecipes.SECOND_IN));
        var definition = new GraphDefinition("Shared chemical and item face", nodes, links);
        line.importBlueprint(LineBlueprint.decode(new LineBlueprint(definition).encode()));
        for (int id : List.of(3, 4, 5)) installMachine(helper, line, id);
        var side = RelativeSide.LEFT.getDirection(line.facing());
        var chemicals = line.chemicalPort(side);
        var items = line.itemPort(side);
        helper.assertTrue(chemicals.getChemicalTanks() == 3 && items.getSlots() == 2,
              "The face must enumerate all chemical tanks and both item slots");
        var fuel = new ChemicalStack(hydrogen.chemical(), 120);
        helper.assertTrue(chemicals.isValid(2, fuel) && !chemicals.isValid(0, fuel)
              && chemicals.insertChemical(0, fuel, Action.EXECUTE).getAmount() == 120
              && chemicals.insertChemical(fuel, Action.SIMULATE).isEmpty() && line.graph.portTank(9).amount() == 0
              && chemicals.insertChemical(fuel, Action.EXECUTE).isEmpty() && line.graph.portTank(9).amount() == 120,
              "Hydrogen must enter only its input tank and simulation must leave it unchanged");
        helper.assertTrue(chemicals.extractChemical(2, 120, Action.SIMULATE).isEmpty()
              && chemicals.extractChemical(fuel, Action.EXECUTE).isEmpty(), "Chemical inputs must be inaccessible to extraction");
        line.graph.portTank(6).insert(200, false);
        line.graph.portTank(8).insert(300, false);
        var selected = chemicals.extractChemical(new ChemicalStack(oxygen.chemical(), 100), Action.EXECUTE);
        var untyped = chemicals.extractChemical(500, Action.SIMULATE);
        helper.assertTrue(selected.is(oxygen.chemical()) && selected.getAmount() == 100
              && untyped.is(ethylene.chemical()) && untyped.getAmount() == 200 && line.graph.portTank(6).amount() == 200
              && chemicals.extractChemical(500, Action.EXECUTE).getAmount() == 200
              && chemicals.extractChemical(500, Action.EXECUTE).is(oxygen.chemical()) && line.graph.portTank(9).amount() == 120,
              "Typed extraction and untyped simulation must keep gases separate and skip input tanks");
        var bamboo = new ItemStack(Items.BAMBOO, 12);
        var substrate = material(Medium.ITEM, "mekanism:substrate").item();
        line.graph.portTank(7).insert(13, false);
        helper.assertTrue(items.insertItem(1, bamboo, false).getCount() == 12 && items.insertItem(0, bamboo, false).isEmpty()
              && items.extractItem(0, 64, false).isEmpty() && items.extractItem(1, 64, false).getCount() == 13
              && items.insertItem(1, substrate, false).is(substrate.getItem()) && line.graph.portTank(2).amount() == 12,
              "Item inputs and outputs must be usable on the same face with independent permissions");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void sharedFluidFaceSupportsSameMaterialInBothDirections(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var water = material(Medium.FLUID, "minecraft:water");
        var brine = material(Medium.FLUID, "mekanism:brine");
        var lithium = material(Medium.FLUID, "mekanism:lithium");
        var nodes = List.of(external(1, true, water, "left", 8, 40),
              graphMachine(2, GraphDefinition.Machine.EVAPORATING, "mekanism:evaporating/brine", water, brine, 85, 40),
              external(3, false, brine, "left", 160, 40), external(4, true, brine, "left", 8, 85),
              graphMachine(5, GraphDefinition.Machine.EVAPORATING, "mekanism:evaporating/lithium", brine, lithium, 85, 85),
              external(6, false, lithium, "left", 160, 85));
        var links = List.of(new GraphDefinition.Link(1, 2), new GraphDefinition.Link(2, 3),
              new GraphDefinition.Link(4, 5), new GraphDefinition.Link(5, 6));
        helper.assertTrue(!GraphDefinition.canShareFace(nodes.get(0), true, nodes.get(3), true)
              && !GraphDefinition.canShareFace(nodes.get(0), false, external(7, true, water, "left", 8, 125), false),
              "One face must reject duplicate fixed inlets and multiple automatic inlets of the same medium");
        line.replaceGraph(new GraphDefinition("Shared fluid face", nodes, links, GraphDefinition.EMPTY.energyFaces(), Set.of(4)));
        for (int id : List.of(2, 5)) {
            helper.assertTrue(line.graph.nodes.get(id).towers().assemble(3, 1, null).equals("mcpl.ok.assembled"), "Could not assemble tower");
        }
        var left = RelativeSide.LEFT.getDirection(line.facing());
        var fluids = line.fluidPort(left);
        var simulate = net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.SIMULATE;
        var execute = net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE;
        var feed = new FluidStack(brine.fluid(), 800);
        var waterFeed = new FluidStack(Fluids.WATER, 600);
        helper.assertTrue(fluids.getTanks() == 4 && fluids.isFluidValid(2, feed) && !fluids.isFluidValid(1, feed)
              && fluids.isFluidValid(0, waterFeed) && !fluids.isFluidValid(2, waterFeed)
              && fluids.fill(feed, simulate) == 800 && line.graph.portTank(4).amount() == 0
              && fluids.fill(feed, execute) == 800 && fluids.fill(waterFeed, execute) == 600,
              "Both fluid inputs must accept only their respective materials");
        helper.assertTrue(fluids.drain(feed, execute).isEmpty() && line.graph.portTank(4).amount() == 800,
              "An empty brine outlet must never drain the same fluid from its input");
        line.graph.nodes.get(2).towers().towers.firstEntry().getValue().output.insert(350, false);
        line.graph.nodes.get(5).towers().towers.firstEntry().getValue().output.insert(220, false);
        var selected = fluids.drain(new FluidStack(lithium.fluid(), 100), execute);
        var untyped = fluids.drain(500, simulate);
        helper.assertTrue(selected.getFluid() == lithium.fluid() && selected.getAmount() == 100
              && untyped.getFluid() == brine.fluid() && untyped.getAmount() == 350 && line.graph.portTank(3).amount() == 350,
              "Typed drain and amount-only drain must return the right output without mixing tanks");
        var rebound = nodes.stream().map(node -> node.id() == 6 ? node.withPorts(node.ports(), "top") : node).toList();
        line.replaceGraph(new GraphDefinition("Rebound lithium", rebound, links, GraphDefinition.EMPTY.energyFaces(), Set.of(4)));
        helper.assertTrue(fluids.drain(feed, execute).isEmpty() && fluids.fill(feed, execute) == 0
              && line.fluidPort(left).getTanks() == 3 && line.fluidPort(Direction.UP).drain(500, execute).getAmount() == 120
              && line.graph.portTank(3).amount() == 350 && line.graph.portTank(4).amount() == 800,
              "Rebinding must preserve each tank and invalidate a cached handler");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void graphPowerFacesShareIntakeAndPreserveBindings(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var destination = new BlockPos(3, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        helper.setBlock(destination, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(destination);
        var level = helper.getLevel();
        var cap = Capabilities.EnergyStorage.BLOCK;
        for (var side : Direction.values()) {
            helper.assertTrue(level.getCapability(cap, line.getBlockPos(), side) != null, "Empty controller must accept power on " + side);
        }
        var first = level.getCapability(cap, line.getBlockPos(), Direction.UP);
        var second = level.getCapability(cap, line.getBlockPos(), Direction.DOWN);
        int limit = first.receiveEnergy(Integer.MAX_VALUE, true);
        int accepted = first.receiveEnergy(limit / 2, false);
        helper.assertTrue(limit == first.getMaxEnergyStored() && accepted == limit / 2
              && second.receiveEnergy(Integer.MAX_VALUE, false) == limit - accepted && first.receiveEnergy(1, false) == 0
              && first.getEnergyStored() == second.getEnergyStored(),
              "Power faces must share the available battery capacity");

        var definition = new GraphDefinition("Two power faces", List.of(), List.of(), java.util.Set.of(RelativeSide.TOP, RelativeSide.LEFT));
        line.replaceGraph(definition);
        var left = RelativeSide.LEFT.getDirection(line.facing());
        helper.assertTrue(!first.canReceive() && !second.canReceive()
              && level.getCapability(cap, line.getBlockPos(), left).canReceive()
              && level.getCapability(cap, line.getBlockPos(), Direction.UP).canReceive()
              && level.getCapability(cap, line.getBlockPos(), Direction.DOWN) == null,
              "Rebinding must invalidate stale energy handlers and expose only selected faces");

        var snapshot = line.saveCustomOnly(level.registryAccess());
        restored.loadWithComponents(snapshot, level.registryAccess());
        helper.assertTrue(restored.graph.definition.equals(definition) && restored.battery.stored() == line.battery.stored()
              && LineBlueprint.decode(new LineBlueprint(definition).encode()).graph().equals(definition),
              "The enabled faces and charge must survive save reload and the face selection must survive blueprint export");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void powerIntakeAcceptsMaxFeAcrossFacesEachTick(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        helper.assertTrue(line.battery.setCapacity(Long.MAX_VALUE), "Could not create a battery large enough to test the FE limit");
        var top = line.energyPort(Direction.UP);
        var bottom = line.energyPort(Direction.DOWN);
        int first = Integer.MAX_VALUE / 2 + 1;
        int remaining = Integer.MAX_VALUE - first;
        helper.assertTrue(top.receiveEnergy(Integer.MAX_VALUE, true) == Integer.MAX_VALUE && line.battery.stored() == 0
              && top.receiveEnergy(first, false) == first
              && bottom.receiveEnergy(Integer.MAX_VALUE, true) == remaining
              && bottom.receiveEnergy(Integer.MAX_VALUE, false) == remaining
              && top.receiveEnergy(1, false) == 0, "Power faces must accept a combined int maximum per tick without overflow");
        long stored = line.battery.stored();
        helper.runAfterDelay(1, () -> {
            helper.assertTrue(bottom.receiveEnergy(Integer.MAX_VALUE, false) == Integer.MAX_VALUE
                  && line.battery.stored() > stored, "The intake allowance must renew on the next tick");
            helper.succeed();
        });
    }

    @GameTest(template = "internal_test")
    public static void itemPortsExposeActualBufferCountsAndLimits(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        placeGraph(helper, origin, "ethene");
        LineBlockEntity line = helper.getBlockEntity(origin);
        var back = RelativeSide.BACK.getDirection(line.facing());
        var input = helper.getLevel().getCapability(Capabilities.ItemHandler.BLOCK, line.getBlockPos(), back);
        var bamboo = new ItemStack(Items.BAMBOO, 64);
        var crusher = line.graph.nodes.get(4);
        var stock = crusher.input();
        int base = bamboo.getMaxStackSize();
        helper.assertTrue(input != null && line.graph.portTank(2) == stock && input.getSlotLimit(0) == 0
              && input.insertItem(0, bamboo, false).getCount() == 64 && stock.amount() == 0,
              "An empty crusher node must have no bamboo capacity");
        var type = Type.CRUSHER;
        helper.assertTrue(crusher.devices().installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed")
              && input.insertItem(0, bamboo, false).isEmpty()
              && input.insertItem(0, bamboo.copyWithCount(1), false).getCount() == 1
              && input.getSlotLimit(0) == base,
              "One crusher must accept exactly one native stack of bamboo through the back face");
        helper.assertTrue(crusher.devices().installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed")
              && input.getSlotLimit(0) == 2 * base && input.getStackInSlot(0).getCount() == base,
              "The existing item handler must report newly installed storage without changing the inventory");
        helper.assertTrue(input.insertItem(0, bamboo.copyWithCount(2), false).isEmpty()
              && input.getStackInSlot(0).getCount() == 66 && input.insertItem(0, bamboo, true).getCount() == 2
              && stock.amount() == 66, "A Pipez-style fullness check must see space beyond one stack without mutating stock");
        stock.insert(stock.space() - 2, false);
        helper.assertTrue(input.insertItem(0, bamboo, false).getCount() == 62
              && input.getStackInSlot(0).getCount() == input.getSlotLimit(0)
              && input.insertItem(0, bamboo, false).getCount() == 64 && input.extractItem(0, 64, false).isEmpty(),
              "Insertion must stop exactly at capacity and leave the input non-extractable");

        var output = line.itemPort(RelativeSide.RIGHT.getDirection(line.facing()));
        var reactor = line.graph.nodes.get(5);
        var chamber = Type.REACTION_CHAMBER;
        helper.assertTrue(output != null && output.getSlotLimit(0) == 0
              && reactor.devices().installShared(new ItemStack(chamber.item(), 3), 3, chamber).equals("mcpl.ok.installed"),
              "The empty reaction node must expose no output capacity");
        var substrate = reactor.output();
        substrate.insert(130, false);
        helper.assertTrue(output != null && output.getStackInSlot(0).getCount() == 130 && output.getSlotLimit(0) == substrate.capacity()
              && output.extractItem(0, 130, false).getCount() == 64 && substrate.amount() == 66,
              "Output inspection must see the whole buffer while extraction still returns a legal stack");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void fluidChemicalAndSharedPortCapacityFollowsEquipment(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        placeGraph(helper, origin, "fusion_fuel");
        LineBlockEntity line = helper.getBlockEntity(origin);
        var graph = line.graph;
        var pump = graph.nodes.get(2);
        var separator = graph.nodes.get(3);
        var saltTower = graph.nodes.get(5);
        var water = graph.portTank(1);
        helper.assertTrue(water.capacity() == 0 && water.insert(1, false) == 0 && pump.input().capacity() == 0
              && pump.output().capacity() == 0 && separator.output().capacity() == 0 && saltTower.input().capacity() == 0
              && saltTower.output().capacity() == 0, "An empty blueprint must not offer fluid or chemical storage");
        helper.assertTrue(pump.devices().installShared(new ItemStack(Type.PUMP.item(), 2), 2, Type.PUMP).equals("mcpl.ok.installed")
              && water.capacity() == 2_000 && pump.output().capacity() == 20_000,
              "A shared inlet must gain exactly the connected pump capacity");
        helper.assertTrue(saltTower.towers().assemble(3, 1, null).equals("mcpl.ok.assembled")
              && water.capacity() == pump.input().capacity() + saltTower.input().capacity()
              && saltTower.output().capacity() == saltTower.towers().towers.firstEntry().getValue().output.capacity(),
              "The assembled tower must contribute its storage to the shared water inlet");
        pump.output().insert(17, false);
        graph.tick(line, helper.getLevel());
        helper.assertTrue(pump.output().amount() == 17 && separator.input().amount() == 0,
              "Output must stay in the producing node while its downstream machine is absent");
        helper.assertTrue(separator.devices().installShared(new ItemStack(Type.SEPARATOR.item()), 1, Type.SEPARATOR).equals("mcpl.ok.installed")
              && separator.output().capacity() == 2_400, "The separator must contribute chemical storage only after installation");
        graph.tick(line, helper.getLevel());
        helper.assertTrue(pump.output().amount() == 0 && separator.input().amount() == 17,
              "Installing the downstream machine must resume transport without losing stock");
        helper.assertTrue(pump.devices().forceStack(Type.PUMP, 0, 2, stack -> {}).equals("mcpl.ok.force_removed")
              && pump.input().capacity() == 0 && pump.output().capacity() == 0 && water.capacity() == saltTower.input().capacity(),
              "Removing the last pump must remove its share of the inlet capacity");
        helper.succeed();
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
    public static void graphSharesItemFacesAndRoutesWithMekTransporter(GameTestHelper helper) {
        var origin = new BlockPos(2, 1, 2);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        var iron = material(GraphMaterial.Medium.ITEM, "minecraft:raw_iron");
        var cobble = material(Medium.ITEM, "minecraft:cobblestone");
        var dust = material(Medium.ITEM, "mekanism:dust_iron");
        var gravel = material(Medium.ITEM, "minecraft:gravel");
        var nodes = List.of(external(1, true, iron, "left", 10, 30), external(2, true, cobble, "left", 10, 60),
              external(3, false, dust, "right", 200, 30), external(4, false, gravel, "right", 200, 60),
              graphMachine(5, GraphDefinition.Machine.ENRICHING, RAW_IRON_ENRICHMENT, iron, dust, 100, 30),
              graphMachine(6, GraphDefinition.Machine.CRUSHING, "mekanism:crushing/cobblestone_to_gravel", cobble, gravel, 100, 60));
        var links = List.of(new GraphDefinition.Link(1, 5), new GraphDefinition.Link(5, 3),
              new GraphDefinition.Link(2, 6), new GraphDefinition.Link(6, 4));
        line.replaceGraph(new GraphDefinition("Shared faces", nodes, links));
        installMachine(helper, line, 5);
        installMachine(helper, line, 6);
        var left = RelativeSide.LEFT.getDirection(line.facing());
        var right = RelativeSide.RIGHT.getDirection(line.facing());
        var level = helper.getLevel();
        var input = level.getCapability(Capabilities.ItemHandler.BLOCK, line.getBlockPos(), left);
        var output = level.getCapability(Capabilities.ItemHandler.BLOCK, line.getBlockPos(), right);
        helper.assertTrue(input != null && input.getSlots() == 2 && output != null && output.getSlots() == 2,
              "Both ports must be exposed on each shared face");
        var rawIron = new ItemStack(Items.RAW_IRON, 4);
        var stone = new ItemStack(Items.COBBLESTONE, 3);
        helper.assertTrue(input.insertItem(0, stone, false).getCount() == 3 && input.insertItem(1, rawIron, false).getCount() == 4
              && output.insertItem(0, rawIron, false).getCount() == 4 && input.insertItem(0, rawIron, true).isEmpty()
              && input.getStackInSlot(0).isEmpty(), "Shared slots accepted the wrong item or mutated during simulation");
        helper.assertTrue(input.insertItem(0, rawIron, false).isEmpty() && input.insertItem(1, stone, false).isEmpty()
              && input.extractItem(0, 4, false).isEmpty() && line.graph.nodes.get(5).input().amount() == 4
              && line.graph.nodes.get(6).input().amount() == 3, "Each input must accept only its own material");
        line.graph.nodes.get(5).output().insert(4, false);
        line.graph.nodes.get(6).output().insert(3, false);
        helper.assertTrue(output.extractItem(0, 64, true).getCount() == 4 && output.extractItem(1, 64, true).getCount() == 3,
              "Graph routing must preserve each material in its own output slot");

        var moved = new java.util.ArrayList<>(nodes);
        moved.set(1, external(2, true, cobble, "top", 10, 60));
        line.replaceGraph(new GraphDefinition("Moved cobblestone input", moved, links));
        var reboundOutput = level.getCapability(Capabilities.ItemHandler.BLOCK, line.getBlockPos(), right);
        var topInput = level.getCapability(Capabilities.ItemHandler.BLOCK, line.getBlockPos(), Direction.UP);
        helper.assertTrue(output.extractItem(0, 64, false).isEmpty() && input.insertItem(1, stone, false).getCount() == 3
              && reboundOutput != null && reboundOutput.getStackInSlot(0).getCount() == 4
              && reboundOutput.getStackInSlot(1).getCount() == 3 && topInput != null && topInput.isItemValid(0, stone),
              "Rebinding must preserve storage and invalidate old item handlers");
        try {
            new GraphDefinition("Conflicting face", List.of(nodes.getFirst(), external(5, true, iron, "left", 200, 20)), List.of());
            helper.fail("Duplicate same-direction items cannot share an item face");
        } catch (IllegalArgumentException expected) {
            helper.assertTrue(expected.getMessage().contains("Conflicting ITEM ports"), "Conflict failed for the wrong reason");
        }
        var pipePos = origin.relative(right);
        var chestPos = pipePos.relative(right);
        helper.setBlock(pipePos, MekanismBlocks.ULTIMATE_LOGISTICAL_TRANSPORTER.get());
        helper.setBlock(chestPos, Blocks.CHEST);
        TileEntityLogisticalTransporter pipe = helper.getBlockEntity(pipePos);
        ChestBlockEntity chest = helper.getBlockEntity(chestPos);
        pipe.getTransmitter().setConnectionTypeRaw(right.getOpposite(), ConnectionType.PULL);
        helper.succeedWhen(() -> helper.assertTrue(chest.countItem(dust.item().getItem()) == 4 && chest.countItem(Items.GRAVEL) == 3,
              "One Mekanism transporter must extract both materials from the shared output"));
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
        var hot = upper.towers().towers.firstEntry().getValue();
        hot.heat = hot.heatCapacity * 3_000;
        graph.nodes.get(1).output().insert(100_000, false);
        var level = helper.getLevel();
        graph.tick(line, level);
        graph.tick(line, level);
        long held = upper.output().amount();
        helper.assertTrue(held > 0 && hot.output.amount() == held && upper.output().capacity() == hot.output.capacity()
              && lower.input().amount() == 0 && graph.moved(1) == 0,
              "Brine must stay in the producing tower while the next tower is missing");

        helper.assertTrue(lower.towers().assemble(3, 1, ItemPlan.backpack(inventory)).equals("mcpl.ok.assembled"), "Could not assemble downstream tower");
        var cold = lower.towers().towers.firstEntry().getValue();
        cold.heat = cold.heatCapacity * 295;
        graph.tick(line, level);
        helper.assertTrue(graph.moved(1) == held && lower.input().amount() == held,
              "Assembling the destination must allow the stored brine to transfer without losing it");
        lower.input().insert(lower.input().space(), false);
        held = upper.output().amount();
        graph.tick(line, level);
        helper.assertTrue(cold.input.amount() == cold.input.capacity() && lower.input().insert(1, true) == 0
              && graph.moved(1) == 0 && upper.output().amount() > held && hot.output.amount() == upper.output().amount(),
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
            var tower = new TowerBay.Tower(id, 3, 1_000, 50_000, 50_000);
            tower.heat = tower.heatCapacity * 295;
            tower.output.insert(50_000, false);
            source.towers().towers.put(id, tower);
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
        helper.assertTrue(source.input().amount() == 90_000 && source.input().space() == 10_000 && source.towers().towers.values().stream()
              .allMatch(tower -> tower.input.amount() == 45_000), "Both towers must receive their share of the full feed batch");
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
        var first = new TowerBay.Tower(1, 3, 1_000, 10_000, 10_000);
        var second = new TowerBay.Tower(2, 3, 1_000, 10_000, 10_000);
        node.towers().towers.put(1, first);
        node.towers().towers.put(2, second);
        var fluidIn = line.fluidPort(RelativeSide.LEFT.getDirection(line.facing()));
        var fluidOut = line.fluidPort(RelativeSide.RIGHT.getDirection(line.facing()));
        var execute = net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE;
        var simulate = net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.SIMULATE;
        var feed = new FluidStack(Fluids.WATER, 15_000);
        helper.assertTrue(fluidIn.getTankCapacity(0) == 20_000 && fluidIn.fill(feed, simulate) == 15_000
              && node.input().amount() == 0 && fluidIn.fill(feed, execute) == 15_000 && node.input().amount() == 15_000,
              "A direct fluid port must follow the live capacity and simulate without mutating the machine");
        first.output.insert(1_500, false);
        second.output.insert(2_500, false);
        second.input.insert(3_000, false);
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
        var menu = new LineMenu(1, helper.makeMockPlayer(GameType.SURVIVAL).getInventory(), restored);
        var view = menu.buildView().getCompound("graph_nodes");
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
    public static void graphMachineBuffersScaleWithInstalledDevices(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        line.importBlueprint(LineBlueprint.builtin("fusion_fuel"));
        var graph = line.graph;
        var pump = graph.nodes.get(2);
        var separator = graph.nodes.get(3);
        helper.assertTrue(pump.devices().installShared(new ItemStack(Type.PUMP.item(), 2), 2, Type.PUMP).equals("mcpl.ok.installed")
              && separator.devices().installShared(new ItemStack(Type.SEPARATOR.item(), 2), 2, Type.SEPARATOR).equals("mcpl.ok.installed"),
              "Could not install the devices");
        helper.assertTrue(pump.output().capacity() == 20_000 && separator.input().capacity() == 48_000
              && separator.output().capacity() == 4_800 && separator.tanks().get("secondary").capacity() == 4_800,
              "Both fluid and chemical machine buffers must scale with the installed devices");
        helper.assertTrue(pump.output().insert(17_000, false) == 17_000, "The pump did not store the test stock");
        graph.tick(line, helper.getLevel());
        helper.assertTrue(graph.moved(1) == 17_000 && pump.output().amount() == 0 && separator.input().amount() == 17_000,
              "The link must transfer all available stock that fits the receiving tank");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void tickStorageExpansionIsOptional(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var level = helper.getLevel();
        var manager = level.getRecipeManager();
        var original = List.copyOf(manager.getRecipes());
        var separator = LineBlueprint.builtin("ethene").graph().nodes().get(2);
        var id = ResourceLocation.parse("mcpl:high_yield_storage_test");
        var recipe = new mekanism.api.recipes.basic.BasicElectrolysisRecipe(
              mekanism.api.recipes.ingredients.creator.IngredientCreatorAccess.fluid().from(Fluids.WATER, 2), 1,
              new ChemicalStack(separator.port(GraphDefinition.OUT).material().chemical(), 1_000),
              new ChemicalStack(separator.port(GraphRecipes.SECONDARY).material().chemical(), 1_000));
        var recipes = new java.util.ArrayList<>(original);
        recipes.add(new net.minecraft.world.item.crafting.RecipeHolder<>(id, recipe));

        boolean previous = McplConfig.expandTickStorage();
        try {
            manager.replaceRecipes(recipes);
            MekanismRecipeType.clearCache();
            line.replaceGraph(new GraphDefinition("Optional storage", List.of(separator.withRecipe(id.toString())), List.of()));
            var node = line.graph.nodes.get(separator.id());
            var type = Type.SEPARATOR;
            var spec = type.spec(4, 8, false, false);
            var bay = node.devices();
            helper.assertTrue(bay.installShared(MekDevices.make(spec, 1), 1, type).equals("mcpl.ok.installed")
                  && bay.planNodeAllocations(type, List.of(new UpgradeTarget(Upgrade.SPEED, 1, 4),
                        new UpgradeTarget(Upgrade.ENERGY, 1, 8))).equals("mcpl.ok.maintained"),
                  "Could not prepare an upgraded separator");
            long operations = MekDevices.immediateOperations(bay.groups().iterator().next().spec());
            long yield = Math.min(Integer.MAX_VALUE, operations * 1_000);
            var secondary = node.tanks().get(GraphRecipes.SECONDARY);
            node.input().insert(1_000, false);
            line.battery.add(line.battery.capacity(), false);
            EXPAND_TICK_STORAGE.set(false);
            line.graph.tick(line, level);
            helper.assertTrue(yield > 2_400 && node.output().capacity() == 2_400 && secondary.capacity() == 2_400
                  && node.output().amount() == 2_000 && secondary.amount() == 2_000,
                  "Native storage must remain the limit when expansion is disabled");
            node.output().extract(2_000, false);
            secondary.extract(2_000, false);
            line.battery.add(line.battery.capacity(), false);

            EXPAND_TICK_STORAGE.set(true);
            long feed = Math.min(Integer.MAX_VALUE, operations * 2);
            helper.assertTrue(node.input().capacity() == Math.max(24_000, feed)
                  && node.output().capacity() == yield && secondary.capacity() == yield,
                  "Only the tanks that cannot hold one tick of work should expand");
            node.input().insert(feed, false);
            long cost = 2 * ChemicalUtil.hydrogenEnergyDensity();
            long produced = Math.min(yield / 1_000, line.battery.stored() / cost) * 1_000;
            line.graph.tick(line, level);
            helper.assertTrue(produced > 2_400 && node.output().amount() == produced && secondary.amount() == produced,
                  "Expanded tanks must let the same equipment settle one full affordable tick of work");
            EXPAND_TICK_STORAGE.set(false);
            helper.assertTrue(node.output().amount() == produced && node.output().insert(1, false) == 0
                  && node.output().extract(produced, false) == produced && node.output().capacity() == 2_400,
                  "Disabling expansion must stop filling above the native limit and retain any existing stock for extraction");
        } finally {
            EXPAND_TICK_STORAGE.set(previous);
            manager.replaceRecipes(original);
            MekanismRecipeType.clearCache();
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void factoryRemovalChecksBuffersAndKeepsReservations(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var copy = new BlockPos(3, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(copy);
        line.importBlueprint(enrichmentFixture());
        var machine = line.graph.nodes.get(2).machine();
        var type = Type.ENRICHER;
        long base = Items.RAW_IRON.getDefaultMaxStackSize();
        helper.assertTrue(machine.devices.installShared(new ItemStack(type.item(), 2), 2, type).equals("mcpl.ok.installed")
              && machine.devices.installShared(new ItemStack(type.item(1)), 1, type).equals("mcpl.ok.installed")
              && machine.input.capacity() == 5 * base && machine.output.capacity() == 5 * base, "Capacity must match two machines and three factory lanes");
        machine.input.insert(4 * base, false);
        machine.output.insert(4 * base, false);
        var factory = machine.devices.groups().stream().filter(group -> group.spec().tier() == 1).findFirst().orElseThrow();
        factory.batch = Batch.start(Work.pair(machine.input, 3, machine.output, 4), 3, 200, 1);
        helper.assertTrue(factory.batch != null, "Could not reserve a running factory batch");
        var cursor = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        var detail = new java.util.concurrent.atomic.AtomicReference<net.minecraft.network.chat.Component>();
        helper.assertTrue(machine.devices.forceStack(type, 0, 2, false, cursor::set, detail::set).equals("mcpl.error.remove_buffer")
              && detail.get() != null && cursor.get().isEmpty() && machine.devices.count() == 3
              && machine.input.amount() == 4 * base - 9 && machine.output.amount() == 4 * base && machine.output.reserved() == 12,
              "An overflowing tank must explain the refusal without changing equipment, stock or reservations");
        machine.input.extract(base - 9, false);
        helper.assertTrue(machine.devices.forceStack(type, 0, 2, cursor::set).equals("mcpl.error.remove_buffer")
              && cursor.get().isEmpty() && machine.output.amount() == 4 * base,
              "Enough input room must not bypass the check for occupied and reserved output space");
        machine.output.extract(base + 12, false);
        helper.assertTrue(machine.devices.forceStack(type, 0, 2, cursor::set).equals("mcpl.ok.force_removed")
              && cursor.get().getCount() == 2
              && machine.input.capacity() == 3 * base && machine.output.insert(1, false) == 0,
              "Removing ordinary machines must lower capacity and block further insertion");
        var registries = helper.getLevel().registryAccess();
        restored.loadWithComponents(line.saveCustomOnly(registries), registries);
        var loaded = restored.graph.nodes.get(2).machine();
        helper.assertTrue(loaded.input.amount() == 3 * base && loaded.output.amount() == 3 * base - 12
              && loaded.output.capacity() == 3 * base && loaded.output.reserved() == 12 && loaded.output.space() == 0,
              "Reloading must preserve input, output and active reservations");
        loaded.output.extract(1, false);
        helper.assertTrue(loaded.output.space() == 1 && loaded.output.insert(2, false) == 1,
              "The buffer must accept new stock when space opens after accounting for reservations");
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
        var tower = new TowerBay.Tower(1, 3, 1_000, 10_000, 10_000);
        tower.heat = tower.heatCapacity * 295;
        tower.output.insert(2_000, false);
        line.graph.nodes.get(1).towers().towers.put(1, tower);
        var registries = helper.getLevel().registryAccess();
        var snapshot = line.saveCustomOnly(registries);
        var inventory = snapshot.getCompound("mcpl_state").getCompound("graph").getCompound("nodes").getCompound("1").getCompound("inventory");
        helper.assertTrue(!inventory.contains("output"), "New production must be saved only in the tower instead of being duplicated");
        restored.loadWithComponents(snapshot, registries);
        var found = restored.graph.nodes.get(1);
        var output = found.output();
        helper.assertTrue(found.towers().towers.firstEntry().getValue().output.amount() == 2_000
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
        helper.assertTrue(pump.installShared(MekDevices.make(Type.PUMP.spec(0, 0, true, false), 1), 1, Type.PUMP).equals("mcpl.ok.installed"),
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
        var warm = warmBay.towers.firstEntry().getValue();
        var cold = coldBay.towers.firstEntry().getValue();
        warm.heat = warm.heatCapacity * 305;
        cold.heat = cold.heatCapacity * 295;
        helper.assertTrue(coldBay.attach(cold.id, new ItemStack(Type.HEATER.item())).equals("mcpl.ok.heater"), "Heater could not be installed");
        line.battery.add(1_000, false);
        graph.nodes.get(1).output().insert(6_000, false);
        graph.tick(line, helper.getLevel());
        helper.assertTrue(graph.moved(0) == 1_000 && graph.moved(1) == 2_500 && graph.moved(2) == 2_500
              && pump.groups().iterator().next().batch != null && warm.batch != null && cold.batch == null && cold.supplied > 0,
              "Water, heat, power or work was shared incorrectly");
        var packed = Block.getDrops(line.getBlockState(), helper.getLevel(), line.getBlockPos(), line).getFirst();
        McplMod.CONTROLLER.get().setPlacedBy(helper.getLevel(), restored.getBlockPos(), restored.getBlockState(), null, packed);
        var warmCopy = restored.graph.nodes.get(3).towers().towers.firstEntry().getValue();
        var coldCopy = restored.graph.nodes.get(4).towers().towers.firstEntry().getValue();
        helper.assertTrue(warmCopy.heat == warm.heat && coldCopy.heaterHeat == cold.heaterHeat && warmCopy.batch != null
              && coldCopy.batch == null && restored.graph.nodes.get(2).output().reserved() > 0,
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
        helper.assertTrue(node.devices().installShared(MekDevices.make(spec, 2), 2, Type.PUMP).equals("mcpl.ok.installed"),
              "Could not place two pumps");
        node.devices().planNodeAllocation(Type.PUMP, 2, Upgrade.FILTER, 1);
        var group = node.devices().groups().iterator().next();
        line.battery.add(line.battery.capacity(), false);
        helper.setBlock(pos.below(), Blocks.WATER);
        graph.tick(line, level);
        helper.assertTrue(group.batch == null && node.processor().reason().equals("input"), "World water must not supply an empty tank");
        helper.setBlock(pos.below(), Blocks.STONE);
        var fluidIn = line.fluidPort(RelativeSide.LEFT.getDirection(line.facing()));
        var execute = net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE;
        helper.assertTrue(fluidIn.fill(new FluidStack(Fluids.WATER, 1), execute) == 1, "The controller inlet must accept the pump's water");
        graph.tick(line, level);
        long product = 2L * MekDevices.pumpHeavyWaterAmount(spec);
        helper.assertTrue(group.batch != null && node.output().reserved() == product && node.input().amount() == 1,
              "Two pumps should both start with one shared, reusable mB of water");
        node.input().extract(1, false);
        var batch = group.batch.state();
        long stored = line.battery.stored();
        graph.tick(line, level);
        helper.assertTrue(group.batch.state().equals(batch) && line.battery.stored() == stored,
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
        int variant = DeviceGroup.ADVANCED_PUMP_VARIANT;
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
        var advanced = standard.withTier(variant);
        line.replaceGraph(new GraphDefinition("Mixed pumps", List.of(external(1, true, water, "left", 10, 40),
              graphMachine(2, GraphDefinition.Machine.PUMP, GraphRecipes.FILTERED_PUMP.toString(), water, heavy, 80, 40)),
              List.of(new GraphDefinition.Link(1, 2))));
        var pump = line.graph.nodes.get(2);
        for (var spec : List.of(standard, advanced)) {
            helper.assertTrue(pump.devices().installShared(MekDevices.make(spec, 1), 1, Type.PUMP).equals("mcpl.ok.installed"),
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
        int variant = DeviceGroup.ADVANCED_PUMP_VARIANT;
        var bare = Type.PUMP.spec(0, 0, false, false).withTier(variant);
        var fitted = MekDevices.withUpgrade(bare, upgrade, 1);
        helper.assertTrue(MekDevices.read(MekDevices.make(fitted, 1)).spec().equals(fitted), "A membrane-equipped item must be normalized correctly");
        helper.assertTrue(conversion.devices().installShared(MekDevices.make(fitted, 1), 1, Type.PUMP).equals("mcpl.ok.installed"),
              "Could not install the advanced pump with its membrane");
        restored.battery.add(restored.battery.capacity(), false);
        helper.assertTrue(conversion.input().capacity() == 1_000 && conversion.input().insert(1_050, false) == 1_000,
              "An advanced pump must store exactly one bucket of feed");
        restored.graph.tick(restored, level);
        helper.assertTrue(conversion.input().amount() == 1_000, "A membrane in the shared stock must not start the conversion");
        conversion.devices().planNodeAllocation(Type.PUMP, 1, upgrade, 1);
        for (int tick = 0; tick < MekDevices.pumpPeriod(bare); tick++) restored.graph.tick(restored, level);
        helper.assertTrue(conversion.input().amount() == 0 && conversion.output().amount() == 1_000
              && DeviceBay.readSpec(DeviceBay.writeSpec(fitted)).equals(fitted),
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

    private static GraphMaterial material(GraphMaterial.Medium medium, String id) {
        return new GraphMaterial(medium, ResourceLocation.parse(id));
    }

    private static GraphDefinition.Node external(int id, boolean input, GraphMaterial material, String face, int x, int y) {
        var port = new GraphDefinition.Port(input ? GraphDefinition.OUT : GraphDefinition.IN, !input, material);
        return new GraphDefinition.Node(id, input ? GraphDefinition.Kind.INPUT : GraphDefinition.Kind.OUTPUT, java.util.List.of(port), "", face, x, y);
    }

    private static GraphDefinition.Node graphMachine(int id, GraphDefinition.Machine type, String recipe,
          GraphMaterial input, GraphMaterial output, int x, int y) {
        var mode = type != GraphDefinition.Machine.ROTARY ? null
              : input.medium() == Medium.FLUID ? RotaryMode.EVAPORATING : RotaryMode.CONDENSING;
        return new GraphDefinition.Node(id, GraphDefinition.Kind.MACHINE,
              List.of(new GraphDefinition.Port(mode == null ? GraphDefinition.IN : mode.input, true, input),
                    new GraphDefinition.Port(mode == null ? GraphDefinition.OUT : mode.output, false, output)),
              recipe, "", x, y, type, null, mode);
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
        solarGroup.batch = Batch.start(Work.pair(activator.input(), 1, activator.output(), 1), 1, 2, 0);
        solarGroup.batch.advance(1, 2);
        level.setDayTime(18000);
        level.updateSkyBrightness();
        line.graph.tick(line, level);
        level.setDayTime(6000);
        level.updateSkyBrightness();
        helper.assertTrue(separator.output().amount() == 0, "A full oxygen tank did not stop electrolysis");
        helper.assertTrue(solarGroup.batch != null && activator.output().amount() == 0, "The night cycle advanced a solar batch");
        var ports = new java.util.ArrayList<>(separate.ports());
        ports.set(2, new GraphDefinition.Port(GraphRecipes.SECONDARY, false, oxygen, true));
        nodes.set(0, new GraphDefinition.Node(separate.id(), separate.kind(), ports, separate.recipe(), "", separate.x(), separate.y(), separate.machine()));
        line.replaceGraph(new GraphDefinition("Chemical nodes", nodes, links));
        for (int tick = 0; tick < 12; tick++) line.graph.tick(line, level);
        helper.assertTrue(line.graph.portTank(5).amount() > 0 && solarGroup.batch == null
              && secondary.amount() == secondary.capacity(), "Expected D-T production with unchanged stored oxygen after unblocking");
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
        helper.assertTrue(oreIn(line).insertItem(0, new ItemStack(Items.RAW_IRON, 3), false).isEmpty(), "Could not insert raw iron");
        var output = line.graph.portTank(4);
        for (int tick = 0; tick < 2_000 && output.amount() < 4; tick++) biomassTick(line, helper.getLevel());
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
        nodes.add(external(10, true, chlorine, "top", 20, 145));
        nodes.add(draftNode(11, GraphDefinition.Kind.MACHINE, GraphDefinition.Machine.CENTRIFUGING));
        var wrong = new GraphDefinition.Link(10, GraphDefinition.OUT, 5, GraphRecipes.SECOND_IN);
        var pending = new GraphDefinition.Link(11, GraphDefinition.OUT, 5, GraphRecipes.SECOND_IN);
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
              && pendingWireIssues.getFirst().upstream() == 11,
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
        var hot = towers.towers.firstEntry().getValue();
        hot.heat = hot.heatCapacity * 3_000;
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
        var menu = new LineMenu(1, inventory, line);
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
        var state = menu.buildView().getCompound("graph_nodes");
        helper.assertTrue(state.getCompound("1").getInt("pending_materials") == (1 << configured.ports().size()) - 1
              && state.getCompound(Integer.toString(outlet)).getInt("pending_materials") == 1,
              name + " must hide all sample ports before feeding");
        int known = 0;
        for (int i = 0; i < inputs.size(); i++) {
            line.graph.nodes.get(i + 2).output().restore(1);
            known |= 1 << configured.ports().indexOf(inputs.get(i));
            boolean complete = i == inputs.size() - 1;
            int pending = complete ? 0 : ((1 << configured.ports().size()) - 1) & ~known;
            state = menu.buildView().getCompound("graph_nodes");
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
        helper.assertTrue(state.devices().installShared(MekDevices.make(speed, 1), 1, type).equals("mcpl.ok.installed")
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
        helper.assertTrue(factory.batch != null && factory.batch.participants() == 3
              && factory.batch.process().inputs().get(state.tanks().get(GraphRecipes.SECOND_IN)) == charge,
              "Each factory lane must reserve exactly its full-cycle native chemical charge");
        int period = factory.batch.period();
        for (int tick = 0; tick <= period; tick++) line.graph.tick(line, level);
        var product = outlet.extractItem(0, 64, false);
        helper.assertTrue(product.getCount() == 3 && ItemStack.isSameItemSameComponents(product, result.item())
              && state.tanks().get(GraphRecipes.SECOND_IN).amount() == 0, "Expected exactly three products with all reagent accounted for");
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
        menu.acceptView(menu.buildView());
        int machineInput = definition.portSelection(definition.port(GraphDefinition.IN));
        int machineOutput = definition.portSelection(definition.port(GraphDefinition.OUT));
        menu.command(player, menu.request(LineMenu.GRAPH_ITEM, machineInput, 0, LineMenu.TO_BACKPACK));
        helper.assertTrue(menu.getCarried().isEmpty() && inventory.countItem(Items.RAW_IRON) == 128 && input.amount() == 62,
              "Shift-click should merge a partial stack and fill a free slot");
        menu.command(player, menu.request(LineMenu.GRAPH_ITEM, machineInput, 0, LineMenu.TO_BACKPACK));
        helper.assertTrue(input.amount() == 62 && menu.buildView().getString("result").equals("mcpl.error.backpack"),
              "A full inventory should leave the buffer untouched and report the reason");
        menu.command(player, menu.request(LineMenu.GRAPH_ITEM, machineInput, 0, 0));
        helper.assertTrue(menu.getCarried().is(Items.RAW_IRON) && menu.getCarried().getCount() == 62 && input.amount() == 0,
              "An ordinary click should still put a stack on the cursor");
        menu.command(player, menu.request(LineMenu.GRAPH_ITEM, machineOutput, 0, LineMenu.TO_BACKPACK));
        helper.assertTrue(menu.getCarried().getCount() == 62 && output.amount() == 65,
              "A Shift-click with an occupied cursor should keep both stacks intact");

        inventory.clearContent();
        menu.setCarried(ItemStack.EMPTY);
        var outlet = line.graph.nodes.get(3).definition();
        helper.assertTrue(line.graph.portTank(outlet.id()) == output, "The controller outlet should share the machine buffer");
        menu.command(player, menu.request(LineMenu.GRAPH_ITEM, outlet.portSelection(outlet.externalPort()), 0, LineMenu.TO_BACKPACK));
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
        menu.acceptView(menu.buildView());
        backpack.setItem(9, new ItemStack(Items.GRAVEL, 2));
        menu.command(player, menu.request(LineMenu.DASHBOARD_MOVE, 0, 0, 0));
        helper.assertTrue(first.space() == 0 && second.space() == 1 && backpack.getItem(9).isEmpty()
              && line.graph.nodes.get(1).definition().externalPort().material().item().is(Items.COBBLESTONE),
              "Fixed inputs must be filled in ID order ahead of the lower-ID automatic inlet");
        backpack.setItem(9, new ItemStack(Items.GRAVEL, 4));
        menu.command(player, menu.request(LineMenu.DASHBOARD_MOVE, 0, 0, 0));
        helper.assertTrue(backpack.getItem(9).isEmpty() && menu.getCarried().isEmpty() && line.graph.portTank(6).space() == 0
              && line.graph.portTank(1).amount() == 3 && line.graph.nodes.get(1).definition().externalPort().material().item().is(Items.GRAVEL),
              "Remaining gravel should switch the automatic inlet and fill its buffer");
        menu.acceptView(menu.buildView());
        backpack.setItem(9, new ItemStack(Items.GRAVEL, 64));
        menu.command(player, menu.request(LineMenu.DASHBOARD_MOVE, 0, 0, 0));
        helper.assertTrue(line.graph.portTank(1).space() == 0 && backpack.getItem(9).getCount() == 3 && backpack.getItem(0).isEmpty(),
              "A partial quick move must leave its remainder in the original backpack slot");
        backpack.setItem(9, new ItemStack(Items.BEDROCK));
        menu.command(player, menu.request(LineMenu.DASHBOARD_MOVE, 0, 0, 0));
        helper.assertTrue(backpack.getItem(9).isEmpty() && backpack.getItem(0).is(Items.BEDROCK) && line.feedProblem() == null,
              "Unrelated items should use the normal backpack move without reporting a failed production feed");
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
        menu.acceptView(menu.buildView());
        backpack.setItem(9, new ItemStack(Items.WATER_BUCKET));
        menu.command(player, menu.request(LineMenu.DASHBOARD_MOVE, 0, 0, 0));
        backpack.setItem(9, new ItemStack(Items.BUCKET));
        menu.command(player, menu.request(LineMenu.DASHBOARD_MOVE, 0, 0, 0));
        helper.assertTrue(line.containerSlots.stack(supplySlot).is(Items.WATER_BUCKET) && line.containerSlots.stack(firstSlot).is(Items.BUCKET)
              && line.containerSlots.stack(secondSlot).isEmpty(), "The lower-ID output should get the bucket, independent of list order");
        backpack.setItem(9, new ItemStack(Items.BUCKET, 2));
        menu.command(player, menu.request(LineMenu.TANK_MOVE, firstSlot.selection(), 0, 0));
        helper.assertTrue(line.containerSlots.stack(secondSlot).isEmpty() && backpack.getItem(0).getCount() == 2,
              "An occupied tank popup must not redirect the stack to a different line slot");
        var stale = menu.request(LineMenu.TANK_MOVE, secondSlot.selection(), 0, 27);
        line.portStorageChanged();
        menu.command(player, stale);
        helper.assertTrue(line.containerSlots.stack(secondSlot).isEmpty() && backpack.getItem(0).getCount() == 2,
              "An outdated tank revision must leave both the shown slot and the backpack untouched");
        menu.acceptView(menu.buildView());
        menu.command(player, menu.request(LineMenu.TANK_MOVE, secondSlot.selection(), 0, 27));
        helper.assertTrue(line.containerSlots.stack(firstSlot).is(Items.BUCKET) && line.containerSlots.stack(secondSlot).is(Items.BUCKET)
              && backpack.getItem(0).getCount() == 1 && menu.getCarried().isEmpty(), "The selected popup should receive one bucket from the hotbar");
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
        menu.acceptView(menu.buildView());
        for (int i = 0; i < Inventory.INVENTORY_SIZE; i++) backpack.setItem(i, new ItemStack(Items.DIRT, 64));
        backpack.setItem(0, new ItemStack(machine, 62));
        backpack.setItem(1, new ItemStack(installer, 63));
        backpack.setItem(2, new ItemStack(speed, 63));
        int target = LineMenu.GRAPH_TARGET + node.definition().id();
        menu.command(player, menu.request(LineMenu.STACK_REMOVE, target, 5, LineMenu.REMOVE_TO_BACKPACK));
        helper.assertTrue(menu.getCarried().isEmpty() && backpack.countItem(machine) == 64 && bay.count() == 3,
              "Shift-click should move two machines into the existing stack and leave three installed");
        menu.command(player, menu.request(LineMenu.STACK_REMOVE, target, 3, LineMenu.REMOVE_TO_BACKPACK));
        helper.assertTrue(bay.count() == 3 && menu.buildView().getString("result").equals("mcpl.error.backpack"),
              "A full backpack must not remove machines");
        menu.command(player, menu.request(LineMenu.STACK_REMOVE, target, 3, LineMenu.REMOVE_HALF));
        helper.assertTrue(menu.getCarried().is(machine) && menu.getCarried().getCount() == 2 && bay.count() == 1,
              "Right-click should still take the rounded-up half to the cursor");
        menu.setCarried(ItemStack.EMPTY);
        menu.command(player, menu.request(LineMenu.FACTORY_WITHDRAW, target, 0, LineMenu.TO_BACKPACK));
        menu.command(player, menu.request(LineMenu.POOL_WITHDRAW, target, Upgrade.SPEED.ordinal(), LineMenu.TO_BACKPACK));
        helper.assertTrue(menu.getCarried().isEmpty() && backpack.countItem(installer) == 64 && node.installers().stock() == 3
              && backpack.countItem(speed) == 64 && bay.withdrawable(type, Upgrade.SPEED) == 3,
              "Installer and pending upgrade quick moves should both transfer the one item that fits");
        backpack.setItem(9, new ItemStack(machine, 2));
        menu.command(player, menu.request(LineMenu.NODE_MOVE, target, 0, 0));
        backpack.setItem(9, new ItemStack(installer));
        menu.command(player, menu.request(LineMenu.NODE_MOVE, target, 0, 0));
        backpack.setItem(9, new ItemStack(speed));
        menu.command(player, menu.request(LineMenu.NODE_MOVE, target, 0, 0));
        backpack.setItem(9, new ItemStack(Items.BAMBOO, 3));
        menu.command(player, menu.request(LineMenu.NODE_MOVE, target, 0, 0));
        helper.assertTrue(menu.getCarried().isEmpty() && backpack.getItem(9).isEmpty() && bay.count() == 3 && node.installers().stock() == 4
              && bay.withdrawable(type, Upgrade.SPEED) == 4 && node.input().amount() == 3 && node.output().amount() == 0,
              "The node quick move should route devices, installers, upgrades and ingredients to separate stores");
        var reactor = line.graph.nodes.get(5).definition();
        int reactorTarget = LineMenu.GRAPH_TARGET + reactor.id();
        backpack.setItem(9, new ItemStack(Items.WATER_BUCKET));
        menu.command(player, menu.request(LineMenu.NODE_MOVE, reactorTarget, 0, 0));
        var chemicalTank = MekanismBlocks.BASIC_CHEMICAL_TANK.asItem();
        backpack.setItem(9, new ItemStack(chemicalTank));
        menu.command(player, menu.request(LineMenu.NODE_MOVE, reactorTarget, 0, 0));
        var fluidSupply = new TankContainerSlots.Slot(reactor.portSelection(reactor.port("fluid_input")), 0);
        var chemicalOutput = new TankContainerSlots.Slot(reactor.portSelection(reactor.port(GraphRecipes.SECONDARY)), 0);
        helper.assertTrue(backpack.getItem(9).isEmpty() && line.containerSlots.stack(fluidSupply).is(Items.WATER_BUCKET)
              && line.containerSlots.stack(chemicalOutput).is(chemicalTank), "Filled and empty containers should reach the matching node slots");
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
        menu.acceptView(menu.buildView());
        var mainSlot = state.definition().port(GraphDefinition.IN);
        var extraSlot = state.definition().port(GraphRecipes.SECOND_IN);
        var mainStore = state.tanks().get(mainSlot.id());
        var extraStore = state.tanks().get(extraSlot.id());
        menu.setCarried(new ItemStack(Items.FLINT, 3));
        menu.command(player, menu.request(LineMenu.GRAPH_ITEM, state.definition().portSelection(extraSlot), 0, 0));
        helper.assertTrue(menu.getCarried().getCount() == 3 && extraStore.amount() == 0,
              "The extra slot must reject the main slot's item");
        menu.command(player, menu.request(LineMenu.GRAPH_ITEM, state.definition().portSelection(mainSlot), 0, 0));
        helper.assertTrue(menu.getCarried().isEmpty() && mainStore.amount() == 3 && extraStore.amount() == 0,
              "The main slot must fill only its own buffer");
        line.battery.add(line.battery.capacity(), false);
        line.graph.tick(line, level);
        var group = state.devices().groups().iterator().next();
        helper.assertTrue(group.batch == null && mainStore.amount() == 3, "A combiner must wait for its second ingredient");
        var intake = line.itemPort(RelativeSide.LEFT.getDirection(line.facing()));
        var cobble = new ItemStack(Items.COBBLESTONE, 3);
        int target = java.util.stream.IntStream.range(0, intake.getSlots()).filter(slot -> intake.isItemValid(slot, cobble)).findFirst().orElseThrow();
        helper.assertTrue(intake.insertItem(target, cobble, false).isEmpty(), "The shared face must accept the second ingredient");
        line.graph.tick(line, level);
        helper.assertTrue(group.batch != null && group.batch.participants() == 3
              && group.batch.process().inputs().keySet().equals(Set.of(mainStore, extraStore)),
              "All three lanes must reserve from both independent buffers");

        var copy = new BlockPos(3, 1, 1);
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        LineBlockEntity restored = helper.getBlockEntity(copy);
        restored.loadWithComponents(line.saveCustomOnly(level.registryAccess()), level.registryAccess());
        helper.assertTrue(!restored.frozen(), "The two-port batch must load from saved data");
        for (int tick = 0; tick <= group.batch.period(); tick++) restored.graph.tick(restored, level);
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
        helper.assertTrue(group.batch == null && state.input().amount() == 9 && line.battery.stored() == stored,
              "A full secondary output must block the sawmill without consuming materials or energy");
        secondary.extract(secondary.amount(), false);
        externalSecondary.extract(externalSecondary.amount(), false);
        line.graph.tick(line, level);
        helper.assertTrue(group.batch != null && group.batch.participants() == 3 && primary.reserved() == 18 && secondary.reserved() == 9,
              "All lanes must reserve both fixed outputs");
        var rates = GraphCapacity.estimates(line, state);
        helper.assertTrue(rates.get(GraphRecipes.SECONDARY).rate == rates.get(GraphDefinition.OUT).rate * 0.5,
              "The secondary output rate must match the fixed recipe yield");

        var copy = new BlockPos(3, 1, 1);
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        LineBlockEntity restored = helper.getBlockEntity(copy);
        restored.loadWithComponents(line.saveCustomOnly(level.registryAccess()), level.registryAccess());
        helper.assertTrue(!restored.frozen(), "Could not restore in-progress sawmill");
        var restoredState = restored.graph.nodes.get(2);
        var restoredSecondary = restoredState.tanks().get(GraphRecipes.SECONDARY);
        var resumed = restoredState.devices().groups().iterator().next().batch;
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
        verifyNucleosynthesis(helper, 0, 1);
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void largeNucleosynthesizerRunsParallelSynthesisAndRestoresTheBatch(GameTestHelper helper) {
        if (Type.NUCLEOSYNTHESIZER.available(DeviceGroup.LARGE_VARIANT)) {
            verifyNucleosynthesis(helper, DeviceGroup.LARGE_VARIANT, 2);
        }
        helper.succeed();
    }

    private static void verifyNucleosynthesis(GameTestHelper helper, int tier, int operations) {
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
        helper.assertTrue(group.batch == null && node.input().amount() == 2
              && node.tanks().get(GraphRecipes.SECOND_IN).amount() == 8, "Power starvation must leave both inputs intact");
        long cost = MekDevices.stepCost(type, group.spec());
        line.battery.add(cost * 4 * operations, false);
        for (int tick = 0; tick < 7; tick++) line.graph.tick(line, level);
        var batch = group.batch;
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

    private static GraphDefinition.Node draftNode(int id, GraphDefinition.Kind kind, GraphDefinition.Machine machine) {
        return new GraphDefinition.Node(id, kind, List.of(), "", "", id * 70, 40, machine);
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
        helper.assertTrue(oreIn(line).insertItem(0, new ItemStack(Blocks.IRON_ORE), false).isEmpty(), "Could not load the current ore");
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
        helper.assertTrue(!oreIn(line).insertItem(0, new ItemStack(Blocks.COPPER_ORE), false).isEmpty()
              && oreIn(line).insertItem(0, new ItemStack(Blocks.GOLD_ORE), false).isEmpty(), "The fixed inlet accepted the wrong material");
        runOre(helper, line, 3);
        assertIngots(helper, line, Items.GOLD_INGOT, 3);
        var fixedOutput = GraphDraft.compile(helper.getLevel(), original.name(), forcedGold.nodes(), originalLinks, original.energyFaces(),
              java.util.Set.of(1), java.util.Set.of(1));
        line.replaceGraph(fixedOutput);
        helper.assertTrue(fixedOutput.automaticInputs().contains(1) && !fixedOutput.automaticPort(14)
              && !oreIn(line).isItemValid(0, new ItemStack(Blocks.IRON_ORE)) && oreIn(line).isItemValid(0, new ItemStack(Blocks.GOLD_ORE)),
              "An automatic inlet must honor a fixed output");
        var inferredOutput = GraphDraft.compile(helper.getLevel(), fixedOutput.name(), fixedOutput.nodes(), fixedOutput.links(),
              fixedOutput.energyFaces(), java.util.Set.of(1, 14), java.util.Set.of(14));
        var ops = net.minecraft.nbt.NbtOps.INSTANCE;
        var synced = GraphDefinition.CODEC.parse(ops, GraphDefinition.CODEC.encodeStart(ops, inferredOutput).getOrThrow()).getOrThrow();
        line.replaceGraph(synced);
        helper.assertTrue(line.graph.definition.automaticPort(14)
              && oreIn(line).insertItem(0, new ItemStack(Blocks.IRON_ORE), false).isEmpty()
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
        helper.assertTrue(oreIn(line).insertItem(0, gold, true).isEmpty() && line.graph == initial, "A simulated insertion changed the graph");
        helper.assertTrue(oreIn(line).insertItem(0, gold, false).isEmpty() && line.graph.nodes.get(10).devices() == bay
              && line.graph.nodes.get(10).installers() == installers, "Ore switching lost factory equipment");
        runOre(helper, line, 3);
        var copper = new ItemStack(Blocks.COPPER_ORE);
        helper.assertTrue(!oreIn(line).insertItem(0, copper, false).isEmpty(), "An output still holding gold must block a material switch");
        assertIngots(helper, line, Items.GOLD_INGOT, 3);

        var graph = line.graph.definition;
        var selected = line.graph.nodes.get(10).execution().recipe();
        line.replaceGraph(new GraphDefinition(graph.name(), graph.nodes().stream().map(node -> node.id() == 10 ? node.withRecipe(selected) : node).toList(),
              graph.links(), graph.energyFaces(), graph.inferredPorts()));
        helper.assertTrue(!oreIn(line).insertItem(0, copper, false).isEmpty(), "An incompatible locked recipe must reject a material switch");
        line.replaceGraph(graph);
        helper.assertTrue(oreIn(line).insertItem(0, copper, false).isEmpty(), "Unlocking the recipe did not permit a new ore");
        runOre(helper, line, 3);
        assertIngots(helper, line, Items.COPPER_INGOT, 3);
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void oreQuadruplingResolvesRawOreYield(GameTestHelper helper) {
        var line = loadTestBlueprint(helper, "ore_4x");
        helper.assertTrue(oreIn(line).insertItem(0, new ItemStack(Blocks.DEEPSLATE_IRON_ORE), false).isEmpty(), "Could not accept a tagged deep ore");
        runOre(helper, line, 4);
        assertIngots(helper, line, Items.IRON_INGOT, 4);
        helper.assertTrue(oreIn(line).insertItem(0, new ItemStack(Items.RAW_COPPER, 3), false).isEmpty(), "Could not select the raw copper recipe");
        runOre(helper, line, 8);
        assertIngots(helper, line, Items.COPPER_INGOT, 8);
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void oreQuintuplingRetunesSlurryAndSurvivesReload(GameTestHelper helper) {
        var line = loadTestBlueprint(helper, "ore_5x");
        helper.assertTrue(oreIn(line).insertItem(0, new ItemStack(Blocks.GOLD_ORE), false).isEmpty(), "Could not bind gold ore and its slurry");
        var dissolver = line.graph.nodes.get(6);
        var group = dissolver.devices().groups().iterator().next();
        for (int tick = 0; tick < 50 && group.batch == null; tick++) biomassTick(line, helper.getLevel());
        helper.assertTrue(group.batch != null && dissolver.output().reserved() == 1_000, "The gold slurry batch failed to start");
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
        helper.assertTrue(water > 0 && oreIn(restored).insertItem(0, new ItemStack(Items.RAW_COPPER, 3), false).isEmpty()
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

    private static net.neoforged.neoforge.items.IItemHandler oreIn(LineBlockEntity line) {
        return line.itemPort(RelativeSide.LEFT.getDirection(line.facing()));
    }

    private static void runOre(GameTestHelper helper, LineBlockEntity line, int expected) {
        var output = line.graph.portTank(14);
        for (int tick = 0; tick < 6_000 && output.amount() < expected; tick++) {
            feedOreReagents(line);
            biomassTick(line, helper.getLevel());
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
        var crusher = line.graph.nodes.get(4).machine();
        helper.assertTrue(crusher.installers.deposit(new ItemStack(MekDevices.factoryInstaller(0))) == 1,
              "Could not insert the crusher's factory installer");
        runInstallerBatch(crusher.installers);
        helper.assertTrue(crusher.devices.groups().iterator().next().spec().tier() == 1
              && crusher.input.capacity() == 3L * Items.BAMBOO.getDefaultMaxStackSize(), "Could not upgrade the crusher to a three-lane factory");
        var chamber = line.graph.nodes.get(5);
        var group = chamber.devices().groups().iterator().next();
        for (int tick = 0; tick < 600 && group.batch == null; tick++) biomassTick(line, level);
        var saved = group.batch;
        helper.assertTrue(saved != null && saved.period() == 100 && saved.stepCost() == MekDevices.stepCost(Type.REACTION_CHAMBER, group.spec())
              && chamber.output().reserved() == 1 && chamber.tanks().get(GraphRecipes.SECONDARY).reserved() == 100,
              "The ethylene reaction must reserve both products and use Mekanism's duration and power");
        var registries = level.registryAccess();
        restored.loadWithComponents(line.saveCustomOnly(registries), registries);
        var reloaded = restored.graph.nodes.get(5);
        var batch = reloaded.devices().groups().iterator().next().batch;
        helper.assertTrue(batch != null && batch.state().equals(saved.state()) && batch.process().inputs().size() == 3
              && reloaded.output().reserved() == 1 && reloaded.tanks().get(GraphRecipes.SECONDARY).reserved() == 100,
              "Reloading lost reaction inputs, progress or one of the output reservations");
        var solidOut = restored.graph.portTank(7);
        solidOut.insert(solidOut.space() - 1, false);
        var ethylene = restored.graph.portTank(6);
        for (int tick = 0; tick < 600 && ethylene.amount() < 200; tick++) biomassTick(restored, level);
        var gas = restored.chemicalPort(RelativeSide.FRONT.getDirection(restored.facing())).extractChemical(0, 500, Action.EXECUTE);
        var oxygen = restored.chemicalPort(RelativeSide.TOP.getDirection(restored.facing())).extractChemical(0, 500, Action.EXECUTE);
        helper.assertTrue(gas.is(MekanismChemicals.ETHENE) && gas.getAmount() == 200
              && oxygen.is(MekanismChemicals.OXYGEN) && oxygen.getAmount() >= 100
              && solidOut.space() == 0 && solidOut == reloaded.output(),
              "The ethylene line must export oxygen and retain substrate in its shared machine/outlet slot");
        var substratePort = restored.itemPort(RelativeSide.RIGHT.getDirection(restored.facing()));
        var substrate = substratePort.extractItem(0, 1, false);
        biomassTick(restored, level);
        helper.assertTrue(substrate.is(MekanismItems.SUBSTRATE) && solidOut.space() == 1,
              "The substrate outlet must free space directly in the reaction chamber");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void hdpeBlueprintMakesPelletsAndRetainsSurplusInternally(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        var level = helper.getLevel();
        prepareBiomassLine(helper, line, "hdpe_pellets", 2);
        helper.assertTrue(line.graph.ports.size() == 3 && line.graph.ports.stream().filter(port -> !port.input()).count() == 1,
              "The HDPE blueprint must expose only the two feed ports and the pellet outlet");
        var separator = line.graph.nodes.get(3);
        var firstReaction = line.graph.nodes.get(5);
        var condenser = line.graph.nodes.get(6);
        var chamber = line.graph.nodes.get(7);
        var group = chamber.devices().groups().iterator().next();
        var output = line.itemPort(RelativeSide.FRONT.getDirection(line.facing()));
        Batch batch = null;
        for (int tick = 0; tick < 1_000 && output.getStackInSlot(0).getCount() < 2; tick++) {
            biomassTick(line, level);
            if (batch == null) batch = group.batch;
        }
        helper.assertTrue(batch != null && batch.period() == 60 && batch.process().outputs().size() == 1
              && batch.stepCost() == MekDevices.stepCost(Type.REACTION_CHAMBER, group.spec(), 1_000)
              && batch.process().inputs().get(chamber.input()) == 1L
              && batch.process().inputs().get(chamber.tanks().get(GraphRecipes.FLUID_IN)) == 50L
              && batch.process().inputs().get(chamber.tanks().get(GraphRecipes.SECOND_IN)) == 10L,
              "HDPE must consume one substrate, 50 mB liquid ethylene and 10 mB oxygen with recipe-specific power");

        var pellets = output.extractItem(0, 64, false);
        helper.assertTrue(pellets.is(MekanismItems.HDPE_PELLET) && pellets.getCount() == 2,
              "Two bamboo and water must produce two HDPE pellets through the single outlet");
        long oxygen = separator.tanks().get(GraphRecipes.SECONDARY).amount() + chamber.tanks().get(GraphRecipes.SECOND_IN).amount();
        long ethylene = firstReaction.tanks().get(GraphRecipes.SECONDARY).amount() + condenser.input().amount()
              + condenser.output().amount() + chamber.tanks().get(GraphRecipes.FLUID_IN).amount();
        helper.assertTrue(ethylene == 100 && oxygen > 0,
              "Surplus ethylene and oxygen must remain in the machines' tanks");
        helper.succeed();
    }

    private static void installMachine(GameTestHelper helper, LineBlockEntity line, int id) {
        var state = line.graph.nodes.get(id);
        var type = state.definition().machine().device();
        helper.assertTrue(state.devices().installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed"),
              "Could not install " + type);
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

    private static void biomassTick(LineBlockEntity line, net.minecraft.world.level.Level level) {
        line.battery.add(line.battery.capacity(), false);
        line.graph.tick(line, level);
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
            biomassTick(line, level);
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
        for (int tick = 0; tick < 1_000 && group.batch == null; tick++) {
            line.battery.add(line.battery.capacity(), false);
            graph.tick(line, level);
            sawElectrolysisHydrogen |= graph.average(electrolysisHydrogen) > 0;
            sawCoalHydrogen |= graph.average(coalHydrogen) > 0;
        }
        var reagent = dissolution.tanks().get(GraphRecipes.SECOND_IN);
        helper.assertTrue(group.batch != null && group.batch.process().inputs().get(reagent) == 100
              && dissolution.output().reserved() == 1_000,
              "Fluorite dissolution must reserve its product and charge a full batch of sulfuric acid");
        helper.assertTrue(sawElectrolysisHydrogen && sawCoalHydrogen && graph.nodes.get(17).input().amount() > 100,
              "The hydrogen outlet must retain gas from electrolysis and coal gasification");
        var savedBatch = group.batch.state();
        var registries = level.registryAccess();
        restored.loadWithComponents(line.saveCustomOnly(registries), registries);
        var reloaded = restored.graph.nodes.get(9);
        var batch = reloaded.devices().groups().iterator().next().batch;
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
            var stack = device == Type.PUMP ? MekDevices.make(Type.PUMP.spec(0, 0, true, false), 1) : new ItemStack(device.item());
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
            var tower = bay.towers.firstEntry().getValue();
            helper.assertTrue(bay.attach(tower.id, new ItemStack(Type.HEATER.item())).equals("mcpl.ok.heater")
                  && bay.power(tower.id, 5_000).equals("mcpl.ok.power"), "Could not configure heater");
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

    private static TileEntityPressurizedTube placePullTube(GameTestHelper helper, BlockPos pos, Direction pullFrom) {
        helper.setBlock(pos, MekanismBlocks.BASIC_PRESSURIZED_TUBE.get());
        TileEntityPressurizedTube tube = helper.getBlockEntity(pos);
        tube.getTransmitter().setConnectionTypeRaw(pullFrom, ConnectionType.PULL);
        return tube;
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
              && inventory.getItem(0).getCount() == 40 && inventory.getItem(1).getCount() == 1 && towers.towers.isEmpty(),
              "Missing one part must not consume any materials");
        inventory.setItem(2, new ItemStack(parts.get(2).item(), 2));
        helper.assertTrue(towers.assemble(3, 1, ItemPlan.backpack(inventory)).equals("mcpl.ok.assembled")
              && inventory.getItem(0).getCount() == 7 && inventory.getItem(1).isEmpty() && inventory.getItem(2).isEmpty(),
              "Assembly did not consume exactly the backpack parts");
        var tower = towers.towers.firstEntry().getValue();
        helper.assertTrue(towers.attach(tower.id, new ItemStack(Type.PUMP.item())).equals("mcpl.error.machine") && tower.heater == null,
              "A pump was accepted into the heater slot");
        helper.assertTrue(towers.attach(tower.id, new ItemStack(Type.HEATER.item())).equals("mcpl.ok.heater")
              && towers.power(tower.id, 7_120).equals("mcpl.ok.power"), "Tower heater configuration failed");
        var removed = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        helper.assertTrue(towers.detach(tower.id, removed::set).equals("mcpl.ok.removed") && tower.heater == null
              && MekDevices.read(removed.get()).power() == 7_120, "Detached heater lost its configured power");
        tower.output.insert(1, false);
        helper.assertTrue(towers.dismantle(tower.id, ItemPlan.backpack(inventory)).equals("mcpl.error.tower_full"),
              "A nonempty tower was dismantled");
        tower.input.insert(12, false);
        tower.batch = Batch.start(Work.pair(tower.input, 10, tower.output, 1), 1, 10, 0);
        helper.assertTrue(tower.batch != null, "Could not seed a pending tower batch");
        for (int i = 0; i < net.minecraft.world.entity.player.Inventory.INVENTORY_SIZE; i++) inventory.setItem(i, new ItemStack(Items.COBBLESTONE, 64));
        helper.assertTrue(towers.dismantle(tower.id, ItemPlan.backpack(inventory), true).equals("mcpl.error.backpack")
              && towers.towers.containsKey(tower.id) && tower.output.amount() == 1 && tower.output.reserved() == 1,
              "Full inventory caused a tower or its contents to be lost");
        inventory.clearContent();
        helper.assertTrue(towers.dismantle(tower.id, ItemPlan.backpack(inventory), true).equals("mcpl.ok.force_dismantled")
              && inventory.countItem(parts.get(0).item()) == 33 && inventory.countItem(parts.get(1).item()) == 1
              && inventory.countItem(parts.get(2).item()) == 2 && towers.towers.isEmpty() && tower.output.reserved() == 0,
              "Force dismantling did not return all parts or release the batch reservation");
        helper.succeed();
    }

    @GameTest(template = "internal_test", timeoutTicks = 100)
    public static void forceRemovalPreservesSharedAndProtectedStock(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        placeGraph(helper, origin, "fusion_fuel");
        LineBlockEntity line = helper.getBlockEntity(origin);
        var pump = line.graph.nodes.get(2);
        var bay = pump.devices();
        var filterPump = MekDevices.make(Type.PUMP.spec(0, 0, true, false), 2);
        helper.assertTrue(bay.installShared(filterPump, 2, Type.PUMP).equals("mcpl.ok.installed")
              && bay.installShared(new ItemStack(Type.PUMP.item()), 1, Type.PUMP).equals("mcpl.ok.installed")
              && bay.planNodeAllocation(Type.PUMP, 2, Upgrade.FILTER, 1).equals("mcpl.ok.maintained"), "Could not install pumps");
        var group = bay.groups().stream().filter(device -> device.spec().filter()).findFirst().orElseThrow();
        var input = pump.input();
        var output = pump.output();
        input.insert(300, false);
        output.insert(5, false);
        group.batch = Batch.start(Work.pair(input, 50, output, 1), 2, 10, 1);
        helper.assertTrue(group.batch != null && bay.groups().size() == 2,
              "Could not prepare a running grade with more than one configuration");
        group.batch.advance(1, 10);
        long oldCapacity = line.battery.capacity();
        line.battery.add(oldCapacity, false);
        var cursor = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        helper.assertTrue(bay.forceStack(Type.PUMP, 0, 3, cursor::set).equals("mcpl.error.remove_buffer")
              && input.amount() == 200 && output.amount() == 5 && output.reserved() == 2 && bay.count() == 3
              && cursor.get().isEmpty() && line.battery.stored() == oldCapacity, "Rejected removal changed stock, progress, or energy");
        helper.assertTrue(group.batch.cancel() && input.amount() == 300, "Could not cancel the fixture's remaining work");
        group.batch = null;
        input.extract(300, false);
        output.extract(5, false);
        helper.assertTrue(bay.forceStack(Type.PUMP, 0, 3, cursor::set).equals("mcpl.ok.force_removed")
              && bay.groups.isEmpty() && !bay.upgradeMaintenancePending()
              && input.capacity() == 0 && output.capacity() == 0 && input.amount() == 0 && output.amount() == 0 && output.reserved() == 0
              && oldCapacity > line.battery.capacity() && line.battery.capacity() == LineBlockEntity.BASE_CAPACITY
              && line.battery.stored() == LineBlockEntity.BASE_CAPACITY,
              "Removal after draining failed to keep the energy that fits the new capacity");
        ItemStack returned = cursor.getAndSet(ItemStack.EMPTY);
        helper.assertTrue(returned.is(Type.PUMP.item()) && returned.getCount() == 3 && !MekDevices.read(returned).spec().filter()
              && bay.withdrawable(Type.PUMP, Upgrade.FILTER) == 2, "Returned machines did not release their shared upgrades");

        bay.installShared(new ItemStack(Type.PUMP.item()), 1, Type.PUMP);
        var protectedGroup = bay.groups().iterator().next();
        var waste = new ChemicalStore(100, () -> MekanismChemicals.SPENT_NUCLEAR_WASTE);
        waste.insert(10, false);
        protectedGroup.batch = Batch.start(Work.pair(waste, 6, output, 1), 1, 10, 1);
        line.battery.add(1, false);
        long protectedEnergy = line.battery.stored();
        helper.assertTrue(!ChemicalDisposal.canDiscard(waste) && protectedGroup.batch != null
              && bay.forceStack(Type.PUMP, 0, 1, cursor::set).equals("mcpl.error.protected_material") && cursor.get().isEmpty()
              && protectedGroup.batch.remaining() == 1 && output.reserved() == 1 && waste.amount() == 4
              && protectedEnergy > LineBlockEntity.BASE_CAPACITY && line.battery.stored() == protectedEnergy,
              "Rejected force removal changed a protected batch or drained energy");
        helper.assertTrue(protectedGroup.batch.cancel(), "Could not recover the protected batch inputs");
        protectedGroup.batch = null;
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void stackRemovalDiscardsOnlyExcessFractionalEnergy(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        placeGraph(helper, origin, enrichmentFixture());
        LineBlockEntity line = helper.getBlockEntity(origin);
        var bay = line.graph.nodes.get(2).devices();
        var type = Type.ENRICHER;
        helper.assertTrue(bay.installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed")
              && bay.installShared(new ItemStack(type.item(1)), 1, type).equals("mcpl.ok.installed"), "Could not install factory grades");
        var registries = helper.getLevel().registryAccess();
        var saved = line.saveCustomOnly(registries);
        var state = saved.getCompound("mcpl_state");
        state.putLong("energy", LineBlockEntity.BASE_CAPACITY);
        state.putString("energy_fraction", "0.25");
        line.loadWithComponents(saved, registries);
        var restored = line.graph.nodes.get(2).devices();
        var cursor = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        helper.assertTrue(restored.forceStack(type, 0, 1, cursor::set).equals("mcpl.ok.force_removed")
              && line.saveCustomOnly(registries).getCompound("mcpl_state").getString("energy_fraction").equals("0.25"),
              "Stack removal discarded fractional energy that fit");
        helper.assertTrue(restored.forceStack(type, 1, 1, cursor::set).equals("mcpl.ok.force_removed")
              && line.battery.stored() == LineBlockEntity.BASE_CAPACITY
              && line.saveCustomOnly(registries).getCompound("mcpl_state").getString("energy_fraction").equals("0"),
              "Stack removal failed to discard the fractional excess at capacity");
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
        helper.assertTrue(machine.devices().installShared(MekDevices.make(model.spec(2, 0, false, false).withTier(1), 2), 2, model)
              .equals("mcpl.ok.installed") && machine.devices().planNodeAllocation(model, 2, Upgrade.SPEED, 2).equals("mcpl.ok.maintained")
              && machine.devices().deposit(model, Upgrade.SPEED, new ItemStack(speed, 3)) == 3
              && machine.installers().deposit(new ItemStack(installer, 2)) == 2, "Could not prepare equipped factory and upgrades");
        machine.input().insert(10, false);
        machine.output().insert(8, false);
        machine.devices().groups().iterator().next().batch = Batch.start(Work.pair(machine.input(), 3, machine.output(), 4), 2, 200, 1);
        helper.assertTrue(machine.input().amount() == 4, "The factory did not hold two unfinished batches");
        var towers = line.graph.nodes.get(6).towers();
        helper.assertTrue(towers.assemble(3, 1, null).equals("mcpl.ok.assembled")
              && towers.attach(1, new ItemStack(Type.HEATER.item())).equals("mcpl.ok.heater"), "Could not prepare evaporation tower");
        towers.towers.get(1).input.insert(200, false);
        towers.towers.get(1).output.insert(50, false);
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
        menu.acceptView(menu.buildView());
        long session = menu.view().getLong("session");
        long revision = line.graphRevision();
        var withoutInlet = new GraphDefinition("Without inlet", nodes.stream().filter(node -> node.id() != 1).toList(),
              List.of(new GraphDefinition.Link(2, 3)));
        var inletJson = GraphDefinition.CODEC.encodeStart(JsonOps.INSTANCE, withoutInlet).getOrThrow().toString();
        menu.applyGraph(player, new LinePackets.Edit(2, session, revision, 0, inletJson, Set.of(1)));
        helper.assertTrue(line.graphRevision() > revision && line.graph.nodes.get(2).input() == machine.input() && machine.input().amount() == 4,
              "Removing a mapped inlet removed its surviving machine's stock");
        revision = line.graphRevision();
        var manager = IRadiationManager.INSTANCE;
        double before = manager.getRadiationLevel(level, pos);
        var drops = new AABB(pos).inflate(1);
        var retained = new GraphDefinition("After recovery", List.of(enrichment.nodes().getLast()), List.of());
        var json = GraphDefinition.CODEC.encodeStart(JsonOps.INSTANCE, retained).getOrThrow().toString();
        var beforeEdit = line.saveCustomOnly(level.registryAccess());
        menu.applyGraph(player, new LinePackets.Edit(2, session, revision, 0, json, Set.of(2, 4, 6)));
        helper.assertTrue(line.saveCustomOnly(level.registryAccess()).equals(beforeEdit) && level.getEntitiesOfClass(ItemEntity.class, drops).isEmpty()
              && manager.getRadiationLevel(level, pos) == before && backpack.getItem(0).getCount() == 63,
              "A rejected edit returned or destroyed assets");
        var edit = new LinePackets.Edit(2, session, revision, 0, json, Set.of(2, 4, 5, 6));
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), level.registryAccess());
        try {
            LinePackets.Edit.CODEC.encode(buffer, edit);
            var decoded = LinePackets.Edit.CODEC.decode(buffer);
            helper.assertTrue(decoded.equals(edit) && !buffer.isReadable(), "The packet lost the chosen removal IDs");
            menu.applyGraph(player, decoded);
        } finally {
            buffer.release();
        }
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
        menu.applyGraph(player, edit);
        helper.assertTrue(level.getEntitiesOfClass(ItemEntity.class, drops).size() == dropped.size() && manager.getRadiationLevel(level, pos) == released,
              "Replaying the original edit duplicated recovered items or radiation");
        manager.removeRadiationSource(level, pos);
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void sharedUpgradeAllocationWaitsAndReturnsItems(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var destination = new BlockPos(3, 1, 1);
        placeGraph(helper, origin, "fusion_fuel");
        helper.setBlock(destination, McplMod.CONTROLLER.get());
        LineBlockEntity original = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(destination);
        var sourceBay = original.graph.nodes.get(2).devices();
        var filter = MekanismItems.FILTER_UPGRADE.asItem();
        var speed = MekanismItems.SPEED_UPGRADE.asItem();
        var bare = new ItemStack(Type.PUMP.item(), 19);
        var upgraded = MekDevices.make(Type.PUMP.spec(0, 0, true, false), 1);
        helper.assertTrue(sourceBay.installShared(bare, 19, Type.PUMP).equals("mcpl.ok.installed")
              && sourceBay.installShared(upgraded, 1, Type.PUMP).equals("mcpl.ok.installed"), "Could not install the pump group");
        helper.assertTrue(sourceBay.allocated(Type.PUMP, Upgrade.FILTER) == 0
              && sourceBay.deposit(Type.PUMP, Upgrade.FILTER, new ItemStack(filter, 15)) == 15
              && sourceBay.planNodeAllocation(Type.PUMP, 20, Upgrade.FILTER, 1).equals("mcpl.error.pool_shortage")
              && sourceBay.missing(sourceBay.allocation(Upgrade.FILTER)) == 4 && sourceBay.held(Type.PUMP, Upgrade.FILTER) == 16,
              "A shortage did not preserve the pool and active configuration");
        var registries = helper.getLevel().registryAccess();
        restored.loadWithComponents(original.saveCustomOnly(registries), registries);
        var pump = restored.graph.nodes.get(2);
        var bay = pump.devices();
        helper.assertTrue(!restored.frozen() && bay.missing(bay.allocation(Upgrade.FILTER)) == 4
              && bay.deposit(Type.PUMP, Upgrade.FILTER, new ItemStack(filter, 4)) == 4,
              "Reload lost the shortage or could not fund the saved target");
        bay.finishMaintenance();
        var filtered = bay.groups.firstEntry().getValue();
        helper.assertTrue(filtered.count() == 20 && filtered.spec().filter() && bay.withdrawable(Type.PUMP, Upgrade.FILTER) == 0,
              "Funding the target did not apply all 20 filters exactly once");
        pump.input().insert(40_000, false);
        filtered.batch = Batch.start(Work.pair(pump.input(), 1_000, pump.output(), 1), 20, 1, 0);
        helper.assertTrue(filtered.batch != null
              && bay.deposit(Type.PUMP, Upgrade.SPEED, new ItemStack(speed, 21)) == 21
              && bay.planNodeAllocation(Type.PUMP, 20, Upgrade.SPEED, 1).equals("mcpl.ok.queued")
              && bay.withdrawable(Type.PUMP, Upgrade.SPEED) == 21,
              "Staged upgrades must remain withdrawable while a batch is active");
        bay.withdraw(Type.PUMP, Upgrade.SPEED, 2);
        helper.assertTrue(bay.missing(bay.allocation(Upgrade.SPEED)) == 1 && bay.allocated(Type.PUMP, Upgrade.SPEED) == 0,
              "Withdrawing pending stock must refresh the shortage without changing active upgrades");
        bay.finishMaintenance();
        helper.assertTrue(filtered.spec().speed() == 0 && filtered.batch.remaining() == 20, "Queued upgrades changed the current batch");
        filtered.batch.advance(20, 1);
        filtered.batch = null;
        bay.finishMaintenance();
        helper.assertTrue(bay.allocation(Upgrade.SPEED) != null && bay.allocated(Type.PUMP, Upgrade.SPEED) == 0,
              "The plan applied without its missing stock");
        bay.deposit(Type.PUMP, Upgrade.SPEED, new ItemStack(speed));
        bay.finishMaintenance();
        var active = bay.groups.firstEntry().getValue();
        pump.input().extract(pump.input().amount(), false);
        pump.output().extract(pump.output().amount(), false);
        var returned = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        helper.assertTrue(active.spec().speed() == 1 && active.count() == 20
              && bay.forceStack(Type.PUMP, 0, 20, returned::set).equals("mcpl.ok.force_removed")
              && MekDevices.counts(MekDevices.read(returned.get()).spec()).isEmpty()
              && bay.withdrawable(Type.PUMP, Upgrade.FILTER) == 20
              && bay.withdrawable(Type.PUMP, Upgrade.SPEED) == 20,
              "Retrieval returned embedded upgrades or lost shared items");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void nodeUpgradesCountMachinesAcrossFactoryGrades(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var destination = new BlockPos(3, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        helper.setBlock(destination, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(destination);
        line.importBlueprint(enrichmentFixture());
        var type = Type.ENRICHER;
        var bay = line.graph.nodes.get(2).devices();
        helper.assertTrue(bay.installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed")
              && bay.installShared(new ItemStack(type.item(2), 2), 2, type).equals("mcpl.ok.installed"),
              "Could not install mixed grades");
        bay.deposit(type, Upgrade.SPEED, new ItemStack(MekanismItems.SPEED_UPGRADE.asItem(), 5));
        helper.assertTrue(bay.planNodeAllocation(type, 3, Upgrade.SPEED, 2).equals("mcpl.error.pool_shortage")
              && bay.missing(bay.allocation(Upgrade.SPEED)) == 1,
              "A factory must count as one device for upgrade allocation");
        var registries = helper.getLevel().registryAccess();
        restored.loadWithComponents(line.saveCustomOnly(registries), registries);
        bay = restored.graph.nodes.get(2).devices();
        helper.assertTrue(bay.allocation(Upgrade.SPEED) != null && bay.missing(bay.allocation(Upgrade.SPEED)) == 1,
              "The node-wide request was not restored");
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var center = restored.getBlockPos().getCenter();
        player.setPos(center.x, center.y, center.z);
        var menu = restored.createMenu(1, player.getInventory(), player);
        player.containerMenu = menu;
        menu.acceptView(menu.buildView());
        var pool = menu.view().getCompound("graph_nodes").getCompound("2").getCompound("upgrade_pools").getCompound(type.key());
        var pending = pool.getCompound("speed").getCompound("target");
        helper.assertTrue(pending.getInt("count") == 3
              && pending.getInt("level") == 2 && pending.getInt("missing") == 1
              && pool.getCompound("speed").getInt("active") == 0 && pool.getCompound("speed").getInt("free") == 5,
              "A reopened menu must synchronize the pending plan separately from the active allocation");
        helper.assertTrue(bay.planNodeAllocations(type, List.of(new UpgradeTarget(Upgrade.SPEED, 2, 1),
                    new UpgradeTarget(Upgrade.SPEED, 1, 2))).equals("mcpl.error.selection")
              && bay.allocation(Upgrade.SPEED).equals(new UpgradeTarget(Upgrade.SPEED, 3, 2)),
              "A request containing the same kind twice must leave the pending plan intact");
        bay.deposit(type, Upgrade.SPEED, new ItemStack(MekanismItems.SPEED_UPGRADE.asItem()));
        bay.finishMaintenance();
        helper.assertTrue(bay.groups().size() == 2 && bay.groups().stream().allMatch(group -> group.spec().speed() == 2)
              && bay.groups().stream().mapToInt(group -> group.count() * group.channels()).sum() == 11
              && bay.allocated(type, Upgrade.SPEED) == 6, "Upgrades did not preserve both factory grades");
        helper.assertTrue(bay.planNodeAllocation(type, 1, Upgrade.SPEED, 1).equals("mcpl.ok.maintained")
              && bay.allocated(type, Upgrade.SPEED) == 1 && bay.withdrawable(type, Upgrade.SPEED) == 5,
              "Reducing node-wide coverage did not refund the unassigned upgrades");
        helper.assertTrue(bay.planNodeAllocation(type, 3, Upgrade.SPEED, 3).equals("mcpl.error.pool_shortage"),
              "The return test must start with a pending change");
        menu.command(player, menu.request(LineMenu.POOL_RETURN, LineMenu.GRAPH_TARGET + 2, 0, 0));
        helper.assertTrue(!bay.upgradeMaintenancePending() && bay.allocated(type, Upgrade.SPEED) == 0
              && bay.withdrawable(type, Upgrade.SPEED) == 6 && menu.getCarried().isEmpty(),
              "Returning upgrades must clear the obsolete plan and refund the active stock to the node");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void upgradePlanAppliesEveryEditedKindTogether(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var destination = new BlockPos(3, 1, 1);
        placeGraph(helper, origin, "fusion_fuel");
        helper.setBlock(destination, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(destination);
        var type = Type.PUMP;
        var node = line.graph.nodes.get(2);
        var bay = node.devices();
        var energy = MekanismItems.ENERGY_UPGRADE.asItem();
        var speed = MekanismItems.SPEED_UPGRADE.asItem();
        helper.assertTrue(bay.installShared(MekDevices.make(type.spec(0, 0, true, false), 4), 4, type).equals("mcpl.ok.installed")
              && bay.planNodeAllocation(type, 4, Upgrade.FILTER, 1).equals("mcpl.ok.maintained"), "Could not install the filtered pumps");
        bay.deposit(type, Upgrade.SPEED, new ItemStack(speed, 6));
        bay.deposit(type, Upgrade.ENERGY, new ItemStack(energy));
        node.input().insert(4_000, false);
        var active = bay.groups.firstEntry().getValue();
        active.batch = Batch.start(Work.pair(node.input(), 1_000, node.output(), 1), 4, 1, 0);
        helper.assertTrue(active.batch != null, "Could not start the running batch");

        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var position = line.getBlockPos().getCenter();
        player.setPos(position.x, position.y, position.z);
        var menu = line.createMenu(1, player.getInventory(), player);
        player.containerMenu = menu;
        menu.acceptView(menu.buildView());
        int target = LineMenu.GRAPH_TARGET + 2;
        var request = menu.upgradeRequest(target, List.of(new UpgradeTarget(Upgrade.SPEED, 4, 2),
              new UpgradeTarget(Upgrade.ENERGY, 3, 2), new UpgradeTarget(Upgrade.FILTER, 2, 1)));
        var registries = helper.getLevel().registryAccess();
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
        try {
            LinePackets.UpgradePlan.CODEC.encode(buf, request);
            var decoded = LinePackets.UpgradePlan.CODEC.decode(buf);
            helper.assertTrue(decoded.equals(request), "The packet did not preserve every edit");
            menu.applyUpgrades(player, decoded);
        } finally {
            buf.release();
        }
        var pool = menu.buildView().getCompound("graph_nodes").getCompound("2").getCompound("upgrade_pools").getCompound(type.key());
        helper.assertTrue(pool.getCompound("speed").getCompound("target").getInt("missing") == 2
              && pool.getCompound("energy").getCompound("target").getInt("missing") == 5
              && pool.getCompound("filter").getCompound("target").getInt("missing") == 0
              && bay.allocated(type, Upgrade.FILTER) == 4 && bay.withdrawable(type, Upgrade.FILTER) == 0,
              "The menu must report both shortages while leaving the funded refund untouched");
        menu.applyUpgrades(player, menu.upgradeRequest(target, List.of(new UpgradeTarget(Upgrade.SPEED, 4, 1))));
        bay.deposit(type, Upgrade.ENERGY, new ItemStack(energy, 5));
        restored.loadWithComponents(line.saveCustomOnly(registries), registries);
        var reloaded = restored.graph.nodes.get(2);
        var planned = reloaded.devices();
        helper.assertTrue(!restored.frozen() && planned.allocation(Upgrade.SPEED).level() == 1
              && planned.allocation(Upgrade.ENERGY).count() == 3 && planned.allocation(Upgrade.FILTER).count() == 2
              && planned.allocationStatus().equals("mcpl.ok.queued"), "Editing one target or reloading lost the other targets or the running batch");
        planned.finishMaintenance();
        helper.assertTrue(planned.allocated(type, Upgrade.SPEED) == 0 && planned.allocated(type, Upgrade.FILTER) == 4,
              "A funded plan changed the active batch");
        var running = planned.groups.firstEntry().getValue();
        running.batch.advance(4, 1);
        running.batch = null;
        planned.finishMaintenance();
        helper.assertTrue(!planned.upgradeMaintenancePending() && reloaded.output().amount() == 4 && planned.count() == 4
              && planned.allocated(type, Upgrade.SPEED) == 4 && planned.withdrawable(type, Upgrade.SPEED) == 2
              && planned.allocated(type, Upgrade.ENERGY) == 6 && planned.withdrawable(type, Upgrade.ENERGY) == 0
              && planned.allocated(type, Upgrade.FILTER) == 2 && planned.withdrawable(type, Upgrade.FILTER) == 2,
              "The whole plan did not settle precisely after the active batch");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void machineAdmissionBalancesInstalledAndPendingUpgrades(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        placeGraph(helper, origin, enrichmentFixture());
        LineBlockEntity line = helper.getBlockEntity(origin);
        var type = Type.ENRICHER;
        var bay = line.graph.nodes.get(2).devices();
        var speed = MekanismItems.SPEED_UPGRADE.asItem();
        var first = MekDevices.make(type.spec(2, 0, false, false), 1);
        helper.assertTrue(bay.installShared(first, 1, type).equals("mcpl.ok.installed")
              && bay.planNodeAllocation(type, 1, Upgrade.SPEED, 2).equals("mcpl.ok.maintained"),
              "Could not set up an upgrade covering the full node");
        var basic = MekDevices.make(type.spec(1, 0, false, false).withTier(1), 2);
        long before = line.battery.capacity();
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var center = line.getBlockPos().getCenter();
        player.setPos(center.x, center.y, center.z);
        var menu = line.createMenu(1, player.getInventory(), player);
        player.containerMenu = menu;
        menu.acceptView(menu.buildView());
        int target = LineMenu.GRAPH_TARGET + 2;
        menu.setCarried(basic.copy());
        menu.command(player, menu.request(LineMenu.NODE_INSTALL, target, 0, -1));
        helper.assertTrue(menu.getCarried().getCount() == 2 && bay.count() == 1
              && bay.held(type, Upgrade.SPEED) == 2 && line.battery.capacity() == before
              && menu.buildView().getString("result").equals("mcpl.error.install_upgrade_shortage"),
              "The shortfall consumed the player's stack or changed the node");
        bay.deposit(type, Upgrade.SPEED, new ItemStack(speed, 2));
        menu.command(player, menu.request(LineMenu.NODE_INSTALL, target, 0, -1));
        helper.assertTrue(menu.getCarried().isEmpty() && bay.count() == 3
              && bay.allocated(type, Upgrade.SPEED) == 6 && bay.withdrawable(type, Upgrade.SPEED) == 0
              && bay.groups().stream().anyMatch(group -> group.spec().tier() == 1 && group.count() == 2),
              "Admission must supplement each factory with precisely its missing upgrade");
        var surplus = MekDevices.make(type.spec(4, 0, false, false), 1);
        helper.assertTrue(bay.installShared(surplus, 1, type).equals("mcpl.ok.installed")
              && bay.allocated(type, Upgrade.SPEED) == 8 && bay.withdrawable(type, Upgrade.SPEED) == 2,
              "Admission did not return surplus upgrades to pending stock");
        helper.assertTrue(bay.planNodeAllocation(type, 4, Upgrade.SPEED, 3).equals("mcpl.error.pool_shortage")
              && bay.installShared(surplus, 1, type).equals("mcpl.error.install_upgrade_shortage")
              && bay.allocation(Upgrade.SPEED).count() == 4, "An incompatible admission changed or bypassed the full-node plan");
        bay.deposit(type, Upgrade.SPEED, new ItemStack(speed));
        helper.assertTrue(bay.installShared(surplus, 1, type).equals("mcpl.ok.installed") && bay.allocation(Upgrade.SPEED).count() == 5,
              "A funded full-node plan did not expand to the new equipment");
        bay.finishMaintenance();
        helper.assertTrue(bay.allocated(type, Upgrade.SPEED) == 15 && bay.withdrawable(type, Upgrade.SPEED) == 0,
              "Expanded allocation did not account for every carried upgrade");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void returningUpgradesWaitsForBatchesAndSurvivesSaving(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var destination = new BlockPos(3, 1, 1);
        placeGraph(helper, origin, "fusion_fuel");
        helper.setBlock(destination, McplMod.CONTROLLER.get());
        LineBlockEntity original = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(destination);
        var type = Type.PUMP;
        var node = original.graph.nodes.get(2);
        var bay = node.devices();
        var pump = MekDevices.make(type.spec(0, 1, true, false), 2);
        helper.assertTrue(bay.installShared(pump, 2, type).equals("mcpl.ok.installed")
              && bay.planNodeAllocation(type, 2, Upgrade.FILTER, 1).equals("mcpl.ok.maintained")
              && bay.planNodeAllocation(type, 2, Upgrade.ENERGY, 1).equals("mcpl.ok.maintained"), "Could not power both filtered pumps");
        node.input().insert(2_000, false);
        var group = bay.groups.firstEntry().getValue();
        group.batch = Batch.start(Work.pair(node.input(), 1_000, node.output(), 1), 2, 1, 0);
        original.battery.add(original.battery.capacity(), false);
        long full = original.battery.stored();
        helper.assertTrue(bay.planNodeAllocation(type, 2, Upgrade.ENERGY, 0).equals("mcpl.error.energy"),
              "Applying an energy downgrade must reject a balance above the smaller capacity");
        long shortfall = bay.upgradeEnergyShortfall();
        helper.assertTrue(shortfall > 0 && bay.returnUpgrades(false).equals("mcpl.error.energy")
              && bay.upgradeEnergyShortfall() == shortfall && !bay.returningUpgrades() && !bay.upgradeMaintenancePending()
              && bay.allocated(type, Upgrade.ENERGY) == 2 && bay.withdrawable(type, Upgrade.ENERGY) == 0
              && original.battery.stored() == full && original.battery.capacity() == full,
              "Both upgrade actions must report the same shortfall without changing the battery or upgrades");
        helper.assertTrue(original.battery.spend(shortfall), "Could not use the excess energy");
        helper.assertTrue(group.batch != null && bay.returnUpgrades(false).equals("mcpl.ok.queued")
              && bay.returnUpgrades(true).equals("mcpl.ok.cancelled") && bay.allocated(type, Upgrade.ENERGY) == 2
              && bay.returnUpgrades(false).equals("mcpl.ok.queued"), "Taking upgrades changed an active batch or could not be withdrawn");
        var registries = helper.getLevel().registryAccess();
        restored.loadWithComponents(original.saveCustomOnly(registries), registries);
        var saved = restored.graph.nodes.get(2);
        var pending = saved.devices();
        helper.assertTrue(!restored.frozen() && pending.returningUpgrades() && pending.allocated(type, Upgrade.FILTER) == 2
              && pending.withdrawable(type, Upgrade.ENERGY) == 0, "Waiting withdrawal was lost or applied during load");
        restored.battery.add(shortfall, false);
        pending.finishMaintenance();
        helper.assertTrue(pending.returningUpgrades() && pending.upgradeEnergyShortfall() == shortfall
              && restored.battery.stored() == full && pending.withdrawable(type, Upgrade.ENERGY) == 0,
              "Recharging during queued maintenance must pause the return without losing stored energy or upgrades");
        restored.battery.spend(shortfall);
        var running = pending.groups.firstEntry().getValue();
        running.batch.advance(2, 1);
        running.batch = null;
        long capacityBefore = restored.battery.capacity();
        pending.finishMaintenance();
        helper.assertTrue(!pending.returningUpgrades() && pending.count() == 2
              && pending.allocated(type, Upgrade.FILTER) == 0 && pending.allocated(type, Upgrade.ENERGY) == 0
              && pending.withdrawable(type, Upgrade.FILTER) == 2 && pending.withdrawable(type, Upgrade.ENERGY) == 2
              && saved.output().amount() == 2 && capacityBefore > restored.battery.capacity()
              && restored.battery.stored() == restored.battery.capacity(), "Return lost items, output, or energy that still fits");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void installedFactoryDropsNormalizeSortingAndStillRejectContents(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var factoryPos = new BlockPos(3, 1, 1);
        placeGraph(helper, origin, enrichmentFixture());
        LineBlockEntity line = helper.getBlockEntity(origin);
        var type = Type.ENRICHER;
        var fresh = new ItemStack(type.item(1));
        helper.setBlock(factoryPos, ((BlockItem) fresh.getItem()).getBlock());
        TileEntityFactory<?> factory = helper.getBlockEntity(factoryPos);
        factory.toggleSorting();
        var drop = Block.getDrops(factory.getBlockState(), helper.getLevel(), helper.absolutePos(factoryPos), factory).getFirst();
        helper.assertTrue(drop.is(type.item(1)) && !drop.getOrDefault(MekanismDataComponents.SORTING, false).equals(
              fresh.getOrDefault(MekanismDataComponents.SORTING, false)), "Factory drop must carry a non-default sorting setting");
        var bay = line.graph.nodes.get(2).devices();
        var stocked = drop.copy();
        stocked.set(MekanismDataComponents.ATTACHED_ITEMS, new AttachedItems(List.of(new ItemStack(Items.RAW_IRON))));
        var restricted = drop.copy();
        restricted.set(MekanismDataComponents.SECURITY, SecurityMode.PRIVATE);
        helper.assertTrue(bay.installShared(stocked, 1, type).equals("mcpl.error.contents")
              && bay.installShared(restricted, 1, type).equals("mcpl.error.security") && bay.count() == 0,
              "The sorting setting must not override the contents or security checks");
        helper.assertTrue(bay.installShared(drop, 1, type).equals("mcpl.ok.installed")
              && bay.installShared(fresh, 1, type).equals("mcpl.ok.installed") && bay.groups().size() == 1,
              "Sorting must normalize to the same group as a newly crafted factory");
        var returned = new java.util.concurrent.atomic.AtomicReference<ItemStack>();
        helper.assertTrue(bay.forceStack(type, 1, 2, returned::set).equals("mcpl.ok.force_removed")
              && returned.get().getCount() == 2 && ItemStack.isSameItemSameComponents(fresh, returned.get()),
              "Returned factories must match a new stack of the same grade");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void linkPrioritiesRoundTripAndKeepUniqueEndpoints(GameTestHelper helper) {
        var preset = enrichmentFixture().graph();
        var first = preset.links().getFirst();
        var second = preset.links().getLast();
        helper.assertTrue(first.priority() == 0 && second.priority() == 0, "An omitted priority must default to zero");
        var graph = new GraphDefinition(preset.name(), preset.nodes(), List.of(first.withPriority(10), second.withPriority(-1)),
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
        var batch = group.batch;
        long stock = recipe.input().amount();
        long reservation = recipe.output().reserved();
        helper.assertTrue(batch != null && reservation > 0, "The fixture must have reserved work");

        var definition = graph.definition;
        var links = List.of(definition.links().getFirst().withPriority(8), definition.links().getLast().withPriority(-5));
        line.replaceGraph(new GraphDefinition(definition.name(), definition.nodes(), links, definition.energyFaces(), definition.inferredPorts()));
        var retained = line.graph.nodes.get(2);
        helper.assertTrue(line.graph.definition.links().equals(links) && retained.devices() == recipe.devices()
              && group.batch == batch && retained.input().amount() == stock && retained.output().reserved() == reservation,
              "Applying link priorities must keep the installed machine, input stock and reserved work");
        var outlet = line.graph.portTank(3);
        for (int tick = 0; tick <= batch.period(); tick++) line.graph.tick(line, helper.getLevel());
        helper.assertTrue(outlet.amount() == reservation, "The existing batch must settle through the updated link");
        helper.succeed();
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

    @GameTest(template = "internal_test")
    public static void gradeStackAllocatesAndRetrievesAcrossConfigurations(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var destination = new BlockPos(3, 1, 1);
        placeGraph(helper, origin, enrichmentFixture());
        helper.setBlock(destination, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(destination);
        var source = line.graph.nodes.get(2).devices();
        var type = Type.ENRICHER;
        var speed = MekanismItems.SPEED_UPGRADE.asItem();
        var energy = MekanismItems.ENERGY_UPGRADE.asItem();
        helper.assertTrue(source.installShared(new ItemStack(type.item(), 2), 2, type).equals("mcpl.ok.installed")
              && source.installShared(new ItemStack(type.item(1), 15), 15, type).equals("mcpl.ok.installed"),
              "Could not admit mixed grades");
        source.deposit(type, Upgrade.SPEED, new ItemStack(speed, 13));
        source.deposit(type, Upgrade.ENERGY, new ItemStack(energy, 2));
        helper.assertTrue(source.planNodeAllocation(type, 1, Upgrade.SPEED, 1).equals("mcpl.ok.maintained")
              && source.planNodeAllocation(type, 6, Upgrade.ENERGY, 2).equals("mcpl.error.pool_shortage")
              && source.missing(source.allocation(Upgrade.ENERGY)) == 10, "Grade allocation did not calculate exact demand");

        var registries = helper.getLevel().registryAccess();
        restored.loadWithComponents(line.saveCustomOnly(registries), registries);
        var machine = restored.graph.nodes.get(2);
        var bay = machine.devices();
        helper.assertTrue(!restored.frozen() && bay.missing(bay.allocation(Upgrade.ENERGY)) == 10, "Grade allocation was lost on reload");
        bay.deposit(type, Upgrade.ENERGY, new ItemStack(energy, 10));
        bay.finishMaintenance();
        helper.assertTrue(bay.planNodeAllocation(type, 13, Upgrade.SPEED, 1).equals("mcpl.ok.maintained")
              && bay.planNodeAllocation(type, 8, Upgrade.SPEED, 1).equals("mcpl.ok.maintained")
              && bay.allocated(type, Upgrade.SPEED) == 8 && bay.allocated(type, Upgrade.ENERGY) == 12
              && bay.withdrawable(type, Upgrade.SPEED) == 5, "Changing coverage affected the other grade or upgrade kind");

        var running = bay.groups().stream().filter(group -> group.spec().tier() == 1 && group.spec().energy() == 2).findFirst().orElseThrow();
        machine.input().insert(3L * running.count(), false);
        running.batch = Batch.start(Work.pair(machine.input(), 1, machine.output(), 1), running.count() * 3, 10, 1);
        helper.assertTrue(running.batch != null && bay.planNodeAllocation(type, 0, Upgrade.ENERGY, 0).equals("mcpl.ok.queued"),
              "Upgrade reassignment tried to change active machines");
        bay.cancelAllocations();
        int retiredSpeed = 0;
        int retiredEnergy = 0;
        for (var group : bay.groups()) {
            if (group.spec().tier() != 1) continue;
            retiredSpeed += group.spec().speed() * group.count();
            retiredEnergy += group.spec().energy() * group.count();
        }
        var cursor = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        restored.battery.add(restored.battery.capacity(), false);
        helper.assertTrue(bay.forceStack(type, 1, 15, cursor::set).equals("mcpl.ok.force_removed"),
              "Factory retrieval did not remove all configurations in the selected grade");
        var returned = cursor.get();
        helper.assertTrue(!bay.upgradeMaintenancePending() && returned.is(type.item(1)) && returned.getCount() == 15
              && MekDevices.counts(MekDevices.read(returned).spec()).isEmpty()
              && bay.allocated(type, Upgrade.SPEED) == 8 - retiredSpeed && bay.withdrawable(type, Upgrade.ENERGY) == retiredEnergy
              && restored.battery.stored() == bay.capacity() && machine.output().reserved() == 0
              && machine.output().amount() == 0, "Grade retrieval lost equipment, upgrades, or excess-only energy handling");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void nativeFactoriesEnrichInParallelAndSurvivePacking(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var destination = new BlockPos(3, 1, 1);
        placeGraph(helper, origin, enrichmentFixture());
        helper.setBlock(destination, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(destination);
        var node = line.graph.nodes.get(2);
        var bay = node.devices();
        var type = Type.ENRICHER;
        var basic = type.spec(0, 0, false, false).withTier(1);
        helper.assertTrue(bay.installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed")
              && bay.installShared(MekDevices.make(basic, 1), 1, type).equals("mcpl.ok.installed")
              && bay.installShared(new ItemStack(Type.PUMP.item()), 1, Type.PUMP).equals("mcpl.error.node_machine"),
              "The enrichment preset did not classify or restrict its equipment");
        var level = helper.getLevel();
        var inputs = line.itemPort(RelativeSide.LEFT.getDirection(line.facing()));
        helper.assertTrue(inputs.insertItem(0, new ItemStack(Items.RAW_IRON, 12), false).isEmpty(),
              "Input port did not accept the raw iron recipe material");
        line.battery.add(1_000_000, false);
        line.graph.tick(line, level);
        var factory = bay.groups.lastEntry().getValue();
        helper.assertTrue(bay.groups.firstEntry().getValue().batch.participants() == 1
              && factory.batch.participants() == 3 && factory.idle() == 0 && node.output().reserved() == 16
              && line.battery.stored() == 1_000_000 - 4 * MekDevices.stepCost(Type.ENRICHER, basic),
              "Enrichment did not start 1 ordinary and 3 factory lanes");
        var packed = Block.getDrops(line.getBlockState(), level, line.getBlockPos(), line).getFirst();
        helper.assertTrue(packed.is(McplMod.CONTROLLER_ITEM.get()), "Enrichment did not pack into the common controller item");
        McplMod.CONTROLLER.get().setPlacedBy(level, restored.getBlockPos(), restored.getBlockState(), null, packed);
        var resumed = restored.graph.nodes.get(2);
        helper.assertTrue(!restored.frozen() && resumed.output().reserved() == 16
              && resumed.devices().groups.lastEntry().getValue().spec().tier() == 1, "Factory grade or work was lost during packing");
        int period = MekDevices.itemProcessingPeriod(basic);
        for (int tick = 0; tick < period; tick++) restored.graph.tick(restored, level);
        var outputs = restored.itemPort(RelativeSide.RIGHT.getDirection(restored.facing()));
        ItemStack dust = outputs.extractItem(0, 64, false);
        helper.assertTrue(dust.getCount() == 16 && ItemStack.isSameItemSameComponents(dust, node.definition().outputItem())
              && resumed.input().amount() == 0, "Parallel lanes did not produce the real Mek recipe output");
        var returned = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        helper.assertTrue(resumed.devices().forceStack(type, 1, 1, returned::set).equals("mcpl.ok.force_removed")
              && returned.get().is(type.item(1)), "Returning a factory lost its grade");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void extrasFactoryTiersAreOptionalAndPreserveWork(GameTestHelper helper) {
        var type = Type.ENRICHER;
        boolean loaded = ModList.get().isLoaded("mekanism_extras");
        helper.assertTrue(type.tierCount() == (loaded ? 9 : 5), "The equipment page exposed the wrong enrichment tiers");
        if (!loaded) {
            helper.succeed();
            return;
        }
        var origin = new BlockPos(1, 1, 1);
        var destination = new BlockPos(3, 1, 1);
        placeGraph(helper, origin, enrichmentFixture());
        helper.setBlock(destination, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(destination);
        var item = net.minecraft.core.registries.BuiltInRegistries.ITEM.get(ResourceLocation.parse("mekanism_extras:absolute_enriching_factory"));
        var node = line.graph.nodes.get(2);
        helper.assertTrue(item != Items.AIR && type.item(5) == item
              && node.devices().installShared(new ItemStack(item), 1, type).equals("mcpl.ok.installed"), "Could not admit the Extra factory");
        line.itemPort(RelativeSide.LEFT.getDirection(line.facing())).insertItem(0, new ItemStack(Items.RAW_IRON, 33), false);
        biomassTick(line, helper.getLevel());
        var group = node.devices().groups.firstEntry().getValue();
        helper.assertTrue(group.channels() == 11 && group.batch != null && group.batch.participants() == 11,
              "The absolute factory did not start eleven lanes");
        var registries = helper.getLevel().registryAccess();
        restored.loadWithComponents(line.saveCustomOnly(registries), registries);
        var resumed = restored.graph.nodes.get(2);
        helper.assertTrue(!restored.frozen() && resumed.devices().groups.firstEntry().getValue().batch.participants() == 11,
              "Saving and reloading lost Extra equipment or its active lanes");
        for (int tick = 0; tick < group.batch.period(); tick++) biomassTick(restored, helper.getLevel());
        var output = restored.itemPort(RelativeSide.RIGHT.getDirection(restored.facing())).extractItem(0, 64, false);
        var cursor = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        helper.assertTrue(output.getCount() == 44 && resumed.devices().forceStack(type, 5, 1, cursor::set).equals("mcpl.ok.force_removed")
              && ItemStack.isSameItemSameComponents(new ItemStack(item), cursor.get()),
              "The absolute factory did not produce the recipe output or return its original item");
        helper.assertTrue(resumed.devices().installShared(new ItemStack(type.item(4)), 1, type).equals("mcpl.ok.installed")
              && resumed.installers().deposit(new ItemStack(MekDevices.factoryInstaller(4))) == 1, "The absolute installer could not enter the slot");
        runInstallerBatch(resumed.installers());
        helper.assertTrue(resumed.devices().groups.firstEntry().getValue().spec().tier() == 5
              && resumed.installers().stock() == 0, "The in-node installer did not promote an Ultimate factory to Absolute");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void moreMachineReactionFactoryIsOptionalAndUsesThreeLanes(GameTestHelper helper) {
        var type = Type.REACTION_CHAMBER;
        boolean loaded = ModList.get().isLoaded("mekmm");
        boolean extra = ModList.get().isLoaded("mekanism_extras");
        helper.assertTrue(type.tierCount() == (loaded ? extra ? 9 : 5 : 1) && type.supportsFactories() == loaded,
              "The reaction equipment page exposed tiers that are not registered");
        if (!loaded) {
            helper.succeed();
            return;
        }
        var origin = new BlockPos(1, 1, 1);
        var destination = new BlockPos(3, 1, 1);
        placeGraph(helper, origin, "ethene");
        helper.setBlock(destination, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(destination);
        var item = net.minecraft.core.registries.BuiltInRegistries.ITEM.get(ResourceLocation.parse("mekmm:basic_pressurised_reacting_factory"));
        var node = line.graph.nodes.get(5);
        helper.assertTrue(item != Items.AIR && item == type.item(1)
              && node.devices().installShared(new ItemStack(item), 1, type).equals("mcpl.ok.installed"), "Could not admit the MekMM factory");
        node.input().insert(6, false);
        node.tanks().get(GraphRecipes.FLUID_IN).insert(2_000, false);
        node.tanks().get(GraphRecipes.SECOND_IN).insert(300, false);
        biomassTick(line, helper.getLevel());
        var factory = node.devices().groups.firstEntry().getValue();
        helper.assertTrue(factory.channels() == 3 && factory.batch != null && factory.batch.participants() == 3 && factory.batch.period() == 100,
              "The reaction factory did not reserve three complete native recipe operations");
        var registries = helper.getLevel().registryAccess();
        restored.loadWithComponents(line.saveCustomOnly(registries), registries);
        var resumed = restored.graph.nodes.get(5);
        helper.assertTrue(!restored.frozen() && resumed.devices().groups.firstEntry().getValue().batch.participants() == 3,
              "Saving and reloading lost the reaction factory or its reserved operations");
        for (int tick = 0; tick < factory.batch.period(); tick++) biomassTick(restored, helper.getLevel());
        var cursor = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        helper.assertTrue(restored.graph.portTank(6).amount() == 300 && restored.graph.portTank(7).amount() == 3,
              "The reaction factory did not produce both outputs");
        helper.assertTrue(resumed.devices().forceStack(type, 1, 1, cursor::set).equals("mcpl.error.remove_buffer") && cursor.get().isEmpty(),
              "Removing the last factory must reject any stored materials");
        resumed.tanks().values().forEach(tank -> tank.extract(tank.amount(), false));
        helper.assertTrue(resumed.devices().forceStack(type, 1, 1, cursor::set).equals("mcpl.ok.force_removed")
              && ItemStack.isSameItemSameComponents(new ItemStack(item), cursor.get())
              && restored.graph.portTank(6).capacity() == 0 && restored.graph.portTank(7).capacity() == 0,
              "An empty factory must return its original item and its final removal must leave zero storage");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void moreMachineFactoriesUseOnlyExistingNodeTypes(GameTestHelper helper) {
        boolean more = ModList.get().isLoaded("mekmm");
        boolean extra = ModList.get().isLoaded("mekanism_extras");
        for (Type type : List.of(Type.OXIDIZER, Type.DISSOLUTION, Type.WASHER, Type.REACTION_CHAMBER,
              Type.CRYSTALLIZER, Type.CENTRIFUGE, Type.PIGMENT_EXTRACTOR, Type.PAINTER)) {
            int tiers = more ? extra ? 9 : 5 : 1;
            helper.assertTrue(type.tierCount() == tiers && type.supportsFactories() == more, "Wrong factory tiers for " + type);
            for (int tier = 1; tier < tiers; tier++) {
                var stack = new ItemStack(type.item(tier));
                var equipment = MekDevices.read(stack);
                helper.assertTrue(equipment.type() == type && equipment.spec().tier() == tier && type.capacity(equipment.spec()) > 0,
                      "The factory item could not be normalized or had no battery for " + type + " tier " + tier);
            }
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void extraStackUpgradesIncreaseWorkOnlyOnEligibleFactories(GameTestHelper helper) {
        var stacking = MekDevices.upgradeItems().keySet().stream().filter(MekDevices::isStackingUpgrade).findFirst();
        if (!ModList.get().isLoaded("mekanism_extras")) {
            helper.assertTrue(stacking.isEmpty(), "An absent add-on exposed its upgrade slot");
            helper.succeed();
            return;
        }
        helper.assertTrue(stacking.isPresent(), "Extra did not expose a registered stacking upgrade");
        Upgrade upgrade = stacking.orElseThrow();
        var type = Type.ENRICHER;
        var origin = new BlockPos(1, 1, 1);
        var destination = new BlockPos(3, 1, 1);
        placeGraph(helper, origin, enrichmentFixture());
        helper.setBlock(destination, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(destination);
        var node = line.graph.nodes.get(2);
        var bay = node.devices();
        var stock = MekDevices.make(MekDevices.withUpgrade(type.spec(0, 0, false, false).withTier(5), upgrade, 2), 1);
        helper.assertTrue(bay.installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed")
              && bay.installShared(stock, 1, type).equals("mcpl.ok.installed") && bay.eligible(upgrade) == 1
              && bay.withdrawable(type, upgrade) == 2 && bay.allocated(type, upgrade) == 0,
              "The high-tier factory must normalize its two carried upgrades independently of the ordinary machine");
        helper.assertTrue(bay.planNodeAllocation(type, 2, upgrade, 1).equals("mcpl.error.selection")
              && bay.planNodeAllocation(type, 1, upgrade, 2).equals("mcpl.ok.maintained")
              && node.input().capacity() == (1 + 11 * 8L) * Items.RAW_IRON.getDefaultMaxStackSize(),
              "Stacking upgrades must not resize the ordinary or Extras processing slots");
        node.input().insert(135, false);
        biomassTick(line, helper.getLevel());
        var factory = bay.groups.values().stream().filter(group -> group.spec().tier() == 5).findFirst().orElseThrow();
        helper.assertTrue(factory.batch != null && factory.batch.participants() == 44 && factory.idle() == 0
              && node.output().reserved() == 180, "A single batch should process four work items in each of the eleven factory channels");
        var registries = helper.getLevel().registryAccess();
        restored.loadWithComponents(line.saveCustomOnly(registries), registries);
        var resumed = restored.graph.nodes.get(2);
        helper.assertTrue(!restored.frozen() && resumed.output().reserved() == 180 && resumed.devices().allocated(type, upgrade) == 2,
              "Reloading lost the installed stack parts or the higher batch size");
        for (int tick = 0; tick < factory.batch.period(); tick++) biomassTick(restored, helper.getLevel());
        var returned = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        helper.assertTrue(restored.graph.portTank(3).amount() == 180,
              "The restored factory did not finish all the reserved work");
        resumed.output().extract(116, false);
        helper.assertTrue(resumed.devices().forceStack(type, 5, 1, returned::set).equals("mcpl.ok.force_removed")
              && resumed.output().capacity() == 64 && resumed.output().amount() == 64
              && MekDevices.read(returned.get()).spec().stack() == 0 && resumed.devices().withdrawable(type, upgrade) == 2,
              "Returning the normalized factory did not preserve both upgrade items");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void tierInstallersReserveExactMachinesAndConsumeOnConversion(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var destination = new BlockPos(3, 1, 1);
        placeGraph(helper, origin, enrichmentFixture());
        helper.setBlock(destination, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(destination);
        var node = line.graph.nodes.get(2);
        var devices = node.devices();
        Type type = Type.ENRICHER;
        helper.assertTrue(devices.installShared(new ItemStack(type.item(), 2), 2, type).equals("mcpl.ok.installed")
              && devices.installShared(new ItemStack(type.item(1)), 1, type).equals("mcpl.ok.installed"),
              "Could not install tier conversion equipment");
        helper.assertTrue(devices.deposit(type, Upgrade.SPEED, new ItemStack(MekanismItems.SPEED_UPGRADE.asItem())) == 1
              && devices.planNodeAllocation(type, 1, Upgrade.SPEED, 1).equals("mcpl.ok.maintained"),
              "Could not split the two ordinary devices");
        var bay = node.installers();
        helper.assertTrue(bay.deposit(new ItemStack(MekDevices.factoryInstaller(2))) == 1, "Could not insert the mismatched installer");
        bay.tick();
        helper.assertTrue(bay.status().equals("mcpl.factory.no_candidates") && !bay.busy() && bay.stock() == 1,
              "An installer for which there was no prerequisite grade was consumed");
        bay.withdraw(1);
        node.input().insert(3, false);
        line.battery.add(1_000_000, false);
        line.graph.tick(line, helper.getLevel());
        helper.assertTrue(devices.groups().stream().anyMatch(group -> group.spec().tier() == 0 && group.batch != null), "The first ordinary group did not begin its batch");
        var basicInstallers = new ItemStack(MekDevices.factoryInstaller(0), 2);
        helper.assertTrue(bay.deposit(basicInstallers) == 2, "Could not insert both installers");
        bay.tick();
        helper.assertTrue(bay.status().equals("mcpl.ok.queued") && bay.progress() == 0
              && bay.stock() == 2 && bay.free() == 0 && bay.withdrawalStack().getCount() == 2,
              "A batch with active machines must wait and allow its reserved installers to be retrieved");
        bay.withdraw(2);
        helper.assertTrue(!bay.busy() && bay.stock() == 0, "Retrieving the reserved stack must cancel the batch");
        bay.deposit(basicInstallers);
        bay.tick();
        var registries = helper.getLevel().registryAccess();
        restored.loadWithComponents(line.saveCustomOnly(registries), registries);
        var reloaded = restored.graph.nodes.get(2);
        var resumed = reloaded.installers();
        helper.assertTrue(!restored.frozen() && resumed.busy() && resumed.stock() == 2 && resumed.free() == 0,
              "Saved conversion lost its reservation");
        for (int tick = 0; tick < 200 + FactoryInstallers.INSTALL_TICKS; tick++) restored.graph.tick(restored, helper.getLevel());
        helper.assertTrue(!resumed.busy() && resumed.stock() == 0 && restored.graph.portTank(3).amount() == 4
              && reloaded.devices().groups().stream().allMatch(group -> group.spec().tier() == 1)
              && reloaded.devices().groups().stream().mapToInt(DeviceBay.Group::count).sum() == 3
              && reloaded.devices().allocated(type, Upgrade.SPEED) == 1,
              "Conversion lost equipment, material, or upgrades, or charged the wrong number of installers");
        int firstBasic = reloaded.devices().groups.firstKey();
        helper.assertTrue(resumed.deposit(new ItemStack(MekDevices.factoryInstaller(1))) == 1, "Could not insert the advanced installer");
        runInstallerBatch(resumed);
        helper.assertTrue(reloaded.devices().groups.get(firstBasic).count() == 1
              && reloaded.devices().groups().stream().anyMatch(group -> group.spec().tier() == 2 && group.spec().speed() == 0),
              "Advanced installer did not convert the first eligible basic group");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void tierInstallerRunsOneProgressForTheWholeBatch(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var destination = new BlockPos(3, 1, 1);
        placeGraph(helper, origin, enrichmentFixture());
        helper.setBlock(destination, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(destination);
        var node = line.graph.nodes.get(2);
        var type = Type.ENRICHER;
        var advancedInstaller = MekDevices.factoryInstaller(1);
        helper.assertTrue(node.devices().installShared(new ItemStack(type.item(1), 8), 8, type).equals("mcpl.ok.installed")
              && node.installers().deposit(new ItemStack(advancedInstaller, 3)) == 3, "Could not stage three installers for eight factories");
        int beforeSave = FactoryInstallers.INSTALL_TICKS - 1;
        for (int tick = 0; tick < beforeSave; tick++) node.installers().tick();
        helper.assertTrue(node.installers().progress() == beforeSave && node.installers().plannedCount() == 3
              && node.installers().stock() == 3 && node.devices().groups.firstEntry().getValue().count() == 8,
              "A batch must leave all three installers and all eight factories intact until the end of a single progress");
        var registries = helper.getLevel().registryAccess();
        restored.loadWithComponents(line.saveCustomOnly(registries), registries);
        var reloaded = restored.graph.nodes.get(2);
        helper.assertTrue(!restored.frozen() && reloaded.installers().progress() == beforeSave, "Installation progress was lost on reload");
        reloaded.installers().tick();
        helper.assertTrue(reloaded.installers().stock() == 0
              && reloaded.devices().groups().stream().anyMatch(group -> group.spec().tier() == 1 && group.count() == 5)
              && reloaded.devices().groups().stream().anyMatch(group -> group.spec().tier() == 2 && group.count() == 3),
              "Three of eight factories must convert and consume all three installers on the same tick");

        var other = new BlockPos(5, 1, 1);
        placeGraph(helper, other, enrichmentFixture());
        LineBlockEntity smallerLine = helper.getBlockEntity(other);
        var smaller = smallerLine.graph.nodes.get(2);
        helper.assertTrue(smaller.devices().installShared(new ItemStack(type.item(1), 3), 3, type).equals("mcpl.ok.installed")
              && smaller.installers().deposit(new ItemStack(advancedInstaller, 8)) == 8, "Could not stage eight installers for three factories");
        runInstallerBatch(smaller.installers());
        smaller.installers().tick();
        helper.assertTrue(!smaller.installers().busy() && smaller.installers().stock() == 5
              && smaller.installers().withdrawalStack().getCount() == 5 && smaller.devices().groups().size() == 1
              && smaller.devices().groups.firstEntry().getValue().spec().tier() == 2
              && smaller.devices().count() == 3, "Only three installers should be spent when eight are supplied for three factories");
        helper.succeed();
    }

    private static void runInstallerBatch(FactoryInstallers installers) {
        for (int tick = 0; tick < FactoryInstallers.INSTALL_TICKS; tick++) installers.tick();
    }

    @GameTest(template = "internal_test")
    public static void empoweredUpgradePlanUsesEachDevicesFinalPrerequisites(GameTestHelper helper) {
        var speed = MekDevices.empoweredSpeed();
        var energy = MekDevices.empoweredEnergy();
        if (speed == null || energy == null) {
            helper.succeed();
            return;
        }
        var position = new BlockPos(1, 1, 1);
        var originalPos = new BlockPos(3, 1, 1);
        var copy = new BlockPos(5, 1, 1);
        placeGraph(helper, position, enrichmentFixture());
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        var type = Type.ENRICHER;
        helper.setBlock(originalPos, ((BlockItem) type.item(1)).getBlock());
        TileEntityMekanism original = helper.getBlockEntity(originalPos);
        LineBlockEntity line = helper.getBlockEntity(position);
        LineBlockEntity restored = helper.getBlockEntity(copy);
        int ordinarySpeed = Upgrade.SPEED.getMax(), ordinaryEnergy = Upgrade.ENERGY.getMax();
        original.getComponent().addUpgrades(Upgrade.SPEED, ordinarySpeed);
        original.getComponent().addUpgrades(Upgrade.ENERGY, ordinaryEnergy);
        original.getComponent().addUpgrades(speed, 4);
        original.getComponent().addUpgrades(energy, 3);
        var drop = Block.getDrops(original.getBlockState(), helper.getLevel(), original.getBlockPos(), original).getFirst();
        var imported = MekDevices.read(drop);
        helper.assertTrue(imported.spec().empoweredSpeed() == 4 && imported.spec().empoweredEnergy() == 3,
              "The native factory drop must retain both kinds of empowered upgrades");
        var bay = line.graph.nodes.get(2).devices();
        helper.assertTrue(bay.installShared(drop, 1, type).equals("mcpl.ok.installed")
              && bay.installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed")
              && bay.withdrawable(type, speed) == 4 && bay.withdrawable(type, energy) == 3,
              "Both grades must share the ordinary and empowered upgrade stocks");
        helper.assertTrue(bay.planNodeAllocation(type, 1, speed, 4).equals("mcpl.error.empowered_prerequisite")
              && bay.allocated(type, speed) == 0, "An unqualified device must not consume an empowered upgrade");
        helper.assertTrue(bay.planNodeAllocations(type, List.of(new UpgradeTarget(energy, 1, 3),
              new UpgradeTarget(Upgrade.SPEED, 1, ordinarySpeed), new UpgradeTarget(Upgrade.ENERGY, 1, ordinaryEnergy)))
              .equals("mcpl.ok.maintained") && bay.qualified(speed) == 1 && bay.qualified(energy) == 1
              && bay.allocated(type, speed) == 4 && bay.allocated(type, energy) == 3,
              "One application must resolve both ordinary prerequisites before the empowered upgrades");
        var registry = helper.getLevel().registryAccess();
        restored.loadWithComponents(line.saveCustomOnly(registry), registry);
        var loaded = restored.graph.nodes.get(2).devices();
        helper.assertTrue(!restored.frozen() && loaded.allocated(type, speed) == 4 && loaded.allocated(type, energy) == 3,
              "Both empowered allocations must survive save and load");
        helper.assertTrue(loaded.planNodeAllocation(type, 1, Upgrade.SPEED, ordinarySpeed - 1).equals("mcpl.ok.maintained")
              && loaded.allocated(type, speed) == 0 && loaded.withdrawable(type, speed) == 4 && loaded.allocated(type, energy) == 3,
              "Lowering ordinary speed must refund empowered speed without changing empowered energy");
        for (int tier : new int[]{0, 1}) loaded.forceStack(type, tier, 1, returned ->
              helper.assertTrue(returned.getComponentsPatch().isEmpty(), "Recovered machines must be normalized"));
        helper.assertTrue(loaded.count() == 0 && loaded.withdrawable(type, energy) == 3,
              "Recovering the machines must refund the remaining empowered upgrades");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void empoweredCurvesMatchRealMachineCapacityPowerAndCycles(GameTestHelper helper) throws ReflectiveOperationException {
        var empoweredSpeed = MekDevices.empoweredSpeed();
        var empoweredEnergy = MekDevices.empoweredEnergy();
        if (empoweredSpeed == null || empoweredEnergy == null) {
            helper.succeed();
            return;
        }
        var block = MekanismBlocks.ENRICHMENT_CHAMBER.get();
        var original = (TileEntityMekanism) ((EntityBlock) block).newBlockEntity(BlockPos.ZERO, block.defaultBlockState());
        int ordinaryEnergy = Math.min(16, Upgrade.ENERGY.getMax());
        original.getComponent().addUpgrades(Upgrade.SPEED, 8);
        original.getComponent().addUpgrades(Upgrade.ENERGY, ordinaryEnergy);
        var energyContainer = (mekanism.common.capabilities.energy.MachineEnergyContainer<?>) original.getEnergyContainers(null).getFirst();
        helper.assertTrue(MekDevices.stepCost(Type.ENRICHER, Type.ENRICHER.spec(8, ordinaryEnergy, false, false))
              == energyContainer.getEnergyPerTick(), "The ordinary offset must match the native 8 Speed and 16 Energy case");
        for (Type type : DeviceBay.NODE_TYPES) {
            for (int tier = 0; tier <= DeviceGroup.ADVANCED_PUMP_VARIANT; tier++) {
                if (!type.available(tier)) continue;
                var nativeBlock = ((BlockItem) type.item(tier)).getBlock();
                var nativeTile = (TileEntityMekanism) ((EntityBlock) nativeBlock).newBlockEntity(BlockPos.ZERO, nativeBlock.defaultBlockState());
                int speed = type.supports(tier, Upgrade.SPEED) ? Upgrade.SPEED.getMax() : 0;
                int energy = type.supports(tier, Upgrade.ENERGY) ? Upgrade.ENERGY.getMax() : 0;
                int reinforcedSpeed = type.supports(tier, empoweredSpeed) ? empoweredSpeed.getMax() : 0;
                int reinforcedEnergy = type.supports(tier, empoweredEnergy) ? empoweredEnergy.getMax() : 0;
                helper.assertTrue((reinforcedSpeed > 0) == (speed > 0 && nativeTile.supportsUpgrade(empoweredSpeed))
                      && (reinforcedEnergy > 0) == (energy > 0 && nativeTile.supportsUpgrade(empoweredEnergy)),
                      type + " tier " + tier + ": native reinforced upgrade support differs");
                if (speed > 0) nativeTile.getComponent().addUpgrades(Upgrade.SPEED, speed);
                if (energy > 0) nativeTile.getComponent().addUpgrades(Upgrade.ENERGY, energy);
                if (reinforcedSpeed > 0) nativeTile.getComponent().addUpgrades(empoweredSpeed, reinforcedSpeed);
                if (reinforcedEnergy > 0) nativeTile.getComponent().addUpgrades(empoweredEnergy, reinforcedEnergy);
                var spec = type.spec(speed, energy, false, false).withTier(tier).withEmpowered(reinforcedSpeed, reinforcedEnergy);
                String kind = type + " tier " + tier;
                for (var container : nativeTile.getEnergyContainers(null)) {
                    if (!(container instanceof mekanism.common.capabilities.energy.MachineEnergyContainer<?> machineEnergy)) continue;
                    long cost = type == Type.SEPARATOR ? MekDevices.separatorStepCost(spec, machineEnergy.getBaseEnergyPerTick())
                          : MekDevices.stepCost(type, spec);
                    helper.assertTrue(type.capacity(spec) == machineEnergy.getMaxEnergy(), kind + ": native storage differs");
                    helper.assertTrue(cost == machineEnergy.getEnergyPerTick(), kind + ": native unit cost " + machineEnergy.getEnergyPerTick() + ", controller " + cost);
                }
                if (speed > 0) {
                    int ticks = MekanismUtils.getTicks(nativeTile, 200);
                    helper.assertTrue(MekDevices.progressPeriod(spec, 200) == Math.max(1, ticks), kind + ": native duration differs");
                }
                if (type == Type.PUMP) {
                    var output = nativeTile.getClass().getDeclaredMethod("getOutput", net.minecraft.world.level.material.Fluid.class, boolean.class);
                    output.setAccessible(true);
                    var heavyWater = (FluidStack) output.invoke(nativeTile, Fluids.WATER, true);
                    helper.assertTrue(MekDevices.pumpHeavyWaterAmount(spec) == heavyWater.getAmount(), kind + ": native heavy-water yield differs");
                }
                if (spec.large() && type != Type.NUCLEOSYNTHESIZER) {
                    var baseline = nativeTile.getClass().getDeclaredField("baselineMaxOperations");
                    baseline.setAccessible(true);
                    long expected = baseline.getInt(nativeTile);
                    if (type != Type.ACTIVATOR) expected *= 4L * Math.max(1, speed);
                    long actual = type == Type.ACTIVATOR ? MekDevices.solarParallelism(spec) : MekDevices.immediateOperations(spec);
                    helper.assertTrue(expected == actual, kind + ": native parallelism " + expected + ", controller " + actual);
                }
            }
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void unleashedUpgradeCurvesMatchEverySupportedNativeDevice(GameTestHelper helper) {
        helper.assertTrue(new UpgradeTarget(Upgrade.SPEED, 64, Integer.MAX_VALUE).required() == 64L * Integer.MAX_VALUE,
              "Upgrade requirements must not wrap when an addon sets a high upgrade limit");
        if (!ModList.get().isLoaded("mekanism_unleashed")) {
            helper.succeed();
            return;
        }
        int limit = Upgrade.SPEED.getMax();
        helper.assertTrue(limit == Upgrade.ENERGY.getMax() && limit == MekDevices.upgradeLimit(Upgrade.SPEED),
              "The controller must use the installed addon's upgrade limit");
        for (Type type : DeviceBay.NODE_TYPES) {
            for (int tier = 0; tier <= DeviceGroup.ADVANCED_PUMP_VARIANT; tier++) {
                if (!type.available(tier)) continue;
                for (int level : new int[]{0, 8, 16, 32}) {
                    if (level <= limit) verifyUnleashedDevice(helper, type, tier, level, level);
                }
                if (limit >= 16) verifyUnleashedDevice(helper, type, tier, 8, 16);
            }
        }
        if (Type.SEPARATOR.available(DeviceGroup.LARGE_VARIANT) && limit >= 32) {
            int large = DeviceGroup.LARGE_VARIANT;
            long operations = 128L << 32;
            for (var type : List.of(Type.SEPARATOR, Type.INFUSER, Type.ROTARY, Type.PIGMENT_MIXER)) {
                helper.assertTrue(MekDevices.immediateOperations(type.spec(32, 0, false, false).withTier(large)) == operations,
                      type + " lost theoretical operations above int range");
            }
            helper.assertTrue(MekDevices.solarParallelism(Type.ACTIVATOR.spec(32, 0, false, false).withTier(large)) == 1L << 32,
                  "The large solar activator must retain all theoretical channels");
            helper.assertTrue(!Type.NUCLEOSYNTHESIZER.supports(large, Upgrade.SPEED) && !Type.NUCLEOSYNTHESIZER.supports(large, Upgrade.ENERGY)
                  && MekDevices.progressOperations(Type.NUCLEOSYNTHESIZER.spec(0, 0, false, false).withTier(large), 400) == 64,
                  "The large nucleosynthesizer only supports muffling and keeps its fixed channels");
        }
        helper.succeed();
    }

    private static void verifyUnleashedDevice(GameTestHelper helper, Type type, int tier, int requestedSpeed, int requestedEnergy) {
        var block = ((BlockItem) type.item(tier)).getBlock();
        var tile = (TileEntityMekanism) ((EntityBlock) block).newBlockEntity(BlockPos.ZERO, block.defaultBlockState());
        var base = type.spec(0, 0, false, false).withTier(tier);
        int speed = tile.supportsUpgrade(Upgrade.SPEED) ? requestedSpeed : 0;
        int energy = tile.supportsUpgrade(Upgrade.ENERGY) ? requestedEnergy : 0;
        if (speed != 0) tile.getComponent().addUpgrades(Upgrade.SPEED, speed);
        if (energy != 0) tile.getComponent().addUpgrades(Upgrade.ENERGY, energy);
        var spec = type.spec(speed, energy, false, false).withTier(tier);
        String device = type + " tier " + tier + ", Speed " + speed + ", Energy " + energy;
        helper.assertTrue(type.valid(spec), device + " could not use its native upgrades");
        long storage = type.capacity(base);
        helper.assertTrue(type.capacity(spec) == MekanismUtils.getMaxEnergy(tile, storage), device + " storage differs from the native curve");
        long usage = MekDevices.stepCost(type, base);
        helper.assertTrue(MekDevices.stepCost(type, spec) == MekanismUtils.getEnergyPerTick(tile, usage), device + " energy use differs from the native curve");
        if (type == Type.PUMP) {
            int ticks = MekanismUtils.getTicks(tile, 19);
            helper.assertTrue(MekDevices.pumpPeriod(spec) == Math.max(1, ticks)
                  && MekDevices.pumpOperations(spec) == (ticks < 0 ? 1L - ticks : 1), device + " pump batch differs from the native timing");
        } else if (tile instanceof mekanism.common.tile.prefab.TileEntityProgressMachine<?> || tile instanceof TileEntityFactory<?>) {
            int baseTicks = TileEntityElectricMachine.BASE_TICKS_REQUIRED;
            boolean singleOperation = tier == 0 && (type == Type.ENRICHER || type == Type.CRUSHER || type == Type.SMELTER || type == Type.OXIDIZER);
            int operations = type == Type.NUCLEOSYNTHESIZER && tier == DeviceGroup.LARGE_VARIANT ? 64
                  : singleOperation ? 1 : MekanismUtils.getOperationsPerTick(tile, baseTicks, 1);
            helper.assertTrue(MekDevices.progressPeriod(spec, baseTicks) == MekanismUtils.getTicks(tile, baseTicks)
                  && MekDevices.progressOperations(spec, baseTicks) == operations,
                  device + " cycle differs from the native curve");
        }
    }

    @GameTest(template = "internal_test")
    public static void unleashedStandaloneEnricherMatchesNativeProduction(GameTestHelper helper) {
        if (!ModList.get().isLoaded("mekanism_unleashed")) {
            helper.succeed();
            return;
        }
        var position = new BlockPos(1, 1, 1);
        var nativePosition = new BlockPos(3, 1, 1);
        var level = helper.getLevel();
        for (int upgrades : new int[]{0, 8, 16, 32}) {
            if (upgrades > Upgrade.SPEED.getMax()) continue;
            helper.setBlock(position, Blocks.AIR);
            helper.setBlock(nativePosition, Blocks.AIR);
            placeGraph(helper, position, enrichmentFixture());
            helper.setBlock(nativePosition, MekanismBlocks.ENRICHMENT_CHAMBER.get());
            LineBlockEntity line = helper.getBlockEntity(position);
            TileEntityElectricMachine original = helper.getBlockEntity(nativePosition);
            var node = line.graph.nodes.get(2);
            var type = Type.ENRICHER;
            var spec = type.spec(upgrades, upgrades, false, false);
            var devices = node.devices();
            helper.assertTrue(devices.installShared(MekDevices.make(spec, 1), 1, type).equals("mcpl.ok.installed"),
                  "Could not install the enrichment chamber");
            if (upgrades > 0) {
                original.getComponent().addUpgrades(Upgrade.SPEED, upgrades);
                original.getComponent().addUpgrades(Upgrade.ENERGY, upgrades);
                devices.planNodeAllocations(type,
                      List.of(new UpgradeTarget(Upgrade.SPEED, 1, upgrades), new UpgradeTarget(Upgrade.ENERGY, 1, upgrades)));
            }
            original.getInventorySlots(null).getFirst().setStack(node.definition().inputItem().copyWithCount(30));
            var originalEnergy = original.getEnergyContainer();
            originalEnergy.setEnergy(originalEnergy.getMaxEnergy());
            node.input().insert(30, false);
            line.battery.add(line.battery.capacity(), false);
            long initialEnergy = line.battery.stored();
            int period = original.getTicksRequired();
            for (int tick = 0; tick < period; tick++) {
                TileEntityMekanism.tickServer(level, original.getBlockPos(), original.getBlockState(), original);
                line.graph.tick(line, level);
            }
            var slots = original.getInventorySlots(null);
            helper.assertTrue(slots.get(1).getCount() > 0 && node.output().amount() == slots.get(1).getCount()
                  && node.input().amount() == slots.getFirst().getCount()
                  && initialEnergy - line.battery.stored() == originalEnergy.getMaxEnergy() - originalEnergy.getEnergy(),
                  "The standalone enrichment chamber differs in production or power at " + upgrades + " upgrades");
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void unleashedPumpSettlesBatchesAndPersistsUpgrades(GameTestHelper helper) {
        if (!ModList.get().isLoaded("mekanism_unleashed") || Upgrade.SPEED.getMax() < 32) {
            helper.succeed();
            return;
        }
        var position = new BlockPos(1, 1, 1);
        var copy = new BlockPos(3, 1, 1);
        placeGraph(helper, position, "fusion_fuel");
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(position);
        LineBlockEntity restored = helper.getBlockEntity(copy);
        var node = line.graph.nodes.get(2);
        var type = Type.PUMP;
        var spec = type.spec(32, 32, true, false);
        var bay = node.devices();
        helper.assertTrue(bay.installShared(MekDevices.make(spec, 1), 1, type).equals("mcpl.ok.installed")
              && bay.planNodeAllocations(type, List.of(new UpgradeTarget(Upgrade.SPEED, 1, 32), new UpgradeTarget(Upgrade.ENERGY, 1, 32),
                    new UpgradeTarget(Upgrade.FILTER, 1, 1))).equals("mcpl.ok.maintained"),
              "Could not apply all 32 Speed and Energy upgrades");
        node.input().insert(1, false);
        line.battery.add(line.battery.capacity(), false);
        var registries = helper.getLevel().registryAccess();
        restored.loadWithComponents(line.saveCustomOnly(registries), registries);
        var reloaded = restored.graph.nodes.get(2);
        long cost = MekDevices.stepCost(type, spec);
        long operations = Math.min(MekDevices.pumpOperations(spec), restored.battery.stored() / cost);
        long stored = restored.battery.stored();
        restored.graph.tick(restored, helper.getLevel());
        helper.assertTrue(operations > 1 && reloaded.input().amount() == 1
              && reloaded.output().amount() == operations * MekDevices.pumpHeavyWaterAmount(spec)
              && restored.battery.stored() == stored - operations * cost, "Reloaded pump must settle the affordable operations without consuming water");
        var returned = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        var devices = reloaded.devices();
        helper.assertTrue(devices.forceStack(type, 0, 1, returned::set).equals("mcpl.error.remove_buffer")
              && returned.get().isEmpty(), "Removing the last pump must protect its retained material");
        reloaded.input().extract(reloaded.input().amount(), false);
        reloaded.output().extract(reloaded.output().amount(), false);
        helper.assertTrue(devices.forceStack(type, 0, 1, returned::set).equals("mcpl.ok.force_removed") && returned.get().is(type.item())
              && devices.withdrawable(type, Upgrade.SPEED) == 32 && devices.withdrawable(type, Upgrade.ENERGY) == 32,
              "Removing the pump must return the full upgrade counts to the shared slots");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void unleashedLargeMachinesSettleMaterialAndPowerLimitedBatches(GameTestHelper helper) {
        int large = DeviceGroup.LARGE_VARIANT;
        if (!ModList.get().isLoaded("mekanism_unleashed") || !Type.SEPARATOR.available(large) || Upgrade.SPEED.getMax() < 32) {
            helper.succeed();
            return;
        }
        var position = new BlockPos(1, 1, 1);
        helper.setBlock(position, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(position);
        var level = helper.getLevel();
        for (var machine : List.of(GraphDefinition.Machine.SEPARATING, GraphDefinition.Machine.ROTARY, GraphDefinition.Machine.INFUSING,
              GraphDefinition.Machine.PIGMENT_MIXING)) {
            var choice = GraphRecipes.choices(level, machine).getFirst();
            var mode = machine != GraphDefinition.Machine.ROTARY ? null
                  : choice.ports().getFirst().material().medium() == Medium.FLUID ? RotaryMode.EVAPORATING : RotaryMode.CONDENSING;
            var definition = new GraphDefinition.Node(1, GraphDefinition.Kind.MACHINE, choice.ports(), choice.id(), "", 10, 40, machine, null, mode);
            line.replaceGraph(new GraphDefinition("Large throughput", List.of(definition), List.of()));
            var node = line.graph.nodes.get(1);
            var type = machine.device();
            var spec = type.spec(32, 32, false, false).withTier(large);
            var devices = node.devices();
            helper.assertTrue(devices.installShared(MekDevices.make(spec, 1), 1, type).equals("mcpl.ok.installed")
                  && devices.planNodeAllocations(type, List.of(new UpgradeTarget(Upgrade.SPEED, 1, 32),
                        new UpgradeTarget(Upgrade.ENERGY, 1, 32))).equals("mcpl.ok.maintained"),
                  "Could not install max-upgrade " + machine);
            var operation = GraphRecipes.resolve(level, node.execution());
            long cost = machine == GraphDefinition.Machine.SEPARATING
                  ? 2 * ChemicalUtil.hydrogenEnergyDensity() * operation.energyMultiplier() : MekDevices.stepCost(type, spec);
            for (var entry : operation.inputs().entrySet()) {
                node.tanks().get(entry.getKey()).insert(321 * entry.getValue(), false);
            }
            line.battery.spend(line.battery.stored());
            long grant = Math.min(123, line.battery.capacity() / cost);
            helper.assertTrue(grant > 0 && GraphMachine.immediateOperations(devices.groups().iterator().next()) > Integer.MAX_VALUE,
                  "Test requires power for at least one operation and a theoretical count above int range");
            line.battery.add(grant * cost, false);
            line.graph.tick(line, level);
            helper.assertTrue(line.graph.totalEnergyUsed() == grant * cost && line.battery.stored() == 0
                  && operation.inputs().entrySet().stream().allMatch(entry -> node.tanks().get(entry.getKey()).amount() == (321 - grant) * entry.getValue())
                  && operation.outputs().entrySet().stream().allMatch(entry -> node.tanks().get(entry.getKey()).amount() == grant * entry.getValue()),
                  machine + " did not settle all affordable operations exactly");
            line.battery.add(line.battery.capacity(), false);
            // Remove the first run's stock and equipment before switching the node to another machine.
            node.tanks().values().forEach(tank -> tank.extract(tank.amount(), false));
            helper.assertTrue(devices.forceStack(type, large, 1, stack -> {}).equals("mcpl.ok.force_removed"),
                  "Could not reset the large test node");
            helper.assertTrue(devices.withdrawable(type, Upgrade.SPEED) == 32 && devices.withdrawable(type, Upgrade.ENERGY) == 32,
                  "The large device did not return all upgrades");
            devices.withdraw(type, Upgrade.SPEED, 32);
            devices.withdraw(type, Upgrade.ENERGY, 32);
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void largeEquipmentUsesNativeVariantsAndSharedControllerSlots(GameTestHelper helper) {
        int large = DeviceGroup.LARGE_VARIANT;
        boolean loaded = ModList.get().isLoaded("mekmm");
        var variants = Set.of(Type.SEPARATOR, Type.ROTARY, Type.ACTIVATOR, Type.INFUSER, Type.PIGMENT_MIXER, Type.NUCLEOSYNTHESIZER);
        for (Type type : Type.values()) {
            helper.assertTrue(type.available(large) == (loaded && variants.contains(type)), "Incorrect large equipment availability: " + type);
            if (type.available(large)) {
                var admission = MekDevices.read(new ItemStack(type.item(large)));
                helper.assertTrue(admission.type() == type && admission.spec().large() && !type.supportsFactories(),
                      "Large equipment must use the existing node without adding factory grades: " + type);
            }
        }
        if (loaded) {
            var separator = Type.SEPARATOR.spec(0, 0, false, false).withTier(large);
            helper.assertTrue(MekDevices.immediateOperations(separator) == 4
                  && (MekDevices.empoweredSpeed() != null || MekDevices.immediateOperations(Type.SEPARATOR.spec(2, 0, false, false).withTier(large)) == 32),
                  "Large separator must follow its native Speed upgrade curve");
            helper.assertTrue(Type.ACTIVATOR.supports(large, Upgrade.SPEED) && !Type.ACTIVATOR.supports(0, Upgrade.SPEED)
                  && (MekDevices.empoweredSpeed() != null || MekDevices.solarParallelism(Type.ACTIVATOR.spec(2, 0, false, false).withTier(large)) == 4)
                  && MekDevices.progressOperations(Type.NUCLEOSYNTHESIZER.spec(0, 0, false, false).withTier(large), 1_000) == 64,
                  "The large activator and nucleosynthesizer must keep their native processing differences");
            withDeviceLimits(3, 10, () -> verifyLargeEquipment(helper, large));
        }
        helper.succeed();
    }

    private static void verifyLargeEquipment(GameTestHelper helper, int large) {
        var pos = new BlockPos(1, 1, 1);
        placeGraph(helper, pos, "ethene");
        LineBlockEntity line = helper.getBlockEntity(pos);
        var node = line.graph.nodes.get(3);
        var bay = node.devices();
        var type = Type.SEPARATOR;
        helper.assertTrue(bay.installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed"),
              "Could not install the standard separator");
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var center = line.getBlockPos().getCenter();
        player.setPos(center.x, center.y, center.z);
        var menu = line.createMenu(1, player.getInventory(), player);
        player.containerMenu = menu;
        menu.acceptView(menu.buildView());
        menu.setCarried(new ItemStack(type.item(large), 3));
        int target = LineMenu.GRAPH_TARGET + 3;
        menu.command(player, menu.request(LineMenu.NODE_INSTALL, target, 0, -1));
        var view = menu.buildView();
        helper.assertTrue(bay.count() == 3 && menu.getCarried().getCount() == 1 && view.getInt("device_count") == 3
              && view.getInt("device_slots_used") == 9 && view.getInt("device_limit") == 10
              && node.input().capacity() == 48_024_000, "Mixed devices must expose actual count, weighted slots and combined tank capacity");
        var other = line.graph.nodes.get(4).devices();
        helper.assertTrue(bay.installShared(new ItemStack(type.item()), 1, type).equals("mcpl.error.node_device_limit")
              && other.installShared(new ItemStack(Type.CRUSHER.item()), 1, Type.CRUSHER).equals("mcpl.ok.installed")
              && bay.installShared(menu.getCarried(), 1, type).equals("mcpl.error.device_limit"),
              "The node ceiling counts devices and the controller ceiling counts weighted slots");
        node.input().insert(200, false);
        line.battery.add(line.battery.capacity(), false);
        line.graph.tick(line, helper.getLevel());
        helper.assertTrue(node.input().amount() == 182 && node.output().amount() == 18
              && node.tanks().get(GraphRecipes.SECONDARY).amount() == 9,
              "One standard and two large separators must jointly perform nine water operations in one tick");
        var copy = new BlockPos(3, 1, 1);
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        LineBlockEntity restored = helper.getBlockEntity(copy);
        var registries = helper.getLevel().registryAccess();
        restored.loadWithComponents(line.saveCustomOnly(registries), registries);
        helper.assertTrue(!restored.frozen() && restored.deviceCount() == 4 && restored.deviceSlotsUsed() == 10
              && restored.graph.nodes.get(3).input().amount() == 182, "The large variant and weighted limits must survive reloading");
        menu.setCarried(ItemStack.EMPTY);
        menu.command(player, menu.request(LineMenu.STACK_REMOVE, target, 2, large | LineMenu.REMOVE_HALF));
        helper.assertTrue(menu.getCarried().is(type.item(large)) && menu.getCarried().getCount() == 1
              && bay.count() == 2 && line.deviceSlotsUsed() == 6 && node.input().capacity() == 24_024_000,
              "Taking half the large stack must return a large block and release exactly four controller slots");
    }

    @GameTest(template = "internal_test")
    public static void fixedRecipesProcessPastTheOldControllerBudget(GameTestHelper helper) {
        var type = Type.SEPARATOR;
        if (!type.available(DeviceGroup.LARGE_VARIANT)) {
            helper.succeed();
            return;
        }
        var pos = new BlockPos(1, 1, 1);
        placeGraph(helper, pos, "ethene");
        LineBlockEntity line = helper.getBlockEntity(pos);
        var separator = line.graph.nodes.get(3);
        var reactor = line.graph.nodes.get(5);
        var bay = separator.devices();
        int machines = 9;
        int speed = 8;
        int operations = 73_728;
        var device = MekDevices.make(type.spec(speed, 8, false, false).withTier(DeviceGroup.LARGE_VARIANT), machines);
        helper.assertTrue(bay.installShared(device, machines, type).equals("mcpl.ok.installed")
              && bay.planNodeAllocation(type, machines, Upgrade.SPEED, speed).equals("mcpl.ok.maintained")
              && bay.planNodeAllocation(type, machines, Upgrade.ENERGY, 8).equals("mcpl.ok.maintained"),
              "Could not install nine fully upgraded large separators");
        var reactorType = Type.REACTION_CHAMBER;
        helper.assertTrue(reactor.devices().installShared(new ItemStack(reactorType.item()), 1, reactorType).equals("mcpl.ok.installed"),
              "Could not install the downstream reaction chamber");
        reactor.input().insert(10, false);
        reactor.tanks().get(GraphRecipes.FLUID_IN).insert(1_000, false);
        separator.input().insert(2L * operations, false);
        line.battery.add(line.battery.capacity(), false);
        long cost = MekDevices.separatorStepCost(type.spec(speed, 8, false, false).withTier(DeviceGroup.LARGE_VARIANT),
              2 * ChemicalUtil.hydrogenEnergyDensity());
        long initialEnergy = line.battery.stored();
        var level = helper.getLevel();
        line.graph.tick(line, level);
        helper.assertTrue(separator.input().amount() == 0 && separator.output().amount() == 2L * operations
              && separator.tanks().get(GraphRecipes.SECONDARY).amount() == operations
              && line.battery.stored() == initialEnergy - cost * operations,
              "One tick must settle all 73,728 operations with exact water, products and energy");
        separator.input().insert(2L * operations, false);
        line.graph.tick(line, level);
        var batch = reactor.devices().groups().iterator().next().batch;
        helper.assertTrue(separator.input().amount() == 0 && batch != null
              && line.graph.totalEnergyUsed() == cost * operations + batch.stepCost(),
              "The downstream chamber must advance in the same tick as another full separator batch");
        for (int tick = 0; tick < batch.period(); tick++) line.graph.tick(line, level);
        helper.assertTrue(line.graph.portTank(6).amount() > 0, "The downstream chamber must deliver its product");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void largeSolarEquipmentWorksWithPartiallyCoveredPanels(GameTestHelper helper) {
        int large = DeviceGroup.LARGE_VARIANT;
        var type = Type.ACTIVATOR;
        if (!type.available(large)) {
            helper.succeed();
            return;
        }
        var pos = new BlockPos(1, 1, 1);
        placeGraph(helper, pos, "fusion_fuel");
        LineBlockEntity line = helper.getBlockEntity(pos);
        var node = line.graph.nodes.get(8);
        var bay = node.devices();
        helper.assertTrue(bay.installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed")
              && bay.installShared(new ItemStack(type.item(large)), 1, type).equals("mcpl.ok.installed")
              && bay.eligible(Upgrade.SPEED) == 1, "Only the large activator should receive Speed upgrades");
        var level = helper.getLevel();
        long time = level.getDayTime();
        SolarConditions.VariantRates open;
        try {
            level.setDayTime(6000);
            level.updateSkyBrightness();
            open = SolarConditions.measureVariants(level, line.getBlockPos(), bay.groups());
        } finally {
            level.setDayTime(time);
            level.updateSkyBrightness();
        }
        helper.setBlock(pos.above(3), Blocks.STONE);
        helper.runAfterDelay(10, () -> {
            long previous = level.getDayTime();
            try {
                level.setDayTime(6000);
                level.updateSkyBrightness();
                var covered = SolarConditions.measureVariants(level, line.getBlockPos(), bay.groups());
                helper.assertTrue(open.standard() > 0 && covered.standard() == 0 && covered.large() > 0 && covered.large() < open.large(),
                      "A roof over the center must stop the standard activator and slow the partly shaded large activator: " + open + " -> " + covered);
                node.input().insert(1_000, false);
                for (int tick = 0; tick < Work.ticks(covered.large()) + 1; tick++) line.graph.tick(line, level);
                helper.assertTrue(node.output().amount() > 0 && line.graph.totalEnergyUsed() == 0,
                      "The partly covered large activator must process with sunlight alone");
            } finally {
                level.setDayTime(previous);
                level.updateSkyBrightness();
            }
            helper.succeed();
        });
    }

    @GameTest(template = "internal_test")
    public static void rotaryInstallationUsesAvailableControllerSlots(GameTestHelper helper) {
        withDeviceLimits(64, 67, () -> rotaryInstallationNearLimit(helper));
    }

    private static void rotaryInstallationNearLimit(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        placeGraph(helper, pos, "fusion_fuel");
        LineBlockEntity line = helper.getBlockEntity(pos);
        var pumps = line.graph.nodes.get(2).devices();
        int remaining = 3;
        int pumpCount = McplConfig.controllerDeviceLimit() - remaining;
        helper.assertTrue(pumps.installShared(new ItemStack(Type.PUMP.item(), pumpCount), pumpCount, Type.PUMP).equals("mcpl.ok.installed")
              && pumps.installShared(new ItemStack(Type.PUMP.item()), 1, Type.PUMP).equals("mcpl.error.node_device_limit"),
              "The pump node should stop at its own cap with space still available on the controller");
        var rotary = line.graph.nodes.get(7).devices();
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var center = line.getBlockPos().getCenter();
        player.setPos(center.x, center.y, center.z);
        var menu = line.createMenu(1, player.getInventory(), player);
        player.containerMenu = menu;
        menu.acceptView(menu.buildView());
        int target = LineMenu.GRAPH_TARGET + 7;
        var stack = new ItemStack(Type.ROTARY.item(), 8);
        var slot = menu.slots.get(0);
        slot.setByPlayer(stack.copy());
        menu.command(player, menu.request(LineMenu.NODE_INSTALL, target, 0, 0));
        var view = menu.buildView();
        helper.assertTrue(rotary.count() == remaining && slot.getItem().getCount() == 5
              && view.getInt("device_count") == 67 && view.getInt("device_limit") == 67 && view.getInt("node_device_limit") == 64,
              "Shift-install must fill the available device slots and preserve the remainder");

        menu.setCarried(stack.copy());
        menu.command(player, menu.request(LineMenu.NODE_INSTALL, target, 0, -1));
        helper.assertTrue(rotary.count() == remaining && menu.getCarried().getCount() == 8
              && menu.buildView().getString("result").equals("mcpl.error.device_limit"),
              "A full controller must reject installation with the specific device limit message");
        helper.assertTrue(rotary.forceStack(Type.ROTARY, 0, remaining, ignored -> {}).equals("mcpl.ok.force_removed"),
              "Could not reopen three device slots for the cursor test");
        menu.command(player, menu.request(LineMenu.NODE_INSTALL, target, 0, -1));
        helper.assertTrue(rotary.count() == remaining && menu.getCarried().getCount() == 5
              && slot.getItem().getCount() == 5, "Cursor installation must consume only the installed machines");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void rightClickProtectsPumpAndSharedWaterStorage(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        placeGraph(helper, pos, "fusion_fuel");
        LineBlockEntity line = helper.getBlockEntity(pos);
        var pump = line.graph.nodes.get(2);
        var downstream = line.graph.nodes.get(3).input();
        helper.assertTrue(pump.devices().installShared(new ItemStack(Type.PUMP.item(), 9), 9, Type.PUMP).equals("mcpl.ok.installed"),
              "Could not install nine pumps");
        installMachine(helper, line, 3);
        helper.assertTrue(line.graph.nodes.get(5).towers().assemble(3, 1, null).equals("mcpl.ok.assembled"),
              "Could not prepare the other branch of the shared water inlet");
        var water = line.graph.portTank(1);
        long full = water.capacity();
        helper.assertTrue(water != pump.input() && water.insert(full, false) == full
              && pump.input().insert(9_000, false) == 9_000, "The shared inlet and pump tank must start full");
        downstream.insert(15_000, false);
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var center = line.getBlockPos().getCenter();
        player.setPos(center.x, center.y, center.z);
        var menu = line.createMenu(1, player.getInventory(), player);
        player.containerMenu = menu;
        menu.acceptView(menu.buildView());
        int target = LineMenu.GRAPH_TARGET + 2;
        menu.command(player, menu.request(LineMenu.STACK_REMOVE, target, 8, LineMenu.REMOVE_HALF));
        helper.assertTrue(menu.getCarried().isEmpty() && pump.devices().count() == 9 && water.amount() == full,
              "A stale device count must leave every tank and device unchanged");
        menu.command(player, menu.request(LineMenu.STACK_REMOVE, target, 9, LineMenu.REMOVE_HALF));
        var details = menu.buildView();
        helper.assertTrue(menu.getCarried().isEmpty() && pump.devices().count() == 9
              && details.getString("result").equals("mcpl.error.remove_buffer") && details.getString("result_node").equals("2")
              && details.contains("result_detail")
              && water.amount() == full && pump.input().amount() == 9_000,
              "A full pump tank must block removal and explain how much water needs to be drained");
        var backpack = player.getInventory();
        backpack.setItem(9, new ItemStack(Items.STICK));
        var staleMove = menu.request(LineMenu.DASHBOARD_MOVE, 0, 0, 0);
        line.portStorageChanged();
        menu.command(player, staleMove);
        var staleReply = menu.buildView();
        helper.assertTrue(backpack.getItem(9).isEmpty() && backpack.getItem(0).is(Items.STICK)
              && staleReply.getString("result").equals(details.getString("result"))
              && staleReply.getString("result_node").equals(details.getString("result_node"))
              && details.get("result_detail").equals(staleReply.get("result_detail")),
              "A stale dashboard quick move must stay in the backpack and preserve the previous feedback");
        menu.acceptView(staleReply);
        backpack.setItem(9, new ItemStack(Items.STICK));
        menu.command(player, menu.request(LineMenu.DASHBOARD_MOVE, 0, 0, 0));
        var nextReply = menu.buildView();
        helper.assertTrue(backpack.getItem(0).getCount() == 2 && nextReply.getString("result").isEmpty()
              && nextReply.getString("result_node").isEmpty() && !nextReply.contains("result_detail"),
              "A current quick move must clear the previous slot feedback, even when it only moves items within the backpack");
        menu.command(player, menu.request(LineMenu.STACK_REMOVE, target, 9, LineMenu.REMOVE_TO_BACKPACK));
        helper.assertTrue(pump.devices().count() == 9 && pump.input().amount() == 9_000 && player.getInventory().countItem(Type.PUMP.item()) == 0
              && menu.buildView().getString("result").equals("mcpl.error.remove_buffer"),
              "A failed shrink check must leave both installed machines and the prepared backpack unchanged");
        pump.input().extract(5_000, false);
        menu.command(player, menu.request(LineMenu.STACK_REMOVE, target, 9, LineMenu.REMOVE_HALF));
        var shared = menu.buildView();
        helper.assertTrue(menu.getCarried().isEmpty() && shared.getString("result").equals("mcpl.error.remove_buffer")
              && shared.contains("result_detail") && !shared.get("result_detail").equals(details.get("result_detail"))
              && water.amount() == full,
              "A full shared port must still block removal when the pump tank already fits");
        water.extract(5_000, false);
        menu.command(player, menu.request(LineMenu.STACK_REMOVE, target, 9, LineMenu.REMOVE_HALF));
        helper.assertTrue(menu.getCarried().is(Type.PUMP.item()) && menu.getCarried().getCount() == 5 && pump.devices().count() == 4,
              "Right-click with nine pumps should return five and keep four installed");
        helper.assertTrue(water.amount() == full - 5_000 && water.capacity() == full - 5_000
              && pump.input().amount() == 4_000 && pump.input().capacity() == 4_000
              && downstream.amount() == 15_000, "Removing pumps must preserve the remaining water and downstream stock");
        var view = menu.buildView().getCompound("graph_nodes").getCompound("1");
        helper.assertTrue(view.getLong(GraphDefinition.OUT) == full - 5_000 && view.getLong(GraphDefinition.OUT + "_capacity") == full - 5_000,
              "The dashboard did not receive the new capacity and unchanged balance");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void reducingConfiguredLimitsPreservesExistingControllers(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        var copy = new BlockPos(3, 1, 1);
        placeGraph(helper, pos, enrichmentFixture());
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        LineBlockEntity restored = helper.getBlockEntity(copy);
        var type = Type.ENRICHER;
        withDeviceLimits(6, 8, () -> {
            var node = line.graph.nodes.get(2);
            helper.assertTrue(node.devices().installShared(new ItemStack(type.item(), 6), 6, type).equals("mcpl.ok.installed"),
                  "Could not install the configured node maximum");
            node.input().insert(17, false);
            var registries = helper.getLevel().registryAccess();
            var saved = line.saveCustomOnly(registries);
            withDeviceLimits(2, 4, () -> {
                restored.loadWithComponents(saved, registries);
                var reloaded = restored.graph.nodes.get(2);
                helper.assertTrue(!restored.frozen() && restored.deviceCount() == 6 && reloaded.input().amount() == 17
                      && reloaded.devices().deviceSlotsRemaining(0) == 0, "A lower limit must leave existing equipment and stock intact");
                var stack = new ItemStack(type.item());
                helper.assertTrue(reloaded.devices().installShared(stack, 1, type).equals("mcpl.error.device_limit")
                      && reloaded.devices().forceStack(type, 0, 6, true, ignored -> {}).equals("mcpl.ok.force_removed")
                      && reloaded.devices().installShared(stack, 1, type).equals("mcpl.error.node_device_limit")
                      && reloaded.devices().forceStack(type, 0, 3, true, ignored -> {}).equals("mcpl.ok.force_removed")
                      && reloaded.devices().installShared(stack, 1, type).equals("mcpl.ok.installed"),
                      "The controller must resume admitting devices below both configured limits");
            });
        });
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void largeGradeRetrievalKeepsRemainingProgress(GameTestHelper helper) {
        withDeviceLimits(128, 256, () -> verifyLargeGradeRetrieval(helper));
    }

    private static void verifyLargeGradeRetrieval(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var destination = new BlockPos(3, 1, 1);
        placeGraph(helper, origin, "fusion_fuel");
        helper.setBlock(destination, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(destination);
        var pump = line.graph.nodes.get(2);
        var pumps = new ItemStack(Type.PUMP.item(), 64);
        helper.assertTrue(pump.devices().installShared(pumps, 64, Type.ROTARY).equals("mcpl.error.node_machine"),
              "An unrelated node accepted the pumps");
        helper.assertTrue(pump.devices().installShared(pumps, 64, Type.PUMP).equals("mcpl.ok.installed")
              && pump.devices().installShared(pumps.copyWithCount(6), 6, Type.PUMP).equals("mcpl.ok.installed"),
              "Could not install a grade larger than one item stack");
        var group = pump.devices().groups.firstEntry().getValue();
        pump.input().insert(4_000, false);
        group.batch = Batch.start(Work.pair(pump.input(), 50, pump.output(), 1), 70, 10, 1);
        helper.assertTrue(group.batch != null, "Could not start the test batch");
        group.batch.advance(3, 10);

        var registries = helper.getLevel().registryAccess();
        restored.loadWithComponents(line.saveCustomOnly(registries), registries);
        var restoredBay = restored.graph.nodes.get(2).devices();
        var cursor = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        helper.assertTrue(restoredBay.forceStack(Type.PUMP, 0, 70, cursor::set).equals("mcpl.ok.force_removed")
              && cursor.get().is(Type.PUMP.item()) && cursor.get().getCount() == cursor.get().getMaxStackSize(),
              "The cursor did not receive exactly one legal item stack");
        helper.setBlock(origin, Blocks.AIR);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        LineBlockEntity reloaded = helper.getBlockEntity(origin);
        reloaded.loadWithComponents(restored.saveCustomOnly(registries), registries);
        var reloadedPump = reloaded.graph.nodes.get(2);
        var remaining = reloadedPump.devices().groups.firstEntry().getValue();
        helper.assertTrue(!reloaded.frozen() && remaining.count() == 6 && remaining.batch != null && remaining.batch.participants() == 6
              && remaining.batch.state().buckets().getOrDefault(1, 0) == 3 && reloadedPump.output().reserved() == 6
              && reloadedPump.input().amount() == 3_700,
              "Retrieval discarded the surviving machines' progress or corrupted reservations");
        helper.assertTrue(reloadedPump.devices().forceStack(Type.PUMP, 0, 6, cursor::set).equals("mcpl.error.remove_buffer"),
              "The final machines must keep their stock and running batch when removal would leave zero storage");
        remaining.batch.advance(6, 1);
        remaining.batch = null;
        reloadedPump.input().extract(reloadedPump.input().amount(), false);
        reloadedPump.output().extract(reloadedPump.output().amount(), false);
        helper.assertTrue(reloadedPump.devices().forceStack(Type.PUMP, 0, 6, cursor::set).equals("mcpl.ok.force_removed")
              && cursor.get().getCount() == 6 && reloadedPump.devices().groups.isEmpty() && reloadedPump.output().reserved() == 0,
              "The remaining machines did not come off on the next click");
        helper.succeed();
    }

    private static void withDeviceLimits(int node, int controller, Runnable test) {
        int previousNode = McplConfig.nodeDeviceLimit();
        int previousController = McplConfig.controllerDeviceLimit();
        NODE_DEVICES.set(node);
        CONTROLLER_DEVICES.set(controller);
        try {
            test.run();
        } finally {
            NODE_DEVICES.set(previousNode);
            CONTROLLER_DEVICES.set(previousController);
        }
    }
}
