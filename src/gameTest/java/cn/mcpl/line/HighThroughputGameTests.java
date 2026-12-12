package cn.mcpl.line;

import cn.mcpl.line.processing.MachineWork;
import static cn.mcpl.line.LineTestFixtures.enrichmentFixture;
import static cn.mcpl.line.LineTestFixtures.placeGraph;
import static cn.mcpl.line.LineTestFixtures.withDeviceLimits;
import static cn.mcpl.line.menu.LineMenuTestAccess.acceptView;
import static cn.mcpl.line.menu.LineMenuTestAccess.buildView;
import static cn.mcpl.line.menu.LineMenuTestAccess.command;

import cn.mcpl.McplMod;
import cn.mcpl.core.DeviceIdentity;
import cn.mcpl.core.DeviceSlot;
import cn.mcpl.core.Work;
import cn.mcpl.graph.GraphDefinition.RotaryMode;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekMachineItems;
import cn.mcpl.integration.mekanism.SolarConditions;
import cn.mcpl.line.device.DeviceBay;
import cn.mcpl.line.menu.LineMenu;
import cn.mcpl.machine.UpgradeTarget;
import java.util.List;
import java.util.Set;
import mekanism.api.Upgrade;
import mekanism.common.registries.MekanismBlocks;
import mekanism.common.tile.base.TileEntityMekanism;
import mekanism.common.tile.factory.TileEntityFactory;
import mekanism.common.tile.prefab.TileEntityElectricMachine;
import mekanism.common.util.ChemicalUtil;
import mekanism.common.util.MekanismUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 验证高倍率设备的并行量、耗电和批量加工边界。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class HighThroughputGameTests {
    private HighThroughputGameTests() {}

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
            for (var tier : type.identities()) {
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
                var spec = type.spec(speed, energy, false, false).withIdentity(tier).withEmpowered(reinforcedSpeed, reinforcedEnergy);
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
            for (var tier : type.identities()) {
                if (!type.available(tier)) continue;
                for (int level : new int[]{0, 8, 16, 32}) {
                    if (level <= limit) verifyUnleashedDevice(helper, type, tier, level, level);
                }
                if (limit >= 16) verifyUnleashedDevice(helper, type, tier, 8, 16);
            }
        }
        if (Type.SEPARATOR.available(DeviceIdentity.LARGE) && limit >= 32) {
            var large = DeviceIdentity.LARGE;
            long operations = 128L << 32;
            for (var type : List.of(Type.SEPARATOR, Type.INFUSER, Type.ROTARY, Type.PIGMENT_MIXER)) {
                helper.assertTrue(MekDevices.immediateOperations(type.spec(32, 0, false, false).withIdentity(large)) == operations,
                      type + " lost theoretical operations above int range");
            }
            helper.assertTrue(MekDevices.solarParallelism(Type.ACTIVATOR.spec(32, 0, false, false).withIdentity(large)) == 1L << 32,
                  "The large solar activator must retain all theoretical channels");
            helper.assertTrue(!Type.NUCLEOSYNTHESIZER.supports(large, Upgrade.SPEED) && !Type.NUCLEOSYNTHESIZER.supports(large, Upgrade.ENERGY)
                  && MekDevices.progressOperations(Type.NUCLEOSYNTHESIZER.spec(0, 0, false, false).withIdentity(large), 400) == 64,
                  "The large nucleosynthesizer only supports muffling and keeps its fixed channels");
        }
        helper.succeed();
    }

    private static void verifyUnleashedDevice(GameTestHelper helper, Type type, DeviceIdentity tier, int requestedSpeed, int requestedEnergy) {
        var block = ((BlockItem) type.item(tier)).getBlock();
        var tile = (TileEntityMekanism) ((EntityBlock) block).newBlockEntity(BlockPos.ZERO, block.defaultBlockState());
        var base = type.spec(0, 0, false, false).withIdentity(tier);
        int speed = tile.supportsUpgrade(Upgrade.SPEED) ? requestedSpeed : 0;
        int energy = tile.supportsUpgrade(Upgrade.ENERGY) ? requestedEnergy : 0;
        if (speed != 0) tile.getComponent().addUpgrades(Upgrade.SPEED, speed);
        if (energy != 0) tile.getComponent().addUpgrades(Upgrade.ENERGY, energy);
        var spec = type.spec(speed, energy, false, false).withIdentity(tier);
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
            boolean singleOperation = tier.base() && (type == Type.ENRICHER || type == Type.CRUSHER || type == Type.SMELTER || type == Type.OXIDIZER);
            int operations = type == Type.NUCLEOSYNTHESIZER && tier.large() ? 64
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
            helper.assertTrue(devices.installShared(MekMachineItems.withUpgrades(spec, 1), 1, type).equals("mcpl.ok.installed"),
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
        helper.assertTrue(bay.installShared(MekMachineItems.withUpgrades(spec, 1), 1, type).equals("mcpl.ok.installed")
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
        helper.assertTrue(devices.forceStack(type, DeviceIdentity.BASE, 1, returned::set).equals("mcpl.error.remove_buffer")
              && returned.get().isEmpty(), "Removing the last pump must protect its retained material");
        reloaded.input().extract(reloaded.input().amount(), false);
        reloaded.output().extract(reloaded.output().amount(), false);
        helper.assertTrue(devices.forceStack(type, DeviceIdentity.BASE, 1, returned::set).equals("mcpl.ok.force_removed") && returned.get().is(type.item())
              && devices.withdrawable(type, Upgrade.SPEED) == 32 && devices.withdrawable(type, Upgrade.ENERGY) == 32,
              "Removing the pump must return the full upgrade counts to the shared slots");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void unleashedLargeMachinesSettleMaterialAndPowerLimitedBatches(GameTestHelper helper) {
        var large = DeviceIdentity.LARGE;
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
            var spec = type.spec(32, 32, false, false).withIdentity(large);
            var devices = node.devices();
            helper.assertTrue(devices.installShared(MekMachineItems.withUpgrades(spec, 1), 1, type).equals("mcpl.ok.installed")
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
            var group = devices.groups().iterator().next();
            var work = MachineWork.of(machine, group.spec(), null);
            helper.assertTrue(grant > 0 && group.theoreticalOperations(work.operationsPerChannel()) > Integer.MAX_VALUE,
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
        var large = DeviceIdentity.LARGE;
        boolean loaded = ModList.get().isLoaded("mekmm");
        var variants = Set.of(Type.SEPARATOR, Type.ROTARY, Type.ACTIVATOR, Type.INFUSER, Type.PIGMENT_MIXER, Type.NUCLEOSYNTHESIZER);
        for (Type type : Type.values()) {
            helper.assertTrue(type.available(large) == (loaded && variants.contains(type)), "Incorrect large equipment availability: " + type);
            if (type.available(large)) {
                var admission = MekMachineItems.read(new ItemStack(type.item(large)));
                helper.assertTrue(admission.type() == type && admission.spec().large() && !type.supportsFactories(),
                      "Large equipment must use the existing node without adding factory grades: " + type);
            }
        }
        if (loaded) {
            var separator = Type.SEPARATOR.spec(0, 0, false, false).withIdentity(large);
            helper.assertTrue(MekDevices.immediateOperations(separator) == 4
                  && (MekDevices.empoweredSpeed() != null || MekDevices.immediateOperations(Type.SEPARATOR.spec(2, 0, false, false).withIdentity(large)) == 32),
                  "Large separator must follow its native Speed upgrade curve");
            helper.assertTrue(Type.ACTIVATOR.supports(large, Upgrade.SPEED) && !Type.ACTIVATOR.supports(0, Upgrade.SPEED)
                  && (MekDevices.empoweredSpeed() != null || MekDevices.solarParallelism(Type.ACTIVATOR.spec(2, 0, false, false).withIdentity(large)) == 4)
                  && MekDevices.progressOperations(Type.NUCLEOSYNTHESIZER.spec(0, 0, false, false).withIdentity(large), 1_000) == 64,
                  "The large activator and nucleosynthesizer must keep their native processing differences");
            withDeviceLimits(3, 10, () -> verifyLargeEquipment(helper, large));
        }
        helper.succeed();
    }

    private static void verifyLargeEquipment(GameTestHelper helper, DeviceIdentity large) {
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
        acceptView(menu, buildView(menu));
        menu.setCarried(new ItemStack(type.item(large), 3));
        int target = LineMenu.GRAPH_TARGET + 3;
        command(menu, player, menu.request(LineMenu.NODE_INSTALL, target, 0, -1));
        var view = buildView(menu);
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
        command(menu, player, menu.request(LineMenu.STACK_REMOVE, target, 2, DeviceSlot.encode(large) | LineMenu.REMOVE_HALF));
        helper.assertTrue(menu.getCarried().is(type.item(large)) && menu.getCarried().getCount() == 1
              && bay.count() == 2 && line.deviceSlotsUsed() == 6 && node.input().capacity() == 24_024_000,
              "Taking half the large stack must return a large block and release exactly four controller slots");
    }

    @GameTest(template = "internal_test")
    public static void fixedRecipesProcessPastTheOldControllerBudget(GameTestHelper helper) {
        var type = Type.SEPARATOR;
        if (!type.available(DeviceIdentity.LARGE)) {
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
        var device = MekMachineItems.withUpgrades(type.spec(speed, 8, false, false).withIdentity(DeviceIdentity.LARGE), machines);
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
        long cost = MekDevices.separatorStepCost(type.spec(speed, 8, false, false).withIdentity(DeviceIdentity.LARGE),
              2 * ChemicalUtil.hydrogenEnergyDensity());
        long initialEnergy = line.battery.stored();
        var level = helper.getLevel();
        line.graph.tick(line, level);
        helper.assertTrue(separator.input().amount() == 0 && separator.output().amount() == 2L * operations
              && separator.tanks().get(GraphRecipes.SECONDARY).amount() == operations
              && line.battery.stored() == initialEnergy - cost * operations,
              "One tick must settle all 73,728 operations with exact water, products and energy");
        separator.input().insert(2L * operations, false);
        line.graph.tick(line, level, level.getGameTime() + 1);
        var batch = reactor.devices().groups().iterator().next().batch();
        helper.assertTrue(separator.input().amount() == 0 && batch != null
              && line.graph.totalEnergyUsed() == cost * operations + batch.stepCost(),
              "The downstream chamber must advance in the same tick as another full separator batch");
        for (int tick = 0; tick < batch.period(); tick++) line.graph.tick(line, level);
        helper.assertTrue(line.graph.portTank(6).amount() > 0, "The downstream chamber must deliver its product");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void largeSolarEquipmentWorksWithPartiallyCoveredPanels(GameTestHelper helper) {
        var large = DeviceIdentity.LARGE;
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
            open = bay.solarRates(level);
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
                var covered = bay.solarRates(level);
                helper.assertTrue(open.standard() > 0 && covered.standard() == 0 && covered.large() > 0 && covered.large() < open.large(),
                      "A roof over the center must stop the standard activator and slow the partly shaded large activator: " + open + " -> " + covered);
                node.input().insert(1_000, false);
                for (int tick = 0; tick < Work.ticks(covered.large()) + 1; tick++) line.graph.tick(line, level, tick);
                helper.assertTrue(node.output().amount() > 0 && line.graph.totalEnergyUsed() == 0,
                      "The partly covered large activator must process with sunlight alone");
            } finally {
                level.setDayTime(previous);
                level.updateSkyBrightness();
            }
            helper.succeed();
        });
    }
}
