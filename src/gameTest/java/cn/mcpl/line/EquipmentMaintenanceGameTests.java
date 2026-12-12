package cn.mcpl.line;

import static cn.mcpl.line.LineTestFixtures.enrichmentFixture;
import static cn.mcpl.line.LineTestFixtures.installMachine;
import static cn.mcpl.line.LineTestFixtures.placeGraph;
import static cn.mcpl.line.LineTestFixtures.withDeviceLimits;
import static cn.mcpl.line.menu.LineMenuTestAccess.acceptView;
import static cn.mcpl.line.menu.LineMenuTestAccess.buildView;
import static cn.mcpl.line.menu.LineMenuTestAccess.command;
import static cn.mcpl.line.LineTestFixtures.firstGroup;

import cn.mcpl.McplMod;
import cn.mcpl.config.McplConfig;
import cn.mcpl.core.Batch;
import cn.mcpl.core.DeviceIdentity;
import cn.mcpl.core.Work;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekMachineItems;
import cn.mcpl.line.menu.LineMenu;
import cn.mcpl.storage.ChemicalDisposal;
import cn.mcpl.storage.ChemicalStore;
import mekanism.api.Upgrade;
import mekanism.common.registries.MekanismChemicals;
import mekanism.common.registries.MekanismItems;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 验证设备装卸、缩容、批次保护和设备数量限制。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class EquipmentMaintenanceGameTests {
    private EquipmentMaintenanceGameTests() {}

    @GameTest(template = "internal_test")
    public static void factoryRemovalChecksBuffersAndKeepsReservations(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        var copy = new BlockPos(3, 1, 1);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        helper.setBlock(copy, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(origin);
        LineBlockEntity restored = helper.getBlockEntity(copy);
        line.importBlueprint(enrichmentFixture());
        var machine = line.graph.nodes.get(2);
        var type = Type.ENRICHER;
        long base = Items.RAW_IRON.getDefaultMaxStackSize();
        helper.assertTrue(machine.devices().installShared(new ItemStack(type.item(), 2), 2, type).equals("mcpl.ok.installed")
              && machine.devices().installShared(new ItemStack(type.item(1)), 1, type).equals("mcpl.ok.installed")
              && machine.input().capacity() == 5 * base && machine.output().capacity() == 5 * base, "Capacity must match two machines and three factory lanes");
        machine.input().insert(4 * base, false);
        machine.output().insert(4 * base, false);
        var factory = machine.devices().groups().stream().filter(group -> group.spec().identity().factoryTier() == 1).findFirst().orElseThrow();
        factory.setBatch(Batch.start(Work.pair(machine.input(), 3, machine.output(), 4), 3, 200, 1));
        helper.assertTrue(factory.batch() != null, "Could not reserve a running factory batch");
        var cursor = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        var detail = new java.util.concurrent.atomic.AtomicReference<net.minecraft.network.chat.Component>();
        helper.assertTrue(machine.devices().forceStack(type, DeviceIdentity.BASE, 2, false, cursor::set, detail::set).equals("mcpl.error.remove_buffer")
              && detail.get() != null && cursor.get().isEmpty() && machine.devices().count() == 3
              && machine.input().amount() == 4 * base - 9 && machine.output().amount() == 4 * base && machine.output().reserved() == 12,
              "An overflowing tank must explain the refusal without changing equipment, stock or reservations");
        machine.input().extract(base - 9, false);
        helper.assertTrue(machine.devices().forceStack(type, DeviceIdentity.BASE, 2, cursor::set).equals("mcpl.error.remove_buffer")
              && cursor.get().isEmpty() && machine.output().amount() == 4 * base,
              "Enough input room must not bypass the check for occupied and reserved output space");
        machine.output().extract(base + 12, false);
        helper.assertTrue(machine.devices().forceStack(type, DeviceIdentity.BASE, 2, cursor::set).equals("mcpl.ok.force_removed")
              && cursor.get().getCount() == 2
              && machine.input().capacity() == 3 * base && machine.output().insert(1, false) == 0,
              "Removing ordinary machines must lower capacity and block further insertion");
        var registries = helper.getLevel().registryAccess();
        restored.loadWithComponents(line.saveCustomOnly(registries), registries);
        var loaded = restored.graph.nodes.get(2);
        helper.assertTrue(loaded.input().amount() == 3 * base && loaded.output().amount() == 3 * base - 12
              && loaded.output().capacity() == 3 * base && loaded.output().reserved() == 12 && loaded.output().space() == 0,
              "Reloading must preserve input, output and active reservations");
        loaded.output().extract(1, false);
        helper.assertTrue(loaded.output().space() == 1 && loaded.output().insert(2, false) == 1,
              "The buffer must accept new stock when space opens after accounting for reservations");
        helper.succeed();
    }

    @GameTest(template = "internal_test", timeoutTicks = 100)
    public static void forceRemovalPreservesSharedAndProtectedStock(GameTestHelper helper) {
        var origin = new BlockPos(1, 1, 1);
        placeGraph(helper, origin, "fusion_fuel");
        LineBlockEntity line = helper.getBlockEntity(origin);
        var pump = line.graph.nodes.get(2);
        var bay = pump.devices();
        var filterPump = MekMachineItems.withUpgrades(Type.PUMP.spec(0, 0, true, false), 2);
        helper.assertTrue(bay.installShared(filterPump, 2, Type.PUMP).equals("mcpl.ok.installed")
              && bay.installShared(new ItemStack(Type.PUMP.item()), 1, Type.PUMP).equals("mcpl.ok.installed")
              && bay.planNodeAllocation(Type.PUMP, 2, Upgrade.FILTER, 1).equals("mcpl.ok.maintained"), "Could not install pumps");
        var group = bay.groups().stream().filter(device -> device.spec().filter()).findFirst().orElseThrow();
        var input = pump.input();
        var output = pump.output();
        input.insert(300, false);
        output.insert(5, false);
        group.setBatch(Batch.start(Work.pair(input, 50, output, 1), 2, 10, 1));
        helper.assertTrue(group.batch() != null && bay.groups().size() == 2,
              "Could not prepare a running grade with more than one configuration");
        group.batch().advance(1, 10);
        long oldCapacity = line.battery.capacity();
        line.battery.add(oldCapacity, false);
        var cursor = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        helper.assertTrue(bay.forceStack(Type.PUMP, DeviceIdentity.BASE, 3, cursor::set).equals("mcpl.error.remove_buffer")
              && input.amount() == 200 && output.amount() == 5 && output.reserved() == 2 && bay.count() == 3
              && cursor.get().isEmpty() && line.battery.stored() == oldCapacity, "Rejected removal changed stock, progress, or energy");
        helper.assertTrue(group.batch().cancel() && input.amount() == 300, "Could not cancel the fixture's remaining work");
        group.setBatch(null);
        input.extract(300, false);
        output.extract(5, false);
        helper.assertTrue(bay.forceStack(Type.PUMP, DeviceIdentity.BASE, 3, cursor::set).equals("mcpl.ok.force_removed")
              && bay.groups().isEmpty() && !bay.upgradeMaintenancePending()
              && input.capacity() == 0 && output.capacity() == 0 && input.amount() == 0 && output.amount() == 0 && output.reserved() == 0
              && oldCapacity > line.battery.capacity() && line.battery.capacity() == LineBlockEntity.BASE_CAPACITY
              && line.battery.stored() == LineBlockEntity.BASE_CAPACITY,
              "Removal after draining failed to keep the energy that fits the new capacity");
        ItemStack returned = cursor.getAndSet(ItemStack.EMPTY);
        helper.assertTrue(returned.is(Type.PUMP.item()) && returned.getCount() == 3 && !MekMachineItems.read(returned).spec().filter()
              && bay.withdrawable(Type.PUMP, Upgrade.FILTER) == 2, "Returned machines did not release their shared upgrades");

        bay.installShared(new ItemStack(Type.PUMP.item()), 1, Type.PUMP);
        var protectedGroup = bay.groups().iterator().next();
        var waste = new ChemicalStore(100, () -> MekanismChemicals.SPENT_NUCLEAR_WASTE);
        waste.insert(10, false);
        protectedGroup.setBatch(Batch.start(Work.pair(waste, 6, output, 1), 1, 10, 1));
        line.battery.add(1, false);
        long protectedEnergy = line.battery.stored();
        helper.assertTrue(!ChemicalDisposal.canDiscard(waste) && protectedGroup.batch() != null
              && bay.forceStack(Type.PUMP, DeviceIdentity.BASE, 1, cursor::set).equals("mcpl.error.protected_material") && cursor.get().isEmpty()
              && protectedGroup.batch().remaining() == 1 && output.reserved() == 1 && waste.amount() == 4
              && protectedEnergy > LineBlockEntity.BASE_CAPACITY && line.battery.stored() == protectedEnergy,
              "Rejected force removal changed a protected batch or drained energy");
        helper.assertTrue(protectedGroup.batch().cancel(), "Could not recover the protected batch inputs");
        protectedGroup.setBatch(null);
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
        helper.assertTrue(restored.forceStack(type, DeviceIdentity.BASE, 1, cursor::set).equals("mcpl.ok.force_removed")
              && line.saveCustomOnly(registries).getCompound("mcpl_state").getString("energy_fraction").equals("0.25"),
              "Stack removal discarded fractional energy that fit");
        helper.assertTrue(restored.forceStack(type, DeviceIdentity.standard(1), 1, cursor::set).equals("mcpl.ok.force_removed")
              && line.battery.stored() == LineBlockEntity.BASE_CAPACITY
              && line.saveCustomOnly(registries).getCompound("mcpl_state").getString("energy_fraction").equals("0"),
              "Stack removal failed to discard the fractional excess at capacity");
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

        var running = bay.groups().stream().filter(group -> group.spec().identity().factoryTier() == 1 && group.spec().energy() == 2).findFirst().orElseThrow();
        machine.input().insert(3L * running.count(), false);
        running.setBatch(Batch.start(Work.pair(machine.input(), 1, machine.output(), 1), running.count() * 3, 10, 1));
        helper.assertTrue(running.batch() != null && bay.planNodeAllocation(type, 0, Upgrade.ENERGY, 0).equals("mcpl.ok.queued"),
              "Upgrade reassignment tried to change active machines");
        bay.cancelAllocations();
        int retiredSpeed = 0;
        int retiredEnergy = 0;
        for (var group : bay.groups()) {
            if (group.spec().identity().factoryTier() != 1) continue;
            retiredSpeed += group.spec().speed() * group.count();
            retiredEnergy += group.spec().energy() * group.count();
        }
        var cursor = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        restored.battery.add(restored.battery.capacity(), false);
        helper.assertTrue(bay.forceStack(type, DeviceIdentity.standard(1), 15, cursor::set).equals("mcpl.ok.force_removed"),
              "Factory retrieval did not remove all configurations in the selected grade");
        var returned = cursor.get();
        helper.assertTrue(!bay.upgradeMaintenancePending() && returned.is(type.item(1)) && returned.getCount() == 15
              && MekDevices.counts(MekMachineItems.read(returned).spec()).isEmpty()
              && bay.allocated(type, Upgrade.SPEED) == 8 - retiredSpeed && bay.withdrawable(type, Upgrade.ENERGY) == retiredEnergy
              && restored.battery.stored() == restored.deviceCapacity() && machine.output().reserved() == 0
              && machine.output().amount() == 0, "Grade retrieval lost equipment, upgrades, or excess-only energy handling");
        helper.succeed();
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
        acceptView(menu, buildView(menu));
        int target = LineMenu.GRAPH_TARGET + 7;
        var stack = new ItemStack(Type.ROTARY.item(), 8);
        var slot = menu.slots.get(0);
        slot.setByPlayer(stack.copy());
        command(menu, player, menu.request(LineMenu.NODE_INSTALL, target, 0, 0));
        var view = buildView(menu);
        helper.assertTrue(rotary.count() == remaining && slot.getItem().getCount() == 5
              && view.getInt("device_count") == 67 && view.getInt("device_limit") == 67 && view.getInt("node_device_limit") == 64,
              "Shift-install must fill the available device slots and preserve the remainder");

        menu.setCarried(stack.copy());
        command(menu, player, menu.request(LineMenu.NODE_INSTALL, target, 0, -1));
        helper.assertTrue(rotary.count() == remaining && menu.getCarried().getCount() == 8
              && buildView(menu).getString("result").equals("mcpl.error.device_limit"),
              "A full controller must reject installation with the specific device limit message");
        helper.assertTrue(rotary.forceStack(Type.ROTARY, DeviceIdentity.BASE, remaining, ignored -> {}).equals("mcpl.ok.force_removed"),
              "Could not reopen three device slots for the cursor test");
        command(menu, player, menu.request(LineMenu.NODE_INSTALL, target, 0, -1));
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
        acceptView(menu, buildView(menu));
        int target = LineMenu.GRAPH_TARGET + 2;
        command(menu, player, menu.request(LineMenu.STACK_REMOVE, target, 8, LineMenu.REMOVE_HALF));
        helper.assertTrue(menu.getCarried().isEmpty() && pump.devices().count() == 9 && water.amount() == full,
              "A stale device count must leave every tank and device unchanged");
        command(menu, player, menu.request(LineMenu.STACK_REMOVE, target, 9, LineMenu.REMOVE_HALF));
        var details = buildView(menu);
        helper.assertTrue(menu.getCarried().isEmpty() && pump.devices().count() == 9
              && details.getString("result").equals("mcpl.error.remove_buffer") && details.getString("result_node").equals("2")
              && details.contains("result_detail")
              && water.amount() == full && pump.input().amount() == 9_000,
              "A full pump tank must block removal and explain how much water needs to be drained");
        var backpack = player.getInventory();
        backpack.setItem(9, new ItemStack(Items.STICK));
        var staleMove = menu.request(LineMenu.DASHBOARD_MOVE, 0, 0, 0);
        line.portStorageChanged();
        command(menu, player, staleMove);
        var staleReply = buildView(menu);
        helper.assertTrue(backpack.getItem(9).isEmpty() && backpack.getItem(0).is(Items.STICK)
              && staleReply.getString("result").equals(details.getString("result"))
              && staleReply.getString("result_node").equals(details.getString("result_node"))
              && details.get("result_detail").equals(staleReply.get("result_detail")),
              "A stale dashboard quick move must stay in the backpack and preserve the previous feedback");
        acceptView(menu, staleReply);
        backpack.setItem(9, new ItemStack(Items.STICK));
        command(menu, player, menu.request(LineMenu.DASHBOARD_MOVE, 0, 0, 0));
        var nextReply = buildView(menu);
        helper.assertTrue(backpack.getItem(0).getCount() == 2 && nextReply.getString("result").isEmpty()
              && nextReply.getString("result_node").isEmpty() && !nextReply.contains("result_detail"),
              "A current quick move must clear the previous slot feedback, even when it only moves items within the backpack");
        command(menu, player, menu.request(LineMenu.STACK_REMOVE, target, 9, LineMenu.REMOVE_TO_BACKPACK));
        helper.assertTrue(pump.devices().count() == 9 && pump.input().amount() == 9_000 && player.getInventory().countItem(Type.PUMP.item()) == 0
              && buildView(menu).getString("result").equals("mcpl.error.remove_buffer"),
              "A failed shrink check must leave both installed machines and the prepared backpack unchanged");
        pump.input().extract(5_000, false);
        command(menu, player, menu.request(LineMenu.STACK_REMOVE, target, 9, LineMenu.REMOVE_HALF));
        var shared = buildView(menu);
        helper.assertTrue(menu.getCarried().isEmpty() && shared.getString("result").equals("mcpl.error.remove_buffer")
              && shared.contains("result_detail") && !shared.get("result_detail").equals(details.get("result_detail"))
              && water.amount() == full,
              "A full shared port must still block removal when the pump tank already fits");
        water.extract(5_000, false);
        command(menu, player, menu.request(LineMenu.STACK_REMOVE, target, 9, LineMenu.REMOVE_HALF));
        helper.assertTrue(menu.getCarried().is(Type.PUMP.item()) && menu.getCarried().getCount() == 5 && pump.devices().count() == 4,
              "Right-click with nine pumps should return five and keep four installed");
        helper.assertTrue(water.amount() == full - 5_000 && water.capacity() == full - 5_000
              && pump.input().amount() == 4_000 && pump.input().capacity() == 4_000
              && downstream.amount() == 15_000, "Removing pumps must preserve the remaining water and downstream stock");
        var view = buildView(menu).getCompound("graph_nodes").getCompound("1");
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
                      && reloaded.devices().deviceSlotsRemaining(DeviceIdentity.BASE) == 0, "A lower limit must leave existing equipment and stock intact");
                var stack = new ItemStack(type.item());
                helper.assertTrue(reloaded.devices().installShared(stack, 1, type).equals("mcpl.error.device_limit")
                      && reloaded.devices().forceStack(type, DeviceIdentity.BASE, 6, true, ignored -> {}).equals("mcpl.ok.force_removed")
                      && reloaded.devices().installShared(stack, 1, type).equals("mcpl.error.node_device_limit")
                      && reloaded.devices().forceStack(type, DeviceIdentity.BASE, 3, true, ignored -> {}).equals("mcpl.ok.force_removed")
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
        var group = firstGroup(pump.devices());
        pump.input().insert(4_000, false);
        group.setBatch(Batch.start(Work.pair(pump.input(), 50, pump.output(), 1), 70, 10, 1));
        helper.assertTrue(group.batch() != null, "Could not start the test batch");
        group.batch().advance(3, 10);

        var registries = helper.getLevel().registryAccess();
        restored.loadWithComponents(line.saveCustomOnly(registries), registries);
        var restoredBay = restored.graph.nodes.get(2).devices();
        var cursor = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        helper.assertTrue(restoredBay.forceStack(Type.PUMP, DeviceIdentity.BASE, 70, cursor::set).equals("mcpl.ok.force_removed")
              && cursor.get().is(Type.PUMP.item()) && cursor.get().getCount() == cursor.get().getMaxStackSize(),
              "The cursor did not receive exactly one legal item stack");
        helper.setBlock(origin, Blocks.AIR);
        helper.setBlock(origin, McplMod.CONTROLLER.get());
        LineBlockEntity reloaded = helper.getBlockEntity(origin);
        reloaded.loadWithComponents(restored.saveCustomOnly(registries), registries);
        var reloadedPump = reloaded.graph.nodes.get(2);
        var remaining = firstGroup(reloadedPump.devices());
        helper.assertTrue(!reloaded.frozen() && remaining.count() == 6 && remaining.batch() != null && remaining.batch().participants() == 6
              && remaining.batch().state().buckets().getOrDefault(1, 0) == 3 && reloadedPump.output().reserved() == 6
              && reloadedPump.input().amount() == 3_700,
              "Retrieval discarded the surviving machines' progress or corrupted reservations");
        helper.assertTrue(reloadedPump.devices().forceStack(Type.PUMP, DeviceIdentity.BASE, 6, cursor::set).equals("mcpl.error.remove_buffer"),
              "The final machines must keep their stock and running batch when removal would leave zero storage");
        remaining.batch().advance(6, 1);
        remaining.setBatch(null);
        reloadedPump.input().extract(reloadedPump.input().amount(), false);
        reloadedPump.output().extract(reloadedPump.output().amount(), false);
        helper.assertTrue(reloadedPump.devices().forceStack(Type.PUMP, DeviceIdentity.BASE, 6, cursor::set).equals("mcpl.ok.force_removed")
              && cursor.get().getCount() == 6 && reloadedPump.devices().groups().isEmpty() && reloadedPump.output().reserved() == 0,
              "The remaining machines did not come off on the next click");
        helper.succeed();
    }
}
