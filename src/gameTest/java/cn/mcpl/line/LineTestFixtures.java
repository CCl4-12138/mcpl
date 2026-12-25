package cn.mcpl.line;

import cn.mcpl.line.device.FactoryInstallers;
import cn.mcpl.McplMod;
import cn.mcpl.config.McplConfig;
import cn.mcpl.core.Tank;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDefinition.RotaryMode;
import cn.mcpl.graph.GraphMaterial;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.line.device.DeviceBay;
import cn.mcpl.line.device.FactoryInstallers;
import cn.mcpl.line.menu.LineMenu;
import cn.mcpl.line.tower.TowerRuntime;
import java.util.List;
import java.util.Objects;
import mekanism.api.RelativeSide;
import mekanism.common.lib.transmitter.ConnectionType;
import mekanism.common.registries.MekanismBlocks;
import mekanism.common.tile.transmitter.TileEntityPressurizedTube;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.common.ModConfigSpec;

/** 提供产线 GameTest 共用的方块、配方、装机和菜单准备方法。 */
public final class LineTestFixtures {
    private LineTestFixtures() {}

    /** 旧版样本只有方块数据时，走当前控制器的打包路径再验证物品放置。 */
    public static ItemStack packController(LineBlockEntity line) {
        return line.packed(line.getLevel().registryAccess());
    }

    static final String RAW_IRON_ENRICHMENT = "mekanism:processing/iron/dust/from_raw_ore";

    static final ModConfigSpec.IntValue NODE_DEVICES = McplConfig.SPEC.getValues().get(List.of("devices", "maxDevicesPerNode"));

    static final ModConfigSpec.IntValue CONTROLLER_DEVICES = McplConfig.SPEC.getValues().get(List.of("devices", "maxDevicesPerController"));

    static DeviceBay.Group firstGroup(DeviceBay devices) { return devices.groups().iterator().next(); }

    static DeviceBay.Group lastGroup(DeviceBay devices) {
        return devices.groups().stream().reduce((earlier, later) -> later).orElseThrow();
    }

    /** 用控制器的正常入口打开服务端菜单，并让测试玩家持有该会话。 */
    public static LineMenu openMenu(LineBlockEntity line, Player player) {
        var center = line.getBlockPos().getCenter();
        player.setPos(center.x, center.y, center.z);
        var menu = Objects.requireNonNull(line.createMenu(1, player.getInventory(), player));
        player.containerMenu = menu;
        return menu;
    }

    /** 记录测试需要观察的控制器状态，供其他测试包核对恢复结果。 */
    public record ControllerState(GraphDefinition graph, boolean frozen, boolean paused, long energy, int devices, int towers) {}

    /** 提供节点的库存和设备视图，供测试核对实际恢复出的库存及批次预留。 */
    public record NodeState(Tank input, Tank output, DeviceBay devices, FactoryInstallers installers, TowerRuntime towers) {}

    public static ControllerState inspectController(LineBlockEntity line) {
        return new ControllerState(line.graph.definition, line.frozen(), line.paused(), line.battery.stored(),
              line.deviceCount(), line.graph.towerCount());
    }

    public static NodeState inspectNode(LineBlockEntity line, int id) {
        var node = Objects.requireNonNull(line.graph.nodes.get(id), "Missing test node " + id);
        return new NodeState(node.input(), node.output(), node.devices(), node.installers(), node.towers());
    }

    static void placeGraph(GameTestHelper helper, BlockPos position, String blueprint) {
        placeGraph(helper, position, LineBlueprint.builtin(blueprint));
    }

    static void placeGraph(GameTestHelper helper, BlockPos position, LineBlueprint blueprint) {
        helper.setBlock(position, McplMod.CONTROLLER.get());
        LineBlockEntity line = helper.getBlockEntity(position);
        line.importBlueprint(blueprint);
    }

    static LineBlueprint enrichmentFixture() {
        var raw = material(Medium.ITEM, "minecraft:raw_iron");
        var dust = material(Medium.ITEM, "mekanism:dust_iron");
        return new LineBlueprint(new GraphDefinition("Iron enrichment", List.of(
              external(1, true, raw, "left", 28, 82),
              graphMachine(2, GraphDefinition.Machine.ENRICHING, RAW_IRON_ENRICHMENT, raw, dust, 126, 82),
              external(3, false, dust, "right", 224, 82)),
              List.of(new GraphDefinition.Link(1, 2), new GraphDefinition.Link(2, 3))));
    }

    static GraphMaterial material(GraphMaterial.Medium medium, String id) {
        return new GraphMaterial(medium, ResourceLocation.parse(id));
    }

    static GraphDefinition.Node external(int id, boolean input, GraphMaterial material, String face, int x, int y) {
        var port = new GraphDefinition.Port(input ? GraphDefinition.OUT : GraphDefinition.IN, !input, material);
        return new GraphDefinition.Node(id, input ? GraphDefinition.Kind.INPUT : GraphDefinition.Kind.OUTPUT, java.util.List.of(port), "", face, x, y);
    }

    static GraphDefinition.Node graphMachine(int id, GraphDefinition.Machine type, String recipe,
          GraphMaterial input, GraphMaterial output, int x, int y) {
        var mode = type != GraphDefinition.Machine.ROTARY ? null
              : input.medium() == Medium.FLUID ? RotaryMode.EVAPORATING : RotaryMode.CONDENSING;
        return new GraphDefinition.Node(id, GraphDefinition.Kind.MACHINE,
              List.of(new GraphDefinition.Port(mode == null ? GraphDefinition.IN : mode.input, true, input),
                    new GraphDefinition.Port(mode == null ? GraphDefinition.OUT : mode.output, false, output)),
              recipe, "", x, y, type, null, mode);
    }

    static GraphDefinition.Node draftNode(int id, GraphDefinition.Kind kind, GraphDefinition.Machine machine) {
        return new GraphDefinition.Node(id, kind, List.of(), "", "", id * 70, 40, machine);
    }

    static net.neoforged.neoforge.items.IItemHandler leftItemInput(LineBlockEntity line) {
        return line.itemPort(RelativeSide.LEFT.getDirection(line.facing()));
    }

    static void installMachine(GameTestHelper helper, LineBlockEntity line, int id) {
        var state = line.graph.nodes.get(id);
        var type = state.definition().machine().device();
        helper.assertTrue(state.devices().installShared(new ItemStack(type.item()), 1, type).equals("mcpl.ok.installed"),
              "Could not install " + type);
    }

    static void tickWithFullBattery(LineBlockEntity line, net.minecraft.world.level.Level level) {
        line.battery.add(line.battery.capacity(), false);
        line.graph.tick(line, level);
    }

    static TileEntityPressurizedTube placePullTube(GameTestHelper helper, BlockPos pos, Direction pullFrom) {
        helper.setBlock(pos, MekanismBlocks.BASIC_PRESSURIZED_TUBE.get());
        TileEntityPressurizedTube tube = helper.getBlockEntity(pos);
        tube.getTransmitter().setConnectionTypeRaw(pullFrom, ConnectionType.PULL);
        return tube;
    }

    static void runInstallerBatch(FactoryInstallers installers) {
        for (int tick = 0; tick < FactoryInstallers.INSTALL_TICKS; tick++) installers.tick();
    }

    static void withDeviceLimits(int node, int controller, Runnable test) {
        int previousNode = McplConfig.nodeDeviceLimit();
        int previousController = McplConfig.controllerDeviceLimit();
        NODE_DEVICES.set(node);
        CONTROLLER_DEVICES.set(controller);
        try {
            test.run();
        } finally {
            NODE_DEVICES.set(previousNode);
            CONTROLLER_DEVICES.set(previousController);
        }
    }
}
