package cn.mcpl.game;

import cn.mcpl.core.Batch;
import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.core.Tank;
import cn.mcpl.core.TowerHeat;
import cn.mcpl.integration.MekDevices;
import cn.mcpl.integration.MekDevices.Type;
import java.util.ArrayList;
import java.util.TreeMap;
import java.util.function.Consumer;
import mekanism.api.heat.HeatAPI;
import mekanism.common.config.MekanismConfig;
import mekanism.common.registries.MekanismDataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;

final class TowerBay {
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
            if (id <= 0 || height < TowerAssembly.MIN_HEIGHT || height > TowerAssembly.MAX_HEIGHT || stage < 0 || stage > 1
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

    String assemble(int stage, int height, int count, ItemPlan plan) {
        if (stage < 0 || stage > 1 || height < TowerAssembly.MIN_HEIGHT || height > TowerAssembly.MAX_HEIGHT || count <= 0
              || count > TowerAssembly.MAX_PER_STAGE - towers.values().stream().filter(tower -> tower.stage == stage).count()
              || host.graph != null && host.graph.towerCount() + count > TowerAssembly.MAX_PER_STAGE * 2
              || nextId <= 0 || nextId > Integer.MAX_VALUE - count) {
            return "mcpl.error.limit";
        }
        for (var part : TowerAssembly.parts(height, count)) {
            if (!plan.takePlain(part.item(), part.count())) return "mcpl.error.parts";
        }
        double ambient = HeatAPI.getAmbientTemp(host.getLevel(), host.getBlockPos());
        var general = MekanismConfig.general;
        var built = new ArrayList<Tower>(count);
        try {
            for (int i = 0; i < count; i++) {
                Tower tower = new Tower(nextId + i, height, stage, general.evaporationHeatCapacity.get() * height,
                      Math.multiplyExact(4L * height, general.evaporationFluidPerTank.get()), general.evaporationOutputTankCapacity.get());
                tower.heat = tower.heatCapacity * ambient;
                built.add(tower);
            }
        } catch (IllegalArgumentException | ArithmeticException e) {
            return "mcpl.error.limit";
        }
        plan.commit();
        for (var tower : built) towers.put(tower.id, tower);
        nextId += count;
        host.setChanged();
        return "mcpl.ok.assembled";
    }

    String dismantle(int id, ItemPlan plan) {
        return dismantle(id, plan, false);
    }

    String dismantle(int id, ItemPlan plan, boolean force) {
        Tower tower = towers.get(id);
        if (tower == null) return "mcpl.error.selection";
        if (force) {
            if (!ChemicalDisposal.canDiscard(tower.batch) || !ChemicalDisposal.canDiscard(tower.input)
                  || !ChemicalDisposal.canDiscard(tower.output)) return "mcpl.error.protected_material";
        } else if (tower.batch != null || tower.input.amount() != 0 || tower.output.amount() != 0) {
            return "mcpl.error.tower_full";
        }
        for (var part : TowerAssembly.parts(tower.height, 1)) {
            if (!plan.give(new ItemStack(part.item()), part.count())) return "mcpl.error.backpack";
        }
        if (tower.heater != null && !plan.give(heaterStack(tower), 1)) {
            return "mcpl.error.backpack";
        }
        if (tower.batch != null) tower.batch.discard();
        towers.remove(id);
        plan.commit();
        host.setChanged();
        return force ? "mcpl.ok.force_dismantled" : "mcpl.ok.dismantled";
    }

    String attach(int id, ItemStack source) {
        Tower tower = towers.get(id);
        if (tower == null || source.isEmpty() || tower.heater != null) return "mcpl.error.selection";
        try {
            var device = MekDevices.read(source);
            if (device.type() != Type.HEATER) return "mcpl.error.machine";
            if (!host.energyFits(host.battery.capacity(), device.energy())) return "mcpl.error.energy";
            host.battery.add(device.energy(), false);
            tower.heater = device.spec();
            tower.heaterHeat = TowerHeat.HEATER_CAPACITY * HeatAPI.getAmbientTemp(host.getLevel(), host.getBlockPos());
            tower.power = Math.min(TowerAssembly.MAX_POWER, Math.max(0, device.power()));
            host.setChanged();
            return "mcpl.ok.heater";
        } catch (ArithmeticException e) {
            return "mcpl.error.limit";
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    String detach(int id, Consumer<ItemStack> receiver) {
        if (host.devices.hasMaintenance()) return "mcpl.error.maintenance";
        Tower tower = towers.get(id);
        if (tower == null || tower.heater == null) return "mcpl.error.selection";
        receiver.accept(heaterStack(tower));
        tower.heater = null;
        tower.heaterHeat = 0;
        tower.supplied = 0;
        host.setChanged();
        return "mcpl.ok.removed";
    }

    private static ItemStack heaterStack(Tower tower) {
        ItemStack stack = MekDevices.make(tower.heater, 1);
        stack.set(MekanismDataComponents.ENERGY_USAGE, tower.power);
        return stack;
    }

    String power(int id, int amount) {
        Tower tower = towers.get(id);
        if (tower == null || tower.heater == null || amount < 0 || amount > TowerAssembly.MAX_POWER) return "mcpl.error.selection";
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
        if (entries.size() > TowerAssembly.MAX_PER_STAGE * 2) throw new IllegalArgumentException("Too many towers");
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
            if (!Double.isFinite(tower.heat) || ++counts[tower.stage] > TowerAssembly.MAX_PER_STAGE) throw new IllegalArgumentException("Invalid tower state");
            if (tag.contains("heater")) {
                tower.heater = DeviceBay.readSpec(tag.getCompound("heater"));
                tower.heaterHeat = tag.getDouble("heater_heat");
                tower.power = tag.getLong("power");
                if (!Type.HEATER.valid(tower.heater) || !Double.isFinite(tower.heaterHeat) || tower.power < 0 || tower.power > TowerAssembly.MAX_POWER) {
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
