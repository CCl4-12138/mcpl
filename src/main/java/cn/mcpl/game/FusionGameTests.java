package cn.mcpl.game;

import cn.mcpl.McplMod;
import cn.mcpl.core.Batch;
import cn.mcpl.core.Work;
import cn.mcpl.game.LineFlow.Edge;
import cn.mcpl.integration.MekDevices;
import cn.mcpl.integration.MekDevices.Type;
import com.mojang.authlib.GameProfile;
import com.mojang.serialization.JsonOps;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import mekanism.api.Action;
import mekanism.api.RelativeSide;
import mekanism.api.Upgrade;
import mekanism.api.radiation.IRadiationManager;
import mekanism.common.lib.transmitter.ConnectionType;
import mekanism.common.lib.transmitter.TransmissionType;
import mekanism.common.registries.MekanismBlocks;
import mekanism.common.registries.MekanismChemicals;
import mekanism.common.registries.MekanismItems;
import mekanism.common.tile.transmitter.TileEntityLogisticalTransporter;
import mekanism.common.tile.transmitter.TileEntityMechanicalPipe;
import mekanism.common.tile.transmitter.TileEntityPressurizedTube;
import mekanism.generators.common.registries.GeneratorsChemicals;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.items.ItemStackHandler;

@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class FusionGameTests {
    private FusionGameTests() {}

    private static void placePreset(GameTestHelper helper, BlockPos position, LineDefinition definition) {
        var block = McplMod.CONTROLLER.get();
        helper.setBlock(position, block);
        LineBlockEntity line = helper.getBlockEntity(position);
        loadLegacyPreset(line, definition);
    }

    private static void loadLegacyPreset(LineBlockEntity line, LineDefinition definition) {
        var state = new CompoundTag();
        state.putInt("version", 6);
        state.putString("definition", definition.id());
        line.restore(state, line.getLevel().registryAccess());
    }

    private static void loadLegacyFixture(LineBlockEntity line, CompoundTag snapshot) {
        line.restore(snapshot.getCompound("mcpl_state"), line.getLevel().registryAccess());
    }

    private static void loadLegacyFixture(LineBlockEntity line, ItemStack packed) {
        loadLegacyFixture(line, packed.get(DataComponents.CUSTOM_DATA).copyTag());
    }

    @GameTest(template = "internal_test")
    public static void localTankOperationsWorkOnHeldContainers(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        placePreset(helper, origin, LineDefinition.FUSION);
        LineBlockEntity line = helper.getBlockEntity(origin);
        line.tank(FusionPort.WATER).insert(2_500, false);
        var cursor = new java.util.concurrent.atomic.AtomicReference<>(new ItemStack(Items.BUCKET));
        int water = LineRecovery.STORES.indexOf("water");
        helper.assertTrue(LineRecovery.dump(line, water, 0, 2_500).equals("mcpl.error.pause_required"), "Running tank was dumped");
        line.togglePause();
        helper.assertTrue(LineRecovery.drain(line, water, 0, cursor.get(), cursor::set).equals("mcpl.ok.drained")
              && cursor.get().is(Items.WATER_BUCKET) && line.tank(FusionPort.WATER).amount() == 1_500,
              "Water was not placed in the held container");
        helper.assertTrue(LineRecovery.dump(line, water, 0, 2_500).equals("mcpl.error.selection")
              && LineRecovery.dump(line, water, 0, 1_500).equals("mcpl.ok.dumped") && line.tank(FusionPort.WATER).amount() == 0,
              "Tank dump ignored the confirmed quantity");
        helper.succeed();
    }

    @GameTest(template = "internal_test", timeoutTicks = 360)
    public static void waterToFusionAndRestore(GameTestHelper helper) {
        BlockPos origin = new BlockPos(1, 1, 1);
        var block = McplMod.CONTROLLER.get();
        helper.setBlock(origin, block.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH));
        LineBlockEntity line = helper.getBlockEntity(origin);
        var world = helper.getLevel();
        BlockPos position = helper.absolutePos(origin);
        var fluids = net.neoforged.neoforge.capabilities.Capabilities.FluidHandler.BLOCK;
        helper.assertTrue(line.definition() == LineDefinition.EMPTY && !line.canRun() && !line.accepts(Type.PUMP)
              && world.getCapability(fluids, position, Direction.EAST) == null, "A plain controller exposed the D-T layout or capabilities");
        var recipe = world.getRecipeManager().byKey(ResourceLocation.fromNamespaceAndPath(McplMod.MOD_ID, McplMod.LINE_ID)).orElse(null);
        helper.assertTrue(recipe != null, "The controller crafting recipe did not load");
        ItemStack configured = recipe.value().getResultItem(world.registryAccess());
        helper.assertTrue(ItemStack.matches(configured, LineBlock.controllerItem(LineDefinition.EMPTY)),
              "Crafting did not produce a blank controller");
        loadLegacyPreset(line, LineDefinition.FUSION);
        world.invalidateCapabilities(line.getBlockPos());
        helper.assertTrue(line.definition() == LineDefinition.FUSION && line.definition().cards().size() == 10
              && line.definition().links().size() == 10 && world.getCapability(fluids, position, Direction.EAST) != null,
              "The configured controller did not activate the D-T layout and input");
        world.setDayTime(6000);
        world.setWeatherParameters(6000, 0, false, false);

        line.devices.items.setStackInSlot(0, new ItemStack(Type.ROTARY.item()));
        helper.assertTrue(line.devices.install(0, 1, 0, Type.PUMP).equals("mcpl.error.node_machine")
              && line.devices.items.getStackInSlot(0).is(Type.ROTARY.item()) && line.devices.groups().isEmpty(),
              "A mismatched machine must remain staged without creating a group");
        for (Type type : new Type[]{Type.PUMP, Type.SEPARATOR, Type.ROTARY, Type.ACTIVATOR, Type.INFUSER}) {
            line.devices.items.setStackInSlot(0, new ItemStack(type.item()));
            helper.assertTrue(line.devices.install(0, 1, 0, type).equals("mcpl.ok.installed"), "Failed to install " + type);
        }
        var pump = line.devices.groups().iterator().next();
        line.devices.items.setStackInSlot(1, new ItemStack(MekanismItems.FILTER_UPGRADE.get()));
        helper.assertTrue(line.devices.maintain(pump.id(), 1, Type.PUMP.spec(0, 0, true, false)).equals("mcpl.ok.maintained"),
              "Pump filter was not installed");
        var filteredPump = line.devices.groups().stream().filter(group -> group.spec().filter()).findFirst().orElseThrow();
        var inventory = helper.makeMockPlayer(GameType.SURVIVAL).getInventory();
        inventory.setItem(0, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_BLOCK.asItem(), 64));
        inventory.setItem(1, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_BLOCK.asItem(), 35));
        inventory.setItem(2, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_CONTROLLER.asItem(), 3));
        inventory.setItem(3, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_VALVE.asItem(), 6));
        helper.assertTrue(line.towers.assemble(0, 3, 2, ItemPlan.backpack(inventory)).equals("mcpl.ok.assembled"), "Failed to build brine towers");
        helper.assertTrue(line.towers.assemble(1, 3, 1, ItemPlan.backpack(inventory)).equals("mcpl.ok.assembled"), "Failed to build lithium tower");

        for (var tower : line.towers.towers.values()) {
            helper.assertTrue(line.towers.attach(tower.id, new ItemStack(Type.HEATER.item())).equals("mcpl.ok.heater"), "Failed to attach heater");
            helper.assertTrue(line.towers.power(tower.id, 5_000).equals("mcpl.ok.power"), "Failed to set power");
        }
        var fluid = net.neoforged.neoforge.capabilities.Capabilities.FluidHandler.BLOCK;
        var energy = net.neoforged.neoforge.capabilities.Capabilities.EnergyStorage.BLOCK;
        var waterPort = world.getCapability(fluid, position, Direction.EAST);
        var energyPort = world.getCapability(energy, position, Direction.SOUTH);
        helper.assertTrue(waterPort != null && energyPort != null && world.getCapability(fluid, position, Direction.WEST) == null
              && world.getCapability(energy, position, Direction.EAST) == null,
              "Input capabilities leaked onto the wrong sides");
        BlockPos pipePos = origin.east();
        helper.setBlock(pipePos, MekanismBlocks.BASIC_MECHANICAL_PIPE.get());
        TileEntityMechanicalPipe pipe = helper.getBlockEntity(pipePos);

        var queued = new java.util.concurrent.atomic.AtomicBoolean();
        helper.onEachTick(() -> {
            energyPort.receiveEnergy(60_000, false);
            pipe.getTransmitter().takeFluid(new FluidStack(Fluids.WATER, 10_000), Action.EXECUTE);
            if (!queued.get() && filteredPump.batch != null) {
                line.devices.items.setStackInSlot(1, new ItemStack(MekanismItems.SPEED_UPGRADE.get()));
                helper.assertTrue(line.devices.maintain(filteredPump.id(), 1, Type.PUMP.spec(1, 0, true, false)).equals("mcpl.ok.queued"),
                      "Upgrade request must wait for a running batch");
                helper.assertTrue(line.devices.items.getStackInSlot(1).isEmpty(), "Upgrade payment was not reserved");
                queued.set(true);
            }
        });
        helper.succeedWhen(() -> {
            helper.assertTrue(pipe.getTransmitter().getConnectionType(Direction.WEST) != ConnectionType.NONE, "Mek pipe did not connect to the controller's left side");
            helper.assertTrue(line.tank(FusionPort.FUEL).amount() > 0 && line.tank(FusionPort.OXYGEN).amount() > 0,
                  "Waiting for water-only fuel. Recipe flags=" + line.runtime.recipeFlags + ", solar=" + line.runtime.solarRate
                        + ", heavy water=" + line.runtime.heavyWater.amount() + ", brine=" + line.runtime.brine.amount()
                        + ", lithium=" + line.runtime.liquidLithium.amount());
            helper.assertTrue(line.runtime.processedRecently(world.getGameTime()) && line.runtime.outputRecently(world.getGameTime()),
                  "Dashboard activity must reflect actual processing and transfer into the output tanks");
            var flows = line.runtime.flow.view();
            for (Edge edge : Edge.values()) {
                helper.assertTrue(flows.getCompound(edge.key()).getDouble("average") > 0, "Missing measured transfer for " + edge);
            }
            helper.assertTrue(queued.get() && !line.devices.hasMaintenance() && line.devices.groups().stream()
                  .anyMatch(group -> group.spec().equals(Type.PUMP.spec(1, 0, true, false))),
                  "Queued upgrade did not apply on the batch boundary");
            verifyRestore(helper, line);
        });
    }

    private static void verifyRestore(GameTestHelper helper, LineBlockEntity line) {
        var level = helper.getLevel();
        var front = level.getCapability(mekanism.common.capabilities.Capabilities.CHEMICAL.block(), line.getBlockPos(), Direction.NORTH);
        helper.assertTrue(front != null, "D-T output capability is missing");
        long amount = line.tank(FusionPort.FUEL).amount();
        helper.assertTrue(front.extractChemical(0, 1, Action.SIMULATE).getAmount() == 1 && line.tank(FusionPort.FUEL).amount() == amount,
              "Simulated output mutated stored fuel");
        int legacyStaging = 4;
        int legacyReturn = DeviceBay.INPUTS + 1;
        line.devices.items.setStackInSlot(legacyStaging, new ItemStack(Items.DIAMOND, 7));
        line.devices.items.setStackInSlot(legacyReturn, new ItemStack(Items.IRON_INGOT, 5));
        var drops = Block.getDrops(line.getBlockState(), level, line.getBlockPos(), line);
        helper.assertTrue(drops.size() == 1 && drops.getFirst().is(McplMod.CONTROLLER_ITEM.get()), "Controller must drop exactly one packed item");
        ItemStack packed = drops.getFirst();
        BlockPos destination = new BlockPos(3, 1, 1);
        helper.setBlock(destination, Blocks.AIR);
        helper.setBlock(destination, McplMod.CONTROLLER.get());
        LineBlockEntity restored = helper.getBlockEntity(destination);
        helper.assertTrue(packed.has(DataComponents.CUSTOM_DATA), "Controller dropped without its saved state");
        loadLegacyFixture(restored, packed);
        level.invalidateCapabilities(restored.getBlockPos());
        helper.assertTrue(!restored.frozen() && restored.definition() == LineDefinition.FUSION, "Packed legacy fixture did not restore");
        helper.assertTrue(restored.tank(FusionPort.FUEL).amount() == amount
              && restored.tank(FusionPort.OXYGEN).amount() == line.tank(FusionPort.OXYGEN).amount()
              && restored.tank(FusionPort.WATER).amount() == line.tank(FusionPort.WATER).amount()
              && restored.battery.stored() == line.battery.stored() && restored.devices.groups().size() == 5
              && restored.towers.towers.size() == 3, "Packed controller lost stored state");
        for (var original : line.towers.towers.values()) {
            var tower = restored.towers.towers.get(original.id);
            helper.assertTrue(tower != null && tower.stage == original.stage && tower.height == original.height
                  && tower.heat == original.heat && tower.heaterHeat == original.heaterHeat
                  && Objects.equals(tower.heater, original.heater) && tower.power == original.power
                  && tower.input.amount() == original.input.amount() && tower.output.amount() == original.output.amount(),
                  "Packed tower lost its configuration or stored state");
        }
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var recovery = new LineMenu(1, player.getInventory(), restored);
        recovery.quickMoveStack(player, legacyStaging);
        recovery.quickMoveStack(player, legacyReturn);
        helper.assertTrue(player.getInventory().countItem(Items.DIAMOND) == 7
              && player.getInventory().countItem(Items.IRON_INGOT) == 5
              && restored.devices.items.getStackInSlot(legacyStaging).isEmpty()
              && restored.devices.items.getStackInSlot(legacyReturn).isEmpty(),
              "Legacy staging items could not be claimed from the restored controller");
        helper.setBlock(destination, restored.getBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.EAST));
        BlockPos position = helper.absolutePos(destination);
        var fluid = net.neoforged.neoforge.capabilities.Capabilities.FluidHandler.BLOCK;
        var energy = net.neoforged.neoforge.capabilities.Capabilities.EnergyStorage.BLOCK;
        var chemical = mekanism.common.capabilities.Capabilities.CHEMICAL.block();
        helper.assertTrue(level.getCapability(fluid, position, Direction.SOUTH) != null && level.getCapability(fluid, position, Direction.NORTH) == null
              && level.getCapability(energy, position, Direction.WEST) != null && level.getCapability(energy, position, Direction.SOUTH) == null
              && level.getCapability(chemical, position, Direction.EAST) != null && level.getCapability(chemical, position, Direction.DOWN) != null,
              "Controller ports must match the side diagram after rotation");
    }

    @GameTest(template = "internal_test", timeoutTicks = 60)
    public static void versionOnePortsAndTubeExtraction(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var block = McplMod.CONTROLLER.get();
        var old = ResourceLocation.fromNamespaceAndPath(McplMod.MOD_ID, McplMod.LINE_ID);
        helper.assertTrue(net.minecraft.core.registries.BuiltInRegistries.BLOCK.get(old) == block
              && net.minecraft.core.registries.BuiltInRegistries.BLOCK_ENTITY_TYPE.get(old) == McplMod.LINE_ENTITY.get(),
              "Legacy block or block entity ID did not resolve to the common controller");
        helper.setBlock(origin, block.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH));
        LineBlockEntity line = helper.getBlockEntity(origin);
        CompoundTag state = new CompoundTag();
        state.putInt("version", 1);
        state.putLong("water", 7_001);
        state.putLong("fuel", 918);
        state.putLong("oxygen", 459);
        state.putLong("energy", 804);
        state.putString("energy_fraction", "0.25");
        state.putBoolean("paused", true);
        var registries = helper.getLevel().registryAccess();
        var items = new ItemStackHandler(DeviceBay.SLOTS);
        items.setStackInSlot(2, new ItemStack(MekanismBlocks.ELECTRIC_PUMP.asItem(), 2));
        CompoundTag devices = new CompoundTag();
        devices.put("items", items.serializeNBT(registries));
        state.put("devices", devices);
        CompoundTag saved = new CompoundTag();
        saved.put("mcpl_state", state);
        line.loadWithComponents(saved, registries);

        var roundTrip = line.saveCustomOnly(registries).getCompound("mcpl_state");
        helper.assertTrue(!line.frozen() && line.paused() && roundTrip.getInt("version") == FusionMigration.VERSION
              && line.definition() == LineDefinition.EMPTY && line.graph.nodes.get(1).output().amount() == 7_001
              && line.graph.nodes.get(10).input().amount() == 918 && line.graph.nodes.get(4).input().amount() == 459
              && roundTrip.getLong("energy") == 804
              && roundTrip.getString("energy_fraction").equals("0.25")
              && roundTrip.getCompound("devices").getCompound("items").equals(devices.getCompound("items")),
              "Version 1 port or staging contents did not round-trip");

        var fuelTube = placePullTube(helper, origin.north(), Direction.SOUTH);
        var oxygenTube = placePullTube(helper, origin.below(), Direction.UP);
        helper.succeedWhen(() -> {
            var fuel = fuelTube.getTransmitter().getBufferWithFallback();
            var oxygen = oxygenTube.getTransmitter().getBufferWithFallback();
            helper.assertTrue(fuel.is(GeneratorsChemicals.FUSION_FUEL) && fuel.getAmount() > 0
                  && oxygen.is(MekanismChemicals.OXYGEN) && oxygen.getAmount() > 0,
                  "The Mek tubes must pull the corresponding chemical from each output face");
            helper.assertTrue(fuel.getAmount() + line.graph.nodes.get(10).input().amount() == 918
                  && oxygen.getAmount() + line.graph.nodes.get(4).input().amount() == 459,
                  "Chemical extraction did not conserve saved port contents");
        });
    }

    @GameTest(template = "internal_test")
    public static void fusionBlueprintBindsPortsAndDiscardsOnlyNewOxygen(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        loadLegacyPreset(line, LineDefinition.FUSION);
        var layout = line.fusionLayout();
        helper.assertTrue(line.definition() == LineDefinition.FUSION && line.devices.count() == 0
              && line.towers.towers.isEmpty() && line.battery.stored() == 0 && layout.links().size() == 10,
              "The D-T example carried assets or missing layout");
        var bindings = new java.util.ArrayList<>(layout.bindings());
        bindings.set(0, new FusionLayout.Binding("water", RelativeSide.RIGHT.getSerializedName()));
        Direction oldSide = RelativeSide.LEFT.getDirection(line.facing());
        var oldWater = line.waterPort(oldSide);
        line.editFusionLayout(new FusionLayout("Moved water", layout.cards(), layout.links(), bindings, true));
        helper.assertTrue(line.waterPort(oldSide) == null
              && line.waterPort(RelativeSide.RIGHT.getDirection(line.facing())) != null
              && oldWater.fill(new FluidStack(Fluids.WATER, 1000), net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE) == 0,
              "An old water capability remained writable after rebinding");
        helper.assertTrue(line.devices.installShared(new ItemStack(Type.SEPARATOR.item()), 1, Type.SEPARATOR).equals("mcpl.ok.installed"),
              "Could not install the separator in the imported example");
        line.battery.add(line.deviceCapacity(), false);
        line.tank(FusionPort.OXYGEN).insert(Long.MAX_VALUE, false);
        line.runtime.bufferOxygen.insert(Long.MAX_VALUE, false);
        line.runtime.heavyWater.insert(100, false);
        long oxygen = line.runtime.bufferOxygen.amount();
        long power = line.battery.stored();
        line.runtime.tick(helper.getLevel());
        helper.assertTrue(line.battery.stored() < power && line.runtime.deuterium.amount() > 0 && line.runtime.bufferOxygen.amount() == oxygen,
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
                    ItemMachineRuntime.RECIPE.toString(), "", 83, 40),
              new GraphDefinition.Node(3, GraphDefinition.Kind.OUTPUT, "mekanism:dust_iron", "", "", RelativeSide.RIGHT.getSerializedName(), 162, 40),
              new GraphDefinition.Node(4, GraphDefinition.Kind.INPUT, "", "minecraft:raw_iron", "", RelativeSide.TOP.getSerializedName(), 8, 86),
              new GraphDefinition.Node(5, GraphDefinition.Kind.MACHINE, "minecraft:raw_iron", "mekanism:dust_iron",
                    ItemMachineRuntime.RECIPE.toString(), "", 83, 86),
              new GraphDefinition.Node(6, GraphDefinition.Kind.OUTPUT, "mekanism:dust_iron", "", "", RelativeSide.BOTTOM.getSerializedName(), 162, 86));
        var definition = new GraphDefinition("Parallel test", nodes, java.util.List.of(
              new GraphDefinition.Link(1, 2), new GraphDefinition.Link(2, 3),
              new GraphDefinition.Link(4, 5), new GraphDefinition.Link(5, 6)));
        line.replaceGraph(definition);
        var first = line.graph.nodes.get(2).machine();
        var second = line.graph.nodes.get(5).machine();
        var type = Type.ENRICHER;
        var level = helper.getLevel();
        line.itemPort(RelativeSide.LEFT.getDirection(line.facing())).insertItem(0, new ItemStack(Items.RAW_IRON, 3), false);
        line.graph.tick(line, level);
        helper.assertTrue(line.graph.nodes.get(1).output().amount() == 3 && first.input.amount() == 0 && line.graph.moved(0) == 0,
              "An empty enrichment node must leave material in the upstream buffer");
        helper.assertTrue(first.devices.installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed")
              && second.devices.installShared(new ItemStack(type.item(1)), 1, type).equals("mcpl.ok.installed"),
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
        helper.assertTrue(restored.graph.nodes.get(3).input().amount() == 4 && restored.graph.nodes.get(6).input().amount() == 12,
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
        var water = line.waterPort(RelativeSide.LEFT.getDirection(line.facing()));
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
        long revision = line.graphRevision();
        var water = original.nodes.get(1).output();
        water.insert(500, false);
        var left = RelativeSide.LEFT.getDirection(line.facing());
        var originalInlet = line.waterPort(left);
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
        var currentInlet = line.waterPort(top);
        helper.assertTrue(line.graphRevision() == revision + 1 && line.graph.definition.equals(edited)
              && line.graph.nodes.get(1).output() == water && line.waterPort(left) == null
              && currentInlet != null && currentInlet.getFluidInTank(0).getAmount() == 500,
              "A valid side change must move the fluid capability and retain the port's inventory");
        var incoming = new FluidStack(Fluids.WATER, 250);
        var execute = net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE;
        helper.assertTrue(originalInlet.fill(incoming, execute) == 0 && currentInlet.fill(incoming, execute) == 250
              && water.amount() == 750, "A stale pipe connection must not accept water after the port moves");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void graphEditorEnforcesTopologyAndMaterialPortLimits(GameTestHelper helper) {
        var blueprint = LineBlueprint.builtin("ethene").graph();
        var water = blueprint.nodes().getFirst().externalPort().material();
        var newPort = new GraphDefinition.Port(GraphDefinition.OUT, false, water);
        var nodes = new java.util.ArrayList<>(blueprint.nodes());
        nodes.add(new GraphDefinition.Node(9, GraphDefinition.Kind.INPUT, List.of(newPort), "", "top", 12, 130));
        var sixPorts = new GraphDefinition("Six material ports", nodes, blueprint.links());
        helper.assertTrue(sixPorts.materialPorts().size() == 6 && sixPorts.energyPorts().size() == 6,
              "A fluid inlet and chemical outlet may share a face, and power faces do not count toward the material limit");
        nodes.add(new GraphDefinition.Node(10, GraphDefinition.Kind.INPUT, List.of(newPort), "", "bottom", 12, 163));
        expectInvalidGraph(helper, nodes, blueprint.links(), "Too many external ports");
        nodes.removeLast();
        nodes.set(nodes.size() - 1, nodes.getLast().withPorts(List.of(newPort), "left"));
        expectInvalidGraph(helper, nodes, blueprint.links(), "Conflicting FLUID ports");

        var repeated = new java.util.ArrayList<>(blueprint.links());
        repeated.add(repeated.getFirst());
        expectInvalidGraph(helper, blueprint.nodes(), repeated, "Invalid link");
        var first = new GraphDefinition.Node(1, GraphDefinition.Kind.MACHINE, "minecraft:raw_iron", "minecraft:raw_iron", "", "", 8, 40);
        var second = new GraphDefinition.Node(2, GraphDefinition.Kind.MACHINE, "minecraft:raw_iron", "minecraft:raw_iron", "", "", 85, 40);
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
    public static void graphRoutesTypedPortsAndLoadsLegacyBlueprint(GameTestHelper helper) {
        var position = new BlockPos(1, 1, 1);
        helper.setBlock(position, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(position);
        var legacy = LineBlueprint.builtin("enrichment").items().orElseThrow();
        helper.assertTrue(legacy.links().stream().allMatch(link -> link.fromPort().equals(GraphDefinition.OUT)
              && link.toPort().equals(GraphDefinition.IN)), "Legacy links did not resolve to named ports");
        var water = new GraphMaterial(GraphMaterial.Medium.FLUID, ResourceLocation.parse("minecraft:water"));
        var oxygen = new GraphMaterial(GraphMaterial.Medium.CHEMICAL, ResourceLocation.parse("mekanism:oxygen"));
        var definition = new GraphDefinition("Typed ports", java.util.List.of(
              new GraphDefinition.Node(1, GraphDefinition.Kind.INPUT, java.util.List.of(new GraphDefinition.Port("output", false, water)), "", "left", 8, 40),
              new GraphDefinition.Node(2, GraphDefinition.Kind.OUTPUT, java.util.List.of(new GraphDefinition.Port("input", true, water)), "", "right", 162, 40),
              new GraphDefinition.Node(3, GraphDefinition.Kind.INPUT, java.util.List.of(new GraphDefinition.Port("output", false, oxygen)), "", "left", 8, 86),
              new GraphDefinition.Node(4, GraphDefinition.Kind.OUTPUT, java.util.List.of(new GraphDefinition.Port("input", true, oxygen)), "", "right", 162, 86)),
              java.util.List.of(new GraphDefinition.Link(1, 2), new GraphDefinition.Link(3, 4)));
        line.replaceGraph(definition);
        var left = RelativeSide.LEFT.getDirection(line.facing());
        var right = RelativeSide.RIGHT.getDirection(line.facing());
        var fluidIn = line.waterPort(left);
        var chemicalIn = line.chemicalPort(left);
        var fluidAction = net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE;
        helper.assertTrue(fluidIn.fill(new FluidStack(Fluids.WATER, 1_250), fluidAction) == 1_250
              && chemicalIn.insertChemical(0, new mekanism.api.chemical.ChemicalStack(MekanismChemicals.OXYGEN, 40), Action.EXECUTE).isEmpty(),
              "Two media could not enter the same face");
        line.graph.tick(line, helper.getLevel());
        helper.assertTrue(line.waterPort(right).drain(2_000, fluidAction).getAmount() == 1_250
              && line.chemicalPort(right).extractChemical(0, 80, Action.EXECUTE).getAmount() == 40,
              "Typed graph did not expose each output to its matching capability");
        try {
            new GraphDefinition("Invalid", definition.nodes(), java.util.List.of(new GraphDefinition.Link(1, 4)));
            helper.fail("Cross-medium link was accepted");
        } catch (IllegalArgumentException expected) {
            helper.succeed();
        }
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
        int limit = first.receiveEnergy(LineBlockEntity.INPUT_FE_LIMIT, true);
        int accepted = first.receiveEnergy(limit / 2, false);
        helper.assertTrue(limit == LineBlockEntity.INPUT_FE_LIMIT && accepted == limit / 2
              && second.receiveEnergy(limit, false) == limit - accepted && first.receiveEnergy(1, false) == 0
              && first.getEnergyStored() == second.getEnergyStored(),
              "Power faces must share one battery and one per-tick FE budget");

        var definition = new GraphDefinition("Two power faces", List.of(), List.of(), java.util.Set.of(RelativeSide.TOP, RelativeSide.LEFT));
        line.replaceGraph(definition);
        var left = RelativeSide.LEFT.getDirection(line.facing());
        helper.assertTrue(!first.canReceive() && !second.canReceive()
              && level.getCapability(cap, line.getBlockPos(), left).canReceive()
              && level.getCapability(cap, line.getBlockPos(), Direction.UP).canReceive()
              && level.getCapability(cap, line.getBlockPos(), Direction.DOWN) == null,
              "Rebinding must invalidate stale energy handlers and expose only selected faces");

        var snapshot = line.saveCustomOnly(level.registryAccess());
        restored.restore(snapshot.getCompound("mcpl_state"), level.registryAccess());
        helper.assertTrue(restored.graph.definition.equals(definition) && restored.battery.stored() == line.battery.stored()
              && LineBlueprint.decode(new LineBlueprint(definition).encode()).graph().equals(definition),
              "The enabled faces and charge must survive save reload and the face selection must survive blueprint export");
        var legacyTop = LineBlueprint.decode("""
              {"version":2,"graph":{"name":"Old Top","nodes":[],"links":[],"energy_face":"top"}}
              """).graph();
        var legacyDefault = LineBlueprint.decode("""
              {"version":2,"graph":{"name":"Old Default","nodes":[],"links":[]}}
              """).graph();
        helper.assertTrue(legacyTop.energyFaces().equals(java.util.Set.of(RelativeSide.TOP))
              && legacyDefault.energyFaces().equals(java.util.Set.of(RelativeSide.BACK))
              && LineBlueprint.builtin("fusion_fuel").graph().energyFaces().size() == Direction.values().length,
              "Old blueprints must retain their original power bindings and the new D-T blueprint must open all faces");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void graphSharesItemFacesAndRoutesWithMekTransporter(GameTestHelper helper) {
        var origin = new BlockPos(2, 1, 2);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        var iron = material(GraphMaterial.Medium.ITEM, "minecraft:raw_iron");
        var oak = material(GraphMaterial.Medium.ITEM, "minecraft:oak_log");
        var nodes = List.of(external(1, true, iron, "left", 10, 30), external(2, true, oak, "left", 10, 60),
              external(3, false, iron, "right", 100, 30), external(4, false, oak, "right", 100, 60));
        var links = List.of(new GraphDefinition.Link(1, 3), new GraphDefinition.Link(2, 4));
        line.replaceGraph(new GraphDefinition("Shared faces", nodes, links));
        var left = RelativeSide.LEFT.getDirection(line.facing());
        var right = RelativeSide.RIGHT.getDirection(line.facing());
        var level = helper.getLevel();
        var input = level.getCapability(Capabilities.ItemHandler.BLOCK, line.getBlockPos(), left);
        var output = level.getCapability(Capabilities.ItemHandler.BLOCK, line.getBlockPos(), right);
        helper.assertTrue(input != null && input.getSlots() == 2 && output != null && output.getSlots() == 2,
              "Both ports must be exposed on each shared face");
        var rawIron = new ItemStack(Items.RAW_IRON, 4);
        var logs = new ItemStack(Items.OAK_LOG, 3);
        helper.assertTrue(input.insertItem(0, logs, false).getCount() == 3 && input.insertItem(1, rawIron, false).getCount() == 4
              && output.insertItem(0, rawIron, false).getCount() == 4 && input.insertItem(0, rawIron, true).isEmpty()
              && input.getStackInSlot(0).isEmpty(), "Shared slots accepted the wrong item or mutated during simulation");
        helper.assertTrue(input.insertItem(0, rawIron, false).isEmpty() && input.insertItem(1, logs, false).isEmpty()
              && input.extractItem(0, 4, false).isEmpty(), "Each input must accept only its own material");
        line.graph.tick(line, level);
        helper.assertTrue(output.extractItem(0, 64, true).getCount() == 4 && output.extractItem(1, 64, true).getCount() == 3,
              "Graph routing must preserve each material in its own output slot");

        var moved = List.of(nodes.get(0), external(2, true, oak, "top", 10, 60), nodes.get(2), nodes.get(3));
        line.replaceGraph(new GraphDefinition("Moved oak input", moved, links));
        var reboundOutput = level.getCapability(Capabilities.ItemHandler.BLOCK, line.getBlockPos(), right);
        var topInput = level.getCapability(Capabilities.ItemHandler.BLOCK, line.getBlockPos(), Direction.UP);
        helper.assertTrue(output.extractItem(0, 64, false).isEmpty() && input.insertItem(1, logs, false).getCount() == 3
              && reboundOutput != null && reboundOutput.getStackInSlot(0).getCount() == 4
              && reboundOutput.getStackInSlot(1).getCount() == 3 && topInput != null && topInput.isItemValid(0, logs),
              "Rebinding must preserve storage and invalidate old item handlers");
        for (var conflict : List.of(external(5, true, iron, "left", 200, 20), external(5, false, oak, "left", 200, 20))) {
            try {
                new GraphDefinition("Conflicting face", List.of(nodes.getFirst(), conflict), List.of());
                helper.fail("Duplicate items or mixed directions cannot share an item face");
            } catch (IllegalArgumentException expected) {
                helper.assertTrue(expected.getMessage().contains("Conflicting ITEM ports"), "Conflict failed for the wrong reason");
            }
        }
        var pipePos = origin.relative(right);
        var chestPos = pipePos.relative(right);
        helper.setBlock(pipePos, MekanismBlocks.ULTIMATE_LOGISTICAL_TRANSPORTER.get());
        helper.setBlock(chestPos, Blocks.CHEST);
        TileEntityLogisticalTransporter pipe = helper.getBlockEntity(pipePos);
        ChestBlockEntity chest = helper.getBlockEntity(chestPos);
        pipe.getTransmitter().setConnectionTypeRaw(right.getOpposite(), ConnectionType.PULL);
        helper.succeedWhen(() -> helper.assertTrue(chest.countItem(Items.RAW_IRON) == 4 && chest.countItem(Items.OAK_LOG) == 3,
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
        helper.assertTrue(upper.towers().assemble(0, 3, 1, ItemPlan.backpack(inventory)).equals("mcpl.ok.assembled"), "Could not assemble upstream tower");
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

        helper.assertTrue(lower.towers().assemble(0, 3, 1, ItemPlan.backpack(inventory)).equals("mcpl.ok.assembled"), "Could not assemble downstream tower");
        var cold = lower.towers().towers.firstEntry().getValue();
        cold.heat = cold.heatCapacity * 295;
        graph.tick(line, level);
        helper.assertTrue(graph.moved(1) == held && lower.input().amount() + cold.input.amount() == held,
              "Assembling the destination must allow the stored brine to transfer without losing it");
        cold.input.insert(cold.input.capacity(), false);
        lower.input().insert(lower.input().capacity(), false);
        held = upper.output().amount();
        graph.tick(line, level);
        helper.assertTrue(graph.moved(1) == 0 && upper.output().amount() > held && hot.output.amount() == upper.output().amount(),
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
            var tower = new TowerBay.Tower(id, 3, 0, 1_000, 50_000, 50_000);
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
        helper.assertTrue(source.input().amount() == 0 && source.towers().towers.values().stream()
              .allMatch(tower -> tower.input.amount() == 45_000), "Both towers must receive their share of the full feed batch");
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
        helper.assertTrue(pump.output().capacity() == 2_000_000 && separator.input().capacity() == 2_000_000
              && separator.output().capacity() == 2_000_000 && separator.tanks().get("secondary").capacity() == 2_000_000,
              "Both fluid and chemical machine buffers must scale with the installed devices");
        helper.assertTrue(pump.output().insert(1_300_000, false) == 1_300_000, "The old machine buffer size still limits stock");
        graph.tick(line, helper.getLevel());
        helper.assertTrue(graph.moved(1) == 1_300_000 && pump.output().amount() == 0 && separator.input().amount() == 1_300_000,
              "The link must transfer all available stock beyond the previous rate and capacity limits");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void factoryBuffersKeepOverflowAndReservationsAfterRemoval(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var copy = new BlockPos(3, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(copy);
        line.importBlueprint(LineBlueprint.builtin("enrichment"));
        var machine = line.graph.nodes.get(2).machine();
        var type = Type.ENRICHER;
        long base = ItemMachineRuntime.BUFFER_CAPACITY;
        helper.assertTrue(machine.devices.installShared(new ItemStack(type.item(), 2), 2, type).equals("mcpl.ok.installed")
              && machine.devices.installShared(new ItemStack(type.item(1)), 1, type).equals("mcpl.ok.installed")
              && machine.input.capacity() == 5 * base && machine.output.capacity() == 5 * base, "Capacity must match two machines and three factory lanes");
        machine.input.insert(4 * base, false);
        machine.output.insert(4 * base, false);
        var factory = machine.devices.groups().stream().filter(group -> group.spec().tier() == 1).findFirst().orElseThrow();
        factory.batch = Batch.start(Work.pair(machine.input, 3, machine.output, 4), 3, 200, 1);
        helper.assertTrue(factory.batch != null, "Could not reserve a running factory batch");
        helper.assertTrue(machine.devices.forceStack(type, 0, 2, stack -> {}).equals("mcpl.ok.force_removed")
              && machine.input.capacity() == 3 * base && machine.output.insert(1, false) == 0,
              "Removing ordinary machines must lower capacity and block further insertion");
        var registries = helper.getLevel().registryAccess();
        restored.restore(line.saveCustomOnly(registries).getCompound("mcpl_state"), registries);
        var loaded = restored.graph.nodes.get(2).machine();
        helper.assertTrue(loaded.input.amount() == 4 * base - 9 && loaded.output.amount() == 4 * base
              && loaded.output.capacity() == 3 * base && loaded.output.reserved() == 12 && loaded.output.space() == 0,
              "Reloading a reduced buffer must preserve stock and active output reservations");
        loaded.output.extract(base + 13, false);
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
        var tower = new TowerBay.Tower(1, 3, 0, 1_000, 10_000, 10_000);
        tower.heat = tower.heatCapacity * 295;
        tower.output.insert(2_000, false);
        line.graph.nodes.get(1).towers().towers.put(1, tower);
        var registries = helper.getLevel().registryAccess();
        var snapshot = line.saveCustomOnly(registries).getCompound("mcpl_state");
        var inventory = snapshot.getCompound("graph").getCompound("nodes").getCompound("1").getCompound("inventory");
        helper.assertTrue(!inventory.contains("output"), "New production must be saved only in the tower instead of being duplicated");
        restored.restore(snapshot, registries);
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
        pump.planTierAllocation(Type.PUMP, 0, 1, Upgrade.FILTER, 1);
        helper.assertTrue(pump.groups().iterator().next().spec().filter(), "The shared filter upgrade was not allocated to its pump");
        var inventory = helper.makeMockPlayer(GameType.SURVIVAL).getInventory();
        inventory.setItem(0, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_BLOCK.asItem(), 64));
        inventory.setItem(1, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_BLOCK.asItem(), 2));
        inventory.setItem(2, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_CONTROLLER.asItem(), 2));
        inventory.setItem(3, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_VALVE.asItem(), 4));
        var warmBay = graph.nodes.get(3).towers();
        var coldBay = graph.nodes.get(4).towers();
        helper.assertTrue(warmBay.assemble(0, 3, 1, ItemPlan.backpack(inventory)).equals("mcpl.ok.assembled")
              && coldBay.assemble(0, 3, 1, ItemPlan.backpack(inventory)).equals("mcpl.ok.assembled"),
              "Separate nodes did not assemble towers independently");
        var warm = warmBay.towers.firstEntry().getValue();
        var cold = coldBay.towers.firstEntry().getValue();
        warm.heat = warm.heatCapacity * 305;
        cold.heat = cold.heatCapacity * 295;
        helper.assertTrue(coldBay.attach(cold.id, new ItemStack(Type.HEATER.item())).equals("mcpl.ok.heater"), "Heater could not be installed");
        line.battery.add(1_000, false);
        graph.nodes.get(1).output().insert(6_000, false);
        graph.tick(line, helper.getLevel());
        helper.assertTrue(graph.moved(0) == 2_000 && graph.moved(1) == 2_000 && graph.moved(2) == 2_000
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

    private static GraphMaterial material(GraphMaterial.Medium medium, String id) {
        return new GraphMaterial(medium, ResourceLocation.parse(id));
    }

    private static GraphDefinition.Node external(int id, boolean input, GraphMaterial material, String face, int x, int y) {
        var port = new GraphDefinition.Port(input ? GraphDefinition.OUT : GraphDefinition.IN, !input, material);
        return new GraphDefinition.Node(id, input ? GraphDefinition.Kind.INPUT : GraphDefinition.Kind.OUTPUT, java.util.List.of(port), "", face, x, y);
    }

    private static GraphDefinition.Node graphMachine(int id, GraphDefinition.Machine type, String recipe,
          GraphMaterial input, GraphMaterial output, int x, int y) {
        return new GraphDefinition.Node(id, GraphDefinition.Kind.MACHINE,
              java.util.List.of(new GraphDefinition.Port(GraphDefinition.IN, true, input), new GraphDefinition.Port(GraphDefinition.OUT, false, output)),
              recipe, "", x, y, type);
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
        var links = java.util.List.of(new GraphDefinition.Link(1, 4), new GraphDefinition.Link(2, 3),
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
        helper.assertTrue(line.graph.nodes.get(5).input().amount() > 0 && solarGroup.batch == null
              && secondary.amount() == secondary.capacity(), "Expected D-T production with unchanged stored oxygen after unblocking");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void draftWiresResolveAnUnlockedMachineChain(GameTestHelper helper) {
        var rawIron = new GraphMaterial(GraphMaterial.Medium.ITEM, ResourceLocation.parse("minecraft:raw_iron"));
        var nodes = List.of(external(1, true, rawIron, "left", 10, 40),
              draftNode(2, GraphDefinition.Kind.MACHINE, GraphDefinition.Machine.ENRICHING),
              draftNode(3, GraphDefinition.Kind.MACHINE, GraphDefinition.Machine.SMELTING),
              draftNode(4, GraphDefinition.Kind.OUTPUT, GraphDefinition.Machine.ENRICHING));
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
        var output = line.graph.nodes.get(4).input();
        for (int tick = 0; tick < 2_000 && output.amount() < 4; tick++) biomassTick(line, helper.getLevel());
        helper.assertTrue(output.amount() == 4, "The unlocked chain did not produce four iron ingots from three raw iron");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void draftWiresReportAmbiguousAndIncompatibleMaterials(GameTestHelper helper) {
        var inlet = draftNode(1, GraphDefinition.Kind.INPUT, GraphDefinition.Machine.ENRICHING);
        var machine = draftNode(2, GraphDefinition.Kind.MACHINE, GraphDefinition.Machine.ENRICHING);
        var links = List.of(new GraphDefinition.Link(1, 2));
        expectDraftProblem(helper, List.of(inlet, machine), links, "mcpl.graph.draft_need_material");

        var bedrock = new GraphMaterial(GraphMaterial.Medium.ITEM, ResourceLocation.parse("minecraft:bedrock"));
        expectDraftProblem(helper, List.of(external(1, true, bedrock, "left", 10, 40), machine), links, "mcpl.graph.draft_conflict");

        var rawIron = new GraphMaterial(GraphMaterial.Medium.ITEM, ResourceLocation.parse("minecraft:raw_iron"));
        var outlet = external(3, false, rawIron, "right", 160, 40);
        var result = GraphDraft.resolve(helper.getLevel(), List.of(inlet, outlet), List.of(new GraphDefinition.Link(1, 3)));
        helper.assertTrue(result.getFirst().externalPort().material().equals(rawIron)
              && !result.getFirst().face().equals(outlet.face()), "An inlet can infer material from its outlet and must pick a compatible face");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void evaporationWiresResolveFromEitherExternalMaterial(GameTestHelper helper) {
        var water = new GraphMaterial(GraphMaterial.Medium.FLUID, ResourceLocation.parse("minecraft:water"));
        var brine = new GraphMaterial(GraphMaterial.Medium.FLUID, ResourceLocation.parse("mekanism:brine"));
        var lithium = new GraphMaterial(GraphMaterial.Medium.FLUID, ResourceLocation.parse("mekanism:lithium"));
        var inlet = draftNode(1, GraphDefinition.Kind.INPUT, GraphDefinition.Machine.ENRICHING);
        var tower = draftNode(2, GraphDefinition.Kind.MACHINE, GraphDefinition.Machine.EVAPORATING);
        var outlet = draftNode(3, GraphDefinition.Kind.OUTPUT, GraphDefinition.Machine.ENRICHING);
        var wires = List.of(new GraphDefinition.Link(1, 2), new GraphDefinition.Link(2, 3));
        var level = helper.getLevel();
        try {
            GraphDraft.resolve(level, List.of(inlet, tower, outlet), wires);
            helper.fail("An entirely blank evaporation path should await a material");
        } catch (GraphDraft.Problem waiting) {
            helper.assertTrue(waiting.awaitingMaterial() && wires.contains(waiting.wire()),
                  "Ambiguous recipes should keep the draft link and report a pending material");
        }
        var brineLine = GraphDraft.resolve(level, List.of(inlet, tower, external(3, false, brine, "right", 160, 40)), wires);
        helper.assertTrue(brineLine.getFirst().externalPort().material().equals(water) && brineLine.get(1).recipe().isEmpty(),
              "Specifying brine output should infer ordinary water without locking a recipe");
        var lithiumLine = GraphDraft.resolve(level, List.of(inlet, tower, external(3, false, lithium, "right", 160, 40)), wires);
        helper.assertTrue(lithiumLine.getFirst().externalPort().material().equals(brine) && lithiumLine.get(1).recipe().isEmpty(),
              "Specifying lithium output should infer ordinary brine, ignoring equivalent flowing brine");
        var byInput = GraphDraft.resolve(level, List.of(external(1, true, brine, "left", 10, 40), tower, outlet), wires);
        helper.assertTrue(byInput.getLast().externalPort().material().equals(lithium),
              "Specifying brine input should infer lithium output");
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
        var draft = preset.nodes().stream().map(node -> node.withRecipe("").withPorts(List.of(), node.face())).toList();
        var graph = GraphDraft.compile(helper.getLevel(), "Unbound quintuple ore", draft, preset.links(), preset.energyFaces(),
              java.util.Set.of(), java.util.Set.of());
        helper.assertTrue(graph.automaticItemOutput() == 14 && graph.automaticItemPath().size() == 10,
              "The automatic inlet and outlet were not paired through the complete processing chain");
        helper.assertTrue(graph.inferredPorts().size() == 6 && graph.nodes().stream().noneMatch(node -> !node.recipe().isEmpty()),
              "The fivefold graph should derive all external materials and machine recipes from wiring");
        helper.assertTrue(graph.nodes().stream().anyMatch(node -> node.external() && node.externalPort().material().fluid() == Fluids.WATER),
              "An inferred water inlet should use ordinary source water");
        var disconnected = new GraphDefinition(graph.name(), graph.nodes(), preset.links().stream().filter(link -> link.to() != 14).toList(),
              preset.energyFaces(), preset.autoOreInput());
        helper.assertTrue(disconnected.autoOreInput() == 0 && disconnected.nodes().equals(graph.nodes()),
              "An inactive automatic binding should preserve its typed graph and allow editing");
        var line = oreLine(helper, new LineBlueprint(graph));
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
        var line = oreLine(helper, "ore_3x");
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
        helper.assertTrue(forcedGold.links().equals(originalLinks) && forcedGold.autoOreInput() == 0
              && forcedGold.nodes().getLast().inputItem().is(Items.GOLD_INGOT), "A fixed material should recompile along the existing wires");
        helper.assertTrue(oreIn(line).insertItem(0, new ItemStack(Blocks.IRON_ORE), false).isEmpty(), "Could not load the current ore");
        try {
            line.replaceGraph(forcedGold);
            helper.fail("Changing material with stock should be blocked");
        } catch (GraphDraft.Problem problem) {
            helper.assertTrue(problem.key().equals("mcpl.graph.retune_busy") && line.graph.definition == original,
                  "Blocked reconfiguration should leave the original line intact");
        }
        runOre(helper, line, 3);
        assertIngots(helper, line, Items.IRON_INGOT, 3);
        var oxygen = line.graph.nodes.get(10).tanks().get(GraphRecipes.SECOND_IN);
        line.replaceGraph(forcedGold);
        helper.assertTrue(line.graph.nodes.get(10).devices() == purifier && line.graph.nodes.get(10).tanks().get(GraphRecipes.SECOND_IN) == oxygen,
              "Applying the new material lost the purifier or its reagent");
        helper.assertTrue(!oreIn(line).insertItem(0, new ItemStack(Blocks.COPPER_ORE), false).isEmpty()
              && oreIn(line).insertItem(0, new ItemStack(Blocks.GOLD_ORE), false).isEmpty(), "The fixed inlet accepted the wrong material");
        runOre(helper, line, 3);
        assertIngots(helper, line, Items.GOLD_INGOT, 3);
        var fixedOutput = GraphDraft.compile(helper.getLevel(), original.name(), forcedGold.nodes(), originalLinks, original.energyFaces(),
              java.util.Set.of(1), java.util.Set.of(1));
        line.replaceGraph(fixedOutput);
        helper.assertTrue(fixedOutput.autoOreInput() == 1 && !fixedOutput.automaticItemPort(14)
              && !oreIn(line).isItemValid(0, new ItemStack(Blocks.IRON_ORE)) && oreIn(line).isItemValid(0, new ItemStack(Blocks.GOLD_ORE)),
              "An automatic inlet must honor a fixed output");
        var inferredOutput = GraphDraft.compile(helper.getLevel(), fixedOutput.name(), fixedOutput.nodes(), fixedOutput.links(),
              fixedOutput.energyFaces(), java.util.Set.of(1, 14), java.util.Set.of(14));
        var ops = net.minecraft.nbt.NbtOps.INSTANCE;
        var synced = GraphDefinition.CODEC.parse(ops, GraphDefinition.CODEC.encodeStart(ops, inferredOutput).getOrThrow()).getOrThrow();
        line.replaceGraph(synced);
        helper.assertTrue(line.graph.definition.automaticItemPort(14)
              && oreIn(line).insertItem(0, new ItemStack(Blocks.IRON_ORE), false).isEmpty()
              && line.graph.nodes.get(14).definition().inputItem().is(Items.IRON_INGOT),
              "Clearing the outlet should survive synchronization and follow the next ore");
        helper.succeed();
    }

    private static GraphDefinition constrainOre(GameTestHelper helper, GraphDefinition graph, GraphMaterial ore) {
        var nodes = graph.nodes().stream().map(node -> node.id() == 1
              ? node.withPorts(List.of(new GraphDefinition.Port(GraphDefinition.OUT, false, ore)), node.face()) : node).toList();
        var affected = graph.automaticItemPath().stream().filter(node -> node.id() != 1).map(GraphDefinition.Node::id)
              .collect(java.util.stream.Collectors.toSet());
        return GraphDraft.compile(helper.getLevel(), graph.name(), nodes, graph.links(), graph.energyFaces(), java.util.Set.of(14), affected);
    }

    @GameTest(template = "internal_test", timeoutTicks = 220)
    public static void oreTriplingSelectsOreAndHonorsRecipeLocks(GameTestHelper helper) {
        var line = oreLine(helper, "ore_3x");
        var initial = line.graph;
        var purifier = initial.nodes.get(10);
        var bay = purifier.devices();
        helper.assertTrue(purifier.definition().recipe().isEmpty() && !purifier.execution().recipe().isEmpty(),
              "The blueprint should use an automatic recipe");
        var installers = purifier.installers();
        helper.assertTrue(installers.deposit(new ItemStack(MekDevices.factoryInstaller(0))) == 1
              && installers.request(1, installers.previewToken()).equals("mcpl.ok.factory_converted")
              && bay.groups().iterator().next().channels() == 3, "The purifier should accept an in-node factory installer");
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
              graph.links(), graph.energyFaces(), graph.autoOreInput()));
        helper.assertTrue(!oreIn(line).insertItem(0, copper, false).isEmpty(), "An incompatible locked recipe must reject a material switch");
        line.replaceGraph(graph);
        helper.assertTrue(oreIn(line).insertItem(0, copper, false).isEmpty(), "Unlocking the recipe did not permit a new ore");
        runOre(helper, line, 3);
        assertIngots(helper, line, Items.COPPER_INGOT, 3);
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void oreQuadruplingResolvesRawOreYield(GameTestHelper helper) {
        var line = oreLine(helper, "ore_4x");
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
        var line = oreLine(helper, "ore_5x");
        helper.assertTrue(oreIn(line).insertItem(0, new ItemStack(Blocks.GOLD_ORE), false).isEmpty(), "Could not bind gold ore and its slurry");
        var dissolver = line.graph.nodes.get(6);
        var group = dissolver.devices().groups().iterator().next();
        for (int tick = 0; tick < 50 && group.batch == null; tick++) biomassTick(line, helper.getLevel());
        helper.assertTrue(group.batch != null && dissolver.output().reserved() == 1_000, "The gold slurry batch failed to start");
        var copy = new BlockPos(3, 1, 1);
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        LineBlockEntity restored = helper.getBlockEntity(copy);
        var registries = helper.getLevel().registryAccess();
        restored.restore(line.saveCustomOnly(registries).getCompound("mcpl_state"), registries);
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

    private static LineBlockEntity oreLine(GameTestHelper helper, String blueprint) {
        return oreLine(helper, LineBlueprint.builtin(blueprint));
    }

    private static LineBlockEntity oreLine(GameTestHelper helper, LineBlueprint blueprint) {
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
        for (var port : line.graph.ports) {
            if (port.medium() == TransmissionType.CHEMICAL) {
                var chemical = new mekanism.api.chemical.ChemicalStack(port.chemical(), 20_000);
                var handler = line.chemicalPort(port.face().getDirection(line.facing()));
                helper.assertTrue(handler.insertChemical(0, chemical, Action.EXECUTE).isEmpty(), "Could not fill " + port.key());
            } else if (port.medium() == TransmissionType.FLUID) {
                var handler = line.waterPort(port.face().getDirection(line.facing()));
                helper.assertTrue(handler.fill(new FluidStack(Fluids.WATER, 30_000),
                      net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction.EXECUTE) == 30_000, "Could not fill wash water");
            }
        }
        return line;
    }

    private static net.neoforged.neoforge.items.IItemHandler oreIn(LineBlockEntity line) {
        return line.itemPort(RelativeSide.LEFT.getDirection(line.facing()));
    }

    private static void runOre(GameTestHelper helper, LineBlockEntity line, int expected) {
        var output = line.graph.nodes.get(14).input();
        for (int tick = 0; tick < 6_000 && output.amount() < expected; tick++) biomassTick(line, helper.getLevel());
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
        helper.assertTrue(crusher.installers.deposit(new ItemStack(MekDevices.factoryInstaller(0))) == 1
              && crusher.installers.request(1, crusher.installers.previewToken()).equals("mcpl.ok.factory_converted")
              && crusher.devices.groups().iterator().next().spec().tier() == 1
              && crusher.input.capacity() == 3L * ItemMachineRuntime.BUFFER_CAPACITY, "Could not upgrade the crusher to a three-lane factory");
        var chamber = line.graph.nodes.get(5);
        var group = chamber.devices().groups().iterator().next();
        for (int tick = 0; tick < 600 && group.batch == null; tick++) biomassTick(line, level);
        var saved = group.batch;
        helper.assertTrue(saved != null && saved.period() == 100 && saved.stepCost() == MekDevices.stepCost(Type.REACTION_CHAMBER, group.spec())
              && chamber.output().reserved() == 1 && chamber.tanks().get(GraphRecipes.SECONDARY).reserved() == 100,
              "The ethylene reaction must reserve both products and use Mekanism's duration and power");
        var registries = level.registryAccess();
        restored.restore(line.saveCustomOnly(registries).getCompound("mcpl_state"), registries);
        var reloaded = restored.graph.nodes.get(5);
        var batch = reloaded.devices().groups().iterator().next().batch;
        helper.assertTrue(batch != null && batch.state().equals(saved.state()) && batch.process().inputs().size() == 3
              && reloaded.output().reserved() == 1 && reloaded.tanks().get(GraphRecipes.SECONDARY).reserved() == 100,
              "Reloading lost reaction inputs, progress or one of the output reservations");
        var solidOut = restored.graph.nodes.get(7).input();
        solidOut.insert(solidOut.capacity() - 1, false);
        var ethylene = restored.graph.nodes.get(6).input();
        for (int tick = 0; tick < 600 && ethylene.amount() < 200; tick++) biomassTick(restored, level);
        var gas = restored.chemicalPort(RelativeSide.FRONT.getDirection(restored.facing())).extractChemical(0, 500, Action.EXECUTE);
        var oxygen = restored.chemicalPort(RelativeSide.TOP.getDirection(restored.facing())).extractChemical(0, 500, Action.EXECUTE);
        helper.assertTrue(gas.is(MekanismChemicals.ETHENE) && gas.getAmount() == 200
              && oxygen.is(MekanismChemicals.OXYGEN) && oxygen.getAmount() >= 100
              && solidOut.space() == 0 && reloaded.output().amount() == 1,
              "The ethylene line must export oxygen and retain a substrate when its outlet fills");
        var substratePort = restored.itemPort(RelativeSide.RIGHT.getDirection(restored.facing()));
        var substrate = substratePort.extractItem(0, 1, false);
        biomassTick(restored, level);
        helper.assertTrue(substrate.is(MekanismItems.SUBSTRATE) && solidOut.space() == 0 && reloaded.output().amount() == 0,
              "The retained substrate must move to the item outlet when space opens");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void hdpeBlueprintMakesPelletsWhileExportingBothGases(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        var level = helper.getLevel();
        prepareBiomassLine(helper, line, "hdpe_pellets", 2);
        var chamber = line.graph.nodes.get(7);
        var group = chamber.devices().groups().iterator().next();
        var oxygenPort = line.chemicalPort(RelativeSide.TOP.getDirection(line.facing()));
        var ethylenePort = line.chemicalPort(RelativeSide.RIGHT.getDirection(line.facing()));
        var output = line.itemPort(RelativeSide.FRONT.getDirection(line.facing()));
        long oxygen = 0;
        long ethylene = 0;
        Batch batch = null;
        for (int tick = 0; tick < 1_000 && output.getStackInSlot(0).getCount() < 2; tick++) {
            biomassTick(line, level);
            if (batch == null) batch = group.batch;
            var extractedOxygen = oxygenPort.extractChemical(0, Long.MAX_VALUE, Action.EXECUTE);
            var extractedEthylene = ethylenePort.extractChemical(0, Long.MAX_VALUE, Action.EXECUTE);
            if (extractedOxygen.is(MekanismChemicals.OXYGEN)) oxygen += extractedOxygen.getAmount();
            if (extractedEthylene.is(MekanismChemicals.ETHENE)) ethylene += extractedEthylene.getAmount();
        }
        helper.assertTrue(batch != null && batch.period() == 60 && batch.process().outputs().size() == 1
              && batch.stepCost() == MekDevices.stepCost(Type.REACTION_CHAMBER, group.spec(), 1_000)
              && batch.process().inputs().get(chamber.input()) == 1L
              && batch.process().inputs().get(chamber.tanks().get(GraphRecipes.FLUID_IN)) == 50L
              && batch.process().inputs().get(chamber.tanks().get(GraphRecipes.SECOND_IN)) == 10L,
              "HDPE must consume one substrate, 50 mB liquid ethylene and 10 mB oxygen with recipe-specific power");

        var pellets = output.extractItem(0, 64, false);
        helper.assertTrue(pellets.is(MekanismItems.HDPE_PELLET) && pellets.getCount() == 2 && ethylene == 100 && oxygen > 0,
              "Two bamboo must produce two HDPE pellets while both gas outlets are being drained");
        helper.succeed();
    }

    private static void prepareBiomassLine(GameTestHelper helper, LineBlockEntity line, String id, int bamboo) {
        var blueprint = LineBlueprint.builtin(id);
        line.importBlueprint(LineBlueprint.decode(blueprint.encode()));
        for (var state : line.graph.nodes.values()) {
            if (state.devices() == null) continue;
            var node = state.definition();
            var type = node.machine().device();
            helper.assertTrue(state.devices().installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed"),
                  "Could not install " + type);
            var holder = helper.getLevel().getRecipeManager().byKey(ResourceLocation.parse(node.recipe())).orElseThrow();
            helper.assertTrue(GraphRecipes.choices(node.machine(), holder).stream().anyMatch(choice ->
                  choice.ports().equals(node.ports().stream().map(port -> new GraphDefinition.Port(port.id(), port.input(), port.material())).toList())),
                  "Could not select " + node.recipe());
        }
        var water = line.waterPort(RelativeSide.LEFT.getDirection(line.facing()));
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
        var water = line.waterPort(RelativeSide.LEFT.getDirection(line.facing()));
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
        restored.restore(line.saveCustomOnly(registries).getCompound("mcpl_state"), registries);
        var reloaded = restored.graph.nodes.get(9);
        var batch = reloaded.devices().groups().iterator().next().batch;
        helper.assertTrue(batch != null && batch.state().equals(savedBatch)
              && batch.process().inputs().get(reloaded.tanks().get(GraphRecipes.SECOND_IN)) == 100L
              && reloaded.output().reserved() == 1_000, "Saved dissolution lost reagent accounting or progress");
        var fuel = restored.graph.nodes.get(15).input();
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
        var oldWater = line.waterPort(RelativeSide.LEFT.getDirection(line.facing()));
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
            var device = state.definition().machine().device();
            if (state.devices() == null) continue;
            var stack = device == Type.PUMP ? MekDevices.make(Type.PUMP.spec(0, 0, true, false), 1) : new ItemStack(device.item());
            helper.assertTrue(state.devices().installShared(stack, 1, device).equals("mcpl.ok.installed"), "Could not install " + device);
            if (device == Type.PUMP) state.devices().planTierAllocation(device, 0, 1, Upgrade.FILTER, 1);
        }
        var supplies = helper.makeMockPlayer(GameType.SURVIVAL).getInventory();
        supplies.setItem(0, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_BLOCK.asItem(), 64));
        supplies.setItem(1, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_BLOCK.asItem(), 2));
        supplies.setItem(2, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_CONTROLLER.asItem(), 2));
        supplies.setItem(3, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_VALVE.asItem(), 4));
        for (int id : new int[]{5, 6}) {
            var bay = line.graph.nodes.get(id).towers();
            helper.assertTrue(bay.assemble(0, 3, 1, ItemPlan.backpack(supplies)).equals("mcpl.ok.assembled"), "Could not build tower in " + id);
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
        });
    }

    @GameTest(template = "internal_test")
    public static void fixedFusionSnapshotMigratesWithHotTowersAndInFlightBatches(GameTestHelper helper) {
        var source = new BlockPos(1, 1, 1);
        var target = new BlockPos(3, 1, 1);
        placePreset(helper, source, LineDefinition.FUSION);
        helper.setBlock(target, McplMod.CONTROLLER.get());
        LineBlockEntity old = helper.getBlockEntity(source);
        LineBlockEntity restored = helper.getBlockEntity(target);
        var level = helper.getLevel();
        var layout = old.fusionLayout();
        var bindings = new java.util.ArrayList<>(layout.bindings());
        bindings.set(3, new FusionLayout.Binding("energy", "top"));
        old.editFusionLayout(new FusionLayout("Migrated D-T", layout.cards(), layout.links(), bindings, true));
        old.tank(FusionPort.WATER).insert(800, false);
        old.tank(FusionPort.FUEL).insert(120, false);
        old.runtime.bufferOxygen.insert(50, false);
        old.battery.add(2_500, false);
        var pump = MekDevices.make(Type.PUMP.spec(0, 0, true, false), 1);
        helper.assertTrue(old.devices.installDirect(pump, 1, Type.PUMP).equals("mcpl.ok.installed"), "Could not seed legacy pump");
        var group = old.devices.groups.firstEntry().getValue();
        old.runtime.pumpWater.insert(1_100, false);
        group.batch = Batch.start(Work.pair(old.runtime.pumpWater, 1_000, old.runtime.pumpOutput, 10), 1, 19, 100);
        group.batch.advance(3, 19);
        var supplies = helper.makeMockPlayer(GameType.SURVIVAL).getInventory();
        supplies.setItem(0, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_BLOCK.asItem(), 33));
        supplies.setItem(1, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_CONTROLLER.asItem(), 1));
        supplies.setItem(2, new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_VALVE.asItem(), 2));
        helper.assertTrue(old.towers.assemble(1, 3, 1, ItemPlan.backpack(supplies)).equals("mcpl.ok.assembled"), "Could not seed lithium tower");
        var tower = old.towers.towers.firstEntry().getValue();
        tower.heat = 618 * tower.heatCapacity;
        tower.input.insert(20, false);
        tower.batch = Batch.start(Work.pair(tower.input, 10, tower.output, 1), 1, 5, 0);
        tower.batch.advance(1, 5);
        var packed = old.packed(level.registryAccess());
        McplMod.CONTROLLER.get().setPlacedBy(level, restored.getBlockPos(), restored.getBlockState(), null, packed);
        var finished = restored.graph;
        var pumpNode = finished.nodes.get(2);
        var newGroup = pumpNode.devices().groups.firstEntry().getValue();
        var newTower = finished.nodes.get(6).towers().towers.firstEntry().getValue();
        helper.assertTrue(!restored.frozen() && restored.runtime == null && finished.definition.name().equals("Migrated D-T")
              && finished.definition.energyFaces().equals(java.util.Set.of(RelativeSide.TOP)) && restored.energyPort(Direction.UP) != null
              && restored.energyPort(RelativeSide.BACK.getDirection(restored.facing())) == null
              && finished.nodes.get(3).definition().port(GraphRecipes.SECONDARY).discard(),
              "Old configuration did not become an editable graph");
        helper.assertTrue(restored.battery.stored() == 2_500 && finished.nodes.get(1).output().amount() == 800
              && finished.nodes.get(10).input().amount() == 120 && finished.nodes.get(3).tanks().get(GraphRecipes.SECONDARY).amount() == 50
              && pumpNode.input().amount() == 100 && pumpNode.output().reserved() == 10
              && newGroup.batch.state().equals(group.batch.state())
              && newTower.heat == tower.heat && newTower.input.amount() == tower.input.amount()
              && newTower.batch.state().equals(tower.batch.state()) && newTower.output.reserved() == 1,
              "Migration lost stored material, energy, heat, or reserved work");
        var legacyText = new LineBlueprint(old.fusionLayout()).encode();
        helper.assertTrue(LineBlueprint.decode(legacyText).graph().equals(finished.definition), "Legacy blueprint configuration did not match the migrated graph");
        helper.succeed();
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
        placePreset(helper, origin, LineDefinition.FUSION);
        LineBlockEntity line = helper.getBlockEntity(origin);
        var inventory = helper.makeMockPlayer(GameType.SURVIVAL).getInventory();
        var parts = TowerAssembly.parts(3, 1);
        inventory.setItem(0, new ItemStack(parts.get(0).item(), 40));
        inventory.setItem(1, new ItemStack(parts.get(1).item()));
        helper.assertTrue(line.towers.assemble(0, 3, 1, ItemPlan.backpack(inventory)).equals("mcpl.error.parts")
              && inventory.getItem(0).getCount() == 40 && inventory.getItem(1).getCount() == 1 && line.towers.towers.isEmpty(),
              "Missing one part must not consume any materials");
        inventory.setItem(2, new ItemStack(parts.get(2).item(), 2));
        helper.assertTrue(line.towers.assemble(0, 3, 1, ItemPlan.backpack(inventory)).equals("mcpl.ok.assembled")
              && inventory.getItem(0).getCount() == 7 && inventory.getItem(1).isEmpty() && inventory.getItem(2).isEmpty(),
              "Assembly did not consume exactly the backpack parts");
        var tower = line.towers.towers.firstEntry().getValue();
        helper.assertTrue(line.towers.attach(tower.id, new ItemStack(Type.PUMP.item())).equals("mcpl.error.machine") && tower.heater == null,
              "A pump was accepted into the heater slot");
        helper.assertTrue(line.towers.attach(tower.id, new ItemStack(Type.HEATER.item())).equals("mcpl.ok.heater")
              && line.towers.power(tower.id, 7_120).equals("mcpl.ok.power"), "Tower heater configuration failed");
        var removed = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        helper.assertTrue(line.towers.detach(tower.id, removed::set).equals("mcpl.ok.removed") && tower.heater == null
              && MekDevices.read(removed.get()).power() == 7_120, "Detached heater lost its configured power");
        tower.output.insert(1, false);
        helper.assertTrue(line.towers.dismantle(tower.id, ItemPlan.backpack(inventory)).equals("mcpl.error.tower_full"),
              "A nonempty tower was dismantled");
        tower.input.insert(12, false);
        tower.batch = Batch.start(Work.pair(tower.input, 10, tower.output, 1), 1, 10, 0);
        helper.assertTrue(tower.batch != null, "Could not seed a pending tower batch");
        for (int i = 0; i < net.minecraft.world.entity.player.Inventory.INVENTORY_SIZE; i++) inventory.setItem(i, new ItemStack(Items.COBBLESTONE, 64));
        helper.assertTrue(line.towers.dismantle(tower.id, ItemPlan.backpack(inventory), true).equals("mcpl.error.backpack")
              && line.towers.towers.containsKey(tower.id) && tower.output.amount() == 1 && tower.output.reserved() == 1,
              "Full inventory caused a tower or its contents to be lost");
        inventory.clearContent();
        helper.assertTrue(line.towers.dismantle(tower.id, ItemPlan.backpack(inventory), true).equals("mcpl.ok.force_dismantled")
              && inventory.countItem(parts.get(0).item()) == 33 && inventory.countItem(parts.get(1).item()) == 1
              && inventory.countItem(parts.get(2).item()) == 2 && line.towers.towers.isEmpty() && tower.output.reserved() == 0,
              "Force dismantling did not return all parts or release the batch reservation");
        helper.succeed();
    }

    @GameTest(template = "internal_test", timeoutTicks = 100)
    public static void forceRemovalPreservesSharedAndProtectedStock(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        placePreset(helper, origin, LineDefinition.FUSION);
        LineBlockEntity line = helper.getBlockEntity(origin);
        var filterPump = MekDevices.make(Type.PUMP.spec(0, 0, true, false), 2);
        helper.assertTrue(line.devices.installDirect(filterPump, 2, Type.PUMP).equals("mcpl.ok.installed"), "Could not install pumps");
        var group = line.devices.groups().iterator().next();
        var input = line.runtime.pumpWater;
        var output = line.runtime.pumpOutput;
        input.insert(300, false);
        output.insert(5, false);
        group.batch = Batch.start(Work.pair(input, 50, output, 1), 2, 10, 1);
        helper.assertTrue(group.batch != null && line.devices.installShared(new ItemStack(Type.PUMP.item()), 1, Type.PUMP).equals("mcpl.ok.installed"),
              "Could not prepare a running grade with more than one configuration");
        group.batch.advance(1, 10);
        long oldCapacity = line.battery.capacity();
        line.battery.add(oldCapacity, false);
        var cursor = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        helper.assertTrue(line.devices.forceStack(Type.PUMP, 0, 3, cursor::set).equals("mcpl.ok.force_removed")
              && line.devices.groups.isEmpty() && !line.devices.hasMaintenance()
              && input.amount() == 200 && output.amount() == 5 && output.reserved() == 0
              && oldCapacity > line.battery.capacity() && line.battery.capacity() == LineBlockEntity.BASE_CAPACITY
              && line.battery.stored() == LineBlockEntity.BASE_CAPACITY,
              "Force removal did not preserve shared stock and the energy that fits the new capacity");
        ItemStack returned = cursor.getAndSet(ItemStack.EMPTY);
        helper.assertTrue(returned.is(Type.PUMP.item()) && returned.getCount() == 3 && !MekDevices.read(returned).spec().filter()
              && line.devices.withdrawable(Type.PUMP, Upgrade.FILTER) == 2, "Returned machines did not release their shared upgrades");

        line.devices.installDirect(new ItemStack(Type.PUMP.item()), 1, Type.PUMP);
        var protectedGroup = line.devices.groups().iterator().next();
        var waste = new ChemicalStore(100, () -> MekanismChemicals.SPENT_NUCLEAR_WASTE);
        waste.insert(10, false);
        protectedGroup.batch = Batch.start(Work.pair(waste, 6, output, 1), 1, 10, 1);
        line.battery.add(1, false);
        long protectedEnergy = line.battery.stored();
        helper.assertTrue(!ChemicalDisposal.canDiscard(waste) && protectedGroup.batch != null
              && line.devices.forceStack(Type.PUMP, 0, 1, cursor::set).equals("mcpl.error.protected_material") && cursor.get().isEmpty()
              && protectedGroup.batch.remaining() == 1 && output.reserved() == 1 && waste.amount() == 4
              && protectedEnergy > LineBlockEntity.BASE_CAPACITY && line.battery.stored() == protectedEnergy,
              "Rejected force removal changed a protected batch or drained energy");
        helper.assertTrue(protectedGroup.batch.cancel(), "Could not recover the protected batch inputs");
        protectedGroup.batch = null;
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void ordinaryRemovalDiscardsOnlyExcessFractionalEnergy(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        placePreset(helper, origin, LineDefinition.FUSION);
        LineBlockEntity line = helper.getBlockEntity(origin);
        helper.assertTrue(line.devices.installDirect(new ItemStack(Type.PUMP.item()), 1, Type.PUMP).equals("mcpl.ok.installed")
              && line.devices.installDirect(MekDevices.make(Type.PUMP.spec(0, 0, true, false), 1), 1, Type.PUMP).equals("mcpl.ok.installed"),
              "Could not install two distinct pump groups");
        var registries = helper.getLevel().registryAccess();
        var saved = line.saveCustomOnly(registries);
        var state = saved.getCompound("mcpl_state");
        state.putLong("energy", LineBlockEntity.BASE_CAPACITY);
        state.putString("energy_fraction", "0.25");
        loadLegacyFixture(line, saved);
        int first = line.devices.groups.firstKey();
        int second = line.devices.groups.lastKey();
        helper.assertTrue(line.devices.remove(first, 1).equals("mcpl.ok.removed")
              && line.saveCustomOnly(registries).getCompound("mcpl_state").getString("energy_fraction").equals("0.25"),
              "Ordinary removal discarded fractional energy that fit");
        helper.assertTrue(line.devices.remove(second, 1).equals("mcpl.ok.removed")
              && line.battery.stored() == LineBlockEntity.BASE_CAPACITY
              && line.saveCustomOnly(registries).getCompound("mcpl_state").getString("energy_fraction").equals("0"),
              "Ordinary removal failed to discard the fractional excess at capacity");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void brokenControllerReleasesSpentWaste(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        placePreset(helper, origin, LineDefinition.FUSION);
        var level = helper.getLevel();
        var pos = helper.absolutePos(origin);
        LineBlockEntity line = helper.getBlockEntity(origin);
        var capability = mekanism.common.capabilities.Capabilities.CHEMICAL.item();
        ItemStack wasteTank = new ItemStack(MekanismBlocks.BASIC_CHEMICAL_TANK.asItem());
        var contents = wasteTank.getCapability(capability);
        contents.setChemicalInTank(0, MekanismChemicals.SPENT_NUCLEAR_WASTE.asStack(50));
        helper.assertTrue(contents.getChemicalInTank(0).getAmount() == 50, "Could not seed spent waste in the staged tank");
        line.devices.items.setStackInSlot(0, wasteTank);
        line.devices.items.setStackInSlot(1, new ItemStack(Items.DIAMOND, 7));
        line.tank(FusionPort.WATER).insert(37, false);
        var manager = IRadiationManager.INSTANCE;
        double before = manager.getRadiationLevel(level, pos);

        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        helper.assertTrue(line.pack(player).equals("mcpl.ok.packed") && manager.getRadiationLevel(level, pos) == before,
              "Deliberate packing accidentally released radiation");
        var packed = player.getInventory().getItem(0);
        placePreset(helper, origin, LineDefinition.FUSION);
        LineBlockEntity restored = helper.getBlockEntity(origin);
        McplMod.CONTROLLER.get().setPlacedBy(level, pos, restored.getBlockState(), null, packed);
        helper.assertTrue(restored.devices.items.getStackInSlot(0).getCapability(capability).getChemicalInTank(0).getAmount() == 50,
              "Deliberate packing destroyed spent waste");
        var drops = Block.getDrops(restored.getBlockState(), level, pos, restored);
        helper.assertTrue(manager.getRadiationLevel(level, pos) == before, "Evaluating loot released radiation before the block broke");
        helper.assertTrue(level.destroyBlock(pos, true), "Could not destroy the controller");
        boolean radiationEnabled = manager.isRadiationEnabled();
        helper.assertTrue(radiationEnabled ? manager.getRadiationLevel(level, pos) > before : manager.getRadiationLevel(level, pos) == before,
              "Breaking released the wrong radiation for the server setting");

        placePreset(helper, origin, LineDefinition.FUSION);
        LineBlockEntity after = helper.getBlockEntity(origin);
        McplMod.CONTROLLER.get().setPlacedBy(level, pos, after.getBlockState(), null, drops.getFirst());
        helper.assertTrue(after.devices.items.getStackInSlot(0).getCapability(capability).getChemicalInTank(0).getAmount() == (radiationEnabled ? 0 : 50)
              && after.devices.items.getStackInSlot(1).getCount() == 7 && after.graph.nodes.get(1).output().amount() == 37,
              "Broken controller duplicated waste or lost unrelated inventory");
        manager.removeRadiationSource(level, pos);
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void sharedUpgradeBalancesSurviveLegacyMigration(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var destination = new BlockPos(3, 1, 1);
        placePreset(helper, origin, LineDefinition.FUSION);
        placePreset(helper, destination, LineDefinition.FUSION);
        LineBlockEntity original = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(destination);
        var registries = helper.getLevel().registryAccess();
        var legacy = original.saveCustomOnly(registries);
        legacy.getCompound("mcpl_state").putInt("version", 1);
        var devices = legacy.getCompound("mcpl_state").getCompound("devices");
        var installed = DeviceBay.writeSpec(Type.PUMP.spec(0, 0, true, false));
        installed.putInt("id", 4);
        installed.putInt("count", 20);
        devices.getList("groups", net.minecraft.nbt.Tag.TAG_COMPOUND).add(installed);
        var maintenance = new CompoundTag();
        maintenance.putInt("group", 4);
        maintenance.putInt("count", 2);
        maintenance.put("target", DeviceBay.writeSpec(Type.PUMP.spec(1, 0, true, false)));
        devices.put("maintenance", maintenance);
        original.loadWithComponents(legacy, registries);
        var pump = original.graph.nodes.get(2).devices();
        helper.assertTrue(!original.frozen() && pump.allocated(Type.PUMP, Upgrade.FILTER) == 20
              && pump.prepaid(Type.PUMP, Upgrade.SPEED) == 2
              && pump.upgrades.available(Type.PUMP, Upgrade.FILTER) == 0,
              "Legacy allocations and payments were not recovered");
        pump.upgrades.change(Type.PUMP, Upgrade.FILTER, 4);
        restored.loadWithComponents(original.saveCustomOnly(registries), registries);
        var restoredPump = restored.graph.nodes.get(2).devices();
        helper.assertTrue(!restored.frozen() && restoredPump.allocated(Type.PUMP, Upgrade.FILTER) == 20
              && restoredPump.prepaid(Type.PUMP, Upgrade.SPEED) == 2
              && restoredPump.upgrades.available(Type.PUMP, Upgrade.FILTER) == 4,
              "Reload duplicated or lost saved upgrades");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void sharedUpgradeAllocationWaitsAndReturnsItems(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var destination = new BlockPos(3, 1, 1);
        placePreset(helper, origin, LineDefinition.FUSION);
        placePreset(helper, destination, LineDefinition.FUSION);
        LineBlockEntity original = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(destination);
        var filter = MekanismItems.FILTER_UPGRADE.asItem();
        var speed = MekanismItems.SPEED_UPGRADE.asItem();
        var bare = new ItemStack(Type.PUMP.item(), 19);
        var upgraded = MekDevices.make(Type.PUMP.spec(0, 0, true, false), 1);
        helper.assertTrue(original.devices.installShared(bare, 19, Type.PUMP).equals("mcpl.ok.installed")
              && original.devices.installShared(upgraded, 1, Type.PUMP).equals("mcpl.ok.installed"), "Could not install the pump group");
        int id = original.devices.groups.firstKey();
        helper.assertTrue(original.devices.allocated(Type.PUMP, Upgrade.FILTER) == 0
              && original.devices.deposit(Type.PUMP, Upgrade.FILTER, new ItemStack(filter, 15)) == 15
              && original.devices.planAllocation(id, 20, Upgrade.FILTER, 1).equals("mcpl.error.pool_shortage")
              && original.devices.missing(Type.PUMP) == 4 && original.devices.held(Type.PUMP, Upgrade.FILTER) == 16,
              "A shortage did not preserve the pool and active configuration");
        var registries = helper.getLevel().registryAccess();
        var versionTwo = original.saveCustomOnly(registries);
        versionTwo.getCompound("mcpl_state").putInt("version", 2);
        loadLegacyFixture(restored, versionTwo);
        helper.assertTrue(!restored.frozen() && restored.devices.missing(Type.PUMP) == 4
              && restored.devices.deposit(Type.PUMP, Upgrade.FILTER, new ItemStack(filter, 4)) == 4,
              "Reload lost the shortage or could not fund the saved target");
        restored.devices.finishMaintenance();
        var filtered = restored.devices.groups.firstEntry().getValue();
        helper.assertTrue(filtered.count() == 20 && filtered.spec().filter() && restored.devices.withdrawable(Type.PUMP, Upgrade.FILTER) == 0,
              "Funding the target did not apply all 20 filters exactly once");
        restored.runtime.pumpWater.insert(40_000, false);
        filtered.batch = Batch.start(Work.pair(restored.runtime.pumpWater, 1_000, restored.runtime.pumpOutput, 1), 20, 1, 0);
        helper.assertTrue(filtered.batch != null
              && restored.devices.deposit(Type.PUMP, Upgrade.SPEED, new ItemStack(speed, 21)) == 21
              && restored.devices.planAllocation(filtered.id(), 20, Upgrade.SPEED, 1).equals("mcpl.ok.queued")
              && restored.devices.reserved(Type.PUMP, Upgrade.SPEED) == 20
              && restored.devices.withdrawable(Type.PUMP, Upgrade.SPEED) == 1,
              "Busy machines did not reserve their upgrades");
        restored.devices.withdraw(Type.PUMP, Upgrade.SPEED, 1);
        restored.devices.finishMaintenance();
        helper.assertTrue(filtered.spec().speed() == 0 && filtered.batch.remaining() == 20, "Queued upgrades changed the current batch");
        filtered.batch.advance(20, 1);
        filtered.batch = null;
        restored.devices.finishMaintenance();
        var active = restored.devices.groups.firstEntry().getValue();
        var returned = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        helper.assertTrue(active.spec().speed() == 1 && active.count() == 20
              && restored.devices.removeToCursor(active.id(), returned::set).equals("mcpl.ok.removed")
              && MekDevices.counts(MekDevices.read(returned.get()).spec()).isEmpty()
              && restored.devices.withdrawable(Type.PUMP, Upgrade.FILTER) == 1
              && restored.devices.withdrawable(Type.PUMP, Upgrade.SPEED) == 1,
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
        line.importBlueprint(LineBlueprint.builtin("enrichment"));
        var type = Type.ENRICHER;
        var bay = line.graph.nodes.get(2).devices();
        helper.assertTrue(bay.installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed")
              && bay.installShared(new ItemStack(type.item(2), 2), 2, type).equals("mcpl.ok.installed"),
              "Could not install mixed grades");
        bay.deposit(type, Upgrade.SPEED, new ItemStack(MekanismItems.SPEED_UPGRADE.asItem(), 5));
        helper.assertTrue(bay.planNodeAllocation(type, 3, Upgrade.SPEED, 2).equals("mcpl.error.pool_shortage") && bay.missing(type) == 1,
              "A factory must count as one device for upgrade allocation");
        var registries = helper.getLevel().registryAccess();
        restored.loadWithComponents(line.saveCustomOnly(registries), registries);
        bay = restored.graph.nodes.get(2).devices();
        helper.assertTrue(bay.allocation(type).wholeNode() && bay.missing(type) == 1, "The node-wide request was not restored");
        bay.deposit(type, Upgrade.SPEED, new ItemStack(MekanismItems.SPEED_UPGRADE.asItem()));
        bay.finishMaintenance();
        helper.assertTrue(bay.groups().size() == 2 && bay.groups().stream().allMatch(group -> group.spec().speed() == 2)
              && bay.groups().stream().mapToInt(group -> group.count() * group.channels()).sum() == 11
              && bay.allocated(type, Upgrade.SPEED) == 6, "Upgrades did not preserve both factory grades");
        helper.assertTrue(bay.planNodeAllocation(type, 1, Upgrade.SPEED, 1).equals("mcpl.ok.maintained")
              && bay.allocated(type, Upgrade.SPEED) == 1 && bay.withdrawable(type, Upgrade.SPEED) == 5,
              "Reducing node-wide coverage did not refund the unassigned upgrades");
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
        var ids = List.of("enrichment", "fusion_fuel", "fissile_fuel", "ethene", "hdpe_pellets", "ore_3x", "ore_4x", "ore_5x");
        for (String id : ids) {
            var builtin = LineBlueprint.builtin(id).graph();
            var exported = new LineBlueprint(builtin).encode();
            var imported = LineBlueprint.decode(exported);
            helper.assertTrue(imported.graph().equals(builtin), "Blueprint settings changed during export: " + id);
            line.importBlueprint(imported);
            restored.restore(line.saveCustomOnly(registries).getCompound("mcpl_state"), registries);
            helper.assertTrue(!restored.frozen() && restored.graph.definition.equals(builtin)
                  && restored.deviceCount() == 0 && restored.battery.stored() == 0, "Blueprint changed after saving: " + id);
            helper.assertTrue(builtin.nodes().stream().flatMap(node -> node.ports().stream()).noneMatch(port -> port.discard() || port.overflow()),
                  "The built-in blueprint must keep byproducts: " + id);
            if (id.startsWith("ore_")) {
                helper.assertTrue(builtin.automaticItemPort(builtin.autoOreInput()) && builtin.automaticItemPort(builtin.automaticItemOutput()),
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
        line.importBlueprint(LineBlueprint.builtin("enrichment"));
        var original = line.graph;
        var revision = line.graphRevision();
        var input = line.graph.nodes.get(1).output();
        input.insert(1, false);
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
        helper.assertTrue(line.graph.definition.automaticItemPort(14), "The empty controller could not load a new blueprint");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void gradeStackAllocatesAndRetrievesAcrossConfigurations(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var destination = new BlockPos(3, 1, 1);
        placePreset(helper, origin, LineDefinition.ENRICHMENT);
        helper.setBlock(destination, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(destination);
        var type = Type.ENRICHER;
        var speed = MekanismItems.SPEED_UPGRADE.asItem();
        var energy = MekanismItems.ENERGY_UPGRADE.asItem();
        helper.assertTrue(line.devices.installShared(new ItemStack(type.item(1), 15), 15, type).equals("mcpl.ok.installed")
              && line.devices.installShared(new ItemStack(type.item(), 2), 2, type).equals("mcpl.ok.installed"),
              "Could not admit mixed grades");
        line.devices.deposit(type, Upgrade.SPEED, new ItemStack(speed, 13));
        line.devices.deposit(type, Upgrade.ENERGY, new ItemStack(energy, 2));
        helper.assertTrue(line.devices.planTierAllocation(type, 0, 1, Upgrade.SPEED, 1).equals("mcpl.ok.maintained")
              && line.devices.planTierAllocation(type, 1, 6, Upgrade.ENERGY, 2).equals("mcpl.error.pool_shortage")
              && line.devices.missing(type) == 10, "Grade allocation did not calculate exact demand");

        var registries = helper.getLevel().registryAccess();
        restored.loadWithComponents(line.saveCustomOnly(registries), registries);
        var bay = restored.devices;
        helper.assertTrue(!restored.frozen() && bay.missing(type) == 10, "Grade allocation was lost on reload");
        bay.deposit(type, Upgrade.ENERGY, new ItemStack(energy, 10));
        bay.finishMaintenance();
        helper.assertTrue(bay.planTierAllocation(type, 1, 12, Upgrade.SPEED, 1).equals("mcpl.ok.maintained")
              && bay.planTierAllocation(type, 1, 7, Upgrade.SPEED, 1).equals("mcpl.ok.maintained")
              && bay.allocated(type, Upgrade.SPEED) == 8 && bay.allocated(type, Upgrade.ENERGY) == 12
              && bay.withdrawable(type, Upgrade.SPEED) == 5, "Changing coverage affected the other grade or upgrade kind");

        var running = bay.groups().stream().filter(group -> group.spec().tier() == 1 && group.spec().energy() == 2).findFirst().orElseThrow();
        restored.workshop.input.insert(3L * running.count(), false);
        running.batch = Batch.start(Work.pair(restored.workshop.input, 1, restored.workshop.output, 1), running.count() * 3, 10, 1);
        helper.assertTrue(running.batch != null && bay.planTierAllocation(type, 1, 0, Upgrade.ENERGY, 0).equals("mcpl.ok.queued"),
              "Upgrade reassignment tried to change active machines");
        bay.cancelAllocation(type);
        var cursor = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        restored.battery.add(restored.battery.capacity(), false);
        helper.assertTrue(bay.forceStack(type, 1, 15, cursor::set).equals("mcpl.ok.force_removed"),
              "Factory retrieval did not remove all configurations in the selected grade");
        var returned = cursor.get();
        helper.assertTrue(!bay.hasMaintenance() && returned.is(type.item(1)) && returned.getCount() == 15
              && MekDevices.counts(MekDevices.read(returned).spec()).isEmpty()
              && bay.allocated(type, Upgrade.SPEED) == 1 && bay.withdrawable(type, Upgrade.ENERGY) == 12
              && restored.battery.stored() == bay.capacity() && restored.workshop.output.reserved() == 0
              && restored.workshop.output.amount() == 0, "Grade retrieval lost equipment, upgrades, or excess-only energy handling");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void nativeFactoriesEnrichInParallelAndSurvivePacking(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var destination = new BlockPos(3, 1, 1);
        placePreset(helper, origin, LineDefinition.ENRICHMENT);
        placePreset(helper, destination, LineDefinition.ENRICHMENT);
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(destination);
        var type = Type.ENRICHER;
        var basic = type.spec(0, 0, false, false).withTier(1);
        helper.assertTrue(line.devices.installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed")
              && line.devices.installShared(MekDevices.make(basic, 1), 1, type).equals("mcpl.ok.installed")
              && line.devices.installShared(new ItemStack(Type.PUMP.item()), 1, Type.PUMP).equals("mcpl.error.node_machine"),
              "The enrichment preset did not classify or restrict its equipment");
        var level = helper.getLevel();
        var inputs = line.itemPort(RelativeSide.LEFT.getDirection(line.facing()));
        helper.assertTrue(inputs.insertItem(0, new ItemStack(Items.RAW_IRON, 12), false).isEmpty(),
              "Input port did not accept the raw iron recipe material");
        line.battery.add(1_000_000, false);
        line.workshop.tick(level);
        var factory = line.devices.groups.lastEntry().getValue();
        helper.assertTrue(line.devices.groups.firstEntry().getValue().batch.participants() == 1
              && factory.batch.participants() == 3 && factory.idle() == 0 && line.workshop.output.reserved() == 16
              && line.battery.stored() == 1_000_000 - 4 * MekDevices.enrichmentCost(basic),
              "Enrichment did not start 1 ordinary and 3 factory lanes");
        var packed = Block.getDrops(line.getBlockState(), level, line.getBlockPos(), line).getFirst();
        helper.assertTrue(packed.is(McplMod.CONTROLLER_ITEM.get()), "Enrichment did not pack into the common controller item");
        McplMod.CONTROLLER.get().setPlacedBy(level, restored.getBlockPos(), restored.getBlockState(), null, packed);
        helper.assertTrue(!restored.frozen() && restored.definition() == LineDefinition.ENRICHMENT && restored.workshop.output.reserved() == 16
              && restored.devices.groups.lastEntry().getValue().spec().tier() == 1, "Factory grade or work was lost during packing");
        int period = MekDevices.enrichmentPeriod(basic);
        for (int tick = 1; tick < period; tick++) restored.workshop.tick(level);
        var outputs = restored.itemPort(RelativeSide.RIGHT.getDirection(restored.facing()));
        ItemStack dust = outputs.extractItem(0, 64, false);
        helper.assertTrue(dust.getCount() == 16 && ItemStack.isSameItemSameComponents(dust, ItemMachineRuntime.prototype(false))
              && restored.workshop.input.amount() == 0, "Parallel lanes did not produce the real Mek recipe output");
        var returned = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        helper.assertTrue(restored.devices.removeToCursor(factory.id(), returned::set).equals("mcpl.ok.removed")
              && returned.get().is(type.item(1)), "Returning a factory lost its grade");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void tierInstallersReserveExactMachinesAndConsumeOnConversion(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var destination = new BlockPos(3, 1, 1);
        placePreset(helper, origin, LineDefinition.ENRICHMENT);
        placePreset(helper, destination, LineDefinition.ENRICHMENT);
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(destination);
        Type type = Type.ENRICHER;
        helper.assertTrue(line.devices.installShared(new ItemStack(type.item(), 2), 2, type).equals("mcpl.ok.installed")
              && line.devices.installShared(new ItemStack(type.item(1)), 1, type).equals("mcpl.ok.installed"),
              "Could not install tier conversion equipment");
        int ordinary = line.devices.groups.firstKey();
        helper.assertTrue(line.devices.deposit(type, Upgrade.SPEED, new ItemStack(MekanismItems.SPEED_UPGRADE.asItem())) == 1
              && line.devices.planAllocation(ordinary, 1, Upgrade.SPEED, 1).equals("mcpl.ok.maintained"),
              "Could not split the two ordinary devices");
        var bay = line.workshop.installers;
        helper.assertTrue(bay.deposit(new ItemStack(MekDevices.factoryInstaller(2))) == 1
              && bay.request(1, bay.previewToken()).equals("mcpl.error.pilot_preview") && bay.stock() == 1,
              "An installer for which there was no prerequisite grade was consumed");
        bay.withdraw(1);
        line.workshop.input.insert(3, false);
        line.battery.add(1_000_000, false);
        line.workshop.tick(helper.getLevel());
        helper.assertTrue(line.devices.groups.get(ordinary).batch != null, "The first ordinary group did not begin its batch");
        helper.assertTrue(bay.deposit(new ItemStack(MekDevices.factoryInstaller(0), 2)) == 2
              && bay.request(2, bay.previewToken()).equals("mcpl.ok.queued")
              && bay.stock() == 2 && bay.free() == 0 && bay.cancel() && bay.free() == 2,
              "Cancellation lost or charged the reserved installers");
        helper.assertTrue(bay.request(2, bay.previewToken()).equals("mcpl.ok.queued"), "Could not queue the two conversions");
        var registries = helper.getLevel().registryAccess();
        restored.loadWithComponents(line.saveCustomOnly(registries), registries);
        var resumed = restored.workshop.installers;
        helper.assertTrue(!restored.frozen() && resumed.busy() && resumed.stock() == 2 && resumed.free() == 0,
              "Saved conversion lost its reservation");
        for (int tick = 0; tick < 200; tick++) restored.workshop.tick(helper.getLevel());
        helper.assertTrue(!resumed.busy() && resumed.stock() == 0 && restored.workshop.output.amount() == 4
              && restored.devices.groups().stream().allMatch(group -> group.spec().tier() == 1)
              && restored.devices.groups().stream().mapToInt(DeviceBay.Group::count).sum() == 3
              && restored.devices.allocated(type, Upgrade.SPEED) == 1,
              "Conversion lost equipment, material, or upgrades, or charged the wrong number of installers");
        int firstBasic = restored.devices.groups.firstKey();
        helper.assertTrue(resumed.deposit(new ItemStack(MekDevices.factoryInstaller(1))) == 1
              && resumed.request(1, resumed.previewToken()).equals("mcpl.ok.factory_converted")
              && restored.devices.groups.get(firstBasic).count() == 1
              && restored.devices.groups().stream().anyMatch(group -> group.spec().tier() == 2 && group.spec().speed() == 0),
              "Advanced installer did not convert the first eligible basic group");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void largeGradeRetrievalKeepsRemainingProgress(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var destination = new BlockPos(3, 1, 1);
        placePreset(helper, origin, LineDefinition.FUSION);
        placePreset(helper, destination, LineDefinition.FUSION);
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(destination);
        var pumps = new ItemStack(Type.PUMP.item(), 64);
        helper.assertTrue(line.devices.installShared(pumps, 64, Type.ROTARY).equals("mcpl.error.node_machine"),
              "An unrelated node accepted the pumps");
        helper.assertTrue(line.devices.installShared(pumps, 64, Type.PUMP).equals("mcpl.ok.installed")
              && line.devices.installShared(pumps.copyWithCount(6), 6, Type.PUMP).equals("mcpl.ok.installed"),
              "Could not install a grade larger than one item stack");
        var group = line.devices.groups.firstEntry().getValue();
        line.runtime.pumpWater.insert(4_000, false);
        group.batch = Batch.start(Work.pair(line.runtime.pumpWater, 50, line.runtime.pumpOutput, 1), 70, 10, 1);
        helper.assertTrue(group.batch != null, "Could not start the test batch");
        group.batch.advance(3, 10);

        var registries = helper.getLevel().registryAccess();
        var snapshot = line.saveCustomOnly(registries);
        var devices = snapshot.getCompound("mcpl_state").getCompound("devices");
        var oldSlots = new net.neoforged.neoforge.items.ItemStackHandler(9);
        oldSlots.setStackInSlot(0, pumps);
        var oldReturns = new CompoundTag();
        oldReturns.put(Type.PUMP.key(), oldSlots.serializeNBT(registries));
        devices.put("node_returns", oldReturns);
        var oldOrder = new CompoundTag();
        oldOrder.putInt("group", group.id());
        oldOrder.putInt("count", 3);
        oldOrder.putBoolean("local", true);
        devices.put("maintenance", oldOrder);
        loadLegacyFixture(restored, snapshot);
        helper.assertTrue(!restored.frozen() && !restored.devices.hasMaintenance(), "Obsolete node retrieval stayed active");

        var cursor = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        helper.assertTrue(restored.devices.forceStack(Type.PUMP, 0, 70, cursor::set).equals("mcpl.ok.force_removed")
              && cursor.get().is(Type.PUMP.item()) && cursor.get().getCount() == cursor.get().getMaxStackSize(),
              "The cursor did not receive exactly one legal item stack");
        helper.setBlock(origin, Blocks.AIR);
        placePreset(helper, origin, LineDefinition.FUSION);
        LineBlockEntity reloaded = helper.getBlockEntity(origin);
        loadLegacyFixture(reloaded, restored.saveCustomOnly(registries));
        var remaining = reloaded.devices.groups.firstEntry().getValue();
        helper.assertTrue(!reloaded.frozen() && remaining.count() == 6 && remaining.batch != null && remaining.batch.participants() == 6
              && remaining.batch.state().buckets().getOrDefault(1, 0) == 3 && reloaded.runtime.pumpOutput.reserved() == 6,
              "Retrieval discarded the surviving machines' progress or corrupted reservations");
        helper.assertTrue(!reloaded.saveCustomOnly(registries).getCompound("mcpl_state").getCompound("devices").contains("node_returns")
              && reloaded.devices.forceStack(Type.PUMP, 0, 6, cursor::set).equals("mcpl.ok.force_removed")
              && cursor.get().getCount() == 6 && reloaded.devices.groups.isEmpty() && reloaded.runtime.pumpOutput.reserved() == 0,
              "The old slots survived or the remaining machines did not come off on the next click");
        helper.succeed();
    }
}
