package cn.mcpl.line;

import cn.mcpl.McplMod;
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
    public static void productionReportLimits(GameTestHelper helper) {
        var pos = new BlockPos(1, 1, 1);
        LineTestFixtures.placeGraph(helper, pos, "hdpe_pellets");
        LineBlockEntity line = helper.getBlockEntity(pos);
        var graph = line.graph;
        var request = new Request(1, 1, 1, 1, 8, "12", "ITEMS_MINUTE", choices(line));
        var limited = ProductionReport.calculate(helper.getLevel(), graph.definition, graph.nodes, request, 1);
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
