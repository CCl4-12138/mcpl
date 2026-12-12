package cn.mcpl.line;

import static cn.mcpl.line.LineTestFixtures.tickWithFullBattery;
import static cn.mcpl.line.LineTestFixtures.enrichmentFixture;
import static cn.mcpl.line.LineTestFixtures.placeGraph;
import static cn.mcpl.line.LineTestFixtures.runInstallerBatch;
import static cn.mcpl.line.LineTestFixtures.firstGroup;
import static cn.mcpl.line.LineTestFixtures.lastGroup;

import cn.mcpl.McplMod;
import cn.mcpl.core.DeviceIdentity;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekMachineItems;
import cn.mcpl.line.device.DeviceBay;
import cn.mcpl.line.device.FactoryInstallers;
import java.util.List;
import mekanism.api.RelativeSide;
import mekanism.api.Upgrade;
import mekanism.api.security.SecurityMode;
import mekanism.common.attachments.containers.item.AttachedItems;
import mekanism.common.registries.MekanismDataComponents;
import mekanism.common.registries.MekanismItems;
import mekanism.common.tile.factory.TileEntityFactory;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 验证原版和附属工厂的识别、安装器转换及取回。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class FactoryGameTests {
    private FactoryGameTests() {}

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
        helper.assertTrue(bay.forceStack(type, DeviceIdentity.standard(1), 2, returned::set).equals("mcpl.ok.force_removed")
              && returned.get().getCount() == 2 && ItemStack.isSameItemSameComponents(fresh, returned.get()),
              "Returned factories must match a new stack of the same grade");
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
              && bay.installShared(MekMachineItems.withUpgrades(basic, 1), 1, type).equals("mcpl.ok.installed")
              && bay.installShared(new ItemStack(Type.PUMP.item()), 1, Type.PUMP).equals("mcpl.error.node_machine"),
              "The enrichment preset did not classify or restrict its equipment");
        var level = helper.getLevel();
        var inputs = line.itemPort(RelativeSide.LEFT.getDirection(line.facing()));
        helper.assertTrue(inputs.insertItem(0, new ItemStack(Items.RAW_IRON, 12), false).isEmpty(),
              "Input port did not accept the raw iron recipe material");
        line.battery.add(1_000_000, false);
        line.graph.tick(line, level);
        var factory = lastGroup(bay);
        helper.assertTrue(firstGroup(bay).batch().participants() == 1
              && factory.batch().participants() == 3 && factory.idle() == 0 && node.output().reserved() == 16
              && line.battery.stored() == 1_000_000 - 4 * MekDevices.stepCost(Type.ENRICHER, basic),
              "Enrichment did not start 1 ordinary and 3 factory lanes");
        var packed = Block.getDrops(line.getBlockState(), level, line.getBlockPos(), line).getFirst();
        helper.assertTrue(packed.is(McplMod.CONTROLLER_ITEM.get()), "Enrichment did not pack into the common controller item");
        McplMod.CONTROLLER.get().setPlacedBy(level, restored.getBlockPos(), restored.getBlockState(), null, packed);
        var resumed = restored.graph.nodes.get(2);
        helper.assertTrue(!restored.frozen() && resumed.output().reserved() == 16
              && lastGroup(resumed.devices()).spec().identity().factoryTier() == 1, "Factory grade or work was lost during packing");
        int period = MekDevices.itemProcessingPeriod(basic);
        for (int tick = 0; tick < period; tick++) restored.graph.tick(restored, level);
        var outputs = restored.itemPort(RelativeSide.RIGHT.getDirection(restored.facing()));
        ItemStack dust = outputs.extractItem(0, 64, false);
        helper.assertTrue(dust.getCount() == 16 && ItemStack.isSameItemSameComponents(dust, node.definition().outputItem())
              && resumed.input().amount() == 0, "Parallel lanes did not produce the real Mek recipe output");
        var returned = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        helper.assertTrue(resumed.devices().forceStack(type, DeviceIdentity.standard(1), 1, returned::set).equals("mcpl.ok.force_removed")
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
        tickWithFullBattery(line, helper.getLevel());
        var group = firstGroup(node.devices());
        helper.assertTrue(group.channels() == 11 && group.batch() != null && group.batch().participants() == 11,
              "The absolute factory did not start eleven lanes");
        var registries = helper.getLevel().registryAccess();
        restored.loadWithComponents(line.saveCustomOnly(registries), registries);
        var resumed = restored.graph.nodes.get(2);
        helper.assertTrue(!restored.frozen() && firstGroup(resumed.devices()).batch().participants() == 11,
              "Saving and reloading lost Extra equipment or its active lanes");
        for (int tick = 0; tick < group.batch().period(); tick++) tickWithFullBattery(restored, helper.getLevel());
        var output = restored.itemPort(RelativeSide.RIGHT.getDirection(restored.facing())).extractItem(0, 64, false);
        var cursor = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        helper.assertTrue(output.getCount() == 44 && resumed.devices().forceStack(type, DeviceIdentity.standard(5), 1, cursor::set).equals("mcpl.ok.force_removed")
              && ItemStack.isSameItemSameComponents(new ItemStack(item), cursor.get()),
              "The absolute factory did not produce the recipe output or return its original item");
        helper.assertTrue(resumed.devices().installShared(new ItemStack(type.item(4)), 1, type).equals("mcpl.ok.installed")
              && resumed.installers().deposit(new ItemStack(MekDevices.factoryInstaller(4))) == 1, "The absolute installer could not enter the slot");
        runInstallerBatch(resumed.installers());
        helper.assertTrue(firstGroup(resumed.devices()).spec().identity().factoryTier() == 5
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
        tickWithFullBattery(line, helper.getLevel());
        var factory = firstGroup(node.devices());
        helper.assertTrue(factory.channels() == 3 && factory.batch() != null && factory.batch().participants() == 3 && factory.batch().period() == 100,
              "The reaction factory did not reserve three complete native recipe operations");
        var registries = helper.getLevel().registryAccess();
        restored.loadWithComponents(line.saveCustomOnly(registries), registries);
        var resumed = restored.graph.nodes.get(5);
        helper.assertTrue(!restored.frozen() && firstGroup(resumed.devices()).batch().participants() == 3,
              "Saving and reloading lost the reaction factory or its reserved operations");
        for (int tick = 0; tick < factory.batch().period(); tick++) tickWithFullBattery(restored, helper.getLevel());
        var cursor = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        helper.assertTrue(restored.graph.portTank(6).amount() == 300 && restored.graph.portTank(7).amount() == 3,
              "The reaction factory did not produce both outputs");
        helper.assertTrue(resumed.devices().forceStack(type, DeviceIdentity.standard(1), 1, cursor::set).equals("mcpl.error.remove_buffer") && cursor.get().isEmpty(),
              "Removing the last factory must reject any stored materials");
        resumed.tanks().values().forEach(tank -> tank.extract(tank.amount(), false));
        helper.assertTrue(resumed.devices().forceStack(type, DeviceIdentity.standard(1), 1, cursor::set).equals("mcpl.ok.force_removed")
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
                var equipment = MekMachineItems.read(stack);
                helper.assertTrue(equipment.type() == type && equipment.spec().identity().factoryTier() == tier && type.capacity(equipment.spec()) > 0,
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
        var stock = MekMachineItems.withUpgrades(MekDevices.withUpgrade(type.spec(0, 0, false, false).withTier(5), upgrade, 2), 1);
        helper.assertTrue(bay.installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed")
              && bay.installShared(stock, 1, type).equals("mcpl.ok.installed") && bay.eligible(upgrade) == 1
              && bay.withdrawable(type, upgrade) == 2 && bay.allocated(type, upgrade) == 0,
              "The high-tier factory must normalize its two carried upgrades independently of the ordinary machine");
        helper.assertTrue(bay.planNodeAllocation(type, 2, upgrade, 1).equals("mcpl.error.selection")
              && bay.planNodeAllocation(type, 1, upgrade, 2).equals("mcpl.ok.maintained")
              && node.input().capacity() == (1 + 11 * 8L) * Items.RAW_IRON.getDefaultMaxStackSize(),
              "Stacking upgrades must not resize the ordinary or Extras processing slots");
        node.input().insert(135, false);
        tickWithFullBattery(line, helper.getLevel());
        var factory = bay.groups().stream().filter(group -> group.spec().identity().factoryTier() == 5).findFirst().orElseThrow();
        helper.assertTrue(factory.batch() != null && factory.batch().participants() == 44 && factory.idle() == 0
              && node.output().reserved() == 180, "A single batch should process four work items in each of the eleven factory channels");
        var registries = helper.getLevel().registryAccess();
        restored.loadWithComponents(line.saveCustomOnly(registries), registries);
        var resumed = restored.graph.nodes.get(2);
        helper.assertTrue(!restored.frozen() && resumed.output().reserved() == 180 && resumed.devices().allocated(type, upgrade) == 2,
              "Reloading lost the installed stack parts or the higher batch size");
        for (int tick = 0; tick < factory.batch().period(); tick++) tickWithFullBattery(restored, helper.getLevel());
        var returned = new java.util.concurrent.atomic.AtomicReference<>(ItemStack.EMPTY);
        helper.assertTrue(restored.graph.portTank(3).amount() == 180,
              "The restored factory did not finish all the reserved work");
        resumed.output().extract(116, false);
        helper.assertTrue(resumed.devices().forceStack(type, DeviceIdentity.standard(5), 1, returned::set).equals("mcpl.ok.force_removed")
              && resumed.output().capacity() == 64 && resumed.output().amount() == 64
              && MekMachineItems.read(returned.get()).spec().stack() == 0 && resumed.devices().withdrawable(type, upgrade) == 2,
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
        helper.assertTrue(devices.groups().stream().anyMatch(group -> group.spec().identity().factoryTier() == 0 && group.batch() != null), "The first ordinary group did not begin its batch");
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
              && reloaded.devices().groups().stream().allMatch(group -> group.spec().identity().factoryTier() == 1)
              && reloaded.devices().groups().stream().mapToInt(DeviceBay.Group::count).sum() == 3
              && reloaded.devices().allocated(type, Upgrade.SPEED) == 1,
              "Conversion lost equipment, material, or upgrades, or charged the wrong number of installers");
        int firstBasic = firstGroup(reloaded.devices()).id();
        helper.assertTrue(resumed.deposit(new ItemStack(MekDevices.factoryInstaller(1))) == 1, "Could not insert the advanced installer");
        runInstallerBatch(resumed);
        helper.assertTrue(reloaded.devices().group(firstBasic).count() == 1
              && reloaded.devices().groups().stream().anyMatch(group -> group.spec().identity().factoryTier() == 2 && group.spec().speed() == 0),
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
              && node.installers().stock() == 3 && firstGroup(node.devices()).count() == 8,
              "A batch must leave all three installers and all eight factories intact until the end of a single progress");
        var registries = helper.getLevel().registryAccess();
        restored.loadWithComponents(line.saveCustomOnly(registries), registries);
        var reloaded = restored.graph.nodes.get(2);
        helper.assertTrue(!restored.frozen() && reloaded.installers().progress() == beforeSave, "Installation progress was lost on reload");
        reloaded.installers().tick();
        helper.assertTrue(reloaded.installers().stock() == 0
              && reloaded.devices().groups().stream().anyMatch(group -> group.spec().identity().factoryTier() == 1 && group.count() == 5)
              && reloaded.devices().groups().stream().anyMatch(group -> group.spec().identity().factoryTier() == 2 && group.count() == 3),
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
              && firstGroup(smaller.devices()).spec().identity().factoryTier() == 2
              && smaller.devices().count() == 3, "Only three installers should be spent when eight are supplied for three factories");
        helper.succeed();
    }
}
