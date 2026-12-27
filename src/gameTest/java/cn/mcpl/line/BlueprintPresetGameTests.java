package cn.mcpl.line;

import static cn.mcpl.line.menu.LineMenuTestAccess.applyGraph;
import static cn.mcpl.line.menu.LineMenuTestAccess.buildView;

import cn.mcpl.McplMod;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.line.blueprint.BalancedBlueprint;
import cn.mcpl.line.blueprint.BlueprintPreset;
import cn.mcpl.line.blueprint.EquipmentChecklist;
import cn.mcpl.line.menu.LineMenu;
import cn.mcpl.network.LinePackets;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 用实际菜单预览所有可用档位，按清单交付物资并验收装机结果。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class BlueprintPresetGameTests {
    private BlueprintPresetGameTests() {}

    @GameTest(template = "internal_test")
    public static void rebuildEveryPresetFromInventory(GameTestHelper helper) {
        var basic = Map.of("ethene", 4, "hdpe_pellets", 6, "fusion_fuel", 7, "fissile_fuel", 12,
              "ore_3x", 10, "ore_4x", 17, "ore_5x", 36, "naquadah_fuel", 9);
        var advanced = Map.of("ethene", 56, "hdpe_pellets", 84, "fusion_fuel", 64, "fissile_fuel", 91,
              "ore_3x", 10, "ore_4x", 17, "ore_5x", 77, "naquadah_fuel", 134);
        for (var example : LineBlueprint.examples()) {
            var id = example.id();
            var layout = LineBlueprint.builtin(id);
            helper.assertTrue(BlueprintPreset.LAYOUT.encode(id).equals(layout.encode()), "Layout changed: " + id);
            for (var tier : new BlueprintPreset[]{BlueprintPreset.BASIC, BlueprintPreset.ADVANCED}) {
                String label = id + "/" + tier;
                String text = tier.encode(id);
                var plan = BalancedBlueprint.decode(text);
                var expected = (tier == BlueprintPreset.BASIC ? basic : advanced).get(id);
                helper.assertTrue(plan.graph().equals(layout.graph()) && plan.groups().stream().mapToInt(BalancedBlueprint.Group::count).sum() == expected,
                      "Wrong layout or count: " + label);
                var pos = new BlockPos(1, 1, 1);
                helper.setBlock(pos, Blocks.AIR);
                helper.setBlock(pos, McplMod.CONTROLLER.get());
                LineBlockEntity line = helper.getBlockEntity(pos);
                var player = helper.makeMockPlayer(GameType.SURVIVAL);
                var center = line.getBlockPos().getCenter();
                player.setPos(center.x, center.y, center.z);
                var inventory = player.getInventory();
                var menu = line.createMenu(1, inventory, player);
                player.containerMenu = menu;
                long session = buildView(menu).getLong("session");
                long revision = line.graphRevision();
                applyGraph(menu, player, new LinePackets.Edit(1, session, 1, revision, LineMenu.REVIEW_TARGET, text, Set.of()));
                helper.assertTrue(buildView(menu).getString("blueprint_reply").equals(text) && line.graph.nodes.isEmpty(), "Preview failed: " + label);
                applyGraph(menu, player, new LinePackets.Edit(1, session, 2, revision, LineMenu.APPLY_TARGET, "1", Set.of()));
                helper.assertTrue(line.equipmentTarget().equals(text) && line.deviceSlotsUsed() == 0, "Import granted devices: " + label);
                for (var part : EquipmentChecklist.calculate(plan, new CompoundTag()).totals()) {
                    for (int left = part.required(); left > 0;) {
                        var stack = new ItemStack(part.item());
                        int count = Math.min(left, stack.getMaxStackSize());
                        stack.setCount(count);
                        // 高级方案的升级件可能占满整个背包，先交付已有物资，再继续装机。
                        if (inventory.getFreeSlot() < 0) EquipmentLoader.load(line, player);
                        helper.assertTrue(inventory.add(stack) && stack.isEmpty(), "Inventory overflow: " + label);
                        left -= count;
                    }
                }
                EquipmentLoader.load(line, player);
                var progress = EquipmentChecklist.calculate(plan, buildView(menu).getCompound("graph_nodes"));
                helper.assertTrue(inventory.isEmpty() && progress.stages().stream().allMatch(s -> s.required() > 0 && s.matched() == s.required())
                      && line.exportBalancedBlueprint().towers().equals(plan.towers()), "Incomplete setup: " + label);
                menu.removed(player);
            }
        }
        helper.succeed();
    }
}
