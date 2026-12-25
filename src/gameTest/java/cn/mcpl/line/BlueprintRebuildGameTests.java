package cn.mcpl.line;

import static cn.mcpl.line.menu.LineMenuTestAccess.buildView;

import cn.mcpl.McplMod;
import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.core.DeviceIdentity;
import cn.mcpl.graph.GraphDefinition.Kind;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.integration.mekanism.MekMachineItems;
import cn.mcpl.line.blueprint.BalancedBlueprint;
import cn.mcpl.line.blueprint.BalancedBlueprint.Group;
import cn.mcpl.line.blueprint.BlueprintPreset;
import cn.mcpl.line.blueprint.EquipmentChecklist;
import cn.mcpl.network.LinePackets;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.stream.Collectors;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 从实装控制器导出，在同一位置分批复建，逐刻核对所有外部端口和电池扣款。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class BlueprintRebuildGameTests {
    private static final BlockPos POS = new BlockPos(1, 1, 1);
    private static final int WARMUP = 4000, SAMPLE = 2000;

    private BlueprintRebuildGameTests() {}

    @GameTest(template = "internal_test")
    public static void rebuildProductionLines(GameTestHelper helper) {
        var level = helper.getLevel();
        long before = level.getDayTime();
        try {
            level.setDayTime(6000);
            for (String id : List.of("ethene", "fusion_fuel", "ore_5x")) {
                compare(helper, id, BalancedBlueprint.decode(BlueprintPreset.ADVANCED.encode(id)));
            }
            var spec = Type.ENRICHER.spec(4, 4, false, false);
            var groups = new ArrayList<>(List.of(new Group(2, spec, 1), new Group(2, spec.withTier(1), 2),
                  new Group(2, spec.withTier(4), 1)));
            if (Type.ENRICHER.available(DeviceIdentity.standard(8))) groups.add(new Group(2, spec.withTier(8), 1));
            compare(helper, "mixed", new BalancedBlueprint(LineTestFixtures.enrichmentFixture().graph(), groups, List.of()));
            if (Type.SEPARATOR.available(DeviceIdentity.LARGE)) {
                var plan = BalancedBlueprint.decode(BlueprintPreset.ADVANCED.encode("ethene"));
                var large = plan.groups().stream().map(g -> g.node() == 3
                      ? new Group(3, g.spec().withIdentity(DeviceIdentity.LARGE), 1) : g).toList();
                compare(helper, "large", new BalancedBlueprint(plan.graph(), large, List.of()));
            }
        } finally {
            level.setDayTime(before);
        }
        helper.succeed();
    }

    private static void compare(GameTestHelper helper, String id, BalancedBlueprint target) {
        // 原线绕开清单装机路径，避免两次使用同一装机逻辑而掩盖错误。
        helper.setBlock(POS, Blocks.AIR);
        LineTestFixtures.placeGraph(helper, POS, new LineBlueprint(target.graph()));
        LineBlockEntity source = helper.getBlockEntity(POS);
        for (var node : source.graph.nodes.values()) {
            if (node.devices() == null) continue;
            var specs = new LinkedHashMap<Spec, Integer>();
            for (var group : target.groups()) {
                if (group.node() != node.definition().id()) continue;
                var stack = MekMachineItems.withUpgrades(group.spec(), group.count());
                String status = node.devices().installShared(stack, group.count(), node.definition().machine().device());
                helper.assertTrue(status.equals("mcpl.ok.installed"), id + " install: " + status);
                specs.put(group.spec(), group.count());
            }
            helper.assertTrue(node.devices().applyBlueprint(specs).isEmpty(), id + " upgrades");
        }
        for (var bank : target.towers()) {
            var towers = source.graph.nodes.get(bank.node()).towers();
            for (var unit : bank.units()) {
                towers.assemble(unit.height(), 1, null);
                towers.attach(towers.ids().stream().mapToInt(Integer::intValue).max().orElseThrow(), new ItemStack(Type.HEATER.item()));
            }
            towers.powerAll(bank.defaultPower(), true);
        }
        var exported = source.exportBalancedBlueprint();
        helper.assertTrue(exported.equals(target), id + " source configuration");
        var reference = measure(helper, source, id, null);

        helper.setBlock(POS, Blocks.AIR);
        helper.setBlock(POS, McplMod.CONTROLLER.get());
        LineBlockEntity copy = helper.getBlockEntity(POS);
        var plan = BalancedBlueprint.decode(exported.encode());
        copy.importTarget(plan, true);
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var inventory = player.getInventory();
        var parts = EquipmentChecklist.calculate(plan, new CompoundTag()).totals();
        int batches = 0;
        for (var part : parts) {
            // 每次只给一组物资，首次交付后重载，余下的物资必须能接着补齐。
            for (int left = part.required(); left > 0;) {
                var stack = new ItemStack(part.item());
                int count = Math.min(left, stack.getMaxStackSize());
                stack.setCount(count);
                helper.assertTrue(inventory.add(stack) && stack.isEmpty(), id + " inventory overflow");
                EquipmentLoader.load(copy, player);
                if (++batches == 1) {
                    var registries = helper.getLevel().registryAccess();
                    copy.loadWithComponents(copy.saveWithFullMetadata(registries), registries);
                }
                left -= count;
            }
        }
        helper.assertTrue(batches > 1 && inventory.isEmpty() && copy.exportBalancedBlueprint().equals(exported), id + " rebuild");
        var menu = LineTestFixtures.openMenu(copy, player);
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
        try {
            var view = buildView(menu);
            var empty = new CompoundTag();
            LinePackets.View.CODEC.encode(buf, LinePackets.View.update(1, empty, view));
            int bytes = buf.readableBytes();
            helper.assertTrue(LinePackets.View.CODEC.decode(buf).resolve(empty).equals(view), id + " menu round trip");
            com.mojang.logging.LogUtils.getLogger().info("MCPL rebuild {} batches={} menu_bytes={}", id, batches, bytes);
        } finally {
            buf.release();
            menu.removed(player);
        }
        measure(helper, copy, id, reference);
    }

    /** 两条线分别从空缓存冷启动。记录实际接收和抽走的数量，最后一列为每轮补满后扣除的焦耳数。 */
    private static long[] measure(GameTestHelper helper, LineBlockEntity line, String id, long[] reference) {
        if (id.equals("ore_5x")) LineTestFixtures.leftItemInput(line).insertItem(0, new ItemStack(Items.IRON_ORE, 32), false);
        var ports = line.graph.definition.nodes().stream().filter(n -> n.external()).toList();
        int width = ports.size() + 1;
        long[] trace = new long[(WARMUP + SAMPLE) * width];
        long[] totals = new long[width];
        var level = helper.getLevel();
        for (int tick = 0; tick < WARMUP + SAMPLE; tick++) {
            int offset = tick * width;
            for (int i = 0; i < ports.size(); i++) {
                var port = ports.get(i);
                var tank = line.graph.portTank(port.id());
                trace[offset + i] = port.kind() == Kind.INPUT ? tank.insert(100_000, false) : tank.extract(100_000, false);
            }
            line.battery.add(line.battery.capacity(), false);
            line.graph.tick(line, level, level.getGameTime() + tick);
            trace[offset + ports.size()] = line.battery.capacity() - line.battery.stored();
            for (int i = 0; i < width; i++) {
                long actual = trace[offset + i];
                if (reference != null && reference[offset + i] != actual) {
                    helper.fail(id + " tick " + tick + " " + (i == ports.size() ? "J" : "port " + ports.get(i).id())
                          + " expected " + reference[offset + i] + " got " + actual);
                }
                if (tick >= WARMUP) totals[i] += actual;
            }
        }
        if (reference != null) {
            String keys = ports.stream().map(p -> p.kind() + "#" + p.id()).collect(Collectors.joining(","));
            com.mojang.logging.LogUtils.getLogger().info("MCPL rebuild {} {} ticks [{},J] {}", id, SAMPLE, keys, Arrays.toString(totals));
        }
        for (int i = 0; i < ports.size(); i++) {
            if (ports.get(i).kind() == Kind.OUTPUT) helper.assertTrue(totals[i] > 0, id + " idle output " + ports.get(i).id());
        }
        helper.assertTrue(totals[ports.size()] > 0, id + " no energy paid");
        return trace;
    }
}
