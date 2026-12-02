package cn.mcpl.game;

import cn.mcpl.core.Tank;
import java.util.List;
import java.util.function.Consumer;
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

public final class LineRecovery {
    public static final List<String> STORES = List.of("water", "pump_water", "tower_water", "pump_output", "heavy", "brine",
          "liquid", "lithium", "activation", "deuterium", "fuel_d", "tritium", "fuel_t", "fuel", "oxygen", "port_fuel", "port_oxygen");

    private record Access(Tank tank, @Nullable Fluid fluid, @Nullable Holder<Chemical> chemical) {}

    private LineRecovery() {}

    static String dump(LineBlockEntity host, int selection, int towerId, long expected) {
        return dump(host, access(host, selection, towerId), expected);
    }

    static String graphDump(LineBlockEntity host, int selection, int towerId, long expected) {
        return dump(host, graphAccess(host, selection, towerId), expected);
    }

    private static String dump(LineBlockEntity host, @Nullable Access access, long expected) {
        if (!host.paused()) return "mcpl.error.pause_required";
        if (access == null || expected <= 0 || access.tank().amount() != expected) return "mcpl.error.selection";
        if (!ChemicalDisposal.canDiscard(access.tank())) return "mcpl.error.protected_material";
        access.tank().extract(expected, false);
        host.setChanged();
        return "mcpl.ok.dumped";
    }

    static String drain(LineBlockEntity host, int selection, int towerId, ItemStack carried, Consumer<ItemStack> receive) {
        return drain(host, access(host, selection, towerId), carried, receive);
    }

    static String graphDrain(LineBlockEntity host, int selection, int towerId, ItemStack carried, Consumer<ItemStack> receive) {
        return drain(host, graphAccess(host, selection, towerId), carried, receive);
    }

    private static String drain(LineBlockEntity host, @Nullable Access access, ItemStack carried, Consumer<ItemStack> receive) {
        if (!host.paused()) return "mcpl.error.pause_required";
        if (access == null) return "mcpl.error.selection";
        if (access.tank().amount() == 0) return "mcpl.error.empty";
        if (carried.isEmpty() || carried.getCount() != 1) return "mcpl.error.container";
        ItemStack container = carried.copy();
        long offered = access.tank().amount();
        long moved;
        if (access.fluid() != null) {
            var handler = container.getCapability(Capabilities.FluidHandler.ITEM);
            if (handler == null) return "mcpl.error.container";
            moved = handler.fill(new FluidStack(access.fluid(), (int) Math.min(offered, Integer.MAX_VALUE)), FluidAction.EXECUTE);
            container = handler.getContainer();
        } else {
            var handler = container.getCapability(mekanism.common.capabilities.Capabilities.CHEMICAL.item());
            if (handler == null) return "mcpl.error.container";
            moved = offered - handler.insertChemical(new ChemicalStack(access.chemical(), offered), Action.EXECUTE).getAmount();
        }
        if (moved <= 0 || moved > offered || container.isEmpty() || container.getCount() != 1) return "mcpl.error.container";
        access.tank().extract(moved, false);
        receive.accept(container);
        host.setChanged();
        return "mcpl.ok.drained";
    }

    private static @Nullable Access graphAccess(LineBlockEntity host, int selection, int towerId) {
        if (host.graph == null || selection <= 0) return null;
        var node = host.graph.nodes.get(selection >>> 4);
        var ports = node == null ? List.<GraphDefinition.Port>of() : node.definition().ports();
        int index = selection & 15;
        if (index >= ports.size()) return null;
        var port = ports.get(index);
        var material = port.material();
        if (material.medium() == GraphMaterial.Medium.ITEM) return null;
        Tank tank = node.tanks().get(port.id());
        if (towerId != 0) {
            var bay = node.towers();
            var tower = bay == null ? null : bay.towers.get(towerId);
            if (tower == null) return null;
            tank = port.input() ? tower.input : tower.output;
        }
        return new Access(tank, material.medium() == GraphMaterial.Medium.FLUID ? material.fluid() : null, material.chemical());
    }

    private static @Nullable Access access(LineBlockEntity host, int selection, int towerId) {
        if (host.runtime == null) return null;
        if (towerId != 0) {
            var tower = host.towers.towers.get(towerId);
            if (tower == null || selection < 0 || selection > 1) return null;
            return new Access(selection == 0 ? tower.input : tower.output, TowerAssembly.fluid(tower.stage, selection == 0), null);
        }
        if (selection < 0 || selection >= STORES.size()) return null;
        String key = STORES.get(selection);
        var port = recoveryPort(key);
        if (port != null) return new Access(host.tank(port), port.fluid(), port.chemical());
        Tank tank = host.runtime.store(key);
        return switch (key) {
            case "pump_water", "tower_water" -> new Access(tank, Fluids.WATER, null);
            case "pump_output", "heavy" -> new Access(tank, MekanismFluids.HEAVY_WATER.get(), null);
            case "brine" -> new Access(tank, MekanismFluids.BRINE.get(), null);
            case "liquid" -> new Access(tank, MekanismFluids.LITHIUM.get(), null);
            case "lithium", "activation" -> new Access(tank, null, MekanismChemicals.LITHIUM);
            case "deuterium", "fuel_d" -> new Access(tank, null, GeneratorsChemicals.DEUTERIUM);
            case "tritium", "fuel_t" -> new Access(tank, null, GeneratorsChemicals.TRITIUM);
            case "fuel" -> new Access(tank, null, GeneratorsChemicals.FUSION_FUEL);
            case "oxygen" -> new Access(tank, null, MekanismChemicals.OXYGEN);
            default -> null;
        };
    }

    static Tank store(LineBlockEntity host, String key) {
        var port = recoveryPort(key);
        return port == null ? host.runtime.store(key) : host.tank(port);
    }

    private static @Nullable LinePort recoveryPort(String key) {
        return switch (key) {
            case "water" -> FusionPort.WATER;
            case "port_fuel" -> FusionPort.FUEL;
            case "port_oxygen" -> FusionPort.OXYGEN;
            default -> null;
        };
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
