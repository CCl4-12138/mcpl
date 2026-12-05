package cn.mcpl.game;

import cn.mcpl.core.Batch;
import cn.mcpl.core.Process;
import cn.mcpl.core.Tank;
import cn.mcpl.core.TowerHeat;
import cn.mcpl.core.TankDistributor;
import cn.mcpl.core.Work;
import cn.mcpl.game.GraphDefinition.Machine;
import cn.mcpl.game.GraphDefinition.Node;
import cn.mcpl.integration.MekDevices;
import cn.mcpl.integration.MekDevices.Type;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import mekanism.api.heat.HeatAPI;
import mekanism.common.config.MekanismConfig;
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
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.BucketPickup;
import net.minecraft.world.level.material.Fluids;

final class GraphMachine {
    private final LineBlockEntity host;
    final DeviceBay devices;
    final TowerBay towers;
    final FactoryInstallers installers;
    private final TankDistributor towerFeed = new TankDistributor();
    private String reason = "machine";

    GraphMachine(LineBlockEntity host, Node node) {
        this.host = host;
        Type device = node.machine().device();
        devices = device == null ? null : new DeviceBay(host, device);
        towers = device == null ? new TowerBay(host) : null;
        installers = device != null && device.supportsFactories() ? new FactoryInstallers(host, devices, device) : null;
    }

    boolean acceptsInput(Node node) {
        if (towers != null) return !towers.towers.isEmpty();
        return devices.groups().stream().anyMatch(group -> node.machine() != Machine.PUMP || GraphRecipes.eligiblePump(node, group.spec()));
    }

    long bufferCapacity(GraphDefinition.Port port, long perUnit) {
        return towers == null ? devices.bufferCapacity(port, perUnit) : perUnit * Math.max(1, towers.towers.size());
    }

    String reason() { return reason; }

    void collect(Node node, Map<String, Tank> tanks, Level level, LinePower power) {
        var operation = GraphRecipes.resolve(level, node);
        reason = !host.canRun() ? "paused" : node.waitingForMaterial() ? "input" : operation == null ? "recipe" : "ready";
        if (reason.equals("ready") && !acceptsInput(node)) {
            reason = towers != null ? "tower" : node.machine() != Machine.PUMP ? "machine"
                  : GraphRecipes.usesMembrane(node) ? "membrane" : "filter";
        }
        if (towers != null) {
            collectTowers(node, tanks, operation, power);
            return;
        }
        devices.finishMaintenance();
        if (installers != null) installers.tick();
        if (!host.canRun()) return;
        Process process = operation == null || node.machine() == Machine.PUMP ? null : process(node, operation, tanks);
        if (reason.equals("ready") && process != null) reason = processReason(process);
        var sunlight = node.machine() == GraphDefinition.Machine.ACTIVATING
              ? SolarConditions.measureVariants(level, host.getBlockPos(), devices.groups()) : SolarConditions.VariantRates.ZERO;
        if (node.machine() == GraphDefinition.Machine.ACTIVATING && !sunlight.hasSunlight() && reason.equals("ready")) reason = "sun";
        for (var group : devices.groups()) {
            if (devices.waitingForMaintenance(group) || installers != null && installers.holds(group)) continue;
            switch (node.machine()) {
                case PUMP -> queuePump(node, group, operation, tanks, level, power);
                case ACTIVATING -> runActivation(group, process, sunlight.forGroup(group));
                case SEPARATING, ROTARY, INFUSING, CENTRIFUGING, WASHING, PIGMENT_MIXING -> {
                    if (process != null) queueImmediate(node, group, process, operation.energyMultiplier(), power);
                }
                case OXIDIZING, DISSOLVING, REACTING, PURIFYING, INJECTING, COMPRESSING, METALLURGIC_INFUSING, COMBINING, SAWING, CRYSTALLIZING, PIGMENT_EXTRACTING, PAINTING, NUCLEOSYNTHESIZING
                      -> queueTimed(node, group, process, operation, tanks, power);
                default -> { }
            }
        }
    }

    private void queuePump(Node node, DeviceBay.Group group, GraphRecipes.Operation operation, Map<String, Tank> tanks, Level level, LinePower power) {
        if (group.batch != null) {
            queueProgress(node, group, null, group.batch.period(), 1, 0, power);
            return;
        }
        if (operation == null || !GraphRecipes.eligiblePump(node, group.spec())) return;
        var yield = GraphRecipes.pumpYield(node, operation, group.spec());
        if (yield == null) return;
        Process process = process(node, yield, tanks);
        if (reason.equals("ready")) reason = processReason(process);
        int period = MekDevices.pumpPeriod(group.spec());
        if (!GraphRecipes.usesWorldWater(node)) {
            queueProgress(node, group, process, period, 1, 0, power);
        } else {
            if (!waterSource(level, false)) {
                if (reason.equals("ready")) reason = "water_source";
                return;
            }
            boolean consume = MekanismConfig.general.pumpInfiniteFluidSources.get()
                  || !level.getGameRules().getBoolean(GameRules.RULE_WATER_SOURCE_CONVERSION);
            queueProgress(node, group, process, period, 1, 0, power, consume ? 1 : Integer.MAX_VALUE,
                  () -> waterSource(level, consume));
        }
    }

    private boolean waterSource(Level level, boolean consume) {
        var pos = host.getBlockPos().below();
        var state = level.getBlockState(pos);
        var fluid = state.getFluidState();
        return fluid.isSource() && fluid.getType() == Fluids.WATER && state.getBlock() instanceof BucketPickup bucket
              && (!consume || !bucket.pickupBlock(null, level, pos, state).isEmpty());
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

    private void queueProgress(Node node, DeviceBay.Group group, Process process, int period, int operations, long recipeEnergy, LinePower power) {
        queueProgress(node, group, process, period, operations, recipeEnergy, power, Integer.MAX_VALUE, null);
    }

    private void queueProgress(Node node, DeviceBay.Group group, Process process, int period, int operations, long recipeEnergy,
          LinePower power, int startLimit, BooleanSupplier startAllowed) {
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
        int maximum = batch == null ? (int) process.limit(Math.min(startLimit, (long) group.count() * group.channels() * operations))
              : batch.remaining();
        if (maximum > 0 && cost > host.battery.stored()) reason = "power";
        if (batch == null && ticks == 1 && startAllowed == null) {
            power.request(node.id(), group.id(), cost, maximum, grant -> execute(process, grant, cost));
            return;
        }
        power.request(node.id(), group.id(), cost, maximum, grant -> {
            if (group.batch == null) {
                int admitted = (int) process.limit(maximum);
                if (admitted == 0 || startAllowed != null && !startAllowed.getAsBoolean()) return;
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
            expense = type == Type.SEPARATOR ? Math.multiplyExact(Math.multiplyExact(2L, ChemicalUtil.hydrogenEnergyDensity()), multiplier)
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
        return (long) group.count() * group.channels() * MekDevices.immediateOperations(group.spec());
    }

    private void runActivation(DeviceBay.Group group, Process process, double rate) {
        if (rate <= 0) return;
        if (group.batch != null) {
            advance(group, group.batch.remaining(), Work.ticks(rate));
        } else if (process != null) {
            int lanes = group.operationsFor(group.count());
            if (rate >= 1) execute(process, Work.operations(rate, lanes), 0);
            else {
                int count = (int) process.limit(lanes);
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

    private void execute(Process process, int grant, long cost) {
        int count = (int) process.limit(grant);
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

    private void collectTowers(Node node, Map<String, Tank> tanks, GraphRecipes.Operation operation, LinePower power) {
        var general = MekanismConfig.general;
        var inlet = tanks.get(GraphDefinition.IN);
        if (host.canRun() && operation != null && towerFeed.distribute(inlet,
              towers.towers.values().stream().map(tower -> tower.input).toList(), inlet.amount()) > 0) host.setChanged();
        for (var tower : towers.towers.values()) {
            tower.supplied = 0;
            tower.produced = 0;
            tower.rate = TowerHeat.rate(tower.height, tower.temperature(), general.evaporationTempMultiplier.get());
            if (!host.canRun()) continue;
            long before = tower.output.amount();
            runTower(tower, operation);
            tower.produced = tower.output.amount() - before;
            if (tower.heater != null && tower.power > 0) {
                power.request(node.id(), tower.id, 1, (int) tower.power, grant -> {
                    if (host.battery.spend(grant)) tower.supplied = grant;
                });
            }
        }
        if (reason.equals("ready") && towers.towers.values().stream().noneMatch(tower -> tower.rate > 0)) reason = "heat";
    }

    private void runTower(TowerBay.Tower tower, GraphRecipes.Operation operation) {
        if (tower.rate <= 0) return;
        if (tower.batch != null) {
            tower.batch.advance(1, Work.ticks(tower.rate));
            if (tower.batch.finished()) tower.batch = null;
            host.setChanged();
        } else if (operation != null) {
            Process process = Work.pair(tower.input, operation.inputs().get(GraphDefinition.IN),
                  tower.output, operation.outputs().get(GraphDefinition.OUT));
            if (tower.rate >= 1) {
                execute(process, Work.operations(tower.rate, 1), 0);
            } else if (process.limit(1) > 0) {
                int period = Work.ticks(tower.rate);
                tower.batch = Batch.start(process, 1, period, 0);
                tower.batch.advance(1, period);
                host.setChanged();
            }
        }
    }

    void finish(Level level) {
        if (towers == null) return;
        var general = MekanismConfig.general;
        double ambient = HeatAPI.getAmbientTemp(level, host.getBlockPos());
        for (var tower : towers.towers.values()) {
            double oldTower = tower.heat, oldHeater = tower.heaterHeat;
            tower.applyHeat(ambient, general.evaporationHeatDissipation.get(), general.resistiveHeaterEfficiency.get());
            if (tower.heat != oldTower || tower.heaterHeat != oldHeater || tower.supplied != 0) host.setChanged();
        }
    }

    CompoundTag save(Map<String, Tank> tanks) {
        var state = new CompoundTag();
        if (towers != null) {
            state.put("towers", towers.save());
            state.putInt("tower_feed", towerFeed.cursor());
        } else {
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
        }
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
        if (towers != null) {
            towers.load(state.getCompound("towers"));
            towerFeed.restore(state.getInt("tower_feed"));
        } else {
            devices.load(state.getCompound("devices"));
            for (Tag raw : state.getList("batches", Tag.TAG_COMPOUND)) {
                var entry = (CompoundTag) raw;
                // A removed sawmill recipe must not turn its old chance output into a guaranteed one.
                if (node.machine() == Machine.SAWING && !entry.getCompound("chances").isEmpty()) continue;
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
}
