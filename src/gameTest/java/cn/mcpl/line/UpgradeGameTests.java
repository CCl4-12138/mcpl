package cn.mcpl.line;

import static cn.mcpl.line.LineTestFixtures.enrichmentFixture;
import static cn.mcpl.line.LineTestFixtures.placeGraph;
import static cn.mcpl.line.menu.LineMenuTestAccess.acceptView;
import static cn.mcpl.line.menu.LineMenuTestAccess.applyUpgrades;
import static cn.mcpl.line.menu.LineMenuTestAccess.buildView;
import static cn.mcpl.line.menu.LineMenuTestAccess.command;
import static cn.mcpl.line.menu.LineMenuTestAccess.upgradeRequest;
import static cn.mcpl.line.LineTestFixtures.firstGroup;

import cn.mcpl.McplMod;
import cn.mcpl.core.Batch;
import cn.mcpl.core.DeviceIdentity;
import cn.mcpl.core.Work;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekMachineItems;
import cn.mcpl.line.menu.LineMenu;
import cn.mcpl.machine.UpgradeTarget;
import cn.mcpl.network.LinePackets;
import io.netty.buffer.Unpooled;
import java.util.List;
import mekanism.api.Upgrade;
import mekanism.common.registries.MekanismItems;
import mekanism.common.tile.base.TileEntityMekanism;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 验证机器入槽标准化、共享升级的分配和退还。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class UpgradeGameTests {
    private UpgradeGameTests() {}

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
        var upgraded = MekMachineItems.withUpgrades(Type.PUMP.spec(0, 0, true, false), 1);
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
        var filtered = firstGroup(bay);
        helper.assertTrue(filtered.count() == 20 && filtered.spec().filter() && bay.withdrawable(Type.PUMP, Upgrade.FILTER) == 0,
              "Funding the target did not apply all 20 filters exactly once");
        pump.input().insert(40_000, false);
        filtered.setBatch(Batch.start(Work.pair(pump.input(), 1_000, pump.output(), 1), 20, 1, 0));
        helper.assertTrue(filtered.batch() != null
              && bay.deposit(Type.PUMP, Upgrade.SPEED, new ItemStack(speed, 21)) == 21
              && bay.planNodeAllocation(Type.PUMP, 20, Upgrade.SPEED, 1).equals("mcpl.ok.queued")
              && bay.withdrawable(Type.PUMP, Upgrade.SPEED) == 21,
              "Staged upgrades must remain withdrawable while a batch is active");
        bay.withdraw(Type.PUMP, Upgrade.SPEED, 2);
        helper.assertTrue(bay.missing(bay.allocation(Upgrade.SPEED)) == 1 && bay.allocated(Type.PUMP, Upgrade.SPEED) == 0,
              "Withdrawing pending stock must refresh the shortage without changing active upgrades");
        bay.finishMaintenance();
        helper.assertTrue(filtered.spec().speed() == 0 && filtered.batch().remaining() == 20, "Queued upgrades changed the current batch");
        filtered.batch().advance(20, 1);
        filtered.setBatch(null);
        bay.finishMaintenance();
        helper.assertTrue(bay.allocation(Upgrade.SPEED) != null && bay.allocated(Type.PUMP, Upgrade.SPEED) == 0,
              "The plan applied without its missing stock");
        bay.deposit(Type.PUMP, Upgrade.SPEED, new ItemStack(speed));
        bay.finishMaintenance();
        var active = firstGroup(bay);
        pump.input().extract(pump.input().amount(), false);
        pump.output().extract(pump.output().amount(), false);
        var returned = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        helper.assertTrue(active.spec().speed() == 1 && active.count() == 20
              && bay.forceStack(Type.PUMP, DeviceIdentity.BASE, 20, returned::set).equals("mcpl.ok.force_removed")
              && MekDevices.counts(MekMachineItems.read(returned.get()).spec()).isEmpty()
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
        acceptView(menu, buildView(menu));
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
        command(menu, player, menu.request(LineMenu.POOL_RETURN, LineMenu.GRAPH_TARGET + 2, 0, 0));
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
        helper.assertTrue(bay.installShared(MekMachineItems.withUpgrades(type.spec(0, 0, true, false), 4), 4, type).equals("mcpl.ok.installed")
              && bay.planNodeAllocation(type, 4, Upgrade.FILTER, 1).equals("mcpl.ok.maintained"), "Could not install the filtered pumps");
        bay.deposit(type, Upgrade.SPEED, new ItemStack(speed, 6));
        bay.deposit(type, Upgrade.ENERGY, new ItemStack(energy));
        node.input().insert(4_000, false);
        var active = firstGroup(bay);
        active.setBatch(Batch.start(Work.pair(node.input(), 1_000, node.output(), 1), 4, 1, 0));
        helper.assertTrue(active.batch() != null, "Could not start the running batch");

        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var position = line.getBlockPos().getCenter();
        player.setPos(position.x, position.y, position.z);
        var menu = line.createMenu(1, player.getInventory(), player);
        player.containerMenu = menu;
        acceptView(menu, buildView(menu));
        int target = LineMenu.GRAPH_TARGET + 2;
        var request = upgradeRequest(menu, target, List.of(new UpgradeTarget(Upgrade.SPEED, 4, 2),
              new UpgradeTarget(Upgrade.ENERGY, 3, 2), new UpgradeTarget(Upgrade.FILTER, 2, 1)));
        var registries = helper.getLevel().registryAccess();
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
        try {
            LinePackets.UpgradePlan.CODEC.encode(buf, request);
            var decoded = LinePackets.UpgradePlan.CODEC.decode(buf);
            helper.assertTrue(decoded.equals(request), "The packet did not preserve every edit");
            applyUpgrades(menu, player, decoded);
        } finally {
            buf.release();
        }
        var pool = buildView(menu).getCompound("graph_nodes").getCompound("2").getCompound("upgrade_pools").getCompound(type.key());
        helper.assertTrue(pool.getCompound("speed").getCompound("target").getInt("missing") == 2
              && pool.getCompound("energy").getCompound("target").getInt("missing") == 5
              && pool.getCompound("filter").getCompound("target").getInt("missing") == 0
              && bay.allocated(type, Upgrade.FILTER) == 4 && bay.withdrawable(type, Upgrade.FILTER) == 0,
              "The menu must report both shortages while leaving the funded refund untouched");
        applyUpgrades(menu, player, upgradeRequest(menu, target, List.of(new UpgradeTarget(Upgrade.SPEED, 4, 1))));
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
        var running = firstGroup(planned);
        running.batch().advance(4, 1);
        running.setBatch(null);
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
        var first = MekMachineItems.withUpgrades(type.spec(2, 0, false, false), 1);
        helper.assertTrue(bay.installShared(first, 1, type).equals("mcpl.ok.installed")
              && bay.planNodeAllocation(type, 1, Upgrade.SPEED, 2).equals("mcpl.ok.maintained"),
              "Could not set up an upgrade covering the full node");
        var basic = MekMachineItems.withUpgrades(type.spec(1, 0, false, false).withTier(1), 2);
        long before = line.battery.capacity();
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var center = line.getBlockPos().getCenter();
        player.setPos(center.x, center.y, center.z);
        var menu = line.createMenu(1, player.getInventory(), player);
        player.containerMenu = menu;
        acceptView(menu, buildView(menu));
        int target = LineMenu.GRAPH_TARGET + 2;
        menu.setCarried(basic.copy());
        command(menu, player, menu.request(LineMenu.NODE_INSTALL, target, 0, -1));
        helper.assertTrue(menu.getCarried().getCount() == 2 && bay.count() == 1
              && bay.held(type, Upgrade.SPEED) == 2 && line.battery.capacity() == before
              && buildView(menu).getString("result").equals("mcpl.error.install_upgrade_shortage"),
              "The shortfall consumed the player's stack or changed the node");
        bay.deposit(type, Upgrade.SPEED, new ItemStack(speed, 2));
        command(menu, player, menu.request(LineMenu.NODE_INSTALL, target, 0, -1));
        helper.assertTrue(menu.getCarried().isEmpty() && bay.count() == 3
              && bay.allocated(type, Upgrade.SPEED) == 6 && bay.withdrawable(type, Upgrade.SPEED) == 0
              && bay.groups().stream().anyMatch(group -> group.spec().identity().factoryTier() == 1 && group.count() == 2),
              "Admission must supplement each factory with precisely its missing upgrade");
        var surplus = MekMachineItems.withUpgrades(type.spec(4, 0, false, false), 1);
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

    /** 对照满电和容量边界，两种按钮的预估值必须与实际退件结算一致。 */
    @GameTest(template = "internal_test")
    public static void removeEnergyUpgradesWhilePowered(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        placeGraph(helper, pos, enrichmentFixture());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var type = Type.ENRICHER;
        var bay = line.graph.nodes.get(2).devices();
        bay.installShared(new ItemStack(type.item()), 1, type);
        long base = line.battery.capacity();
        for (var upgrade : List.of(Upgrade.SPEED, Upgrade.ENERGY)) {
            bay.deposit(type, upgrade, new ItemStack(MekDevices.upgradeItems().get(upgrade), 8));
        }
        for (boolean refund : new boolean[]{false, true}) {
            for (long balance : new long[]{base - 1, base, base + 1, Long.MAX_VALUE}) {
                bay.planNodeAllocation(type, 1, Upgrade.ENERGY, 8);
                bay.planNodeAllocation(type, 1, Upgrade.SPEED, 8);
                line.battery.spend(line.battery.stored());
                line.battery.add(Math.min(balance, line.battery.capacity()), false);
                long before = line.battery.stored();
                helper.assertTrue(bay.planNodeAllocation(type, 1, Upgrade.SPEED, 0).equals("mcpl.ok.maintained")
                      && line.battery.stored() == before, "Speed removal lost energy");
                var snapshot = bay.groups().stream().map(g -> new cn.mcpl.core.DeviceGroup(g.id(), g.spec(), g.count())).toList();
                var targets = List.of(new UpgradeTarget(Upgrade.ENERGY, 1, 0));
                long preview = cn.mcpl.line.device.DeviceBay.previewCapacity(type, snapshot, line.battery.capacity(), targets, refund);
                helper.assertTrue(preview == base && line.battery.stored() == before && bay.allocated(type, Upgrade.ENERGY) == 8,
                      "Preview changed energy or upgrades");
                String result = refund ? bay.returnUpgrades(false) : bay.planNodeAllocations(type, targets);
                helper.assertTrue(result.equals(refund ? "mcpl.ok.upgrades_returned" : "mcpl.ok.maintained")
                      && line.battery.capacity() == preview && line.battery.stored() == Math.min(before, preview)
                      && bay.withdrawable(type, Upgrade.ENERGY) == 8, "Unexpected upgrade refund or energy loss");
            }
        }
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
        var pump = MekMachineItems.withUpgrades(type.spec(0, 1, true, false), 2);
        helper.assertTrue(bay.installShared(pump, 2, type).equals("mcpl.ok.installed")
              && bay.planNodeAllocation(type, 2, Upgrade.FILTER, 1).equals("mcpl.ok.maintained")
              && bay.planNodeAllocation(type, 2, Upgrade.ENERGY, 1).equals("mcpl.ok.maintained"), "Could not power both filtered pumps");
        node.input().insert(2_000, false);
        var group = firstGroup(bay);
        group.setBatch(Batch.start(Work.pair(node.input(), 1_000, node.output(), 1), 2, 1, 0));
        original.battery.add(original.battery.capacity(), false);
        long full = original.battery.stored();
        helper.assertTrue(group.batch() != null && bay.returnUpgrades(false).equals("mcpl.ok.queued")
              && bay.returnUpgrades(true).equals("mcpl.ok.cancelled") && bay.allocated(type, Upgrade.ENERGY) == 2
              && bay.returnUpgrades(false).equals("mcpl.ok.queued"), "Taking upgrades changed an active batch or could not be withdrawn");
        helper.assertTrue(original.battery.stored() == full, "Queue or cancel discarded energy");
        original.battery.spend(full);
        var registries = helper.getLevel().registryAccess();
        restored.loadWithComponents(original.saveCustomOnly(registries), registries);
        var saved = restored.graph.nodes.get(2);
        var pending = saved.devices();
        helper.assertTrue(!restored.frozen() && pending.returningUpgrades() && pending.allocated(type, Upgrade.FILTER) == 2
              && pending.withdrawable(type, Upgrade.ENERGY) == 0, "Waiting withdrawal was lost or applied during load");
        restored.battery.add(full, false);
        pending.finishMaintenance();
        helper.assertTrue(pending.returningUpgrades()
              && restored.battery.stored() == full && pending.withdrawable(type, Upgrade.ENERGY) == 0,
              "Recharging during queued maintenance must pause the return without losing stored energy or upgrades");

        var running = firstGroup(pending);
        running.batch().advance(2, 1);
        running.setBatch(null);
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
        var imported = MekMachineItems.read(drop);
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
        for (int tier : new int[]{0, 1}) loaded.forceStack(type, DeviceIdentity.standard(tier), 1, returned ->
              helper.assertTrue(returned.getComponentsPatch().isEmpty(), "Recovered machines must be normalized"));
        helper.assertTrue(loaded.count() == 0 && loaded.withdrawable(type, energy) == 3,
              "Recovering the machines must refund the remaining empowered upgrades");
        helper.succeed();
    }
}
