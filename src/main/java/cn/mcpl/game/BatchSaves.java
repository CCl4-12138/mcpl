package cn.mcpl.game;

import cn.mcpl.core.Batch;
import cn.mcpl.core.Process;
import cn.mcpl.core.Tank;
import cn.mcpl.core.Work;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

final class BatchSaves {
    private BatchSaves() {}

    static CompoundTag save(Batch batch, Tank input, Tank output) {
        return save(batch, input, null, output);
    }

    static CompoundTag save(Batch batch, Tank input, Tank second, Tank output) {
        CompoundTag data = saveState(batch);
        data.putLong("input", batch.process().inputs().get(input));
        if (second != null) data.putLong("second_input", batch.process().inputs().get(second));
        data.putLong("output", batch.process().outputs().get(output));
        return data;
    }

    static CompoundTag save(Batch batch, Map<String, Tank> tanks) {
        var data = saveState(batch);
        var inputs = new CompoundTag();
        var outputs = new CompoundTag();
        var chances = new CompoundTag();
        tanks.forEach((key, tank) -> {
            Long input = batch.process().inputs().get(tank);
            Long output = batch.process().outputs().get(tank);
            if (input != null) inputs.putLong(key, input);
            if (output != null) {
                outputs.putLong(key, output);
                var chance = batch.process().chances().get(tank);
                if (chance != null) chances.putDouble(key, chance);
            }
        });
        data.put("inputs", inputs);
        data.put("outputs", outputs);
        if (!chances.isEmpty()) data.put("chances", chances);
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

    static Batch load(CompoundTag data, Tank input, Tank output, int maximum) {
        return load(data, input, null, output, maximum);
    }

    static Batch load(CompoundTag data, Tank input, Tank second, Tank output, int maximum) {
        Process process = second == null ? Work.pair(input, data.getLong("input"), output, data.getLong("output"))
              : new Process(Map.of(input, data.getLong("input"), second, data.getLong("second_input")),
                    Map.of(output, data.getLong("output")));
        return load(data, process, maximum);
    }

    static Batch load(CompoundTag data, GraphDefinition.Node node, Map<String, Tank> tanks, int maximum) {
        var inputs = readMaterials(data.getCompound("inputs"), node, tanks, true);
        var outputs = readMaterials(data.getCompound("outputs"), node, tanks, false);
        if (inputs.size() != node.ports().stream().filter(port -> port.input() && node.portEnabled(port.id())).count()) {
            throw new IllegalArgumentException("Batch is missing inputs");
        }
        var chances = new HashMap<Tank, Double>();
        var savedChances = data.getCompound("chances");
        for (String key : savedChances.getAllKeys()) {
            var tank = tanks.get(key);
            if (tank == null || !outputs.containsKey(tank) || !savedChances.contains(key, Tag.TAG_DOUBLE)) {
                throw new IllegalArgumentException("Invalid batch probability port " + key);
            }
            chances.put(tank, savedChances.getDouble(key));
        }
        return load(data, new Process(inputs, outputs, chances), maximum);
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
        return Batch.restore(process,
              new Batch.State(participants, data.getInt("period"), data.getLong("cost"), buckets, data.getInt("cursor")));
    }
}
