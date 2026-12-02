package cn.mcpl.game;

import cn.mcpl.core.Tank;
import mekanism.api.Action;
import mekanism.api.chemical.Chemical;
import mekanism.api.chemical.ChemicalStack;
import mekanism.common.registries.MekanismChemicals;
import mekanism.common.registries.MekanismFluids;
import mekanism.generators.common.registries.GeneratorsChemicals;
import net.minecraft.core.Holder;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction;
import org.jetbrains.annotations.Nullable;

final class LineRecovery {
    static final String[] STORES = {"water", "pump_water", "tower_water", "pump_output", "heavy", "brine",
          "liquid", "lithium", "activation", "deuterium", "fuel_d", "tritium", "fuel_t", "fuel", "oxygen",
          "port_fuel", "port_oxygen"};

    private LineRecovery() {}

    static String drain(LineBlockEntity host, int selection, int towerId, int slot) {
        if (!host.paused()) return "mcpl.error.pause_required";
        if (host.devices.hasMaintenance()) return "mcpl.error.maintenance";
        if (slot < 0 || slot >= DeviceBay.INPUTS) return "mcpl.error.selection";
        var tower = host.towers.towers.get(towerId);
        if (towerId != 0) {
            if (tower == null || selection < 0 || selection > 1) return "mcpl.error.selection";
            Tank tank = selection == 0 ? tower.input : tower.output;
            Fluid fluid = selection == 0
                  ? (tower.stage == 0 ? Fluids.WATER : MekanismFluids.BRINE.get())
                  : (tower.stage == 0 ? MekanismFluids.BRINE.get() : MekanismFluids.LITHIUM.get());
            return drainToContainer(host, tank, fluid, null, slot);
        }
        if (selection < 0 || selection >= STORES.length) return "mcpl.error.selection";
        String key = STORES[selection];
        var port = recoveryPort(key);
        if (port != null) return drainToContainer(host, host.tank(port), port.fluid(), port.chemical(), slot);
        Tank tank = store(host, key);
        return switch (key) {
            case "pump_water", "tower_water" -> drainToContainer(host, tank, Fluids.WATER, null, slot);
            case "pump_output", "heavy" -> drainToContainer(host, tank, MekanismFluids.HEAVY_WATER.get(), null, slot);
            case "brine" -> drainToContainer(host, tank, MekanismFluids.BRINE.get(), null, slot);
            case "liquid" -> drainToContainer(host, tank, MekanismFluids.LITHIUM.get(), null, slot);
            case "lithium", "activation" -> drainToContainer(host, tank, null, MekanismChemicals.LITHIUM, slot);
            case "deuterium", "fuel_d" -> drainToContainer(host, tank, null, GeneratorsChemicals.DEUTERIUM, slot);
            case "tritium", "fuel_t" -> drainToContainer(host, tank, null, GeneratorsChemicals.TRITIUM, slot);
            case "fuel" -> drainToContainer(host, tank, null, GeneratorsChemicals.FUSION_FUEL, slot);
            case "oxygen" -> drainToContainer(host, tank, null, MekanismChemicals.OXYGEN, slot);
            default -> "mcpl.error.selection";
        };
    }

    static Tank store(LineBlockEntity host, String key) {
        var port = recoveryPort(key);
        return port == null ? host.runtime.store(key) : host.tank(port);
    }

    private static @Nullable FusionPort recoveryPort(String key) {
        return switch (key) {
            case "water" -> FusionPort.WATER;
            case "port_fuel" -> FusionPort.FUEL;
            case "port_oxygen" -> FusionPort.OXYGEN;
            default -> null;
        };
    }

    private static String drainToContainer(LineBlockEntity host, Tank tank, Fluid fluid, Holder<Chemical> chemical, int slot) {
        if (tank.amount() == 0) return "mcpl.error.empty";
        var plan = new ItemPlan(host.devices.items);
        ItemStack container = plan.stack(slot).copyWithCount(1);
        if (container.isEmpty()) return "mcpl.error.container";
        long moved;
        if (fluid != null) {
            var handler = container.getCapability(Capabilities.FluidHandler.ITEM);
            if (handler == null) return "mcpl.error.container";
            int offered = (int) Math.min(tank.amount(), Integer.MAX_VALUE);
            moved = handler.fill(new FluidStack(fluid, offered), FluidAction.EXECUTE);
            container = handler.getContainer();
        } else {
            var handler = container.getCapability(mekanism.common.capabilities.Capabilities.CHEMICAL.item());
            if (handler == null) return "mcpl.error.container";
            var remainder = handler.insertChemical(new ChemicalStack(chemical, tank.amount()), Action.EXECUTE);
            moved = tank.amount() - remainder.getAmount();
        }
        if (moved <= 0 || moved > tank.amount() || container.isEmpty() || container.getCount() != 1) return "mcpl.error.container";
        if (!DeviceBay.fitsStorage(container, host.getLevel().registryAccess())) return "mcpl.error.limit";
        if (!plan.give(container, 1)) return "mcpl.error.return";
        if (!plan.take(slot, 1)) return "mcpl.error.selection";
        tank.extract(moved, false);
        plan.commit();
        host.setChanged();
        return "mcpl.ok.drained";
    }

    static String cancelBatch(LineBlockEntity host, int id, boolean tower) {
        if (!host.paused()) return "mcpl.error.pause_required";
        if (tower) {
            var entry = host.towers.towers.get(id);
            if (entry == null || entry.batch == null) return "mcpl.error.selection";
            if (!entry.batch.cancel()) return "mcpl.error.input_full";
            entry.batch = null;
        } else {
            var entry = host.devices.groups.get(id);
            if (entry == null || entry.batch == null) return "mcpl.error.selection";
            if (!entry.batch.cancel()) return "mcpl.error.input_full";
            entry.batch = null;
        }
        host.setChanged();
        return "mcpl.ok.cancelled";
    }
}
