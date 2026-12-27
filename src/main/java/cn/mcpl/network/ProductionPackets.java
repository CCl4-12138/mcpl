package cn.mcpl.network;

import cn.mcpl.McplMod;
import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.core.DeviceSlot;
import cn.mcpl.graph.GraphDefinition;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** 按需收发一次产量规划，避免把整份工序结果塞进周期性菜单快照。 */
public final class ProductionPackets {
    private ProductionPackets() {}

    /** 只传设备槽和可调升级，机器类型、功能升级和现有设备均由服务端确定。 */
    public record Choice(int node, int slot, int speed, int energy, int chemical, int stack, int extraSpeed, int extraEnergy) {
        public static Choice of(int node, Spec spec) {
            return new Choice(node, DeviceSlot.encode(spec.identity()), spec.speed(), spec.energy(), spec.chemical(),
                  spec.stack(), spec.empoweredSpeed(), spec.empoweredEnergy());
        }
    }

    /** 限制单次请求大小，使用原始目标文本和单位保留小数精度。 */
    public record Request(int menu, long session, int sequence, long revision, int outlet, String amount, String unit,
                          List<Choice> choices) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(McplMod.MOD_ID, "production_plan"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeVarInt(p.menu).writeLong(p.session);
            buf.writeVarInt(p.sequence).writeLong(p.revision);
            buf.writeVarInt(p.outlet);
            buf.writeUtf(p.amount, 18);
            buf.writeUtf(p.unit, 24);
            buf.writeVarInt(p.choices.size());
            for (var c : p.choices) {
                buf.writeVarInt(c.node);
                buf.writeVarInt(c.slot);
                buf.writeVarInt(c.speed);
                buf.writeVarInt(c.energy);
                buf.writeVarInt(c.chemical);
                buf.writeVarInt(c.stack);
                buf.writeVarInt(c.extraSpeed);
                buf.writeVarInt(c.extraEnergy);
            }
        }, buf -> {
            int menu = buf.readVarInt();
            long session = buf.readLong();
            int sequence = buf.readVarInt();
            long revision = buf.readLong();
            int outlet = buf.readVarInt();
            String amount = buf.readUtf(18), unit = buf.readUtf(24);
            int size = buf.readVarInt();
            if (size < 0 || size > GraphDefinition.MAX_NODES) throw new DecoderException("Invalid stage count");
            var choices = new ArrayList<Choice>(size);
            for (int i = 0; i < size; i++) choices.add(new Choice(buf.readVarInt(), buf.readVarInt(), buf.readVarInt(),
                  buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt()));
            return new Request(menu, session, sequence, revision, outlet, amount, unit, List.copyOf(choices));
        });

        @Override public Type<Request> type() { return TYPE; }
    }

    /** 回显菜单会话、请求序号和布局版本，过期结果不能替代后一次计算。 */
    public record Reply(int menu, long session, int sequence, long revision, CompoundTag data) implements CustomPacketPayload {
        public static final Type<Reply> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(McplMod.MOD_ID, "production_result"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Reply> CODEC = StreamCodec.of((buf, p) -> {
            buf.writeVarInt(p.menu).writeLong(p.session);
            buf.writeVarInt(p.sequence).writeLong(p.revision);
            buf.writeNbt(p.data);
        }, buf -> new Reply(buf.readVarInt(), buf.readLong(), buf.readVarInt(), buf.readLong(), buf.readNbt()));

        @Override public Type<Reply> type() { return TYPE; }
    }
}
