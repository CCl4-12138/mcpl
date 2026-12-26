package cn.mcpl.line.processing;

import cn.mcpl.graph.GraphDefinition.Link;
import cn.mcpl.graph.GraphDefinition.ProcessingModel;
import cn.mcpl.line.processing.GraphProductionPlan.Estimate;
import cn.mcpl.line.processing.GraphProductionPlan.Stage;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.world.level.Level;

/** 估算联产余料经单路即时转换后，末端计时机为接住一次集中出料需要的最少追加台数。 */
final class BatchReserve {
    private BatchReserve() {}

    static Map<Integer, Integer> minimum(Level level, Map<Integer, NodeState> nodes, Estimate plan) {
        var minimum = new HashMap<Integer, Integer>();
        var stages = new HashMap<Integer, Stage>();
        for (var stage : plan.stages()) stages.put(stage.node(), stage);
        for (var source : plan.stages()) {
            for (var port : source.surplus().keySet()) {
                var first = onlyConsumer(plan, stages, source.node(), port);
                if (first == null) continue;
                var converter = stages.get(first.to());
                if (converter.inputs().size() != 1 || converter.outputs().size() != 1
                      || nodes.get(first.to()).definition().machine().model() != ProcessingModel.IMMEDIATE) continue;
                var output = converter.outputs().keySet().iterator().next();
                var last = onlyConsumer(plan, stages, converter.node(), output);
                if (last == null) continue;
                var sink = stages.get(last.to());
                // 混装的各组未必同刻出料，多源也未必同刻到达，不把它们假设成一个同步批次。
                if (!uniform(nodes, source) || !uniform(nodes, converter) || !uniform(nodes, sink)
                      || plan.flows().keySet().stream().anyMatch(edge -> !edge.equals(last)
                      && edge.to() == last.to() && edge.toPort().equals(last.toPort()))) continue;
                var upstream = nodes.get(source.node());
                var downstream = nodes.get(sink.node());
                var from = NodeProductionPlan.recipe(level, upstream);
                var via = NodeProductionPlan.recipe(level, nodes.get(first.to()));
                var to = NodeProductionPlan.recipe(level, downstream);
                var producer = MachineWork.of(upstream.definition().machine(), source.candidate(), from);
                var consumer = MachineWork.of(downstream.definition().machine(), sink.candidate(), to);
                if (producer.period() <= 1 || consumer.period() <= producer.period()) continue;
                // 即时转换机在下次出料前能处理整批时，平均速率已足够。否则按物流的一批备料规则回算。
                var pulse = batch(source, producer, from.outputs().get(port))
                      .multiply(BigInteger.valueOf(upstream.devices().count() + source.equipment().additional()));
                var throughput = converter.equipment().projected().inputs().get(first.toPort()).toBigIntegerExact();
                if (throughput.multiply(BigInteger.valueOf(producer.period())).compareTo(pulse) >= 0) continue;
                var converted = ceil(pulse, BigInteger.valueOf(via.inputs().get(first.toPort())))
                      .multiply(BigInteger.valueOf(via.outputs().get(output)));
                long charge = consumer.inputUnits(downstream.definition().machine(), sink.candidate(), to,
                      last.toPort(), to.inputs().get(last.toPort()));
                var needed = ceil(converted, batch(sink, consumer, charge))
                      .subtract(BigInteger.valueOf(downstream.devices().count())).min(BigInteger.valueOf(Integer.MAX_VALUE));
                if (needed.signum() > 0) minimum.merge(sink.node(), needed.intValueExact(), Math::max);
            }
        }
        return minimum;
    }

    private static BigInteger batch(Stage stage, MachineWork work, long units) {
        return BigInteger.valueOf(work.operationsPerChannel()).multiply(BigInteger.valueOf(stage.candidate().identity().channels()))
              .multiply(BigInteger.valueOf(units));
    }

    private static BigInteger ceil(BigInteger amount, BigInteger units) {
        return amount.subtract(BigInteger.ONE).divide(units).add(BigInteger.ONE);
    }

    private static boolean uniform(Map<Integer, NodeState> nodes, Stage stage) {
        return nodes.get(stage.node()).devices().groups().stream().allMatch(g -> g.spec().equals(stage.candidate()));
    }

    private static Link onlyConsumer(Estimate plan, Map<Integer, Stage> stages, int source, String port) {
        Link found = null;
        for (var link : plan.flows().keySet()) {
            if (link.from() != source || !link.fromPort().equals(port) || !stages.containsKey(link.to())) continue;
            if (found != null) return null;
            found = link;
        }
        return found;
    }
}
