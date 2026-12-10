package cn.mcpl.line;

import cn.mcpl.McplMod;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.machine.UpgradeTarget;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import mekanism.api.Upgrade;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

public final class LinePackets {
    private LinePackets() {}

    public record Command(int menu, long session, int sequence, int action, int target, int amount, long options, long revision) implements CustomPacketPayload {
        static final Type<Command> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(McplMod.MOD_ID, "command"));
        static final StreamCodec<RegistryFriendlyByteBuf, Command> CODEC = StreamCodec.of(
              (buf, data) -> {
                  buf.writeVarInt(data.menu);
                  buf.writeLong(data.session);
                  buf.writeVarInt(data.sequence);
                  buf.writeVarInt(data.action);
                  buf.writeVarInt(data.target);
                  buf.writeVarInt(data.amount);
                  buf.writeVarLong(data.options);
                  buf.writeLong(data.revision);
              }, buf -> new Command(buf.readVarInt(), buf.readLong(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readVarLong(), buf.readLong()));
        @Override public Type<Command> type() { return TYPE; }
    }

    public record View(int menu, boolean delta, CompoundTag state) implements CustomPacketPayload {
        static final Type<View> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(McplMod.MOD_ID, "view"));
        static final StreamCodec<RegistryFriendlyByteBuf, View> CODEC = StreamCodec.of(
              (buf, data) -> { buf.writeVarInt(data.menu); buf.writeBoolean(data.delta); buf.writeNbt(data.state); },
              buf -> new View(buf.readVarInt(), buf.readBoolean(), buf.readNbt()));

        static View update(int menu, CompoundTag previous, CompoundTag current) {
            if (previous.isEmpty() || previous.getLong("graph_revision") != current.getLong("graph_revision")
                  || !previous.getAllKeys().equals(current.getAllKeys())) return new View(menu, false, current);
            var changes = new CompoundTag();
            for (String key : current.getAllKeys()) {
                var value = current.get(key);
                if (value.equals(previous.get(key))) continue;
                if (nodeSection(key)) {
                    var before = previous.getCompound(key);
                    var after = current.getCompound(key);
                    if (!before.getAllKeys().equals(after.getAllKeys())) return new View(menu, false, current);
                    var nodes = new CompoundTag();
                    for (String id : after.getAllKeys()) {
                        var oldNode = before.getCompound(id);
                        var newNode = after.getCompound(id);
                        if (oldNode.equals(newNode)) continue;
                        if (!oldNode.getAllKeys().equals(newNode.getAllKeys())) return new View(menu, false, current);
                        var fields = new CompoundTag();
                        for (String field : newNode.getAllKeys()) {
                            if (!newNode.get(field).equals(oldNode.get(field))) fields.put(field, newNode.get(field));
                        }
                        nodes.put(id, fields);
                    }
                    changes.put(key, nodes);
                } else changes.put(key, value);
            }
            return new View(menu, true, changes);
        }

        CompoundTag resolve(CompoundTag previous) {
            if (!delta) return state;
            // Copy the changed maps without mutating the previous client view.
            var merged = new CompoundTag();
            for (String key : previous.getAllKeys()) merged.put(key, previous.get(key));
            for (String key : state.getAllKeys()) {
                if (nodeSection(key)) {
                    var before = previous.getCompound(key);
                    var updated = new CompoundTag();
                    for (String id : before.getAllKeys()) updated.put(id, before.get(id));
                    var nodes = state.getCompound(key);
                    for (String id : nodes.getAllKeys()) {
                        var fields = new CompoundTag();
                        var old = before.getCompound(id);
                        for (String field : old.getAllKeys()) fields.put(field, old.get(field));
                        var fresh = nodes.getCompound(id);
                        for (String field : fresh.getAllKeys()) fields.put(field, fresh.get(field));
                        updated.put(id, fields);
                    }
                    merged.put(key, updated);
                } else merged.put(key, state.get(key));
            }
            return merged;
        }

        private static boolean nodeSection(String key) {
            return key.equals("graph_nodes") || key.equals("graph_diagnostics");
        }

        @Override public Type<View> type() { return TYPE; }
    }

    record UpgradePlan(int menu, long session, int sequence, int node, long revision,
          List<UpgradeTarget> targets) implements CustomPacketPayload {
        static final Type<UpgradePlan> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(McplMod.MOD_ID, "upgrade_plan"));
        static final StreamCodec<RegistryFriendlyByteBuf, UpgradePlan> CODEC = StreamCodec.of(
              (buf, plan) -> {
                  buf.writeVarInt(plan.menu);
                  buf.writeLong(plan.session);
                  buf.writeVarInt(plan.sequence);
                  buf.writeVarInt(plan.node);
                  buf.writeLong(plan.revision);
                  buf.writeVarInt(plan.targets.size());
                  for (UpgradeTarget target : plan.targets) {
                      buf.writeEnum(target.upgrade());
                      buf.writeVarInt(target.count());
                      buf.writeVarInt(target.level());
                  }
              }, buf -> {
                  int menu = buf.readVarInt();
                  long session = buf.readLong();
                  int sequence = buf.readVarInt();
                  int node = buf.readVarInt();
                  long revision = buf.readLong();
                  int size = buf.readVarInt();
                  if (size < 1 || size > Upgrade.values().length) throw new DecoderException("Invalid upgrade plan size");
                  var targets = new ArrayList<UpgradeTarget>(size);
                  for (int i = 0; i < size; i++) targets.add(new UpgradeTarget(buf.readEnum(Upgrade.class), buf.readVarInt(), buf.readVarInt()));
                  return new UpgradePlan(menu, session, sequence, node, revision, List.copyOf(targets));
              });
        @Override public Type<UpgradePlan> type() { return TYPE; }
    }

    public record DebugFill(int menu, long session, int sequence, long revision, LineDebugCommands.Loadout loadout) implements CustomPacketPayload {
        static final Type<DebugFill> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(McplMod.MOD_ID, "debug_fill"));
        static final StreamCodec<RegistryFriendlyByteBuf, DebugFill> CODEC = StreamCodec.of((buf, request) -> {
            buf.writeVarInt(request.menu);
            buf.writeLong(request.session);
            buf.writeVarInt(request.sequence);
            buf.writeLong(request.revision);
            var loadout = request.loadout;
            buf.writeVarInt(loadout.count());
            buf.writeVarInt(loadout.factoryTier());
            buf.writeBoolean(loadout.preferLarge());
            buf.writeVarInt(loadout.speed());
            buf.writeVarInt(loadout.energy());
            buf.writeVarInt(loadout.empoweredSpeed());
            buf.writeVarInt(loadout.empoweredEnergy());
        }, buf -> new DebugFill(buf.readVarInt(), buf.readLong(), buf.readVarInt(), buf.readLong(),
              new LineDebugCommands.Loadout(buf.readVarInt(), buf.readVarInt(), buf.readBoolean(), buf.readVarInt(), buf.readVarInt(),
                    buf.readVarInt(), buf.readVarInt())));

        @Override public Type<DebugFill> type() { return TYPE; }
    }

    public record Edit(int menu, long session, long revision, int kind, String graph, Set<Integer> forcedRemovals) implements CustomPacketPayload {
        static final Type<Edit> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(McplMod.MOD_ID, "edit"));
        static final StreamCodec<RegistryFriendlyByteBuf, Edit> CODEC = StreamCodec.of(
              (buf, edit) -> {
                  buf.writeVarInt(edit.menu);
                  buf.writeLong(edit.session);
                  buf.writeLong(edit.revision);
                  buf.writeByte(edit.kind);
                  buf.writeUtf(edit.graph, LineBlueprint.MAX_TEXT);
                  buf.writeVarInt(edit.forcedRemovals.size());
                  for (int id : edit.forcedRemovals) buf.writeVarInt(id);
              }, buf -> {
                  int menu = buf.readVarInt();
                  long session = buf.readLong();
                  long revision = buf.readLong();
                  int kind = buf.readUnsignedByte();
                  String graph = buf.readUtf(LineBlueprint.MAX_TEXT);
                  int count = buf.readVarInt();
                  if (count < 0 || count > GraphDefinition.MAX_NODES) throw new DecoderException("Invalid forced removal count");
                  var removals = new HashSet<Integer>();
                  for (int i = 0; i < count; i++) {
                      int id = buf.readVarInt();
                      if (id < 1 || id > 65_535 || !removals.add(id)) throw new DecoderException("Invalid forced removal node");
                  }
                  return new Edit(menu, session, revision, kind, graph, removals);
              });

        public Edit {
            forcedRemovals = Set.copyOf(forcedRemovals);
        }

        @Override public Type<Edit> type() { return TYPE; }
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("30");
        registrar.playToServer(Command.TYPE, Command.CODEC, (data, context) -> {
            if (context.player().containerMenu instanceof LineMenu menu && menu.containerId == data.menu()) {
                menu.command(context.player(), data);
            }
        });
        registrar.playToClient(View.TYPE, View.CODEC, (data, context) -> {
            if (context.player().containerMenu instanceof LineMenu menu && menu.containerId == data.menu()) {
                menu.acceptView(data.resolve(menu.view()));
            }
        });
        registrar.playToServer(UpgradePlan.TYPE, UpgradePlan.CODEC, (data, context) -> {
            if (context.player().containerMenu instanceof LineMenu menu && menu.containerId == data.menu()) {
                menu.applyUpgrades(context.player(), data);
            }
        });
        registrar.playToServer(DebugFill.TYPE, DebugFill.CODEC, (data, context) -> {
            if (context.player().containerMenu instanceof LineMenu menu && menu.containerId == data.menu()) {
                menu.applyDebugFill(context.player(), data);
            }
        });
        registrar.playToServer(Edit.TYPE, Edit.CODEC, (data, context) -> {
            if (context.player().containerMenu instanceof LineMenu menu && menu.containerId == data.menu()) {
                menu.applyGraph(context.player(), data);
            }
        });
    }
}
