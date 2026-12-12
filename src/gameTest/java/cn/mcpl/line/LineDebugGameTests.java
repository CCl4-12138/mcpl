package cn.mcpl.line;

import static cn.mcpl.line.LineTestFixtures.RAW_IRON_ENRICHMENT;
import static cn.mcpl.line.LineTestFixtures.graphMachine;
import static cn.mcpl.line.LineTestFixtures.material;
import static cn.mcpl.line.LineTestFixtures.placeGraph;
import static cn.mcpl.line.menu.LineMenuTestAccess.acceptView;
import static cn.mcpl.line.menu.LineMenuTestAccess.applyDebugFill;
import static cn.mcpl.line.menu.LineMenuTestAccess.buildView;
import static cn.mcpl.line.tower.TowerTestAccess.firstTower;

import cn.mcpl.McplMod;
import cn.mcpl.core.DeviceIdentity;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.machine.TowerAssembly;
import cn.mcpl.network.DebugLoadout;
import cn.mcpl.network.LinePackets;
import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.netty.buffer.Unpooled;
import java.util.List;
import java.util.UUID;
import mekanism.api.Upgrade;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** 验证调试权限、一键装机和菜单反馈。 */
@GameTestHolder(McplMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class LineDebugGameTests {
    private LineDebugGameTests() {}

    @GameTest(template = "internal_test")
    public static void debugCommandFillsOnlyEmptyNodesWhenEnabled(GameTestHelper helper) throws CommandSyntaxException {
        var origin = new BlockPos(1, 1, 1);
        placeGraph(helper, origin, "fusion_fuel");
        LineBlockEntity line = helper.getBlockEntity(origin);
        var level = helper.getLevel();
        var server = level.getServer();
        var player = new ServerPlayer(server, level, new GameProfile(UUID.randomUUID(), "mcpl_debug_test"),
              ClientInformation.createDefault());
        var other = new ServerPlayer(server, level, new GameProfile(UUID.randomUUID(), "mcpl_debug_other"),
              ClientInformation.createDefault());
        var center = line.getBlockPos().getCenter();
        player.setPos(center.x, center.y, center.z);
        var source = player.createCommandSourceStack().withPermission(2).withSuppressedOutput();
        var otherSource = other.createCommandSourceStack().withPermission(2).withSuppressedOutput();
        var commands = server.getCommands().getDispatcher();
        var pos = line.getBlockPos();
        String fill = "mcpl debug fill " + pos.getX() + " " + pos.getY() + " " + pos.getZ();

        try {
            commands.execute("mcpl debug on", source.withPermission(0));
            helper.fail("A player without operator permission enabled debug mode");
        } catch (CommandSyntaxException expected) {
            helper.assertTrue(commands.execute("mcpl debug", source) == 0, "Debug mode must be off initially");
        }
        commands.execute("mcpl debug on", source);
        helper.assertTrue(commands.execute("mcpl debug", otherSource) == 0, "Debug mode leaked to another operator");
        try {
            commands.execute(fill, otherSource);
            helper.fail("An operator with debug mode off installed devices");
        } catch (CommandSyntaxException expected) {
            helper.assertTrue(line.deviceCount() == 0 && line.graph.towerCount() == 0, "Rejected fill changed the controller");
        }
        try {
            commands.execute(fill + " 2 " + (MekDevices.upgradeLimit(Upgrade.SPEED) + 1), source);
            helper.fail("Fill accepted an upgrade above the configured limit");
        } catch (CommandSyntaxException expected) {
            helper.assertTrue(line.deviceCount() == 0, "Invalid upgrade settings installed machines");
        }

        var menu = line.createMenu(1, player.getInventory(), player);
        helper.assertTrue(menu != null, "Could not open controller for the command guard test");
        player.containerMenu = menu;
        try {
            commands.execute(fill, source);
            helper.fail("Fill edited a controller with an open menu");
        } catch (CommandSyntaxException expected) {
            helper.assertTrue(line.deviceCount() == 0, "Fill changed a controller that was in use");
        }
        line.closeMenu(menu);
        var pump = line.graph.nodes.get(2).devices();
        int added = commands.execute(fill + " 2 1 1", source);
        helper.assertTrue(added == 14 && line.deviceCount() == 10 && line.graph.towerCount() == 4,
              "Fill did not populate every D-T machine and tower node");
        helper.assertTrue(pump.allocated(Type.PUMP, Upgrade.SPEED) == 2 && pump.allocated(Type.PUMP, Upgrade.ENERGY) == 2
              && pump.allocated(Type.PUMP, Upgrade.FILTER) == 2, "The pump did not receive speed, energy, and filtration upgrades");
        var tower = firstTower(line.graph.nodes.get(5).towers());
        helper.assertTrue(tower.height() == TowerAssembly.MAX_HEIGHT && tower.hasHeater() && tower.power() > 0,
              "The debug tower was not built and configured for heating");
        helper.assertTrue(commands.execute(fill + " 4", source) == 0 && pump.count() == 2
              && pump.allocated(Type.PUMP, Upgrade.SPEED) == 2, "A repeat fill modified an equipped node");

        commands.execute("mcpl debug off", source);
        try {
            commands.execute(fill, source);
            helper.fail("Fill remained available after disabling debug mode");
        } catch (CommandSyntaxException expected) {
            helper.succeed();
        }
    }

    @GameTest(template = "internal_test")
    public static void debugMenuChecksServerPermissionAndFillsCurrentController(GameTestHelper helper) throws CommandSyntaxException {
        var origin = new BlockPos(1, 1, 1);
        placeGraph(helper, origin, "fusion_fuel");
        LineBlockEntity line = helper.getBlockEntity(origin);
        var graph = line.graph.definition;
        var nodes = new java.util.ArrayList<>(graph.nodes());
        nodes.add(graphMachine(11, GraphDefinition.Machine.ENRICHING, RAW_IRON_ENRICHMENT,
              material(Medium.ITEM, "minecraft:raw_iron"), material(Medium.ITEM, "mekanism:dust_iron"), 85, 100));
        line.replaceGraph(new GraphDefinition(graph.name(), nodes, graph.links(), graph.energyFaces()));
        var level = helper.getLevel();
        var player = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "mcpl_debug_gui")) {
            @Override protected int getPermissionLevel() { return 2; }
        };
        var center = line.getBlockPos().getCenter();
        player.setPos(center.x, center.y, center.z);
        var menu = line.createMenu(1, player.getInventory(), player);
        helper.assertTrue(menu != null, "Could not open the debug test menu");
        player.containerMenu = menu;
        acceptView(menu, buildView(menu));
        helper.assertTrue(!menu.view().getBoolean("debug_enabled"), "The initial menu exposed debug controls");
        var plain = new DebugLoadout(2, 1, 1);
        applyDebugFill(menu, player, menu.debugFillRequest(plain));
        helper.assertTrue(line.deviceCount() == 0 && line.graph.towerCount() == 0, "The menu filled without debug mode");

        var source = player.createCommandSourceStack().withSuppressedOutput();
        var commands = level.getServer().getCommands().getDispatcher();
        commands.execute("mcpl debug on", source);
        acceptView(menu, buildView(menu));
        helper.assertTrue(menu.view().getBoolean("debug_enabled")
              && menu.view().getInt("debug_speed_limit") == MekDevices.upgradeLimit(Upgrade.SPEED),
              "The menu did not sync debug mode and its upgrade limit");
        var stale = menu.debugFillRequest(plain);
        applyDebugFill(menu, player, new LinePackets.DebugFill(stale.menu(), stale.session(), stale.sequence(), stale.revision() - 1, stale.loadout()));
        helper.assertTrue(line.deviceCount() == 0, "A stale debug request changed the controller");

        int factory = Type.ENRICHER.tierCount() - 1;
        boolean large = Type.SEPARATOR.available(DeviceIdentity.LARGE);
        var empoweredSpeed = MekDevices.empoweredSpeed();
        var empoweredEnergy = MekDevices.empoweredEnergy();
        int reinforcedSpeed = empoweredSpeed == null ? 0 : Math.min(2, MekDevices.upgradeLimit(empoweredSpeed));
        int reinforcedEnergy = empoweredEnergy == null ? 0 : Math.min(3, MekDevices.upgradeLimit(empoweredEnergy));
        helper.assertTrue(menu.view().getInt("debug_factory_limit") >= factory && menu.view().getBoolean("debug_large") == large
              && (menu.view().getInt("debug_empowered_speed_limit") > 0) == (empoweredSpeed != null)
              && (menu.view().getInt("debug_empowered_energy_limit") > 0) == (empoweredEnergy != null),
              "The menu did not report the equipment or upgrade options for this profile");
        var unavailable = new DebugLoadout(2, factory, large, 1, 1, menu.view().getInt("debug_empowered_speed_limit") + 1, 0);
        applyDebugFill(menu, player, menu.debugFillRequest(unavailable));
        helper.assertTrue(line.deviceCount() == 0, "An unavailable empowered upgrade changed the controller");

        var request = menu.debugFillRequest(new DebugLoadout(2, factory, large, 1, 1, reinforcedSpeed, reinforcedEnergy));
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), level.registryAccess());
        try {
            LinePackets.DebugFill.CODEC.encode(buffer, request);
            var decoded = LinePackets.DebugFill.CODEC.decode(buffer);
            helper.assertTrue(decoded.equals(request) && !buffer.isReadable(), "The debug packet lost options during encoding");
            applyDebugFill(menu, player, decoded);
        } finally {
            buffer.release();
        }
        var view = buildView(menu);
        var reply = view.getCompound("debug_reply");
        var feedback = ComponentSerialization.CODEC.listOf().parse(NbtOps.INSTANCE, reply.get("messages")).getOrThrow();
        var pump = line.graph.nodes.get(2).devices().groups().iterator().next().spec();
        var enricher = line.graph.nodes.get(11).devices().groups().iterator().next().spec();
        var separator = line.graph.nodes.get(3).devices().groups().iterator().next().spec();
        helper.assertTrue(reply.getInt("sequence") == request.sequence() && feedback.size() == 1
              && line.deviceCount() == 12 && line.graph.towerCount() == 4 && pump.identity().factoryTier() == 0 && pump.filter()
              && enricher.identity().factoryTier() == factory && separator.large() == large && (!large || line.deviceSlotsUsed() >= 18),
              "The menu did not install the requested tier, large device and standard fallback together");
        for (var spec : List.of(pump, enricher, separator)) {
            var type = MekDevices.type(spec.type());
            int expectedSpeed = reinforcedSpeed > 0 && type.supports(spec.identity(), empoweredSpeed) ? reinforcedSpeed : 0;
            int expectedEnergy = reinforcedEnergy > 0 && type.supports(spec.identity(), empoweredEnergy) ? reinforcedEnergy : 0;
            helper.assertTrue(spec.empoweredSpeed() == expectedSpeed && spec.empoweredEnergy() == expectedEnergy
                  && spec.speed() == (expectedSpeed > 0 ? Upgrade.SPEED.getMax() : 1)
                  && spec.energy() == (expectedEnergy > 0 ? Upgrade.ENERGY.getMax() : 1),
                  "The loadout did not apply the native empowered prerequisites on " + type);
        }

        commands.execute("mcpl debug off", source);
        var blocked = menu.debugFillRequest(new DebugLoadout(6, 2, 2));
        applyDebugFill(menu, player, blocked);
        view = buildView(menu);
        reply = view.getCompound("debug_reply");
        feedback = ComponentSerialization.CODEC.listOf().parse(NbtOps.INSTANCE, reply.get("messages")).getOrThrow();
        helper.assertTrue(!view.getBoolean("debug_enabled") && reply.getInt("sequence") == blocked.sequence()
              && feedback.getFirst().getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents message
              && message.getKey().equals("mcpl.debug.required"), "The server accepted a menu request after debug mode was disabled");
        menu.removed(player);
        helper.succeed();
    }
}
