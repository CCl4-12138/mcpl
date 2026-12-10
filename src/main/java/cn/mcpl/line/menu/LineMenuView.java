package cn.mcpl.line.menu;

import java.util.List;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;

/** 将控制器快照和当前菜单会话的反馈合并为同步数据。 */
final class LineMenuView {
    private LineMenuView() {}

    static CompoundTag debugReply(int sequence, List<Component> messages) {
        var reply = new CompoundTag();
        reply.putInt("sequence", sequence);
        reply.put("messages", ComponentSerialization.CODEC.listOf().encodeStart(NbtOps.INSTANCE, messages).getOrThrow());
        return reply;
    }

    /** 将会话字段写入新采集的控制器快照，不读取或修改控制器运行状态。 */
    static CompoundTag build(CompoundTag data, long session, LineMenu.Feedback feedback, String editError, CompoundTag debugReply) {
        data.putLong("session", session);
        data.putString("result", feedback.key());
        data.putString("result_node", feedback.node());
        if (feedback.detail() != null) {
            data.put("result_detail", ComponentSerialization.CODEC.encodeStart(NbtOps.INSTANCE, feedback.detail()).getOrThrow());
        }
        data.putString("graph_error", editError);
        if (!debugReply.isEmpty()) data.put("debug_reply", debugReply);
        return data;
    }
}
