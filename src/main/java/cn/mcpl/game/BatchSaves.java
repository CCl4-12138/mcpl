package cn.mcpl.game;

import cn.mcpl.core.Batch;
import cn.mcpl.core.Tank;
import cn.mcpl.core.Work;
import java.util.HashMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

final class BatchSaves {
    private BatchSaves() {}

    static CompoundTag save(Batch batch, Tank input, Tank output) {
        Batch.State state = batch.state();
        CompoundTag data = new CompoundTag();
        data.putLong("input", batch.process().inputs().get(input));
        data.putLong("output", batch.process().outputs().get(output));
        data.putInt("participants", state.participants());
        data.putInt("period", state.period());
        data.putLong("cost", state.stepCost());
        data.putInt("cursor", state.cursor());
        ListTag buckets = new ListTag();
        state.buckets().forEach((progress, amount) -> {
            CompoundTag entry = new CompoundTag();
            entry.putInt("progress", progress);
            entry.putInt("count", amount);
            buckets.add(entry);
        });
        data.put("progress", buckets);
        return data;
    }

    static Batch load(CompoundTag data, Tank input, Tank output, int maximum) {
        int participants = data.getInt("participants");
        ListTag entries = data.getList("progress", Tag.TAG_COMPOUND);
        if (participants <= 0 || participants > maximum || entries.size() > participants) {
            throw new IllegalArgumentException("Invalid batch participation");
        }
        var buckets = new HashMap<Integer, Integer>();
        for (Tag value : entries) {
            CompoundTag entry = (CompoundTag) value;
            if (buckets.putIfAbsent(entry.getInt("progress"), entry.getInt("count")) != null) {
                throw new IllegalArgumentException("Duplicate progress bucket");
            }
        }
        return Batch.restore(Work.pair(input, data.getLong("input"), output, data.getLong("output")),
              new Batch.State(participants, data.getInt("period"), data.getLong("cost"), buckets, data.getInt("cursor")));
    }
}
