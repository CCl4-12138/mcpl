package cn.mcpl.line;

import cn.mcpl.McplMod;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.line.blueprint.BalancedBlueprint;
import cn.mcpl.line.blueprint.EquipmentChecklist;
import cn.mcpl.line.menu.LineMenu;
import cn.mcpl.network.LinePackets;
import java.util.Set;
import net.minecraft.world.item.ItemStack;
import cn.mcpl.line.menu.LineMenuTestAccess;
import cn.mcpl.line.processing.ProductionReport;
import cn.mcpl.network.ProductionPackets.Choice;
import cn.mcpl.network.ProductionPackets.Request;
import cn.mcpl.network.ProductionPackets.Reply;
import com.mojang.authlib.GameProfile;
import io.netty.buffer.Unpooled;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.Tag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 通过真实控制器验证产量查询的编解码、只读边界和菜单会话校验。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ProductionReportGameTests {
    private ProductionReportGameTests() {}

    private static List<Choice> choices(LineBlockEntity line) {
        return line.graph.definition.nodes().stream().filter(n -> !n.external())
              .map(n -> new Choice(n.id(), 0, 0, 0, 0, 0, 0, 0)).toList();
    }

    @GameTest(template = "internal_test")
    public static void productionRoundTrip(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        LineTestFixtures.placeGraph(helper, pos, "ethene");
        LineBlockEntity line = helper.getBlockEntity(pos);
        var player = new FakePlayer(helper.getLevel(), new GameProfile(UUID.randomUUID(), "mcpl_plan"));
        var menu = LineTestFixtures.openMenu(line, player);
        var view = LineMenuTestAccess.buildView(menu);
        long session = view.getLong("session"), revision = view.getLong("graph_revision");
        var devices = choices(line);
        var before = LineTestFixtures.inspectController(line);
        var wrong = new Request(1, session + 1, 1, revision, 6, "20", "MB_SECOND", devices);
        helper.assertTrue(LineMenuTestAccess.calculate(menu, player, wrong) == null, "Accepted wrong session");
        var stale = new Request(1, session, 1, revision - 1, 6, "20", "MB_SECOND", devices);
        helper.assertTrue(LineMenuTestAccess.calculate(menu, player, stale).data().getString("error").equals("stale"), "Stale graph");
        var request = new Request(1, session, 2, revision, 6, "20", "MB_SECOND", devices);
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
        try {
            Request.CODEC.encode(buf, request);
            var decoded = Request.CODEC.decode(buf);
            helper.assertTrue(decoded.equals(request) && !buf.isReadable(), "Request codec");
            var reply = LineMenuTestAccess.calculate(menu, player, decoded);
            Reply.CODEC.encode(buf, reply);
            var result = Reply.CODEC.decode(buf);
            helper.assertTrue(reply.equals(result) && !buf.isReadable(), "Reply codec");
            var data = result.data();
            helper.assertTrue(data.getString("target").equals("1") && data.getString("projected").equals("1")
                  && data.getInt("used") == 4 && data.getList("stages", Tag.TAG_COMPOUND).size() == 3
                  && data.getList("materials", Tag.TAG_COMPOUND).size() == 5 && data.contains("average")
                  && data.getLong("power") > 0, "Wrong report " + data);
            helper.assertTrue(LineMenuTestAccess.calculate(menu, player, decoded) == null, "Accepted replay");
            var busy = new Request(1, session, 3, revision, 6, "1", "MB", devices);
            helper.assertTrue(LineMenuTestAccess.calculate(menu, player, busy).data().getString("error").equals("busy"), "Rate limit");
            helper.assertTrue(before.equals(LineTestFixtures.inspectController(line)), "Planning changed controller");
        } finally {
            buf.release();
            menu.removed(player);
        }
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void productionExpansion(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        LineTestFixtures.placeGraph(helper, pos, "ethene");
        LineBlockEntity line = helper.getBlockEntity(pos);
        var graph = line.graph;
        var bay = graph.nodes.get(4).devices();
        bay.installShared(new ItemStack(Type.CRUSHER.item()), 1, Type.CRUSHER);
        var player = new FakePlayer(helper.getLevel(), new GameProfile(UUID.randomUUID(), "mcpl_expand"));
        var menu = LineTestFixtures.openMenu(line, player);
        var view = LineMenuTestAccess.buildView(menu);
        long session = view.getLong("session"), revision = view.getLong("graph_revision");
        var request = new Request(1, session, 1, revision, 6, "20", "MB_SECOND", choices(line));
        var text = LineMenuTestAccess.calculate(menu, player, request).data().getString("blueprint");
        var plan = BalancedBlueprint.decode(text);
        var preview = EquipmentChecklist.calculate(plan, view.getCompound("graph_nodes"));
        helper.assertTrue(preview.stages().stream().noneMatch(EquipmentChecklist.Stage::incompatible)
              && preview.stages().stream().mapToInt(EquipmentChecklist.Stage::matched).sum() == 1, "Incorrect first preview");
        helper.assertTrue(plan.groups().stream().mapToInt(g -> g.count()).sum() == 4
              && line.equipmentTarget().isEmpty() && bay.count() == 1, "Preview must include existing equipment");
        LineMenuTestAccess.applyGraph(menu, player, new LinePackets.Edit(1, session, 2, revision,
              LineMenu.APPLY_PRODUCTION, "1", Set.of()));
        helper.assertTrue(line.graph == graph && line.equipmentTarget().equals(text)
              && line.graphRevision() == revision + 1, "Expansion replaced runtime or lost target");
        LineMenuTestAccess.applyGraph(menu, player, new LinePackets.Edit(1, session, 3, revision + 1,
              LineMenu.APPLY_PRODUCTION, "1", Set.of()));
        helper.assertTrue(line.graphRevision() == revision + 1, "Reused preview");
        // 首批只补一台粉碎机，余下机器从第二批背包物品中补齐。
        var inventory = player.getInventory();
        inventory.setItem(0, new ItemStack(Type.CRUSHER.item(), 2));
        EquipmentLoader.load(line, player);
        helper.assertTrue(bay.count() == 2 && inventory.getItem(0).getCount() == 1, "Wrong crusher shortage");
        inventory.setItem(1, new ItemStack(Type.SEPARATOR.item()));
        inventory.setItem(2, new ItemStack(Type.REACTION_CHAMBER.item()));
        EquipmentLoader.load(line, player);
        helper.assertTrue(inventory.getItem(0).getCount() == 1 && inventory.getItem(1).isEmpty()
              && inventory.getItem(2).isEmpty(), "Wrong inventory after rebuild");
        // 蓝图按首次出现顺序合并同配置组，导出按节点遍历。比较含节点、型号、升级和台数的完整组。
        var actual = line.exportBalancedBlueprint().groups();
        helper.assertTrue(Set.copyOf(actual).equals(Set.copyOf(plan.groups())), "Wrong rebuild " + actual + " vs " + plan.groups());
        menu.removed(player);
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void productionExpiredTarget(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        LineTestFixtures.placeGraph(helper, pos, "ethene");
        LineBlockEntity line = helper.getBlockEntity(pos);
        var player = new FakePlayer(helper.getLevel(), new GameProfile(UUID.randomUUID(), "mcpl_stale"));
        var menu = LineTestFixtures.openMenu(line, player);
        var view = LineMenuTestAccess.buildView(menu);
        long session = view.getLong("session"), revision = view.getLong("graph_revision");
        var request = new Request(1, session, 1, revision, 6, "20", "MB_SECOND", choices(line));
        helper.assertTrue(LineMenuTestAccess.calculate(menu, player, request).data().contains("blueprint"), "Missing plan");
        // 装机不改变图修订号。多装一台后，旧预览不能覆盖新的装机现场。
        var bay = line.graph.nodes.get(4).devices();
        bay.installShared(new ItemStack(Type.CRUSHER.item(), 3), 3, Type.CRUSHER);
        LineMenuTestAccess.applyGraph(menu, player, new LinePackets.Edit(1, session, 2, revision,
              LineMenu.APPLY_PRODUCTION, "1", Set.of()));
        helper.assertTrue(bay.count() == 3 && line.equipmentTarget().isEmpty()
              && line.graphRevision() == revision, "Accepted outdated equipment list");
        menu.removed(player);
        helper.succeed();
    }

    @GameTest(template = "internal_test")
    public static void productionReportLimits(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        LineTestFixtures.placeGraph(helper, pos, "hdpe_pellets");
        LineBlockEntity line = helper.getBlockEntity(pos);
        var graph = line.graph;
        var request = new Request(1, 1, 1, 1, 8, "12", "ITEMS_MINUTE", choices(line));
        var limited = ProductionReport.calculate(helper.getLevel(), graph.definition, graph.nodes, request, 1,
              line::exportBalancedBlueprint);
        helper.assertTrue(!limited.contains("blueprint"), "Generated unreachable plan");
        helper.assertTrue(!limited.contains("average") && !limited.getString("shortfall").isEmpty()
              && limited.getString("shortfall").equals("0.01") && limited.getInt("used") == 1, "Budget " + limited);
        var wrongUnit = new Request(1, 1, 1, 1, 8, "1", "MB", choices(line));
        helper.assertTrue(ProductionReport.calculate(helper.getLevel(), graph.definition, graph.nodes, wrongUnit, 64)
              .getString("error").equals("invalid_target"), "Wrong medium accepted");
        for (var bad : List.of(new Choice(3, 99, 0, 0, 0, 0, 0, 0), new Choice(3, 0, -1, 0, 0, 0, 0, 0),
              new Choice(3, 0, 999, 0, 0, 0, 0, 0))) {
            var invalid = new Request(1, 1, 1, 1, 8, "1", "ITEMS", List.of(bad));
            helper.assertTrue(ProductionReport.calculate(helper.getLevel(), graph.definition, graph.nodes, invalid, 64)
                  .getString("error").equals("invalid_device"), "Invalid choice " + bad);
        }
        helper.succeed();
    }
}
