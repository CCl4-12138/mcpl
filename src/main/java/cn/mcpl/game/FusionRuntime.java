package cn.mcpl.game;

import cn.mcpl.core.Batch;
import cn.mcpl.core.EnergyScheduler;
import cn.mcpl.core.Process;
import cn.mcpl.core.Tank;
import cn.mcpl.core.Work;
import cn.mcpl.integration.FusionRecipes;
import cn.mcpl.integration.MekDevices;
import cn.mcpl.integration.MekDevices.Type;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;
import mekanism.api.heat.HeatAPI;
import mekanism.common.config.MekanismConfig;
import mekanism.common.util.ChemicalUtil;
import mekanism.common.util.WorldUtils;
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
    final Tank lithium = new Tank(128_000);
    final Tank activationInput = new Tank(128_000);
    final Tank deuterium = new Tank(128_000);
    final Tank tritium = new Tank(128_000);
    final Tank fuelDeuterium = new Tank(128_000);
    final Tank fuelTritium = new Tank(128_000);
    final Tank bufferFuel = new Tank(128_000);
    final Tank bufferOxygen = new Tank(128_000);
    private final Map<String, Tank> stores;
    private int workRemaining;
    double solarRate;
    int recipeFlags;

    private record PoweredWork(long id, long unitCost, int maximum, IntConsumer apply) {}

    FusionRuntime(LineBlockEntity host) {
        this.host = host;
        stores = Map.of("heavy", heavyWater, "liquid", liquidLithium, "lithium", lithium,
              "activation", activationInput, "deuterium", deuterium, "tritium", tritium, "fuel_d", fuelDeuterium,
              "fuel_t", fuelTritium, "fuel", bufferFuel, "oxygen", bufferOxygen);
    }

    void tick(Level level) {
        var catalog = recipes.resolve(level.getRecipeManager());
        recipeFlags = (catalog.separation() == null ? 1 : 0) | (catalog.rotary() == null ? 2 : 0)
              | (catalog.activation() == null ? 4 : 0) | (catalog.infusion() == null ? 8 : 0)
              | (catalog.brine() == null ? 16 : 0) | (catalog.lithium() == null ? 32 : 0);
        solarRate = solarRate(level);
        if (!host.canRun()) return;

        transportRear();
        workRemaining = WORK_LIMIT;
        var requests = new ArrayList<PoweredWork>();
        for (var group : host.devices.groups()) {
            var type = MekDevices.type(group.spec().type());
            switch (type) {
                case SEPARATOR -> prepareSeparator(group, catalog.separation(), requests);
                case ROTARY -> preparePair(group, catalog.rotary(), liquidLithium, lithium, requests);
                case ACTIVATOR -> runActivation(group, catalog.activation());
                case INFUSER -> prepareInfuser(group, catalog.infusion(), requests);
                default -> { }
            }
        }
        runPowered(requests);
    }

    private void transportRear() {
        // Downstream first. Output added to a different tank later in this phase will wait a tick.
        long moved = Work.move(bufferFuel, host.fuel, MOVE_LIMIT) + Work.move(bufferOxygen, host.oxygen, MOVE_LIMIT)
              + Work.move(deuterium, fuelDeuterium, MOVE_LIMIT) + Work.move(tritium, fuelTritium, MOVE_LIMIT)
              + Work.move(lithium, activationInput, MOVE_LIMIT);
        if (moved != 0) host.setChanged();
    }

    private void prepareSeparator(DeviceBay.Group group, FusionRecipes.Separation recipe, List<PoweredWork> requests) {
        if (recipe == null) return;
        Process process = new Process(Map.of(heavyWater, recipe.input()),
              Map.of(deuterium, recipe.deuterium(), bufferOxygen, recipe.oxygen()));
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
        for (int i = 0; i < requests.size(); i++) {
            if (grants[i] > 0) requests.get(i).apply().accept(grants[i]);
        }
        if (power.cursor() != previousCursor || power.waiting() != previousWaiting) host.setChanged();
    }

    private double solarRate(Level level) {
        var pos = host.getBlockPos();
        if (!WorldUtils.canSeeSun(level, pos.above())) return 0;
        Biome biome = level.getBiomeManager().getBiome(pos).value();
        boolean precipitation = biome.getPrecipitationAt(pos) != Biome.Precipitation.NONE;
        // The public Mek heat API applies the position adjustment and clamps extreme modded biomes.
        float temperatureOffset = (float) ((HeatAPI.AMBIENT_TEMP - HeatAPI.getAmbientTemp(level, pos)) / 25);
        float climate = 1.0F + 0.3F * temperatureOffset
              + (precipitation ? -0.3F * biome.getModifiedClimateSettings().downfall() : 0);
        float rate = MekanismConfig.general.maxSolarNeutronActivatorRate.get() * climate * WorldUtils.getSunBrightness(level, 1.0F);
        return Math.max(0, precipitation && (level.isRaining() || level.isThundering()) ? rate * 0.2F : rate);
    }

    CompoundTag save() {
        CompoundTag data = new CompoundTag();
        stores.forEach((name, tank) -> data.putLong(name, tank.amount()));
        data.putLong("power_cursor", power.cursor());
        data.putLong("power_waiting", power.waiting());
        ListTag batches = new ListTag();
        for (var group : host.devices.groups()) {
            if (group.batch == null) continue;
            CompoundTag entry = BatchSaves.save(group.batch, activationInput, tritium);
            entry.putInt("group", group.id());
            batches.add(entry);
        }
        data.put("batches", batches);
        return data;
    }

    void load(CompoundTag data) {
        stores.forEach((name, tank) -> tank.restore(data.getLong(name)));
        power.restore(data.getLong("power_cursor"), data.contains("power_waiting") ? data.getLong("power_waiting") : -1);
        ListTag batches = data.getList("batches", Tag.TAG_COMPOUND);
        if (batches.size() > DeviceBay.MAX_GROUPS) throw new IllegalArgumentException("Too many saved batches");
        for (Tag serialized : batches) {
            CompoundTag entry = (CompoundTag) serialized;
            var group = host.devices.groups.get(entry.getInt("group"));
            if (group == null || group.batch != null || MekDevices.type(group.spec().type()) != Type.ACTIVATOR) {
                throw new IllegalArgumentException("Invalid saved batch group");
            }
            group.batch = BatchSaves.load(entry, activationInput, tritium, group.count());
        }
    }
}
