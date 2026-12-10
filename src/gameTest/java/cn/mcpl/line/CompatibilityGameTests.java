package cn.mcpl.line;

import cn.mcpl.McplMod;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import java.io.IOException;
import java.util.function.BiConsumer;
import mekanism.api.Upgrade;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.item.ItemStack;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 验证公开版控制器、打包物品和蓝图可恢复，并确认指定的附属测试环境实际生效。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class CompatibilityGameTests {
    private CompatibilityGameTests() {}

    @GameTest(template = "internal_test")
    public static void publicReleaseDeviceStateRestores(GameTestHelper helper) throws IOException {
        verifyReleaseFixture(helper, "devices.nbt", (line, label) -> {
            var crusher = line.graph.nodes.get(4);
            var bay = crusher.devices();
            var group = bay.groups().stream().filter(candidate -> candidate.spec().tier() == 1).findFirst().orElseThrow();
            var target = bay.allocation(Upgrade.SPEED);
            var batch = group.batch();
            helper.assertTrue(bay.count() == 3 && bay.allocated(Type.CRUSHER, Upgrade.SPEED) == 2
                  && bay.withdrawable(Type.CRUSHER, Upgrade.SPEED) == 5 && target != null && target.count() == 3
                  && target.level() == 2, "Released equipment or upgrade allocations changed after " + label);
            helper.assertTrue(batch != null && batch.participants() == 2 && batch.state().buckets().getOrDefault(1, 0) == 1
                  && crusher.input().amount() == 27 && crusher.output().amount() == 7 && crusher.output().reserved() == 4,
                  "Released batch or material balances changed after " + label);
            var installers = line.graph.nodes.get(20).installers();
            helper.assertTrue(installers.stock() == 3 && installers.plannedCount() == 2 && installers.progress() == 1
                  && line.battery.stored() == 43_210, "Released factory conversion or energy changed after " + label);
        });
    }

    @GameTest(template = "internal_test")
    public static void publicReleaseTowerStateRestores(GameTestHelper helper) throws IOException {
        verifyReleaseFixture(helper, "towers.nbt", (line, label) -> {
            var node = line.graph.nodes.get(5);
            var towers = node.towers();
            helper.assertTrue(towers.count() == 2 && node.input().amount() == 377 && towers.pendingInput(node.input()) == 222
                  && node.output().amount() == 777 && node.output().reserved() == 7
                  && towers.tank(1, true).amount() == 100 && towers.tank(2, true).amount() == 55
                  && towers.tank(1, false).amount() == 333 && towers.tank(2, false).amount() == 444,
                  "Released tower material balances changed after " + label);
            var first = towers.snapshot().getCompound(0);
            helper.assertTrue(first.getBoolean("heater") && first.getLong("power") == 7_120
                  && first.getDouble("temperature") == 412 && first.getBoolean("busy"),
                  "Released heater or tower batch changed after " + label);
        });
    }

    @GameTest(template = "internal_test")
    public static void addonProfileLoadsExpectedMods(GameTestHelper helper) {
        String profile = System.getProperty("mcpl.gameTest.profile", "base");
        if (!profile.equals("base")) {
            boolean unleashed = profile.equals("unleashed-both");
            String accelerator = unleashed ? "mekanism_unleashed" : "mekanism_empowered_unleashed";
            String otherAccelerator = unleashed ? "mekanism_empowered_unleashed" : "mekanism_unleashed";
            var mods = ModList.get();
            for (String id : new String[]{"mekanism_extras", "mekmm", accelerator}) {
                helper.assertTrue(mods.isLoaded(id), profile + " requires " + id + " in its mods directory");
            }
            helper.assertTrue(!mods.isLoaded(otherAccelerator), profile + " already uses " + accelerator + ". Remove " + otherAccelerator);
            // 高倍率用例在升级上限不足时会跳过，先确认所选环境能覆盖它们。
            if (unleashed) {
                helper.assertTrue(Upgrade.SPEED.getMax() >= 32 && Upgrade.ENERGY.getMax() >= 32,
                      profile + " requires maxUpgrades = 32 in mekanism_unleashed-startup.toml");
            } else {
                helper.assertTrue(MekDevices.empoweredSpeed() != null && MekDevices.empoweredEnergy() != null,
                      profile + " did not register both empowered upgrades");
            }
        }
        helper.succeed();
    }

    /** 同一公开版样本分别走方块读取、打包物品放置和蓝图导入，恢复后再检查一次保存往返。 */
    private static void verifyReleaseFixture(GameTestHelper helper, String file, BiConsumer<LineBlockEntity, String> verify) throws IOException {
        String resource = "/fixtures/mcpl/v1.0.0/" + file;
        try (var input = CompatibilityGameTests.class.getResourceAsStream(resource)) {
            if (input == null) throw new IOException("Missing public release fixture " + resource);
            var fixture = NbtIo.readCompressed(input, NbtAccounter.unlimitedHeap());
            var registry = helper.getLevel().registryAccess();

            var source = placeController(helper, new BlockPos(1, 1, 1));
            source.loadWithComponents(fixture.getCompound("block"), registry);
            verifyRestored(helper, source, "loading the block", verify);

            var packed = ItemStack.parseOptional(registry, fixture.getCompound("item"));
            helper.assertTrue(packed.is(McplMod.CONTROLLER_ITEM.get()), "Released packed item ID changed");
            var packedPos = new BlockPos(3, 1, 1);
            var placed = placeController(helper, packedPos);
            McplMod.CONTROLLER.get().setPlacedBy(helper.getLevel(), helper.absolutePos(packedPos), placed.getBlockState(), null, packed);
            verifyRestored(helper, placed, "placing the packed item", verify);

            var imported = placeController(helper, new BlockPos(2, 1, 1));
            imported.loadWithComponents(placed.saveWithFullMetadata(registry), registry);
            verifyRestored(helper, imported, "saving and loading again", verify);

            var blueprint = LineBlueprint.decode(fixture.getString("blueprint"));
            helper.assertTrue(blueprint.graph().equals(source.graph.definition), "Released blueprint definition changed");
            var blank = placeController(helper, new BlockPos(2, 1, 2));
            blank.importBlueprint(blueprint);
            helper.assertTrue(blueprint.graph().equals(blank.graph.definition) && blank.deviceCount() == 0 && blank.graph.towerCount() == 0,
                  "The released blueprint did not restore just the line configuration");
        }
        helper.succeed();
    }

    private static void verifyRestored(GameTestHelper helper, LineBlockEntity controller, String label,
          BiConsumer<LineBlockEntity, String> verify) {
        helper.assertTrue(!controller.frozen() && controller.paused(), "Could not restore a runnable graph and its pause flag after " + label);
        verify.accept(controller, label);
    }

    private static LineBlockEntity placeController(GameTestHelper helper, BlockPos position) {
        helper.setBlock(position, McplMod.CONTROLLER.get());
        return helper.getBlockEntity(position);
    }
}
