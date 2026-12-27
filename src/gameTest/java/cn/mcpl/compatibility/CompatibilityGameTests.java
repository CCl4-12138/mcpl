package cn.mcpl.compatibility;

import static cn.mcpl.line.LineTestFixtures.inspectController;
import static cn.mcpl.line.LineTestFixtures.inspectNode;
import static cn.mcpl.line.LineTestFixtures.openMenu;
import static cn.mcpl.line.LineTestFixtures.packController;
import static cn.mcpl.line.menu.LineMenuTestAccess.applyGraph;
import static cn.mcpl.line.menu.LineMenuTestAccess.buildView;

import cn.mcpl.McplMod;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.line.LineBlockEntity;
import cn.mcpl.network.LinePackets;
import cn.mcpl.network.ProductionPackets;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.network.protocol.PacketFlow;
import net.neoforged.neoforge.network.negotiation.NegotiableNetworkComponent;
import net.neoforged.neoforge.network.negotiation.NetworkComponentNegotiator;
import java.util.function.BiConsumer;
import mekanism.api.Upgrade;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 验证公开版控制器、打包物品和蓝图可恢复，并确认指定的附属测试环境实际生效。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class CompatibilityGameTests {
    private CompatibilityGameTests() {}

    /** 协议 31 不支持强删确认，32 不支持配平预览。两个连接方向均须在协商时拒绝。 */
    @GameTest(template = "internal_test")
    public static void editProtocolRejectsLegacyPeers(GameTestHelper helper) {
        var current = LinePackets.PROTOCOL_VERSION;
        helper.assertTrue(current.equals("34"), "Production planning protocol not enabled");
        for (var type : List.of(LinePackets.View.TYPE, LinePackets.Command.TYPE, LinePackets.UpgradePlan.TYPE,
              LinePackets.DebugFill.TYPE, LinePackets.Edit.TYPE, ProductionPackets.Request.TYPE, ProductionPackets.Reply.TYPE)) {
            var flow = Optional.of(type.id().equals(LinePackets.View.TYPE.id()) || type.id().equals(ProductionPackets.Reply.TYPE.id())
                  ? PacketFlow.CLIENTBOUND : PacketFlow.SERVERBOUND);
            var now = new NegotiableNetworkComponent(type.id(), current, flow, false);
            for (var legacy : List.of("31", "32", "33")) {
                var old = new NegotiableNetworkComponent(type.id(), legacy, flow, false);
                helper.assertTrue(NetworkComponentNegotiator.validateComponent(now, now, "client").isEmpty()
                      && NetworkComponentNegotiator.validateComponent(now, old, "client").filter(r -> !r.success()).isPresent()
                      && NetworkComponentNegotiator.validateComponent(old, now, "server").filter(r -> !r.success()).isPresent(),
                      "Wrong protocol negotiation for " + type.id() + " with " + legacy);
            }
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void publicReleaseDeviceStateRestores(GameTestHelper helper) throws IOException {
        verifyDevices(helper, "v1.0.0");
    }

    @GameTest(template = "internal_test")
    public static void release101DevicesRestores(GameTestHelper helper) throws IOException {
        verifyDevices(helper, "v1.0.1");
    }

    @GameTest(template = "internal_test")
    public static void release110DevicesRestores(GameTestHelper helper) throws IOException {
        verifyDevices(helper, "v1.1.0");
    }

    private static void verifyDevices(GameTestHelper helper, String release) throws IOException {
        verifyReleaseFixture(helper, release + "/devices.nbt", (line, label) -> {
            var crusher = inspectNode(line, 4);
            var bay = crusher.devices();
            var group = bay.groups().stream().filter(candidate -> candidate.spec().identity().factoryTier() == 1).findFirst().orElseThrow();
            var target = bay.allocation(Upgrade.SPEED);
            var batch = group.batch();
            helper.assertTrue(bay.count() == 3 && bay.allocated(Type.CRUSHER, Upgrade.SPEED) == 2
                  && bay.withdrawable(Type.CRUSHER, Upgrade.SPEED) == 5 && target != null && target.count() == 3
                  && target.level() == 2, "Released equipment or upgrade allocations changed after " + label);
            helper.assertTrue(batch != null && batch.participants() == 2 && batch.state().buckets().getOrDefault(1, 0) == 1
                  && crusher.input().amount() == 27 && crusher.output().amount() == 7 && crusher.output().reserved() == 4,
                  "Released batch or material balances changed after " + label);
            var installers = inspectNode(line, 20).installers();
            helper.assertTrue(installers.stock() == 3 && installers.plannedCount() == 2 && installers.progress() == 1
                  && inspectController(line).energy() == 43_210, "Released factory conversion or energy changed after " + label);
        });
    }

    @GameTest(template = "internal_test")
    public static void publicReleaseTowerStateRestores(GameTestHelper helper) throws IOException {
        verifyTowers(helper, "v1.0.0");
    }

    @GameTest(template = "internal_test")
    public static void release101TowersRestores(GameTestHelper helper) throws IOException {
        verifyTowers(helper, "v1.0.1");
    }

    @GameTest(template = "internal_test")
    public static void release110TowersRestores(GameTestHelper helper) throws IOException {
        verifyTowers(helper, "v1.1.0");
    }

    private static void verifyTowers(GameTestHelper helper, String release) throws IOException {
        verifyReleaseFixture(helper, release + "/towers.nbt", (line, label) -> {
            var node = inspectNode(line, 5);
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

    /** 新版 HDPE 预设增加两个出口，不能改写玩家已经建成的旧产线。 */
    @GameTest(template = "internal_test")
    public static void restoreHdpeFrom111(GameTestHelper helper) throws IOException {
        try (var input = CompatibilityGameTests.class.getResourceAsStream("/fixtures/mcpl/v1.1.1/hdpe.nbt")) {
            if (input == null) throw new IOException("Missing 1.1.1 HDPE fixture");
            var block = NbtIo.readCompressed(input, NbtAccounter.unlimitedHeap());
            // 样本顶层附带原版布局文本，不能把它当成方块自身的存档字段。
            String text = block.getString("review_layout");
            block.remove("review_layout");
            var layout = LineBlueprint.decode(text);
            var registry = helper.getLevel().registryAccess();
            var source = placeController(helper, new BlockPos(1, 1, 1));
            source.loadWithComponents(block, registry);
            checkHdpe(helper, source, layout, "block");
            var packed = ItemStack.parse(registry, packController(source).save(registry)).orElseThrow();
            var pos = new BlockPos(3, 1, 1);
            var placed = placeController(helper, pos);
            McplMod.CONTROLLER.get().setPlacedBy(helper.getLevel(), helper.absolutePos(pos), placed.getBlockState(), null, packed);
            checkHdpe(helper, placed, layout, "packed item");
            var reloaded = placeController(helper, new BlockPos(2, 1, 1));
            reloaded.loadWithComponents(placed.saveWithFullMetadata(registry), registry);
            checkHdpe(helper, reloaded, layout, "resave");
            verifyBlueprintImport(helper, source, text);
        }
        helper.succeed();
    }

    private static void checkHdpe(GameTestHelper helper, LineBlockEntity line, LineBlueprint layout, String step) {
        var state = inspectController(line);
        helper.assertTrue(!state.frozen() && state.graph().equals(layout.graph())
              && state.graph().nodes().stream().filter(node -> node.external()).count() == 3
              && state.devices() == 5 && state.energy() == 1_202_945 && inspectNode(line, 7).output().amount() == 2,
              "1.1.1 HDPE layout, inventory or energy changed after " + step);
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var menu = openMenu(line, player);
        helper.assertTrue(!buildView(menu).contains("equipment_target"), "Unexpected HDPE target after " + step);
        menu.removed(player);
    }

    /** 同一公开版样本分别走方块读取、打包物品放置和蓝图导入，恢复后再检查一次保存往返。 */
    private static void verifyReleaseFixture(GameTestHelper helper, String file, BiConsumer<LineBlockEntity, String> verify) throws IOException {
        String resource = "/fixtures/mcpl/" + file;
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

            var reloaded = placeController(helper, new BlockPos(2, 1, 1));
            var current = placed.saveWithFullMetadata(registry);
            // 1.1.0 样本由发布标签重存 1.0.1 的同一场景，验证格式 13 自身的往返。
            int originalFormat = file.startsWith("v1.1.0/") ? 13 : 12;
            helper.assertTrue(fixture.getCompound("block").getCompound("mcpl_state").getInt("version") == originalFormat
                  && current.getCompound("mcpl_state").getInt("version") == 13, "Unexpected controller format during release round trip");
            reloaded.loadWithComponents(current, registry);
            verifyRestored(helper, reloaded, "saving and loading again", verify);

            verifyBlueprintImport(helper, source, fixture.getString("blueprint"));
        }
        helper.succeed();
    }

    private static void verifyRestored(GameTestHelper helper, LineBlockEntity controller, String label,
          BiConsumer<LineBlockEntity, String> verify) {
        var state = inspectController(controller);
        helper.assertTrue(!state.frozen() && state.paused(), "Could not restore a runnable graph and its pause flag after " + label);
        verify.accept(controller, label);
    }

    /** 通过玩家使用的菜单请求导入旧蓝图，核对图定义和新控制器的空库存。 */
    private static void verifyBlueprintImport(GameTestHelper helper, LineBlockEntity source, String text) {
        var blueprint = LineBlueprint.decode(text);
        helper.assertTrue(blueprint.graph().equals(inspectController(source).graph()), "Released blueprint definition changed");
        var blank = placeController(helper, new BlockPos(2, 1, 2));
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var menu = openMenu(blank, player);
        var view = buildView(menu);
        applyGraph(menu, player, new LinePackets.Edit(menu.containerId, view.getLong("session"), 1,
              view.getLong("graph_revision"), 1, text, Set.of()));
        var imported = inspectController(blank);
        helper.assertTrue(buildView(menu).getString("result").equals("mcpl.graph.applied")
              && blueprint.graph().equals(imported.graph()) && imported.devices() == 0 && imported.towers() == 0,
              "The released blueprint did not restore just the line configuration");
    }

    private static LineBlockEntity placeController(GameTestHelper helper, BlockPos position) {
        helper.setBlock(position, McplMod.CONTROLLER.get());
        return helper.getBlockEntity(position);
    }
}
