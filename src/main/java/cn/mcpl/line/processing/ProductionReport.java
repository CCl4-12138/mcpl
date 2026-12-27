package cn.mcpl.line.processing;

import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.core.DeviceSlot;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.network.ProductionPackets;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.level.Level;

/** 在当前服务端运行图上校验候选并生成只读报告。结果仅含显示所需的编号与数值。 */
public final class ProductionReport {
    private ProductionReport() {}

    public static CompoundTag error(String reason, int node) {
        var data = new CompoundTag();
        data.putString("error", reason);
        data.putInt("node", node);
        return data;
    }

    public static CompoundTag calculate(Level level, GraphDefinition graph, Map<Integer, NodeState> nodes,
                                        ProductionPackets.Request request, int slots) {
        var end = nodes.get(request.outlet());
        if (end == null || end.definition().kind() != GraphDefinition.Kind.OUTPUT) return error("invalid_outlet", request.outlet());
        var unit = ProductionSettings.Unit.choices(end.definition().externalPort().material().medium()).stream()
              .filter(u -> u.name().equals(request.unit())).findFirst().orElse(null);
        if (unit == null || unit.perTick(request.amount()) == null) return error("invalid_target", request.outlet());
        var specs = new HashMap<Integer, Spec>();
        for (var choice : request.choices()) {
            int id = choice.node();
            var state = nodes.get(id);
            var model = DeviceSlot.decode(choice.slot());
            if (state == null || state.definition().external() || state.definition().machine().device() == null
                  || model == null || specs.containsKey(id)) return error("invalid_device", id);
            var node = state.definition();
            var type = node.machine().device();
            try {
                var spec = new Spec(type.key(), choice.speed(), choice.energy(), GraphRecipes.isHeavyWaterPump(node),
                      false, model, choice.chemical(), choice.stack(), GraphRecipes.usesMembrane(node),
                      choice.extraSpeed(), choice.extraEnergy());
                if (!NodeProductionPlan.validCandidate(type, spec)) return error("invalid_device", id);
                specs.put(id, spec);
            } catch (IllegalArgumentException invalid) {
                return error("invalid_device", id);
            }
        }
        var goal = unit.exact(request.amount());
        var result = GraphProductionPlan.estimate(level, graph, nodes, request.outlet(), goal, specs, slots);
        if (result instanceof GraphProductionPlan.Blocked blocked) {
            var data = error(blocked.reason().name().toLowerCase(java.util.Locale.ROOT), blocked.node());
            data.putString("port", blocked.port());
            return data;
        }
        var estimate = (GraphProductionPlan.Estimate) result;
        var data = new CompoundTag();
        data.putInt("outlet", request.outlet());
        data.putString("target", goal.decimal().toPlainString());
        data.putString("current", estimate.currentCapacity().toPlainString());
        data.putString("projected", estimate.projectedCapacity().toPlainString());
        data.putString("shortfall", estimate.shortfall().toPlainString());
        data.putLong("current_power", estimate.currentPower());
        data.putLong("power", estimate.projectedPower());
        estimate.targetPower().ifPresent(value -> data.putString("average", value.toPlainString()));
        data.putInt("used", estimate.usedSlots());
        data.putInt("available", slots);
        var stages = new ListTag();
        for (var stage : estimate.stages()) {
            var row = new CompoundTag();
            var equipment = stage.equipment();
            row.putInt("node", stage.node());
            row.putInt("slot", DeviceSlot.encode(stage.candidate().identity()));
            row.putInt("existing", nodes.get(stage.node()).devices().count());
            row.putInt("additional", equipment.additional());
            row.putString("required", equipment.required().toString());
            row.putLong("power", equipment.projected().power());
            // 选择实际参与下游供料的一个产物，同一端口对照目标产量和当前规划的满载能力。
            String port = stage.outputs().keySet().stream()
                  .filter(key -> stage.outputs().get(key).compareTo(stage.surplus().getOrDefault(key, BigDecimal.ZERO)) > 0)
                  .sorted().findFirst().orElseThrow();
            row.putString("port", port);
            row.putString("target", stage.outputs().get(port).toPlainString());
            row.putString("capacity", equipment.projected().outputs().getOrDefault(port, BigDecimal.ZERO).toPlainString());
            stages.add(row);
        }
        data.put("stages", stages);
        // 目标未达标时仍保留原目标的配方需求，不能误标为实际物流。
        var materials = new ListTag();
        append(materials, estimate.inputs());
        append(materials, estimate.exports());
        data.put("materials", materials);
        return data;
    }

    private static void append(ListTag rows, Map<Integer, BigDecimal> amounts) {
        amounts.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            var row = new CompoundTag();
            row.putInt("node", entry.getKey());
            row.putString("rate", entry.getValue().toPlainString());
            rows.add(row);
        });
    }
}
