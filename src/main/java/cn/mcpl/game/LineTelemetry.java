package cn.mcpl.game;

import cn.mcpl.core.Work;
import cn.mcpl.game.LineFlow.Node;
import cn.mcpl.integration.FusionRecipes.Catalog;
import cn.mcpl.integration.MekDevices;
import cn.mcpl.integration.MekDevices.Type;
import net.minecraft.nbt.CompoundTag;

final class LineTelemetry {
    static final int WINDOW = 100;
    private static final Node[] NODES = {Node.PUMP, Node.BRINE, Node.DISTILL, Node.SEPARATE, Node.ROTARY, Node.ACTIVATE, Node.INFUSE};
    private static final int PUMP = 0, BRINE = 1, DISTILL = 2, SEPARATE = 3, ROTARY = 4, ACTIVATE = 5, INFUSE = 6;
    private static final int STAGES = NODES.length;
    private final long[][] samples = new long[STAGES][WINDOW];
    private final long[] totals = new long[STAGES];
    private final long[] before = new long[STAGES];
    private final double[] possible = new double[STAGES];
    private final double[] configured = new double[STAGES];
    private final String[] reason = new String[STAGES];
    private int phase;
    private int length;

    void begin(LineBlockEntity host) {
        var runtime = host.runtime;
        before[PUMP] = runtime.pumpOutput.amount();
        before[BRINE] = before[DISTILL] = 0;
        before[SEPARATE] = runtime.deuterium.amount();
        before[ROTARY] = runtime.lithium.amount();
        before[ACTIVATE] = runtime.tritium.amount();
        before[INFUSE] = runtime.bufferFuel.amount();
    }

    void end(LineBlockEntity host, Catalog recipes) {
        var runtime = host.runtime;
        long brine = 0;
        long distilled = 0;
        for (var tower : host.towers.towers.values()) {
            if (tower.stage == 0) brine += tower.produced;
            else distilled += tower.produced;
        }
        long[] after = {runtime.pumpOutput.amount(), brine, distilled, runtime.deuterium.amount(),
              runtime.lithium.amount(), runtime.tritium.amount(), runtime.bufferFuel.amount()};
        for (int i = 0; i < STAGES; i++) {
            long amount = Math.max(0, after[i] - before[i]);
            totals[i] += amount - samples[i][phase];
            samples[i][phase] = amount;
            possible[i] = configured[i] = 0;
        }
        phase = (phase + 1) % WINDOW;
        length = Math.min(WINDOW, length + 1);
        int[] counts = new int[STAGES];
        for (var group : host.devices.groups()) {
            Type type = MekDevices.type(group.spec().type());
            int count = group.count();
            switch (type) {
                case PUMP -> {
                    if (group.spec().filter()) {
                        counts[PUMP] += count;
                        possible[PUMP] += (double) count * mekanism.common.config.MekanismConfig.general.pumpHeavyWaterAmount.get()
                              / MekDevices.pumpPeriod(group.spec());
                    }
                }
                case SEPARATOR -> {
                    counts[SEPARATE] += count;
                    if (recipes.separation() != null) possible[SEPARATE] += scaled(group, recipes.separation().deuterium());
                }
                case ROTARY -> {
                    counts[ROTARY] += count;
                    if (recipes.rotary() != null) possible[ROTARY] += scaled(group, recipes.rotary().output());
                }
                case ACTIVATOR -> {
                    counts[ACTIVATE] += count;
                    if (recipes.activation() != null) {
                        possible[ACTIVATE] += count * steady(runtime.solarRate) * recipes.activation().output();
                        configured[ACTIVATE] += count * steady(runtime.solarPeak) * recipes.activation().output();
                    }
                }
                case INFUSER -> {
                    counts[INFUSE] += count;
                    if (recipes.infusion() != null) possible[INFUSE] += scaled(group, recipes.infusion().output());
                }
                default -> { }
            }
        }
        boolean[] towerInput = new boolean[2];
        boolean[] towerOutput = new boolean[2];
        for (var tower : host.towers.towers.values()) {
            int index = tower.stage == 0 ? BRINE : DISTILL;
            counts[index]++;
            var recipe = tower.stage == 0 ? recipes.brine() : recipes.lithium();
            if (recipe != null) {
                possible[index] += steady(tower.rate) * recipe.output();
                configured[index] += steady(cn.mcpl.core.TowerHeat.rate(tower.height, 3_000,
                      mekanism.common.config.MekanismConfig.general.evaporationTempMultiplier.get())) * recipe.output();
                towerInput[tower.stage] |= tower.input.amount() >= recipe.input();
                towerOutput[tower.stage] |= tower.output.space() >= recipe.output();
            }
        }
        for (int index : new int[]{PUMP, SEPARATE, ROTARY, INFUSE}) configured[index] = possible[index];
        reason[PUMP] = state(host, counts[PUMP], true, runtime.pumpWater.amount() >= 1000, runtime.pumpOutput.space() > 0,
              true, "filter", "power");
        reason[BRINE] = state(host, counts[BRINE], recipes.brine() != null, towerInput[0], towerOutput[0],
              possible[BRINE] > 0, "tower", "heat");
        reason[DISTILL] = state(host, counts[DISTILL], recipes.lithium() != null, towerInput[1], towerOutput[1],
              possible[DISTILL] > 0, "tower", "heat");
        reason[SEPARATE] = !host.discardsOxygen() && runtime.bufferOxygen.space() == 0 && counts[SEPARATE] != 0 && host.canRun() ? "oxygen_full"
              : state(host, counts[SEPARATE], recipes.separation() != null, runtime.heavyWater.amount() > 0,
                    runtime.deuterium.space() > 0, true, "machine", "power");
        reason[ROTARY] = state(host, counts[ROTARY], recipes.rotary() != null, runtime.liquidLithium.amount() > 0,
              runtime.lithium.space() > 0, true, "machine", "power");
        reason[ACTIVATE] = state(host, counts[ACTIVATE], recipes.activation() != null, runtime.activationInput.amount() > 0,
              runtime.tritium.space() > 0, runtime.solarRate > 0, "machine", "sun");
        reason[INFUSE] = state(host, counts[INFUSE], recipes.infusion() != null,
              runtime.fuelDeuterium.amount() > 0 && runtime.fuelTritium.amount() > 0, runtime.bufferFuel.space() > 0,
              true, "machine", "power");
    }

    CompoundTag view() {
        CompoundTag stages = new CompoundTag();
        for (int i = 0; i < STAGES; i++) {
            CompoundTag entry = new CompoundTag();
            entry.putDouble("actual", length == 0 ? 0 : (double) totals[i] / length);
            entry.putDouble("possible", possible[i]);
            entry.putDouble("configured", configured[i]);
            entry.putString("reason", reason[i] == null ? "idle" : reason[i]);
            stages.put(NODES[i].key(), entry);
        }
        return stages;
    }

    private static long scaled(DeviceBay.Group group, long output) {
        long operations = (long) group.count() << group.spec().speed();
        return output > Long.MAX_VALUE / operations ? Long.MAX_VALUE : output * operations;
    }

    private static double steady(double rate) {
        return rate >= 1 ? Math.floor(rate) : rate > 0 ? 1.0 / Work.ticks(rate) : 0;
    }

    private static String state(LineBlockEntity host, int count, boolean recipe, boolean input, boolean output,
          boolean environment, String missing, String condition) {
        if (!host.canRun()) return "paused";
        if (count == 0) return missing;
        if (!recipe) return "recipe";
        if (!environment) return condition;
        if (!output) return "output";
        if (!input) return "input";
        if (condition.equals("power") && host.battery.stored() == 0) return "power";
        if (host.runtime.budgetSpent()) return "budget";
        return "ready";
    }
}
