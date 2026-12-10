package cn.mcpl.line;

import cn.mcpl.core.Batch;
import cn.mcpl.core.LinePower;
import cn.mcpl.core.Process;
import cn.mcpl.core.Tank;
import cn.mcpl.core.Work;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDefinition.Machine;
import cn.mcpl.graph.GraphDefinition.Node;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.integration.mekanism.SolarConditions;
import cn.mcpl.persistence.BatchSaves;
import cn.mcpl.storage.ChemicalDisposal;
import cn.mcpl.storage.ChemicalStore;
import java.util.HashMap;
import java.util.Map;
import mekanism.common.tile.machine.TileEntityChemicalDissolutionChamber;
import mekanism.common.tile.machine.TileEntityChemicalOxidizer;
import mekanism.common.tile.machine.TileEntityCombiner;
import mekanism.common.tile.machine.TileEntityMetallurgicInfuser;
import mekanism.common.tile.machine.TileEntityPrecisionSawmill;
import mekanism.common.tile.machine.TileEntityPaintingMachine;
import mekanism.common.tile.machine.TileEntityPigmentExtractor;
import mekanism.common.tile.machine.TileEntityChemicalCrystallizer;
import mekanism.common.tile.prefab.TileEntityAdvancedElectricMachine;
import mekanism.common.util.ChemicalUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

/** 调度气液转换、化学加工和蒸馏等节点，协调批次推进、供电请求和设备维护。 */
final class GraphMachine {
    private final LineBlockEntity host;
    final DeviceBay devices;
    private final @Nullable TowerRuntime towerRuntime;
    final FactoryInstallers installers;
    private String reason = "machine";

    GraphMachine(LineBlockEntity host, Node node) {
        this.host = host;
        Type device = node.machine().device();
        devices = device == null ? null : new DeviceBay(host, device);
        towerRuntime = device == null ? new TowerRuntime(host, node.id()) : null;
        installers = device != null && device.supportsFactories() ? new FactoryInstallers(host, devices, device) : null;
    }

    boolean acceptsInput(Node node) {
        if (towerRuntime != null) return !towerRuntime.bay().towers.isEmpty();
        return devices.groups().stream().anyMatch(group -> node.machine() != Machine.PUMP || GraphRecipes.eligiblePump(node, group.spec()));
    }

    String reason() { return reason; }

    @Nullable TowerBay towerBay() { return towerRuntime == null ? null : towerRuntime.bay(); }

    void collect(Node node, Map<String, Tank> tanks, Level level, LinePower power) {
        var operation = GraphRecipes.resolve(level, node);
        reason = !host.canRun() ? "paused" : node.waitingForMaterial() ? "input" : operation == null ? "recipe" : "ready";
        if (reason.equals("ready") && !acceptsInput(node)) {
            reason = towerRuntime != null ? "tower" : node.machine() != Machine.PUMP ? "machine"
                  : GraphRecipes.usesMembrane(node) ? "membrane" : "filter";
        }
        if (towerRuntime != null) {
            towerRuntime.collect(node.id(), (TowerInputs) tanks.get(GraphDefinition.IN), operation, power);
            if (reason.equals("ready") && !towerRuntime.hasWorkingTemperature()) reason = "heat";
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
            switch (node.machine()) {
                case PUMP -> queuePump(node, group, operation, tanks, power);
                case ACTIVATING -> runActivation(group, process, sunlight.rate(group.spec().large()));
                case SEPARATING, ROTARY, INFUSING, CENTRIFUGING, WASHING, PIGMENT_MIXING -> {
                    if (process != null) queueImmediate(node, group, process, operation.energyMultiplier(), power);
                }
                case OXIDIZING, DISSOLVING, REACTING, PURIFYING, INJECTING, COMPRESSING, METALLURGIC_INFUSING, COMBINING, SAWING, CRYSTALLIZING, PIGMENT_EXTRACTING, PAINTING, NUCLEOSYNTHESIZING
                      -> queueTimed(node, group, process, operation, tanks, power);
                default -> { }
            }
        }
    }

    private void queuePump(Node node, DeviceBay.Group group, GraphRecipes.Operation operation, Map<String, Tank> tanks, LinePower power) {
        if (GraphRecipes.isHeavyWaterPump(node) && tanks.get(GraphDefinition.IN).amount() == 0) {
            if (reason.equals("ready")) reason = "input";
            return;
        }
        if (group.batch != null) {
            queueProgress(node, group, null, group.batch.period(), 1, 0, power);
            return;
        }
        if (operation == null || !GraphRecipes.eligiblePump(node, group.spec())) return;
        var yield = GraphRecipes.pumpYield(node, operation, group.spec());
        if (yield == null) return;
        Process process = process(node, yield, tanks);
        if (reason.equals("ready")) reason = processReason(process);
        queueProgress(node, group, process, MekDevices.pumpPeriod(group.spec()), MekDevices.pumpOperations(group.spec()), 0, power);
    }

    private void queueTimed(Node node, DeviceBay.Group group, Process process, GraphRecipes.Operation operation, Map<String, Tank> tanks,
          LinePower power) {
        var spec = group.spec();
        if (group.batch != null) {
            queueProgress(node, group, process, group.batch.period(), 1, 0, power);
            return;
        }
        if (process == null) return;
        int base = basePeriod(node.machine(), operation);
        int period = MekDevices.progressPeriod(spec, base);
        if (operation.perTickChemical()) {
            var inputs = new HashMap<>(process.inputs());
            var reagent = tanks.get(GraphRecipes.SECOND_IN);
            try {
                inputs.computeIfPresent(reagent, (tank, amount) -> MekDevices.chemicalCharge(node.machine().device(), spec, amount, period, base));
            } catch (ArithmeticException error) {
                reason = "recipe";
                return;
            }
            process = new Process(inputs, process.outputs());
            if (reason.equals("ready")) reason = processReason(process);
        }
        queueProgress(node, group, process, period, MekDevices.progressOperations(spec, base), operation.extraEnergy(), power);
    }

    static int basePeriod(Machine machine, GraphRecipes.Operation operation) {
        return switch (machine) {
            case OXIDIZING -> TileEntityChemicalOxidizer.BASE_TICKS_REQUIRED;
            case DISSOLVING -> TileEntityChemicalDissolutionChamber.BASE_TICKS_REQUIRED;
            case PURIFYING, INJECTING, COMPRESSING -> TileEntityAdvancedElectricMachine.BASE_TICKS_REQUIRED;
            case METALLURGIC_INFUSING -> TileEntityMetallurgicInfuser.BASE_TICKS_REQUIRED;
            case COMBINING -> TileEntityCombiner.BASE_TICKS_REQUIRED;
            case SAWING -> TileEntityPrecisionSawmill.BASE_TICKS_REQUIRED;
            case PIGMENT_EXTRACTING -> TileEntityPigmentExtractor.BASE_TICKS_REQUIRED;
            case PAINTING -> TileEntityPaintingMachine.BASE_TICKS_REQUIRED;
            case CRYSTALLIZING -> TileEntityChemicalCrystallizer.BASE_TICKS_REQUIRED;
            default -> operation.duration();
        };
    }

    private void queueProgress(Node node, DeviceBay.Group group, Process process, int period, long operations, long recipeEnergy, LinePower power) {
        var batch = group.batch;
        if (batch == null && process == null) return;
        long cost;
        try {
            cost = batch == null ? MekDevices.stepCost(node.machine().device(), group.spec(), recipeEnergy) : batch.stepCost();
        } catch (ArithmeticException error) {
            reason = "power";
            return;
        }
        int ticks = batch == null ? period : batch.period();
        int maximum = batch == null ? (int) process.limit(Math.min(Integer.MAX_VALUE, group.theoreticalOperations(operations)))
              : batch.remaining();
        if (maximum > 0 && cost > host.battery.stored()) reason = "power";
        if (batch == null && ticks == 1) {
            power.request(node.id(), group.id(), cost, maximum, grant -> execute(process, grant, cost));
            return;
        }
        power.request(node.id(), group.id(), cost, maximum, grant -> {
            if (group.batch == null) {
                int admitted = (int) process.limit(maximum);
                if (admitted == 0) return;
                group.batch = Batch.start(process, admitted, ticks, cost);
            }
            int steps = Math.min(grant, group.batch.remaining());
            if (host.battery.spend(Math.multiplyExact(cost, steps))) advance(group, steps, ticks);
        });
    }

    private void queueImmediate(Node node, DeviceBay.Group group, Process process, long multiplier, LinePower power) {
        Type type = node.machine().device();
        long expense;
        try {
            expense = type == Type.SEPARATOR ? MekDevices.separatorStepCost(group.spec(),
                  Math.multiplyExact(Math.multiplyExact(2L, ChemicalUtil.hydrogenEnergyDensity()), multiplier))
                  : MekDevices.stepCost(type, group.spec());
        } catch (ArithmeticException error) {
            reason = "power";
            return;
        }
        int maximum = (int) process.limit(Math.min(Integer.MAX_VALUE, immediateOperations(group)));
        if (maximum > 0 && expense > host.battery.stored()) reason = "power";
        power.request(node.id(), group.id(), expense, maximum, grant -> execute(process, grant, expense));
    }

    static long immediateOperations(DeviceBay.Group group) {
        return group.theoreticalOperations(MekDevices.immediateOperations(group.spec()));
    }

    private void runActivation(DeviceBay.Group group, Process process, double rate) {
        if (!Double.isFinite(rate) || rate <= 0) return;
        if (group.batch != null) {
            advance(group, group.batch.remaining(), Work.ticks(rate));
        } else if (process != null) {
            long lanes = group.theoreticalOperations(MekDevices.solarParallelism(group.spec()));
            if (rate >= 1) execute(process, Work.scaleOperations((long) rate, lanes), 0);
            else {
                int count = (int) process.limit(Math.min(Integer.MAX_VALUE, lanes));
                if (count == 0) return;
                int period = Work.ticks(rate);
                group.batch = Batch.start(process, count, period, 0);
                advance(group, count, period);
            }
        }
    }

    private void advance(DeviceBay.Group group, int steps, int period) {
        group.batch.advance(steps, period);
        if (group.batch.finished()) group.batch = null;
        host.setChanged();
    }

    private void execute(Process process, long grant, long cost) {
        long count = process.limit(grant);
        if (count > 0 && process.execute(count, Math.multiplyExact(count, cost), host.battery)) {
            host.setChanged();
        }
    }

    private static String processReason(Process process) {
        if (process.inputs().entrySet().stream().anyMatch(entry -> entry.getKey().amount() < entry.getValue())) return "input";
        if (process.outputs().entrySet().stream().anyMatch(entry -> entry.getKey().space() < entry.getValue())) return "output";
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

    void finish(Level level) {
        if (towerRuntime != null) towerRuntime.finish(level);
    }

    CompoundTag save(Map<String, Tank> tanks) {
        if (towerRuntime != null) return towerRuntime.save();
        var state = new CompoundTag();
        state.put("devices", devices.save());
        if (installers != null) state.put("installers", installers.save());
        ListTag batches = new ListTag();
        for (var group : devices.groups()) {
            if (group.batch == null) continue;
            var batch = BatchSaves.save(group.batch, tanks);
            batch.putInt("group", group.id());
            batches.add(batch);
        }
        state.put("batches", batches);
        return state;
    }

    void spillChemicals(CompoundTag state, java.util.function.DoubleConsumer release) {
        if (devices == null) return;
        state.getList("batches", Tag.TAG_COMPOUND).removeIf(raw -> {
            var group = devices.groups.get(((CompoundTag) raw).getInt("group"));
            double magnitude = ChemicalDisposal.heldRadiation(group.batch);
            if (magnitude <= 0) return false;
            release.accept(magnitude);
            return true;
        });
    }

    void load(Node node, Map<String, Tank> tanks, CompoundTag state) {
        if (towerRuntime != null) {
            towerRuntime.load(state);
            return;
        }
        devices.load(state.getCompound("devices"));
        for (Tag raw : state.getList("batches", Tag.TAG_COMPOUND)) {
            var entry = (CompoundTag) raw;
            var group = devices.groups.get(entry.getInt("group"));
            if (group == null || group.batch != null) throw new IllegalArgumentException("Invalid graph batch group");
            int lanes = group.operationsFor(group.count());
            group.batch = BatchSaves.load(entry, node, tanks, lanes);
        }
        var savedInstallers = state.getCompound("installers");
        if (installers != null) installers.load(savedInstallers);
        else if (savedInstallers.getInt("stock") > 0) throw new IllegalArgumentException("Unavailable factory installers");
    }
}
