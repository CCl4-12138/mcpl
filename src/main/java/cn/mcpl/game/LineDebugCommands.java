package cn.mcpl.game;

import cn.mcpl.core.DeviceGroup;
import cn.mcpl.integration.MekDevices;
import cn.mcpl.integration.MekDevices.Type;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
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
        var result = fillController(line, count, speed, energy, source::sendFailure);
        source.sendSuccess(result::summary, result.added() > 0);
        return result.added();
    }

    static FillResult fillController(LineBlockEntity line, int count, int speed, int energy, Consumer<Component> report) throws CommandSyntaxException {
        if (line.isRemoved() || line.frozen()) throw problem("mcpl.debug.controller");
        if (count < 1 || count > McplConfig.HARD_NODE_DEVICE_LIMIT) throw problem("mcpl.error.selection");
        int speedLimit = MekDevices.upgradeLimit(Upgrade.SPEED);
        int energyLimit = MekDevices.upgradeLimit(Upgrade.ENERGY);
        if (speed < 0 || speed > speedLimit || energy < 0 || energy > energyLimit) {
            throw problem("mcpl.debug.upgrade_limit", speedLimit, energyLimit);
        }

        int machines = 0;
        int towers = 0;
        int skipped = 0;
        for (var node : line.graph.nodes.values()) {
            var bay = node.devices();
            var towerBay = node.towers();
            if (bay != null) {
                if (bay.count() == 0) machines += install(report, node, bay, count, speed, energy);
                else skipped++;
            } else if (towerBay != null) {
                if (towerBay.towers.isEmpty()) towers += assemble(report, node, towerBay, count);
                else skipped++;
            }
        }
        return new FillResult(machines, towers, skipped);
    }

    private static int install(Consumer<Component> report, GraphRuntime.NodeState node, DeviceBay bay, int count, int speed, int energy) {
        Type type = node.definition().machine().device();
        boolean membrane = GraphRecipes.usesMembrane(node.execution());
        int tier = membrane ? DeviceGroup.ADVANCED_PUMP_VARIANT : 0;
        int installed = Math.min(count, bay.deviceSlotsRemaining(tier));
        if (installed == 0) {
            report.accept(failure(node, bay.installLimit(tier, 1)));
            return 0;
        }
        var spec = type.spec(type.supports(tier, Upgrade.SPEED) ? speed : 0, type.supports(tier, Upgrade.ENERGY) ? energy : 0,
              type == Type.PUMP && !membrane, false).withTier(tier);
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
        String result = bay.installShared(MekDevices.make(spec, installed), installed, type);
        if (!result.equals("mcpl.ok.installed")) {
            report.accept(failure(node, result));
            return 0;
        }
        var upgrades = MekDevices.counts(spec).entrySet().stream()
              .map(entry -> new UpgradeTarget(entry.getKey(), installed, entry.getValue())).toList();
        if (!upgrades.isEmpty()) {
            result = bay.planNodeAllocations(type, upgrades);
            if (!result.equals("mcpl.ok.maintained")) report.accept(failure(node, result));
        }
        return installed;
    }

    private static int assemble(Consumer<Component> report, GraphRuntime.NodeState node, TowerBay bay, int count) {
        int built = Math.min(count, bay.assemblySlotsRemaining());
        String result = bay.assemble(TowerAssembly.MAX_HEIGHT, built, null);
        if (!result.equals("mcpl.ok.assembled")) {
            report.accept(failure(node, result));
            return 0;
        }
        for (var tower : bay.towers.values()) {
            String attached = bay.attach(tower.id, new ItemStack(Type.HEATER.item()));
            if (attached.equals("mcpl.ok.heater")) bay.power(tower.id, HEATER_POWER);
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
