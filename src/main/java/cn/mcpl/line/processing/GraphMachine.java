package cn.mcpl.line.processing;

import cn.mcpl.machine.ProcessingHost;
import cn.mcpl.core.Batch;
import cn.mcpl.core.LinePower;
import cn.mcpl.core.Process;
import cn.mcpl.core.LimitWindow;
import cn.mcpl.core.Tank;
import cn.mcpl.core.Work;
import cn.mcpl.graph.GraphDefinition.Machine;
import cn.mcpl.graph.GraphDefinition.Node;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.SolarConditions;
import cn.mcpl.line.device.DeviceBay;
import cn.mcpl.line.device.FactoryInstallers;
import cn.mcpl.line.tower.TowerRuntime;
import cn.mcpl.persistence.BatchSaves;
import cn.mcpl.storage.ChemicalDisposal;
import cn.mcpl.storage.ChemicalStore;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

/** 调度气液转换、化学加工和蒸馏等节点，协调批次推进、供电请求和设备维护。 */
public final class GraphMachine {
    private final ProcessingHost host;
    final DeviceBay devices;
    private final @Nullable TowerRuntime towerRuntime;
    final FactoryInstallers installers;
    // 只有完成扣料交付或推进在制进度才置位，零耗电加工也算实际运行。
    private int materialLimits;
    public int materialLimits() { return materialLimits; }

    private boolean advanced;
    private String reason = "machine";

    public GraphMachine(TowerRuntime.Host host, DeviceBay.Host devicesHost, Node node) {
        this.host = host;
        Type device = node.machine().device();
        devices = device == null ? null : new DeviceBay(devicesHost, device);
        towerRuntime = device == null ? new TowerRuntime(host, node.id()) : null;
        installers = device != null && device.supportsFactories() ? devices.createInstallers() : null;
    }

    public DeviceBay devices() { return devices; }

    boolean acceptsInput(Node node) {
        if (towerRuntime != null) return towerRuntime.count() != 0;
        return devices.groups().stream().anyMatch(group -> node.machine() != Machine.PUMP || GraphRecipes.eligiblePump(node, group.spec()));
    }

    boolean advanced() { return towerRuntime != null ? towerRuntime.advanced() : advanced; }

    public String reason() { return reason; }

    public @Nullable TowerRuntime towers() { return towerRuntime; }

    /** 更新节点诊断并提交本轮供电请求。太阳能活化与蒸馏的加工进度由各自的速率驱动。 */
    public void collect(Node node, Map<String, Tank> tanks, Level level, LinePower power, boolean newWorldTick) {
        advanced = false;
        materialLimits = 0;
        var operation = GraphRecipes.resolve(level, node);
        reason = !host.canRun() ? "paused" : node.waitingForMaterial() ? "input" : operation == null ? "recipe" : "ready";
        if (reason.equals("ready") && !acceptsInput(node)) {
            reason = towerRuntime != null ? "tower" : node.machine() != Machine.PUMP || devices.groups().isEmpty() ? "machine"
                  : GraphRecipes.usesMembrane(node) ? "membrane" : "filter";
        }
        if (towerRuntime != null) {
            towerRuntime.collect(node.id(), tanks.get(GraphDefinition.IN), operation, power, newWorldTick);
            if (reason.equals("ready")) {
                materialLimits = towerRuntime.materialLimits();
                if (!towerRuntime.hasWorkingTemperature()) reason = "heat";
                else if ((materialLimits & LimitWindow.INPUT) != 0) reason = "input";
                else if ((materialLimits & LimitWindow.OUTPUT) != 0) reason = "output";
            }
            return;
        }
        devices.finishMaintenance();
        if (installers != null) installers.tick();
        if (!host.canRun()) return;
        Process process = operation == null || node.machine() == Machine.PUMP ? null : process(node, operation, tanks);
        if (reason.equals("ready") && process != null) reason = processReason(process);
        var sunlight = node.machine() == GraphDefinition.Machine.ACTIVATING
              ? devices.solarRates(level) : SolarConditions.VariantRates.ZERO;
        if (node.machine() == GraphDefinition.Machine.ACTIVATING && !sunlight.hasSunlight() && reason.equals("ready")) reason = "sun";
        for (var group : devices.groups()) {
            if (devices.waitingForMaintenance(group) || installers != null && installers.holds(group)) continue;
            switch (node.machine().model()) {
                case PUMP -> queuePump(node, group, operation, tanks, power);
                case SOLAR -> runActivation(group, process, sunlight.rate(group.spec().large()));
                case IMMEDIATE -> {
                    if (process != null) queueImmediate(node, group, process, operation.energyMultiplier(), power);
                }
                case TIMED, RECIPE_TIMED -> queueTimed(node, group, process, operation, tanks, power);
                case ITEM, TOWER -> throw new IllegalStateException("Unexpected processor " + node.machine());
            }
        }
    }

    private void queuePump(Node node, DeviceBay.Group group, GraphRecipes.Operation operation, Map<String, Tank> tanks, LinePower power) {
        if (GraphRecipes.isHeavyWaterPump(node) && tanks.get(GraphDefinition.IN).amount() == 0) {
            if (reason.equals("ready")) {
                materialLimits |= LimitWindow.INPUT;
                reason = "input";
            }
            return;
        }
        if (group.batch() != null) {
            queueProgress(node, group, null, group.batch().period(), 1, 0, power);
            return;
        }
        if (operation == null || !GraphRecipes.eligiblePump(node, group.spec())) return;
        var yield = GraphRecipes.pumpYield(node, operation, group.spec());
        if (yield == null) return;
        Process process = process(node, yield, tanks);
        if (reason.equals("ready")) reason = processReason(process);
        var work = MachineWork.of(node.machine(), group.spec(), yield);
        queueProgress(node, group, process, work.period(), work.operationsPerChannel(), 0, power);
    }

    private void queueTimed(Node node, DeviceBay.Group group, Process process, GraphRecipes.Operation operation, Map<String, Tank> tanks,
          LinePower power) {
        var spec = group.spec();
        if (group.batch() != null) {
            queueProgress(node, group, process, group.batch().period(), 1, 0, power);
            return;
        }
        if (process == null) return;
        var work = MachineWork.of(node.machine(), spec, operation);
        if (operation.perTickChemical()) {
            // 开工时按加工周期预扣试剂总量，后续 tick 只推进这批已扣过料的作业。
            var inputs = new HashMap<>(process.inputs());
            var reagent = tanks.get(GraphRecipes.SECOND_IN);
            try {
                inputs.computeIfPresent(reagent, (tank, amount) -> work.inputUnits(node.machine(), spec, operation, GraphRecipes.SECOND_IN, amount));
            } catch (ArithmeticException error) {
                reason = "recipe";
                return;
            }
            process = new Process(inputs, process.outputs());
            if (reason.equals("ready")) reason = processReason(process);
        }
        queueProgress(node, group, process, work.period(), work.operationsPerChannel(), operation.extraEnergy(), power);
    }

    private void queueProgress(Node node, DeviceBay.Group group, Process process, int period, long operations, long recipeEnergy, LinePower power) {
        var batch = group.batch();
        if (batch == null && process == null) return;
        long cost;
        try {
            cost = batch == null ? MekDevices.stepCost(node.machine().device(), group.spec(), recipeEnergy) : batch.stepCost();
        } catch (ArithmeticException error) {
            reason = "power";
            return;
        }
        int ticks = batch == null ? period : batch.period();
        // 新批次先按装机、原料和产物空间算上限，旧批次只申请推进剩余操作所需的电力。
        int maximum = batch == null ? (int) process.limit(Math.min(Integer.MAX_VALUE, group.theoreticalOperations(operations)))
              : batch.remaining();
        if (maximum > 0 && cost > host.battery().stored()) reason = "power";
        // 两种泵单次出水量不同，比较每 mB 耗电。其他设备组共用同一配方，按每份比较即可。
        long output = node.machine() == Machine.PUMP
              ? (batch == null ? process : batch.process()).outputs().values().iterator().next() : 1;
        if (batch == null && ticks == 1) {
            power.request(node.id(), group.id(), cost, maximum, 1, output, false,
                  () -> (int) process.limit(maximum), grant -> execute(group, process, grant, cost));
            return;
        }
        power.request(node.id(), group.id(), cost, maximum, ticks, output, batch != null,
              () -> batch == null ? (int) process.limit(maximum) : maximum, grant -> {
            if (group.batch() == null) {
                // 等待供电期间其他组可能已动过库存，开工前再计算能预留多少份。
                int admitted = (int) process.limit(maximum);
                if (admitted == 0) return;
                group.setBatch(Batch.start(process, admitted, ticks, cost));
            }
            int steps = Math.min(grant, group.batch().remaining());
            if (host.battery().spend(Math.multiplyExact(cost, steps))) advance(group, steps, ticks);
        });
    }

    private void queueImmediate(Node node, DeviceBay.Group group, Process process, long multiplier, LinePower power) {
        Type type = node.machine().device();
        long expense;
        try {
            expense = MekDevices.immediateCost(type, group.spec(), multiplier);
        } catch (ArithmeticException error) {
            reason = "power";
            return;
        }
        var work = MachineWork.of(node.machine(), group.spec(), null);
        int maximum = (int) process.limit(Math.min(Integer.MAX_VALUE, group.theoreticalOperations(work.operationsPerChannel())));
        if (maximum > 0 && expense > host.battery().stored()) reason = "power";
        power.request(node.id(), group.id(), expense, maximum, 1, 1, false,
                  () -> (int) process.limit(maximum), grant -> execute(group, process, grant, expense));
    }

    private void runActivation(DeviceBay.Group group, Process process, double rate) {
        if (!Double.isFinite(rate) || rate <= 0) return;
        if (group.batch() != null) {
            advance(group, group.batch().remaining(), Work.ticks(rate));
        } else if (process != null) {
            var work = MachineWork.of(Machine.ACTIVATING, group.spec(), null);
            long lanes = group.theoreticalOperations(work.operationsPerChannel());
            if (rate >= 1) execute(group, process, Work.scaleOperations((long) rate, lanes), 0);
            else {
                int count = (int) process.limit(Math.min(Integer.MAX_VALUE, lanes));
                if (count == 0) return;
                int period = Work.ticks(rate);
                group.setBatch(Batch.start(process, count, period, 0));
                advance(group, count, period);
            }
        }
    }

    private void advance(DeviceBay.Group group, int steps, int period) {
        advanced = true;
        group.recordWork(group.batch().advance(steps, period), steps * group.batch().stepCost());
        if (group.batch().finished()) group.setBatch(null);
        host.setChanged();
    }

    private void execute(DeviceBay.Group group, Process process, long grant, long cost) {
        // 即时加工按执行时的库存收紧配额，一次性结算实际产量和电量。
        long count = process.limit(grant);
        if (count > 0 && process.execute(count, Math.multiplyExact(count, cost), host.battery())) {
            group.recordWork(count, count * cost);
            advanced = true;
            host.setChanged();
        }
    }

    private String processReason(Process process) {
        // 两侧同时受限时分别计数，主状态仍沿用缺料优先的顺序。
        for (var entry : process.inputs().entrySet()) {
            if (entry.getKey().amount() < entry.getValue()) materialLimits |= LimitWindow.INPUT;
        }
        for (var entry : process.outputs().entrySet()) {
            if (entry.getKey().space() < entry.getValue()) materialLimits |= LimitWindow.OUTPUT;
        }
        if ((materialLimits & LimitWindow.INPUT) != 0) return "input";
        if ((materialLimits & LimitWindow.OUTPUT) != 0) return "output";
        return "ready";
    }

    private static Process process(Node node, GraphRecipes.Operation operation, Map<String, Tank> tanks) {
        var inputs = new HashMap<Tank, Long>();
        var outputs = new HashMap<Tank, Long>();
        operation.inputs().forEach((key, amount) -> inputs.put(tanks.get(key), amount));
        operation.outputs().forEach((key, amount) -> {
            Tank output = tanks.get(key);
            if (!node.port(key).discard() || output instanceof ChemicalStore store
                  && !ChemicalDisposal.canDiscard(store.stack(amount))) {
                outputs.put(output, amount);
            }
        });
        return new Process(inputs, outputs);
    }

    public void finish(Level level) {
        if (towerRuntime != null) towerRuntime.finish(level);
    }

    public CompoundTag save(Map<String, Tank> tanks) {
        if (towerRuntime != null) return towerRuntime.save();
        var state = new CompoundTag();
        state.put("devices", devices.save());
        if (installers != null) state.put("installers", installers.save());
        ListTag batches = new ListTag();
        for (var group : devices.groups()) {
            if (group.batch() == null) continue;
            var batch = BatchSaves.save(group.batch(), tanks);
            batch.putInt("group", group.id());
            batches.add(batch);
        }
        state.put("batches", batches);
        return state;
    }

    public void spillChemicals(CompoundTag state, java.util.function.DoubleConsumer release) {
        if (devices == null) return;
        state.getList("batches", Tag.TAG_COMPOUND).removeIf(raw -> {
            var group = devices.group(((CompoundTag) raw).getInt("group"));
            double magnitude = ChemicalDisposal.heldRadiation(group.batch());
            if (magnitude <= 0) return false;
            release.accept(magnitude);
            return true;
        });
    }

    public void load(Node node, Map<String, Tank> tanks, CompoundTag state) {
        if (towerRuntime != null) {
            towerRuntime.load(state);
            return;
        }
        devices.load(state.getCompound("devices"));
        for (Tag raw : state.getList("batches", Tag.TAG_COMPOUND)) {
            var entry = (CompoundTag) raw;
            var group = devices.group(entry.getInt("group"));
            if (group == null || group.batch() != null) throw new IllegalArgumentException("Invalid graph batch group");
            int lanes = group.operationsFor(group.count());
            group.setBatch(BatchSaves.load(entry, node, tanks, lanes));
        }
        var savedInstallers = state.getCompound("installers");
        if (installers != null) installers.load(savedInstallers);
        else if (savedInstallers.getInt("stock") > 0) throw new IllegalArgumentException("Unavailable factory installers");
    }
}
