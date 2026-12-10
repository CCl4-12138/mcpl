package cn.mcpl.line;

import cn.mcpl.line.device.DeviceBay;
import cn.mcpl.config.McplConfig;
import cn.mcpl.core.DeviceGroup;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.integration.mekanism.MekMachineItems;
import cn.mcpl.line.tower.TowerRuntime;
import cn.mcpl.machine.TowerAssembly;
import cn.mcpl.machine.UpgradePool;
import cn.mcpl.machine.UpgradeTarget;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import mekanism.api.Upgrade;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import static com.mojang.brigadier.arguments.IntegerArgumentType.getInteger;
import static com.mojang.brigadier.arguments.IntegerArgumentType.integer;
import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

/** 注册调试命令，并校验、执行调试界面请求的批量装机。 */
public final class LineDebugCommands {
    private static final int PERMISSION_LEVEL = 2;
    private static final Set<ServerPlayer> ENABLED = Collections.newSetFromMap(new WeakHashMap<>());
    private static final int HEATER_POWER = 5_000;

    private LineDebugCommands() {}

    public static void register(RegisterCommandsEvent event) {
        var energy = argument("energy", integer(0))
              .executes(context -> fill(context.getSource(), BlockPosArgument.getBlockPos(context, "pos"),
                    getInteger(context, "count"), getInteger(context, "speed"), getInteger(context, "energy")));
        var speed = argument("speed", integer(0))
              .executes(context -> fill(context.getSource(), BlockPosArgument.getBlockPos(context, "pos"),
                    getInteger(context, "count"), getInteger(context, "speed"), 0))
              .then(energy);
        var count = argument("count", integer(1, McplConfig.HARD_NODE_DEVICE_LIMIT))
              .executes(context -> fill(context.getSource(), BlockPosArgument.getBlockPos(context, "pos"),
                    getInteger(context, "count"), 0, 0))
              .then(speed);
        var pos = argument("pos", BlockPosArgument.blockPos())
              .executes(context -> fill(context.getSource(), BlockPosArgument.getBlockPos(context, "pos"), 1, 0, 0))
              .then(count);
        event.getDispatcher().register(literal("mcpl").then(literal("debug")
              .requires(source -> source.hasPermission(PERMISSION_LEVEL))
              .executes(context -> status(context.getSource()))
              .then(literal("on").executes(context -> toggle(context.getSource(), true)))
              .then(literal("off").executes(context -> toggle(context.getSource(), false)))
              .then(literal("fill").then(pos))));
    }

    private static int status(CommandSourceStack source) throws CommandSyntaxException {
        boolean enabled = ENABLED.contains(source.getPlayerOrException());
        source.sendSuccess(() -> Component.translatable(enabled ? "mcpl.debug.enabled" : "mcpl.debug.disabled"), false);
        return enabled ? 1 : 0;
    }

    private static int toggle(CommandSourceStack source, boolean enabled) throws CommandSyntaxException {
        var player = source.getPlayerOrException();
        if (enabled) ENABLED.add(player);
        else ENABLED.remove(player);
        status(source);
        return 1;
    }

    static boolean enabled(Player player) {
        return player instanceof ServerPlayer server && server.hasPermissions(PERMISSION_LEVEL) && ENABLED.contains(server);
    }

    /** 记录调试装机的设备台数、工厂等级、机型偏好和升级数量。 */
    public record Loadout(int count, int factoryTier, boolean preferLarge, int speed, int energy, int empoweredSpeed, int empoweredEnergy) {
        Loadout(int count, int speed, int energy) {
            this(count, 0, false, speed, energy, 0, 0);
        }
    }

    /** 汇总当前产线能提供的调试装机选项及强化升级上限。 */
    record Options(int maxFactoryTier, boolean large, int empoweredSpeedLimit, int empoweredEnergyLimit) {}

    static Options options(LineBlockEntity line) {
        int maxFactoryTier = 0;
        boolean large = false;
        for (var node : line.graph.nodes.values()) {
            if (node.devices() == null) continue;
            Type type = node.definition().machine().device();
            maxFactoryTier = Math.max(maxFactoryTier, type.tierCount() - 1);
            large |= type.available(DeviceGroup.LARGE_VARIANT);
        }
        return new Options(maxFactoryTier, large, empoweredLimit(MekDevices.empoweredSpeed()), empoweredLimit(MekDevices.empoweredEnergy()));
    }

    private static int empoweredLimit(Upgrade upgrade) {
        return upgrade == null ? 0 : MekDevices.upgradeLimit(upgrade);
    }

    /** 统计调试装机实际安装的设备、蒸馏塔和跳过的节点。 */
    record FillResult(int machines, int towers, int skipped) {
        int added() { return machines + towers; }

        Component summary() {
            return Component.translatable("mcpl.debug.filled", machines, towers, skipped);
        }
    }

    private static int fill(CommandSourceStack source, BlockPos pos, int count, int speed, int energy) throws CommandSyntaxException {
        if (!ENABLED.contains(source.getPlayerOrException())) throw problem("mcpl.debug.required");
        var level = source.getLevel();
        if (!level.isLoaded(pos) || !(level.getBlockEntity(pos) instanceof LineBlockEntity line)
              || line.isRemoved() || line.frozen()) throw problem("mcpl.debug.controller");
        if (line.hasOpenMenu()) throw problem("mcpl.error.controller_in_use");
        var result = fillController(line, new Loadout(count, speed, energy), source::sendFailure);
        source.sendSuccess(result::summary, result.added() > 0);
        return result.added();
    }

    static FillResult fillController(LineBlockEntity line, Loadout loadout, Consumer<Component> report) throws CommandSyntaxException {
        if (line.isRemoved() || line.frozen()) throw problem("mcpl.debug.controller");
        var options = options(line);
        if (loadout.count() < 1 || loadout.count() > McplConfig.HARD_NODE_DEVICE_LIMIT || loadout.factoryTier() < 0
              || loadout.factoryTier() > options.maxFactoryTier() || loadout.preferLarge() && !options.large()) {
            throw problem("mcpl.error.selection");
        }
        int speedLimit = MekDevices.upgradeLimit(Upgrade.SPEED);
        int energyLimit = MekDevices.upgradeLimit(Upgrade.ENERGY);
        if (loadout.speed() < 0 || loadout.speed() > speedLimit || loadout.energy() < 0 || loadout.energy() > energyLimit) {
            throw problem("mcpl.debug.upgrade_limit", speedLimit, energyLimit);
        }
        if (loadout.empoweredSpeed() < 0 || loadout.empoweredSpeed() > options.empoweredSpeedLimit()
              || loadout.empoweredEnergy() < 0 || loadout.empoweredEnergy() > options.empoweredEnergyLimit()) {
            throw problem("mcpl.debug.empowered_limit", options.empoweredSpeedLimit(), options.empoweredEnergyLimit());
        }

        int machines = 0;
        int towers = 0;
        int skipped = 0;
        for (var node : line.graph.nodes.values()) {
            var bay = node.devices();
            var towerBay = node.towers();
            if (bay != null) {
                if (bay.count() == 0) machines += install(report, node, bay, loadout);
                else skipped++;
            } else if (towerBay != null) {
                if (towerBay.count() == 0) towers += assemble(report, node, towerBay, loadout.count());
                else skipped++;
            }
        }
        return new FillResult(machines, towers, skipped);
    }

    private static int install(Consumer<Component> report, GraphRuntime.NodeState node, DeviceBay bay, Loadout loadout) {
        Type type = node.definition().machine().device();
        boolean membrane = GraphRecipes.usesMembrane(node.execution());
        int tier = Math.min(loadout.factoryTier(), type.tierCount() - 1);
        if (membrane) tier = DeviceGroup.ADVANCED_PUMP_VARIANT;
        else if (loadout.preferLarge() && type.available(DeviceGroup.LARGE_VARIANT)) tier = DeviceGroup.LARGE_VARIANT;
        int installed = Math.min(loadout.count(), bay.deviceSlotsRemaining(tier));
        if (installed == 0) {
            report.accept(failure(node, bay.installLimit(tier, 1)));
            return 0;
        }
        int empoweredSpeed = loadout.empoweredSpeed() > 0 && type.supports(tier, MekDevices.empoweredSpeed()) ? loadout.empoweredSpeed() : 0;
        int empoweredEnergy = loadout.empoweredEnergy() > 0 && type.supports(tier, MekDevices.empoweredEnergy()) ? loadout.empoweredEnergy() : 0;
        int speed = empoweredSpeed > 0 ? MekDevices.upgradeLimit(Upgrade.SPEED) : loadout.speed();
        int energy = empoweredEnergy > 0 ? MekDevices.upgradeLimit(Upgrade.ENERGY) : loadout.energy();
        var spec = type.spec(type.supports(tier, Upgrade.SPEED) ? speed : 0, type.supports(tier, Upgrade.ENERGY) ? energy : 0,
              type == Type.PUMP && !membrane, false).withTier(tier).withEmpowered(empoweredSpeed, empoweredEnergy);
        if (membrane) {
            var upgrade = MekDevices.upgradeItems().keySet().stream().filter(MekDevices::isMembraneUpgrade).findFirst();
            if (upgrade.isEmpty()) {
                report.accept(failure(node, "mcpl.error.node_machine"));
                return 0;
            }
            spec = MekDevices.withUpgrade(spec, upgrade.get(), 1);
        }
        if (!type.valid(spec)) {
            report.accept(failure(node, "mcpl.error.node_machine"));
            return 0;
        }
        var upgradeCounts = MekDevices.counts(spec);
        for (var entry : upgradeCounts.entrySet()) {
            installed = Math.min(installed, (UpgradePool.MAX_HELD - bay.held(type, entry.getKey())) / entry.getValue());
        }
        if (installed <= 0) {
            report.accept(failure(node, "mcpl.error.pool_full"));
            return 0;
        }
        String result = bay.installShared(MekMachineItems.withUpgrades(spec, installed), installed, type);
        if (!result.equals("mcpl.ok.installed")) {
            report.accept(failure(node, result));
            return 0;
        }
        var upgrades = new ArrayList<UpgradeTarget>(upgradeCounts.size());
        for (var entry : upgradeCounts.entrySet()) upgrades.add(new UpgradeTarget(entry.getKey(), installed, entry.getValue()));
        if (!upgrades.isEmpty()) {
            result = bay.planNodeAllocations(type, upgrades);
            if (!result.equals("mcpl.ok.maintained")) report.accept(failure(node, result));
        }
        return installed;
    }

    private static int assemble(Consumer<Component> report, GraphRuntime.NodeState node, TowerRuntime bay, int count) {
        int built = Math.min(count, bay.assemblySlotsRemaining());
        String result = bay.assemble(TowerAssembly.MAX_HEIGHT, built, null);
        if (!result.equals("mcpl.ok.assembled")) {
            report.accept(failure(node, result));
            return 0;
        }
        for (int id : bay.ids()) {
            String attached = bay.attach(id, new ItemStack(Type.HEATER.item()));
            if (attached.equals("mcpl.ok.heater")) bay.power(id, HEATER_POWER);
            else report.accept(failure(node, attached));
        }
        return built;
    }

    private static Component failure(GraphRuntime.NodeState node, String reason) {
        return Component.translatable("mcpl.debug.node_result", node.definition().id(), Component.translatable(reason));
    }

    private static CommandSyntaxException problem(String key, Object... args) {
        return new SimpleCommandExceptionType(Component.translatable(key, args)).create();
    }
}
