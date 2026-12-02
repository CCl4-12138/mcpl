package cn.mcpl.game;

import cn.mcpl.McplMod;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

public final class LinePackets {
    private LinePackets() {}

    public record Command(int menu, long session, int sequence, int action, int target, int amount, int options, long revision) implements CustomPacketPayload {
        static final Type<Command> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(McplMod.MOD_ID, "command"));
        static final StreamCodec<RegistryFriendlyByteBuf, Command> CODEC = StreamCodec.of(
              (buf, data) -> {
                  buf.writeVarInt(data.menu);
                  buf.writeLong(data.session);
                  buf.writeVarInt(data.sequence);
                  buf.writeVarInt(data.action);
                  buf.writeVarInt(data.target);
                  buf.writeVarInt(data.amount);
                  buf.writeVarInt(data.options);
                  buf.writeLong(data.revision);
              }, buf -> new Command(buf.readVarInt(), buf.readLong(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readLong()));
        @Override public Type<Command> type() { return TYPE; }
    }

    public record View(int menu, CompoundTag state) implements CustomPacketPayload {
        static final Type<View> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(McplMod.MOD_ID, "view"));
        static final StreamCodec<RegistryFriendlyByteBuf, View> CODEC = StreamCodec.of(
              (buf, data) -> { buf.writeVarInt(data.menu); buf.writeNbt(data.state); },
              buf -> new View(buf.readVarInt(), buf.readNbt()));
        @Override public Type<View> type() { return TYPE; }
    }

    public record Edit(int menu, long session, long revision, int kind, String graph) implements CustomPacketPayload {
        static final Type<Edit> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(McplMod.MOD_ID, "edit"));
        static final StreamCodec<RegistryFriendlyByteBuf, Edit> CODEC = StreamCodec.of(
              (buf, edit) -> {
                  buf.writeVarInt(edit.menu);
                  buf.writeLong(edit.session);
                  buf.writeLong(edit.revision);
                  buf.writeByte(edit.kind);
                  buf.writeUtf(edit.graph, LineBlueprint.MAX_TEXT);
              }, buf -> new Edit(buf.readVarInt(), buf.readLong(), buf.readLong(), buf.readUnsignedByte(), buf.readUtf(LineBlueprint.MAX_TEXT)));
        @Override public Type<Edit> type() { return TYPE; }
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("17");
        registrar.playToServer(Command.TYPE, Command.CODEC, (data, context) -> {
            if (context.player().containerMenu instanceof LineMenu menu && menu.containerId == data.menu()) {
                menu.command(context.player(), data);
            }
        });
        registrar.playToClient(View.TYPE, View.CODEC, (data, context) -> {
            if (context.player().containerMenu instanceof LineMenu menu && menu.containerId == data.menu()) {
                menu.acceptView(data.state());
            }
        });
        registrar.playToServer(Edit.TYPE, Edit.CODEC, (data, context) -> {
            if (context.player().containerMenu instanceof LineMenu menu && menu.containerId == data.menu()) {
                menu.applyGraph(context.player(), data);
            }
        });
    }
}
