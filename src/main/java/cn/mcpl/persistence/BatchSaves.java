package cn.mcpl.persistence;

import cn.mcpl.core.Batch;
import cn.mcpl.core.Process;
import cn.mcpl.core.Tank;
import cn.mcpl.core.Work;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphRecipes;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

/** 保存批次开工时的用料、产量、耗电和进度，并将存档中的物料端口重新绑定到当前的库存。 */
public final class BatchSaves {
    private BatchSaves() {}

    public static CompoundTag save(Batch batch, Tank input, Tank output) {
        return save(batch, input, null, output);
    }

    public static CompoundTag save(Batch batch, Tank input, Tank second, Tank output) {
        CompoundTag data = saveState(batch);
        data.putLong("input", batch.process().inputs().get(input));
        if (second != null) data.putLong("second_input", batch.process().inputs().get(second));
        data.putLong("output", batch.process().outputs().get(output));
        return data;
    }

    public static CompoundTag save(Batch batch, Map<String, Tank> tanks) {
        var data = saveState(batch);
        var inputs = new CompoundTag();
        var outputs = new CompoundTag();
        tanks.forEach((key, tank) -> {
            Long input = batch.process().inputs().get(tank);
            Long output = batch.process().outputs().get(tank);
            if (input != null) inputs.putLong(key, input);
            if (output != null) outputs.putLong(key, output);
        });
        data.put("inputs", inputs);
        data.put("outputs", outputs);
        return data;
    }

    private static CompoundTag saveState(Batch batch) {
        Batch.State state = batch.state();
        CompoundTag data = new CompoundTag();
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

    public static Batch load(CompoundTag data, Tank input, Tank output, int maximum) {
        return load(data, input, null, output, maximum);
    }

    public static Batch load(CompoundTag data, Tank input, Tank second, Tank output, int maximum) {
        Process process = second == null ? Work.pair(input, data.getLong("input"), output, data.getLong("output"))
              : new Process(Map.of(input, data.getLong("input"), second, data.getLong("second_input")),
                    Map.of(output, data.getLong("output")));
        return load(data, process, maximum);
    }

    public static Batch load(CompoundTag data, GraphDefinition.Node node, Map<String, Tank> tanks, int maximum) {
        var inputs = readMaterials(data.getCompound("inputs"), node, tanks, true);
        var outputs = readMaterials(data.getCompound("outputs"), node, tanks, false);
        // 重水泵只检查水是否存在。它的在制批次可以没有预扣的原料。
        if (!(GraphRecipes.isHeavyWaterPump(node) && inputs.isEmpty())
              && inputs.size() != node.ports().stream().filter(port -> port.input() && node.portEnabled(port.id())).count()) {
            throw new IllegalArgumentException("Batch is missing inputs");
        }
        return load(data, new Process(inputs, outputs), maximum);
    }

    private static Map<Tank, Long> readMaterials(CompoundTag data, GraphDefinition.Node node, Map<String, Tank> tanks, boolean input) {
        var materials = new HashMap<Tank, Long>();
        for (String key : data.getAllKeys()) {
            var port = node.port(key);
            if (port == null || !node.portEnabled(key) || port.input() != input || !data.contains(key, Tag.TAG_LONG)) {
                throw new IllegalArgumentException("Invalid batch material port " + key);
            }
            materials.put(tanks.get(key), data.getLong(key));
        }
        return materials;
    }

    private static Batch load(CompoundTag data, Process process, int maximum) {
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
        // 库存中的原料已经在开工时扣除，恢复批次只重建未完工产物的空间预留。
        return Batch.restore(process,
              new Batch.State(participants, data.getInt("period"), data.getLong("cost"), buckets, data.getInt("cursor")));
    }
}
