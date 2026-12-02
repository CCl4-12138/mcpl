package cn.mcpl.game;

import cn.mcpl.McplMod;
import cn.mcpl.game.LineFlow.Edge;
import cn.mcpl.integration.MekDevices;
import cn.mcpl.integration.MekDevices.Type;
import java.util.Objects;
import mekanism.api.Action;
import mekanism.common.lib.transmitter.ConnectionType;
import mekanism.common.registries.MekanismBlocks;
import mekanism.common.registries.MekanismChemicals;
import mekanism.common.registries.MekanismItems;
import mekanism.common.tile.transmitter.TileEntityMechanicalPipe;
import mekanism.common.tile.transmitter.TileEntityPressurizedTube;
import mekanism.generators.common.registries.GeneratorsChemicals;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.items.ItemStackHandler;

@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class FusionGameTests {
    private FusionGameTests() {}

    @GameTest(template = "internal_test", timeoutTicks = 360)
    public static void waterToFusionAndRestore(GameTestHelper helper) {
        BlockPos origin = new BlockPos(1, 1, 1);
        var block = McplMod.LINE.get();
        helper.setBlock(origin, block.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH));
        LineBlockEntity line = helper.getBlockEntity(origin);
        var world = helper.getLevel();
        BlockPos position = helper.absolutePos(origin);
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
        helper.assertTrue(drops.size() == 1 && drops.getFirst().is(McplMod.LINE_ITEM.get()), "Controller must drop exactly one packed item");
        ItemStack packed = drops.getFirst();
        BlockPos destination = new BlockPos(3, 1, 1);
        helper.setBlock(destination, Blocks.AIR);
        helper.setBlock(destination, McplMod.LINE.get());
        LineBlockEntity restored = helper.getBlockEntity(destination);
        helper.assertTrue(packed.has(DataComponents.CUSTOM_DATA), "Controller dropped without its saved state");
        McplMod.LINE.get().setPlacedBy(level, restored.getBlockPos(), restored.getBlockState(), null, packed);
        helper.assertTrue(!restored.frozen(), "Packed controller did not restore");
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
        var block = McplMod.LINE.get();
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
        helper.assertTrue(!line.frozen() && line.paused() && roundTrip.getInt("version") == 1
              && roundTrip.getLong("water") == 7_001 && roundTrip.getLong("fuel") == 918
              && roundTrip.getLong("oxygen") == 459 && roundTrip.getLong("energy") == 804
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
            helper.assertTrue(fuel.getAmount() + line.tank(FusionPort.FUEL).amount() == 918
                  && oxygen.getAmount() + line.tank(FusionPort.OXYGEN).amount() == 459,
                  "Chemical extraction did not conserve saved port contents");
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
        helper.setBlock(origin, McplMod.LINE.get());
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
        tower.output.extract(1, false);
        for (int i = 0; i < net.minecraft.world.entity.player.Inventory.INVENTORY_SIZE; i++) inventory.setItem(i, new ItemStack(Items.COBBLESTONE, 64));
        helper.assertTrue(line.towers.dismantle(tower.id, ItemPlan.backpack(inventory)).equals("mcpl.error.return")
              && line.towers.towers.containsKey(tower.id), "Full inventory caused a tower or its parts to be lost");
        inventory.clearContent();
        helper.assertTrue(line.towers.dismantle(tower.id, ItemPlan.backpack(inventory)).equals("mcpl.ok.dismantled")
              && inventory.countItem(parts.get(0).item()) == 33 && inventory.countItem(parts.get(1).item()) == 1
              && inventory.countItem(parts.get(2).item()) == 2 && line.towers.towers.isEmpty(), "Dismantling did not return all parts");
        helper.succeed();
    }

    @GameTest(template = "internal_test", timeoutTicks = 100)
    public static void nodeReturnsSurviveBatchAndSave(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var destination = new BlockPos(3, 1, 1);
        helper.setBlock(origin, McplMod.LINE.get());
        helper.setBlock(destination, McplMod.LINE.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(destination);
        var pumps = new ItemStack(Type.PUMP.item(), 2);
        helper.assertTrue(line.devices.installDirect(pumps, 2, Type.ROTARY).equals("mcpl.error.node_machine"),
              "An unrelated node accepted the pumps");
        helper.assertTrue(line.devices.installDirect(pumps, 1, Type.PUMP).equals("mcpl.ok.installed")
              && line.devices.installDirect(pumps, 1, Type.PUMP).equals("mcpl.ok.installed") && line.devices.groups().size() == 1,
              "Directly installed identical machines did not merge");
        int id = line.devices.groups().iterator().next().id();
        helper.assertTrue(line.devices.maintain(id, 2, Type.PUMP.spec(0, 0, true, false), true).equals("mcpl.ok.maintained"),
              "Node maintenance did not apply the filter to the group");
        var group = line.devices.groups().iterator().next();
        line.tank(FusionPort.WATER).insert(8_000, false);
        line.battery.add(200_000, false);

        var registries = helper.getLevel().registryAccess();
        var queued = new java.util.concurrent.atomic.AtomicBoolean();
        helper.onEachTick(() -> {
            if (group.batch == null || queued.get()) return;
            helper.assertTrue(line.devices.maintain(group.id(), 2, Type.PUMP.spec(1, 0, true, false), true).equals("mcpl.ok.queued")
                  && line.devices.cancelMaintenance().equals("mcpl.ok.cancelled"), "A paid node upgrade could not be cancelled");
            var refund = line.devices.returns(Type.PUMP).extractItem(0, 2, false);
            helper.assertTrue(refund.is(MekanismItems.SPEED_UPGRADE.get()) && refund.getCount() == 2,
                  "Cancelled upgrades were not refunded into the node claim slots");
            helper.assertTrue(line.devices.remove(group.id(), 2, true).equals("mcpl.ok.queued")
                  && line.devices.returns(Type.PUMP).getStackInSlot(0).isEmpty(), "Busy machines were returned before the batch boundary");
            restored.loadWithComponents(line.saveCustomOnly(registries), registries);
            helper.assertTrue(!restored.frozen() && restored.devices.hasMaintenance(), "Saved node removal did not resume");
            queued.set(true);
        });
        helper.succeedWhen(() -> {
            var returned = restored.devices.returns(Type.PUMP).getStackInSlot(0);
            helper.assertTrue(queued.get() && !restored.devices.hasMaintenance() && returned.getCount() == 2
                  && MekDevices.read(returned).spec().filter() && restored.devices.returns(Type.ROTARY).getStackInSlot(0).isEmpty()
                  && restored.devices.items.getStackInSlot(DeviceBay.INPUTS).isEmpty(), "Expected both filtered pumps in this node's claim slot");
            line.loadWithComponents(restored.saveCustomOnly(registries), registries);
            helper.assertTrue(ItemStack.matches(returned, line.devices.returns(Type.PUMP).getStackInSlot(0)), "Node claim items did not survive reload");
        });
    }
}
