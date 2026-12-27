package cn.mcpl.line;

import static cn.mcpl.line.menu.LineMenuTestAccess.buildView;

import cn.mcpl.McplMod;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDraft;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.line.menu.LineMenu;
import cn.mcpl.line.tower.TowerTestAccess;
import cn.mcpl.network.LinePackets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Set;
import mekanism.api.Upgrade;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 混装、双塔和供电波动下，同时测量多个运行图与打开菜单的开销。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class MixedLoadGameTests {
    private MixedLoadGameTests() {}

    @GameTest(template = "internal_test")
    public static void menuTopologyRefreshesObservedMaterials(GameTestHelper helper) {
        var graph = LineTestFixtures.enrichmentFixture().graph();
        // 入口和出口均为自动换料。保留候选端口，但不锁定配方，只有本次进料才能确定整链物料。
        var nodes = graph.nodes().stream().map(n -> n.external() ? n : n.withRecipe("")).toList();
        var topology = new GraphDraft.MaterialTopology(nodes, graph.links());
        var inferred = Set.of(1, 3);
        var fed = topology.knownMaterials(inferred, (node, port) -> node.id() == 1);
        var empty = topology.knownMaterials(inferred, (node, port) -> false);
        helper.assertTrue(empty.values().stream().allMatch(ports -> ports.isEmpty()), "Stale inferred materials");
        helper.assertTrue(fed.get(2).size() == 2 && fed.get(3).size() == 1, "Lost previous snapshot");
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void menuUpgradeCountsMatchMixedGroups(GameTestHelper helper) {
        var bay = create(helper, new BlockPos(1, 1, 1)).graph.nodes.get(2).devices();
        var type = MekDevices.Type.ENRICHER;
        var spare = new ItemStack(MekDevices.upgradeItems().get(Upgrade.SPEED), 3);
        helper.assertTrue(bay.deposit(type, Upgrade.SPEED, spare) == 3, "Missing spare upgrades");
        for (var upgrade : MekDevices.upgradeItems().keySet()) {
            var counts = bay.upgradeCounts(type, upgrade);
            helper.assertTrue(counts.active() == bay.allocated(type, upgrade) && counts.held() == bay.held(type, upgrade)
                  && counts.eligible() == bay.eligible(upgrade), "Wrong menu totals for " + upgrade);
            if (MekDevices.empoweredPrerequisite(upgrade) != null) {
                helper.assertTrue(counts.qualified() == bay.qualified(upgrade), "Wrong prerequisites for " + upgrade);
            }
        }
        helper.succeed();
    }

    private static final int COUNT = 4;
    private static final int TICKS = 200;
    private static final int INTERVAL = 5;

    @GameTest(template = "internal_test")
    public static void mixedLoadWithMenus(GameTestHelper helper) {
        var world = helper.getLevel();
        var lines = new LineBlockEntity[COUNT];
        var menus = new LineMenu[COUNT];
        var previous = new CompoundTag[COUNT];
        for (int i = 0; i < COUNT; i++) {
            lines[i] = create(helper, new BlockPos(1 + i % 2, 1, 1 + i / 2));
            menus[i] = LineTestFixtures.openMenu(lines[i], helper.makeMockPlayer(GameType.SURVIVAL));
            previous[i] = new CompoundTag();
        }

        var work = new long[TICKS];
        var snapshots = new long[TICKS / INTERVAL];
        var encoding = new long[snapshots.length];
        int full = 0, delta = 0, packed = 0;
        boolean split = false;
        var buffer = new RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), world.registryAccess());
        try {
            // 每轮先布置相同负载。计时只覆盖四张图或四份菜单的合计，不计测试补料和断言。
            for (int tick = -40; tick < TICKS; tick++) {
                for (var line : lines) {
                    var node = line.graph.nodes.get(2);
                    node.input().insert(64, false);
                    node.output().extract(64, false);
                    line.battery.spend(line.battery.stored());
                    line.battery.add(Math.floorMod(tick, 20) < 10 ? 100 : 100_000, false);
                }
                long start = System.nanoTime();
                for (var line : lines) line.graph.tick(line, world);
                if (tick < 0) continue;
                work[tick] = System.nanoTime() - start;
                split |= lines[0].graph.nodes.get(2).devices().groups().stream()
                      .anyMatch(g -> g.batch() != null && g.batch().state().buckets().size() > 1);
                if (tick % INTERVAL != 0) continue;
                for (int i = 0; i < COUNT; i++) {
                    buffer.clear();
                    start = System.nanoTime();
                    var view = buildView(menus[i]);
                    long built = System.nanoTime();
                    var packet = LinePackets.View.update(1, previous[i], view);
                    LinePackets.View.CODEC.encode(buffer, packet);
                    long end = System.nanoTime();
                    snapshots[tick / INTERVAL] += end - start;
                    encoding[tick / INTERVAL] += end - built;
                    if (packet.delta()) delta = Math.max(delta, buffer.readableBytes());
                    else full = Math.max(full, buffer.readableBytes());
                    helper.assertTrue(LinePackets.View.CODEC.decode(buffer).resolve(previous[i]).equals(view), "Snapshot mismatch");
                    previous[i] = view;
                }
            }
            helper.assertTrue(split && full > delta && delta > 0, "Expected split progress and incremental updates");
            for (var line : lines) {
                var towers = line.graph.nodes.get(5).towers();
                for (int id : towers.ids()) helper.assertTrue(TowerTestAccess.towerAt(towers, id).supplied() == 1000, "Inactive heater");
                var stack = line.packed(world.registryAccess());
                buffer.clear();
                ItemStack.STREAM_CODEC.encode(buffer, stack);
                packed = Math.max(packed, buffer.readableBytes());
                var data = ItemStack.STREAM_CODEC.decode(buffer).get(DataComponents.CUSTOM_DATA);
                var pos = new BlockPos(3, 1, 3);
                helper.setBlock(pos, McplMod.CONTROLLER.get());
                LineBlockEntity restored = helper.getBlockEntity(pos);
                restored.loadWithComponents(data.copyTag(), world.registryAccess());
                helper.assertTrue(!restored.frozen() && restored.graph.save().equals(line.graph.save()), "Lost mixed state");
                var original = line.graph.nodes.get(2).output();
                helper.assertTrue(original.reserved() > 0 && restored.graph.nodes.get(2).output().reserved() == original.reserved(),
                      "Lost in-flight output reservation");
            }
        } finally {
            buffer.release();
        }
        Arrays.sort(work);
        Arrays.sort(snapshots);
        Arrays.sort(encoding);
        com.mojang.logging.LogUtils.getLogger().info(
              "MCPL mixed profile: lines={}, tick_p95_us={}, menus_p95_us={}, encode_p95_us={}, max_view_bytes={}, max_delta_bytes={}, packed_bytes={}",
              COUNT, p95Micros(work), p95Micros(snapshots), p95Micros(encoding), full, delta, packed);
        helper.succeed();
    }

    private static long p95Micros(long[] sorted) {
        return sorted[Math.ceilDiv(sorted.length * 95, 100) - 1] / 1000;
    }

    private static LineBlockEntity create(GameTestHelper helper, BlockPos pos) {
        helper.setBlock(pos, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(pos);
        var graph = LineTestFixtures.enrichmentFixture().graph();
        var nodes = new ArrayList<>(graph.nodes());
        nodes.add(LineBlueprint.builtin("fusion_fuel").graph().nodes().stream().filter(n -> n.id() == 5).findFirst().orElseThrow());
        line.replaceGraph(new GraphDefinition("Mixed load", nodes, graph.links()));
        var bay = line.graph.nodes.get(2).devices();
        var type = MekDevices.Type.ENRICHER;
        for (int tier : new int[]{0, 1}) {
            helper.assertTrue(bay.installShared(new ItemStack(type.item(tier), 8), 8, type).equals("mcpl.ok.installed"), "Install failed");
        }
        var speed = new ItemStack(MekDevices.upgradeItems().get(Upgrade.SPEED), 8);
        helper.assertTrue(bay.deposit(type, Upgrade.SPEED, speed) == 8 &&
              bay.planNodeAllocation(type, 8, Upgrade.SPEED, 1).equals("mcpl.ok.maintained"), "Upgrade failed");
        helper.assertTrue(bay.groups().stream().map(group -> group.spec().speed()).distinct().count() == 2,
              "Missing mixed speed groups");
        var towers = line.graph.nodes.get(5).towers();
        helper.assertTrue(towers.assemble(3, 2, null).equals("mcpl.ok.assembled"), "Assembly failed");
        for (int id : towers.ids()) {
            helper.assertTrue(towers.attach(id, new ItemStack(MekDevices.Type.HEATER.item())).equals("mcpl.ok.heater")
                  && towers.power(id, 1000).equals("mcpl.ok.power"), "Heater failed");
            TowerTestAccess.towerAt(towers, id).input().insert(5000, false);
        }
        return line;
    }
}
