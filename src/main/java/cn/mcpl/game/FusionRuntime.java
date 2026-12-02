package cn.mcpl.game;

import cn.mcpl.core.Batch;
import cn.mcpl.core.EnergyScheduler;
import cn.mcpl.core.Process;
import cn.mcpl.core.Tank;
import cn.mcpl.core.TowerHeat;
import cn.mcpl.core.WaterRouter;
import cn.mcpl.core.Work;
import cn.mcpl.game.LineFlow.Edge;
import cn.mcpl.integration.FusionRecipes;
import cn.mcpl.integration.MekDevices;
import cn.mcpl.integration.MekDevices.Type;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.DoubleConsumer;
import java.util.function.IntConsumer;
import mekanism.api.heat.HeatAPI;
import mekanism.common.config.MekanismConfig;
import mekanism.common.registries.MekanismChemicals;
import mekanism.common.util.ChemicalUtil;
import mekanism.common.util.WorldUtils;
import mekanism.generators.common.registries.GeneratorsChemicals;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;

final class FusionRuntime {
    static final int MOVE_LIMIT = 64_000;
    static final int WORK_LIMIT = 65_536;
    private final LineBlockEntity host;
    private final FusionRecipes recipes = new FusionRecipes();
    private final EnergyScheduler power = new EnergyScheduler();
    final Tank heavyWater = new Tank(128_000);
    final Tank liquidLithium = new Tank(128_000);
    final Tank lithium = new ChemicalStore(128_000, () -> MekanismChemicals.LITHIUM);
    final Tank activationInput = new ChemicalStore(128_000, () -> MekanismChemicals.LITHIUM);
    final Tank deuterium = new ChemicalStore(128_000, () -> GeneratorsChemicals.DEUTERIUM);
    final Tank tritium = new ChemicalStore(128_000, () -> GeneratorsChemicals.TRITIUM);
    final Tank fuelDeuterium = new ChemicalStore(128_000, () -> GeneratorsChemicals.DEUTERIUM);
    final Tank fuelTritium = new ChemicalStore(128_000, () -> GeneratorsChemicals.TRITIUM);
    final Tank bufferFuel = new ChemicalStore(128_000, () -> GeneratorsChemicals.FUSION_FUEL);
    final Tank bufferOxygen = new ChemicalStore(128_000, () -> MekanismChemicals.OXYGEN);
    final Tank pumpWater = new Tank(512_000);
    final Tank pumpOutput = new Tank(128_000);
    final Tank towerWater = new Tank(512_000);
    final Tank brine = new Tank(512_000);
    private final Map<String, Tank> stores;
    private final WaterRouter waterSplit = new WaterRouter();
    private final WaterRouter brineFeed = new WaterRouter();
    private final WaterRouter waterFeed = new WaterRouter();
    private int outputCursor;
    private int workRemaining;
    private long lastProcessingTick = -20;
    private long lastOutputTick = -20;
    double solarRate;
    double solarPeak;
    int recipeFlags;
    final LineTelemetry telemetry = new LineTelemetry();
    final FlowTelemetry flow = new FlowTelemetry();

    private record PoweredWork(long id, long unitCost, int maximum, IntConsumer apply) {}

    FusionRuntime(LineBlockEntity host) {
        this.host = host;
        stores = Map.ofEntries(Map.entry("heavy", heavyWater), Map.entry("liquid", liquidLithium), Map.entry("lithium", lithium),
              Map.entry("activation", activationInput), Map.entry("deuterium", deuterium), Map.entry("tritium", tritium),
              Map.entry("fuel_d", fuelDeuterium), Map.entry("fuel_t", fuelTritium), Map.entry("fuel", bufferFuel),
              Map.entry("oxygen", bufferOxygen), Map.entry("pump_water", pumpWater), Map.entry("pump_output", pumpOutput),
              Map.entry("tower_water", towerWater), Map.entry("brine", brine));
    }

    Tank store(String key) { return stores.get(key); }
    boolean budgetSpent() { return workRemaining <= 0; }
    boolean processedRecently(long now) { return now - lastProcessingTick < 10; }
    boolean outputRecently(long now) { return now - lastOutputTick < 10; }

    void tick(Level level) {
        var catalog = recipes.resolve(level.getRecipeManager());
        recipeFlags = (catalog.separation() == null ? 1 : 0) | (catalog.rotary() == null ? 2 : 0)
              | (catalog.activation() == null ? 4 : 0) | (catalog.infusion() == null ? 8 : 0)
              | (catalog.brine() == null ? 16 : 0) | (catalog.lithium() == null ? 32 : 0);
        solarRate = solarRate(level);
        double ambient = HeatAPI.getAmbientTemp(level, host.getBlockPos());
        var general = MekanismConfig.general;
        boolean enabled = host.canRun();
        for (var tower : host.towers.towers.values()) {
            tower.supplied = 0;
            tower.produced = 0;
            tower.rate = TowerHeat.rate(tower.height, tower.temperature(), general.evaporationTempMultiplier.get());
        }

        flow.begin();
        if (enabled) {
            transportRear(level.getGameTime());
            transportFront();
        }
        flow.end();
        telemetry.begin(host);
        workRemaining = WORK_LIMIT;
        if (enabled) {
            var requests = new ArrayList<PoweredWork>();
            for (var group : host.devices.groups()) {
                if (host.devices.waitingForMaintenance(group)) continue;
                var type = MekDevices.type(group.spec().type());
                switch (type) {
                    case PUMP -> preparePump(group, requests);
                    case SEPARATOR -> prepareSeparator(group, catalog.separation(), requests);
                    case ROTARY -> preparePair(group, catalog.rotary(), liquidLithium, lithium, requests);
                    case ACTIVATOR -> runActivation(group, catalog.activation());
                    case INFUSER -> prepareInfuser(group, catalog.infusion(), requests);
                    default -> { }
                }
            }
            for (var tower : host.towers.towers.values()) {
                runTower(tower, tower.stage == 0 ? catalog.brine() : catalog.lithium());
                if (tower.heater != null && tower.power > 0) {
                    requests.add(new PoweredWork((long) Integer.MAX_VALUE + tower.id, 1, (int) tower.power, grant -> {
                        if (host.battery.spend(grant)) tower.supplied = grant;
                    }));
                }
            }
            runPowered(requests);
        }
        for (var tower : host.towers.towers.values()) {
            double oldTower = tower.heat;
            double oldHeater = tower.heaterHeat;
            tower.applyHeat(ambient, general.evaporationHeatDissipation.get(), general.resistiveHeaterEfficiency.get());
            if (tower.heat != oldTower || tower.heaterHeat != oldHeater || tower.supplied != 0) host.setChanged();
        }
        if (workRemaining < WORK_LIMIT) lastProcessingTick = level.getGameTime();
        telemetry.end(host, catalog);
    }

    private void transportRear(long now) {
        // Downstream first. Output added to a different tank later in this phase will wait a tick.
        long output = flow.moved(Edge.INFUSION_FUEL, Work.move(bufferFuel, host.tank(FusionPort.FUEL), MOVE_LIMIT))
              + flow.moved(Edge.SEPARATION_OXYGEN, Work.move(bufferOxygen, host.tank(FusionPort.OXYGEN), MOVE_LIMIT));
        if (output != 0) lastOutputTick = now;
        long moved = output + flow.moved(Edge.SEPARATION_INFUSION, Work.move(deuterium, fuelDeuterium, MOVE_LIMIT))
              + flow.moved(Edge.ACTIVATION_INFUSION, Work.move(tritium, fuelTritium, MOVE_LIMIT))
              + flow.moved(Edge.ROTARY_ACTIVATION, Work.move(lithium, activationInput, MOVE_LIMIT));
        if (moved != 0) host.setChanged();
    }

    private void transportFront() {
        var cold = new ArrayList<Tank>();
        var salt = new ArrayList<Tank>();
        var towers = new ArrayList<>(host.towers.towers.values());
        for (var tower : towers) (tower.stage == 0 ? cold : salt).add(tower.input);

        long moved = flow.moved(Edge.PUMP_SEPARATION, Work.move(pumpOutput, heavyWater, MOVE_LIMIT));
        moved += flow.moved(Edge.BRINE_DISTILL, brineFeed.distribute(brine, salt, MOVE_LIMIT));
        moved += flow.moved(Edge.WATER_BRINE, waterFeed.distribute(towerWater, cold, MOVE_LIMIT));
        long firstBudget = MOVE_LIMIT;
        long secondBudget = MOVE_LIMIT;
        for (int i = 0; i < towers.size(); i++) {
            var tower = towers.get((outputCursor % towers.size() + i) % towers.size());
            long transferred = tower.stage == 0 ? Work.move(tower.output, brine, firstBudget)
                  : Work.move(tower.output, liquidLithium, secondBudget);
            if (tower.stage == 0) firstBudget -= transferred;
            else secondBudget -= transferred;
            moved += transferred;
        }
        flow.moved(Edge.DISTILL_ROTARY, MOVE_LIMIT - secondBudget);
        if (!towers.isEmpty()) outputCursor = (outputCursor % towers.size() + 1) % towers.size();
        var branches = new ArrayList<Tank>(2);
        if (host.devices.groups().stream().anyMatch(group -> group.spec().filter() || group.batch != null
              && MekDevices.type(group.spec().type()) == Type.PUMP)) branches.add(pumpWater);
        if (!cold.isEmpty()) branches.add(towerWater);
        long pumpBefore = pumpWater.amount();
        moved += waterSplit.distribute(host.tank(FusionPort.WATER), branches, MOVE_LIMIT);
        flow.moved(Edge.WATER_PUMP, pumpWater.amount() - pumpBefore);
        if (moved != 0 || towers.size() > 1) host.setChanged();
    }

    private void preparePump(DeviceBay.Group group, List<PoweredWork> requests) {
        if (!group.spec().filter()) return;
        if (group.batch != null) {
            long cost = group.batch.stepCost();
            int maximum = Math.min(workRemaining, group.batch.remaining());
            queuePump(group, null, maximum, group.batch.period(), cost, requests);
            return;
        }
        long output = MekanismConfig.general.pumpHeavyWaterAmount.get();
        Process process = Work.pair(pumpWater, 1_000, pumpOutput, output);
        int maximum = (int) process.limit(Math.min(workRemaining, group.idle()));
        queuePump(group, process, maximum, MekDevices.pumpPeriod(group.spec()), MekDevices.stepCost(Type.PUMP, group.spec()), requests);
    }

    private void queuePump(DeviceBay.Group group, Process process, int maximum, int period, long cost, List<PoweredWork> requests) {
        if (maximum <= 0) return;
        IntConsumer apply = grant -> {
            int count = Math.min(grant, workRemaining);
            if (process != null) {
                int held = (int) process.limit(Math.min(maximum, workRemaining));
                count = Math.min(count, held);
                if (count <= 0) return;
                group.batch = Batch.start(process, held, period, cost);
            }
            if (count > 0 && host.battery.spend(Math.multiplyExact(count, cost))) {
                group.batch.advance(count, period);
                workRemaining -= count;
                if (group.batch.finished()) group.batch = null;
                host.setChanged();
            }
        };
        if (cost == 0) apply.accept(maximum);
        else requests.add(new PoweredWork(group.id(), cost, maximum, apply));
    }

    private void runTower(TowerBay.Tower tower, FusionRecipes.Pair recipe) {
        if (tower.rate <= 0 || workRemaining <= 0) return;
        long previousOutput = tower.output.amount();
        if (tower.batch != null) {
            tower.batch.advance(1, Work.ticks(tower.rate));
            workRemaining--;
            if (tower.batch.finished()) tower.batch = null;
            host.setChanged();
        } else if (recipe != null) {
            Process process = Work.pair(tower.input, recipe.input(), tower.output, recipe.output());
            if (tower.rate >= 1) {
                execute(process, Work.operations(tower.rate, 1, workRemaining), 0);
            } else if (process.limit(1) > 0) {
                int period = Work.ticks(tower.rate);
                tower.batch = Batch.start(process, 1, period, 0);
                tower.batch.advance(1, period);
                workRemaining--;
                host.setChanged();
            }
        }
        tower.produced = tower.output.amount() - previousOutput;
    }

    private void prepareSeparator(DeviceBay.Group group, FusionRecipes.Separation recipe, List<PoweredWork> requests) {
        if (recipe == null) return;
        Process process = new Process(Map.of(heavyWater, recipe.input()),
              host.discardsOxygen() ? Map.of(deuterium, recipe.deuterium())
                    : Map.of(deuterium, recipe.deuterium(), bufferOxygen, recipe.oxygen()));
        long expense = Math.multiplyExact(Math.multiplyExact(2L, ChemicalUtil.hydrogenEnergyDensity()), recipe.multiplier());
        prepareImmediate(group, process, expense, requests);
    }

    private void preparePair(DeviceBay.Group group, FusionRecipes.Pair recipe, Tank input, Tank output, List<PoweredWork> requests) {
        if (recipe == null) return;
        prepareImmediate(group, Work.pair(input, recipe.input(), output, recipe.output()),
              MekDevices.stepCost(Type.ROTARY, group.spec()), requests);
    }

    private void prepareInfuser(DeviceBay.Group group, FusionRecipes.Infusion recipe, List<PoweredWork> requests) {
        if (recipe == null) return;
        Process process = new Process(Map.of(fuelDeuterium, recipe.deuterium(), fuelTritium, recipe.tritium()),
              Map.of(bufferFuel, recipe.output()));
        prepareImmediate(group, process, MekDevices.stepCost(Type.INFUSER, group.spec()), requests);
    }

    private void prepareImmediate(DeviceBay.Group group, Process process, long expense, List<PoweredWork> requests) {
        int maximum = (int) process.limit(Math.min(workRemaining, (long) group.count() << group.spec().speed()));
        if (maximum == 0) return;
        if (expense == 0) {
            execute(process, maximum, 0);
        } else {
            requests.add(new PoweredWork(group.id(), expense, maximum, grant -> execute(process, grant, expense)));
        }
    }

    private void execute(Process process, int granted, long expense) {
        int count = (int) process.limit(Math.min(granted, workRemaining));
        if (count > 0 && process.execute(count, Math.multiplyExact(count, expense), host.battery)) {
            workRemaining -= count;
            host.setChanged();
        }
    }

    private void runActivation(DeviceBay.Group group, FusionRecipes.Pair recipe) {
        if (solarRate <= 0 || workRemaining <= 0) return;
        if (group.batch != null) {
            int count = Math.min(workRemaining, group.batch.remaining());
            group.batch.advance(count, Work.ticks(solarRate));
            workRemaining -= count;
            if (group.batch.finished()) group.batch = null;
            host.setChanged();
            return;
        }
        if (recipe == null) return;
        Process process = Work.pair(activationInput, recipe.input(), tritium, recipe.output());
        if (solarRate >= 1) {
            execute(process, Work.operations(solarRate, group.count(), workRemaining), 0);
        } else {
            int period = Work.ticks(solarRate);
            int count = (int) process.limit(Math.min(group.count(), workRemaining));
            if (period <= 0 || count <= 0) return;
            group.batch = Batch.start(process, count, period, 0);
            group.batch.advance(count, period);
            workRemaining -= count;
            if (group.batch.finished()) group.batch = null;
            host.setChanged();
        }
    }

    private void runPowered(List<PoweredWork> requests) {
        requests.sort(Comparator.comparingLong(PoweredWork::id));
        List<EnergyScheduler.Request> demand = requests.stream()
              .map(request -> new EnergyScheduler.Request(request.id(), request.unitCost(), request.maximum())).toList();
        long previousCursor = power.cursor();
        long previousWaiting = power.waiting();
        int[] grants = power.allocate(demand, host.battery.stored(), host.battery.capacity());
        int start = 0;
        while (start < requests.size() && requests.get(start).id() < previousCursor) start++;
        for (int offset = 0; offset < requests.size(); offset++) {
            int i = (start + offset) % requests.size();
            if (grants[i] > 0) requests.get(i).apply().accept(grants[i]);
        }
        if (power.cursor() != previousCursor || power.waiting() != previousWaiting) host.setChanged();
    }

    private double solarRate(Level level) {
        var pos = host.getBlockPos();
        Biome biome = level.getBiomeManager().getBiome(pos).value();
        boolean precipitation = biome.getPrecipitationAt(pos) != Biome.Precipitation.NONE;
        // The public Mek heat API applies the position adjustment and clamps extreme modded biomes.
        float temperatureOffset = (float) ((HeatAPI.AMBIENT_TEMP - HeatAPI.getAmbientTemp(level, pos)) / 25);
        float climate = 1.0F + 0.3F * temperatureOffset
              + (precipitation ? -0.3F * biome.getModifiedClimateSettings().downfall() : 0);
        solarPeak = Math.max(0, MekanismConfig.general.maxSolarNeutronActivatorRate.get() * climate);
        if (!WorldUtils.canSeeSun(level, pos.above())) return 0;
        float rate = (float) solarPeak * WorldUtils.getSunBrightness(level, 1.0F);
        return Math.max(0, precipitation && (level.isRaining() || level.isThundering()) ? rate * 0.2F : rate);
    }

    CompoundTag save() {
        CompoundTag data = new CompoundTag();
        stores.forEach((name, tank) -> data.putLong(name, tank.amount()));
        data.putLong("power_cursor", power.cursor());
        data.putLong("power_waiting", power.waiting());
        data.putInt("water_split", waterSplit.cursor());
        data.putInt("tower_water_split", waterFeed.cursor());
        data.putInt("brine_split", brineFeed.cursor());
        data.putInt("tower_merge", outputCursor);
        ListTag batches = new ListTag();
        for (var group : host.devices.groups()) {
            if (group.batch == null) continue;
            boolean pump = MekDevices.type(group.spec().type()) == Type.PUMP;
            CompoundTag entry = BatchSaves.save(group.batch, pump ? pumpWater : activationInput, pump ? pumpOutput : tritium);
            entry.putInt("group", group.id());
            batches.add(entry);
        }
        data.put("batches", batches);
        return data;
    }

    void spillChemicals(CompoundTag snapshot, DoubleConsumer release) {
        stores.forEach((name, tank) -> ChemicalDisposal.spillStore(snapshot, name, tank, release));
        snapshot.getList("batches", Tag.TAG_COMPOUND).removeIf(batch -> {
            var group = host.devices.groups.get(((CompoundTag) batch).getInt("group"));
            double magnitude = ChemicalDisposal.heldRadiation(group.batch);
            if (magnitude <= 0) return false;
            release.accept(magnitude);
            return true;
        });
    }

    void load(CompoundTag data) {
        stores.forEach((name, tank) -> tank.restore(data.getLong(name)));
        power.restore(data.getLong("power_cursor"), data.contains("power_waiting") ? data.getLong("power_waiting") : -1);
        waterSplit.restore(data.getInt("water_split"));
        waterFeed.restore(data.getInt("tower_water_split"));
        brineFeed.restore(data.getInt("brine_split"));
        outputCursor = Math.max(0, data.getInt("tower_merge"));
        ListTag batches = data.getList("batches", Tag.TAG_COMPOUND);
        if (batches.size() > DeviceBay.MAX_GROUPS) throw new IllegalArgumentException("Too many saved batches");
        for (Tag serialized : batches) {
            CompoundTag entry = (CompoundTag) serialized;
            var group = host.devices.groups.get(entry.getInt("group"));
            if (group == null || group.batch != null) {
                throw new IllegalArgumentException("Invalid saved batch group");
            }
            group.batch = switch (MekDevices.type(group.spec().type())) {
                case PUMP -> BatchSaves.load(entry, pumpWater, pumpOutput, group.count());
                case ACTIVATOR -> BatchSaves.load(entry, activationInput, tritium, group.count());
                default -> throw new IllegalArgumentException("Invalid saved batch type");
            };
        }
    }
}
