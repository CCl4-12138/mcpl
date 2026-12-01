package cn.mcpl.game;

import cn.mcpl.core.Batch;
import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.core.Tank;
import cn.mcpl.core.TowerHeat;
import cn.mcpl.integration.MekDevices;
import cn.mcpl.integration.MekDevices.Type;
import java.util.TreeMap;
import mekanism.api.heat.HeatAPI;
import mekanism.common.config.MekanismConfig;
import mekanism.common.registries.MekanismBlocks;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;

final class TowerBay {
    static final int MAX_PER_STAGE = 16;
    static final long MAX_POWER = 250_000;
    private final LineBlockEntity host;
    final TreeMap<Integer, Tower> towers = new TreeMap<>();
    private int nextId = 1;

    TowerBay(LineBlockEntity host) { this.host = host; }

    static final class Tower {
        final int id;
        final int height;
        final int stage;
        final double heatCapacity;
        final Tank input;
        final Tank output;
        double heat;
        Spec heater;
        double heaterHeat;
        long power = 100;
        long supplied;
        double transfer;
        double loss;
        double rate;
        long produced;
        Batch batch;

        Tower(int id, int height, int stage, double heatCapacity, long inputCapacity, long outputCapacity) {
            if (id <= 0 || height < 3 || height > 18 || stage < 0 || stage > 1
                  || !Double.isFinite(heatCapacity) || heatCapacity <= 0) throw new IllegalArgumentException("Invalid tower");
            this.id = id;
            this.height = height;
            this.stage = stage;
            this.heatCapacity = heatCapacity;
            input = new Tank(inputCapacity);
            output = new Tank(outputCapacity);
        }

        double temperature() { return heat / heatCapacity; }

        void applyHeat(double ambient, double dissipation, double efficiency) {
            var delta = TowerHeat.delta(heat, heatCapacity, ambient, dissipation, heater != null, heaterHeat, supplied, efficiency);
            heat += delta.tower();
            heaterHeat += delta.heater();
            transfer = delta.transferred();
            loss = delta.towerToEnvironment();
        }
    }

    String assemble(int stage, int height, int count) {
        if (stage < 0 || stage > 1 || height < 3 || height > 18 || count <= 0
              || count > MAX_PER_STAGE - towers.values().stream().filter(tower -> tower.stage == stage).count()) {
            return "mcpl.error.limit";
        }
        int blocks = (12 * height - 3) * count;
        ItemPlan plan = new ItemPlan(host.devices.items);
        if (!plan.takePlain(MekanismBlocks.THERMAL_EVAPORATION_BLOCK.asItem(), blocks)
              || !plan.takePlain(MekanismBlocks.THERMAL_EVAPORATION_CONTROLLER.asItem(), count)
              || !plan.takePlain(MekanismBlocks.THERMAL_EVAPORATION_VALVE.asItem(), 2 * count)) {
            return "mcpl.error.parts";
        }
        double ambient = HeatAPI.getAmbientTemp(host.getLevel(), host.getBlockPos());
        var general = MekanismConfig.general;
        for (int i = 0; i < count; i++) {
            Tower tower = new Tower(nextId++, height, stage, general.evaporationHeatCapacity.get() * height,
                  4L * height * general.evaporationFluidPerTank.get(), general.evaporationOutputTankCapacity.get());
            tower.heat = tower.heatCapacity * ambient;
            towers.put(tower.id, tower);
        }
        plan.commit();
        host.setChanged();
        return "mcpl.ok.assembled";
    }

    String dismantle(int id) {
        if (host.devices.hasMaintenance()) return "mcpl.error.maintenance";
        Tower tower = towers.get(id);
        if (tower == null) return "mcpl.error.selection";
        if (tower.batch != null || tower.input.amount() != 0 || tower.output.amount() != 0) return "mcpl.error.tower_full";
        ItemPlan plan = new ItemPlan(host.devices.items);
        if (!plan.give(new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_BLOCK.asItem()), 12 * tower.height - 3)
              || !plan.give(new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_CONTROLLER.asItem()), 1)
              || !plan.give(new ItemStack(MekanismBlocks.THERMAL_EVAPORATION_VALVE.asItem()), 2)
              || tower.heater != null && !plan.give(MekDevices.make(tower.heater, 1), 1)) {
            return "mcpl.error.return";
        }
        towers.remove(id);
        plan.commit();
        host.setChanged();
        return "mcpl.ok.dismantled";
    }

    String attach(int id, int slot) {
        Tower tower = towers.get(id);
        if (tower == null || slot < 0 || slot >= DeviceBay.INPUTS || tower.heater != null) return "mcpl.error.selection";
        ItemPlan plan = new ItemPlan(host.devices.items);
        try {
            var device = MekDevices.read(plan.stack(slot));
            if (device.type() != Type.HEATER) return "mcpl.error.machine";
            if (!host.energyFits(host.battery.capacity(), device.energy())) return "mcpl.error.energy";
            if (!plan.take(slot, 1)) return "mcpl.error.selection";
            host.battery.add(device.energy(), false);
            tower.heater = device.spec();
            tower.heaterHeat = TowerHeat.HEATER_CAPACITY * HeatAPI.getAmbientTemp(host.getLevel(), host.getBlockPos());
            tower.power = Math.min(MAX_POWER, Math.max(0, device.power()));
            plan.commit();
            host.setChanged();
            return "mcpl.ok.heater";
        } catch (ArithmeticException e) {
            return "mcpl.error.limit";
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    String detach(int id) {
        if (host.devices.hasMaintenance()) return "mcpl.error.maintenance";
        Tower tower = towers.get(id);
        if (tower == null || tower.heater == null) return "mcpl.error.selection";
        ItemPlan plan = new ItemPlan(host.devices.items);
        if (!plan.give(MekDevices.make(tower.heater, 1), 1)) return "mcpl.error.return";
        tower.heater = null;
        tower.heaterHeat = 0;
        tower.supplied = 0;
        plan.commit();
        host.setChanged();
        return "mcpl.ok.removed";
    }

    String power(int id, int amount) {
        Tower tower = towers.get(id);
        if (tower == null || tower.heater == null || amount < 0 || amount > MAX_POWER) return "mcpl.error.selection";
        tower.power = amount;
        host.setChanged();
        return "mcpl.ok.power";
    }

    CompoundTag save() {
        CompoundTag state = new CompoundTag();
        ListTag entries = new ListTag();
        for (Tower tower : towers.values()) {
            CompoundTag tag = new CompoundTag();
            tag.putInt("id", tower.id);
            tag.putInt("height", tower.height);
            tag.putInt("stage", tower.stage);
            tag.putLong("capacity_in", tower.input.capacity());
            tag.putLong("capacity_out", tower.output.capacity());
            tag.putLong("input", tower.input.amount());
            tag.putLong("output", tower.output.amount());
            tag.putDouble("heat_capacity", tower.heatCapacity);
            tag.putDouble("heat", tower.heat);
            if (tower.heater != null) {
                tag.put("heater", DeviceBay.writeSpec(tower.heater));
                tag.putDouble("heater_heat", tower.heaterHeat);
                tag.putLong("power", tower.power);
            }
            if (tower.batch != null) tag.put("batch", BatchSaves.save(tower.batch, tower.input, tower.output));
            entries.add(tag);
        }
        state.putInt("next", nextId);
        state.put("towers", entries);
        return state;
    }

    void load(CompoundTag state) {
        ListTag entries = state.getList("towers", Tag.TAG_COMPOUND);
        if (entries.size() > MAX_PER_STAGE * 2) throw new IllegalArgumentException("Too many towers");
        towers.clear();
        int[] counts = new int[2];
        int highest = 0;
        for (Tag entry : entries) {
            CompoundTag tag = (CompoundTag) entry;
            Tower tower = new Tower(tag.getInt("id"), tag.getInt("height"), tag.getInt("stage"),
                  tag.getDouble("heat_capacity"), tag.getLong("capacity_in"), tag.getLong("capacity_out"));
            tower.input.restore(tag.getLong("input"));
            tower.output.restore(tag.getLong("output"));
            tower.heat = tag.getDouble("heat");
            if (!Double.isFinite(tower.heat) || ++counts[tower.stage] > MAX_PER_STAGE) throw new IllegalArgumentException("Invalid tower state");
            if (tag.contains("heater")) {
                tower.heater = DeviceBay.readSpec(tag.getCompound("heater"));
                tower.heaterHeat = tag.getDouble("heater_heat");
                tower.power = tag.getLong("power");
                if (!Type.HEATER.valid(tower.heater) || !Double.isFinite(tower.heaterHeat) || tower.power < 0 || tower.power > MAX_POWER) {
                    throw new IllegalArgumentException("Invalid heater state");
                }
            }
            if (tag.contains("batch")) tower.batch = BatchSaves.load(tag.getCompound("batch"), tower.input, tower.output, 1);
            if (towers.putIfAbsent(tower.id, tower) != null) throw new IllegalArgumentException("Duplicate tower");
            highest = Math.max(highest, tower.id);
        }
        nextId = Math.max(Math.addExact(highest, 1), state.getInt("next"));
    }
}
