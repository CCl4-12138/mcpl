package cn.mcpl.line;

import static cn.mcpl.line.LineTestFixtures.RAW_IRON_ENRICHMENT;
import static cn.mcpl.line.LineTestFixtures.enrichmentFixture;
import static cn.mcpl.line.LineTestFixtures.external;
import static cn.mcpl.line.LineTestFixtures.graphMachine;
import static cn.mcpl.line.LineTestFixtures.installMachine;
import static cn.mcpl.line.LineTestFixtures.material;
import static cn.mcpl.line.LineTestFixtures.placeGraph;
import static cn.mcpl.line.LineTestFixtures.placePullTube;
import static cn.mcpl.line.tower.TowerTestAccess.firstTower;

import cn.mcpl.McplMod;
import cn.mcpl.config.McplConfig;
import cn.mcpl.core.DeviceIdentity;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.graph.GraphMaterial;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekMachineItems;
import cn.mcpl.machine.UpgradeTarget;
import java.util.List;
import java.util.Set;
import mekanism.api.Action;
import mekanism.api.RelativeSide;
import mekanism.api.Upgrade;
import mekanism.api.chemical.ChemicalStack;
import mekanism.common.lib.transmitter.ConnectionType;
import mekanism.common.recipe.MekanismRecipeType;
import mekanism.common.registries.MekanismBlocks;
import mekanism.common.registries.MekanismChemicals;
import mekanism.common.tile.transmitter.TileEntityLogisticalTransporter;
import mekanism.common.util.ChemicalUtil;
import mekanism.generators.common.registries.GeneratorsChemicals;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 验证对外端口、物料缓存容量和自动进出料。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ControllerPortGameTests {
    private ControllerPortGameTests() {}

    private static final ModConfigSpec.BooleanValue EXPAND_TICK_STORAGE = McplConfig.SPEC.getValues().get(List.of("storage", "expandToTickWork"));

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
        firstTower(line.graph.nodes.get(2).towers()).output().insert(350, false);
        firstTower(line.graph.nodes.get(5).towers()).output().insert(220, false);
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
              && saltTower.output().capacity() == firstTower(saltTower.towers()).output().capacity(),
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
        helper.assertTrue(pump.devices().forceStack(Type.PUMP, DeviceIdentity.BASE, 2, stack -> {}).equals("mcpl.ok.force_removed")
              && pump.input().capacity() == 0 && pump.output().capacity() == 0 && water.capacity() == saltTower.input().capacity(),
              "Removing the last pump must remove its share of the inlet capacity");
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
            helper.assertTrue(bay.installShared(MekMachineItems.withUpgrades(spec, 1), 1, type).equals("mcpl.ok.installed")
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
}
