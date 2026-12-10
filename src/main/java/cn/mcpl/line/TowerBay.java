package cn.mcpl.line;

import cn.mcpl.core.Batch;
import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.core.Tank;
import cn.mcpl.core.TowerHeat;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.machine.TowerAssembly;
import cn.mcpl.persistence.BatchSaves;
import cn.mcpl.storage.ChemicalDisposal;
import cn.mcpl.storage.ItemPlan;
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
import org.jetbrains.annotations.Nullable;

/** 管理一个蒸馏节点内各座塔的装配、拆卸、加热器和存档。 */
final class TowerBay {
    private final LineBlockEntity host;
    private final int node;
    final TreeMap<Integer, Tower> towers = new TreeMap<>();
    private int nextId = 1;

    TowerBay(LineBlockEntity host, int node) {
        this.host = host;
        this.node = node;
    }

    /** 保存单座蒸馏塔的储罐、热量和在制批次。 */
    static final class Tower {
        final int id;
        final int height;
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

        Tower(int id, int height, double heatCapacity, long inputCapacity, long outputCapacity) {
            if (id <= 0 || height < TowerAssembly.MIN_HEIGHT || height > TowerAssembly.MAX_HEIGHT
                  || !Double.isFinite(heatCapacity) || heatCapacity <= 0) throw new IllegalArgumentException("Invalid tower");
            this.id = id;
            this.height = height;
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

    int assemblySlotsRemaining() {
        return Math.min(TowerAssembly.MAX_PER_NODE - towers.size(), TowerAssembly.MAX_PER_CONTROLLER - host.graph.towerCount());
    }

    String assemble(int height, int count, @Nullable ItemPlan plan) {
        if (height < TowerAssembly.MIN_HEIGHT || height > TowerAssembly.MAX_HEIGHT || count <= 0
              || count > assemblySlotsRemaining() || nextId <= 0 || nextId > Integer.MAX_VALUE - count) {
            return "mcpl.error.limit";
        }
        if (plan != null) {
            for (var part : TowerAssembly.parts(height, count)) {
                if (!plan.takePlain(part.item(), part.count())) return "mcpl.error.parts";
            }
        }
        double ambient = HeatAPI.getAmbientTemp(host.getLevel(), host.getBlockPos());
        var general = MekanismConfig.general;
        var built = new ArrayList<Tower>(count);
        try {
            for (int i = 0; i < count; i++) {
                Tower tower = new Tower(nextId + i, height, general.evaporationHeatCapacity.get() * height,
                      Math.multiplyExact(4L * height, general.evaporationFluidPerTank.get()), general.evaporationOutputTankCapacity.get());
                tower.heat = tower.heatCapacity * ambient;
                built.add(tower);
            }
        } catch (IllegalArgumentException | ArithmeticException e) {
            return "mcpl.error.limit";
        }
        if (plan != null) plan.commit();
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
        if (host.containerSlots.hasTower(node, id)) return "mcpl.error.tank_slot_occupied";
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
        return detach(id, receiver, null);
    }

    String detach(int id, Consumer<ItemStack> receiver, @Nullable ItemPlan backpack) {
        Tower tower = towers.get(id);
        if (tower == null || tower.heater == null) return "mcpl.error.selection";
        var stack = heaterStack(tower);
        if (backpack != null && !backpack.give(stack, 1)) return "mcpl.error.backpack";
        tower.heater = null;
        tower.heaterHeat = 0;
        tower.supplied = 0;
        if (backpack == null) receiver.accept(stack);
        else backpack.commit();
        host.setChanged();
        return "mcpl.ok.removed";
    }

    static ItemStack heaterStack(Tower tower) {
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
        if (entries.size() > TowerAssembly.MAX_PER_NODE) throw new IllegalArgumentException("Too many towers");
        towers.clear();
        int highest = 0;
        for (Tag entry : entries) {
            CompoundTag tag = (CompoundTag) entry;
            Tower tower = new Tower(tag.getInt("id"), tag.getInt("height"),
                  tag.getDouble("heat_capacity"), tag.getLong("capacity_in"), tag.getLong("capacity_out"));
            tower.input.restore(tag.getLong("input"));
            tower.output.restore(tag.getLong("output"));
            tower.heat = tag.getDouble("heat");
            if (!Double.isFinite(tower.heat)) throw new IllegalArgumentException("Invalid tower state");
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
