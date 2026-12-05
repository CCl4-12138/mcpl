package cn.mcpl.game;

import cn.mcpl.core.DeviceGroup;
import cn.mcpl.integration.MekDevices;
import cn.mcpl.integration.MekDevices.Type;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import mekanism.api.Upgrade;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import static com.mojang.brigadier.arguments.IntegerArgumentType.getInteger;
import static com.mojang.brigadier.arguments.IntegerArgumentType.integer;
import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

public final class LineDebugCommands {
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
              .requires(source -> source.hasPermission(2))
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

    private static int fill(CommandSourceStack source, BlockPos pos, int count, int speed, int energy) throws CommandSyntaxException {
        if (!ENABLED.contains(source.getPlayerOrException())) throw problem("mcpl.debug.required");
        var level = source.getLevel();
        if (!level.isLoaded(pos) || !(level.getBlockEntity(pos) instanceof LineBlockEntity line)
              || line.isRemoved() || line.frozen()) throw problem("mcpl.debug.controller");
        if (line.hasOpenMenu()) throw problem("mcpl.error.controller_in_use");
        int speedLimit = MekDevices.upgradeLimit(Upgrade.SPEED);
        int energyLimit = MekDevices.upgradeLimit(Upgrade.ENERGY);
        if (speed > speedLimit || energy > energyLimit) throw problem("mcpl.debug.upgrade_limit", speedLimit, energyLimit);

        int machines = 0;
        int towers = 0;
        int skipped = 0;
        for (var node : line.graph.nodes.values()) {
            var bay = node.devices();
            var towerBay = node.towers();
            if (bay != null) {
                if (bay.count() == 0) machines += install(source, node, bay, count, speed, energy);
                else skipped++;
            } else if (towerBay != null) {
                if (towerBay.towers.isEmpty()) towers += assemble(source, node, towerBay, count);
                else skipped++;
            }
        }
        var feedback = Component.translatable("mcpl.debug.filled", machines, towers, skipped);
        source.sendSuccess(() -> feedback, machines + towers > 0);
        return machines + towers;
    }

    private static int install(CommandSourceStack source, GraphRuntime.NodeState node, DeviceBay bay, int count, int speed, int energy) {
        Type type = node.definition().machine().device();
        boolean membrane = GraphRecipes.usesMembrane(node.execution());
        int tier = membrane ? DeviceGroup.ADVANCED_PUMP_VARIANT : 0;
        int installed = Math.min(count, bay.deviceSlotsRemaining(tier));
        if (installed == 0) {
            failure(source, node, bay.installLimit(tier, 1));
            return 0;
        }
        var spec = type.spec(type.supports(tier, Upgrade.SPEED) ? speed : 0, type.supports(tier, Upgrade.ENERGY) ? energy : 0,
              type == Type.PUMP && !membrane, false).withTier(tier);
        if (membrane) {
            var upgrade = MekDevices.upgradeItems().keySet().stream().filter(MekDevices::isMembraneUpgrade).findFirst();
            if (upgrade.isEmpty()) {
                failure(source, node, "mcpl.error.node_machine");
                return 0;
            }
            spec = MekDevices.withUpgrade(spec, upgrade.get(), 1);
        }
        if (!type.valid(spec)) {
            failure(source, node, "mcpl.error.node_machine");
            return 0;
        }
        String result = bay.installShared(MekDevices.make(spec, installed), installed, type);
        if (!result.equals("mcpl.ok.installed")) {
            failure(source, node, result);
            return 0;
        }
        var upgrades = MekDevices.counts(spec).entrySet().stream()
              .map(entry -> new UpgradeTarget(entry.getKey(), installed, entry.getValue())).toList();
        if (!upgrades.isEmpty()) {
            result = bay.planNodeAllocations(type, upgrades);
            if (!result.equals("mcpl.ok.maintained")) failure(source, node, result);
        }
        return installed;
    }

    private static int assemble(CommandSourceStack source, GraphRuntime.NodeState node, TowerBay bay, int count) {
        int built = Math.min(count, bay.assemblySlotsRemaining());
        String result = bay.assemble(TowerAssembly.MAX_HEIGHT, built, null);
        if (!result.equals("mcpl.ok.assembled")) {
            failure(source, node, result);
            return 0;
        }
        for (var tower : bay.towers.values()) {
            String attached = bay.attach(tower.id, new ItemStack(Type.HEATER.item()));
            if (attached.equals("mcpl.ok.heater")) bay.power(tower.id, HEATER_POWER);
            else failure(source, node, attached);
        }
        return built;
    }

    private static void failure(CommandSourceStack source, GraphRuntime.NodeState node, String reason) {
        source.sendFailure(Component.translatable("mcpl.debug.node_result", node.definition().id(), Component.translatable(reason)));
    }

    private static CommandSyntaxException problem(String key, Object... args) {
        return new SimpleCommandExceptionType(Component.translatable(key, args)).create();
    }
}
