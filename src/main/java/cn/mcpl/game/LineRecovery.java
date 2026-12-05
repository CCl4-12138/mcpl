package cn.mcpl.game;

import cn.mcpl.core.Tank;
import java.util.List;
import java.util.function.Consumer;
import mekanism.api.Action;
import mekanism.api.MekanismAPI;
import mekanism.api.chemical.Chemical;
import mekanism.api.chemical.ChemicalStack;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluid;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction;
import org.jetbrains.annotations.Nullable;

final class LineRecovery {
    private static final GraphMaterial WATER = new GraphMaterial(GraphMaterial.Medium.FLUID, ResourceLocation.withDefaultNamespace("water"));
    private record Access(GraphDefinition.Node definition, GraphDefinition.Port port, Tank tank) {
        int node() { return definition.id(); }
        @Nullable Fluid fluid() { return port.material().medium() == GraphMaterial.Medium.FLUID ? port.material().fluid() : null; }
        @Nullable Holder<Chemical> chemical() { return port.material().chemical(); }
        boolean input() { return definition.external() ? definition.kind() == GraphDefinition.Kind.INPUT : port.input(); }
    }

    private LineRecovery() {}

    static String graphDump(LineBlockEntity host, int selection, int towerId, long expected) {
        return dump(host, graphAccess(host, selection, towerId), expected);
    }

    private static String dump(LineBlockEntity host, @Nullable Access access, long expected) {
        if (!host.paused()) return "mcpl.error.pause_required";
        if (access == null || expected <= 0 || access.tank().amount() != expected) return "mcpl.error.selection";
        if (!ChemicalDisposal.canDiscard(access.tank())) return "mcpl.error.protected_material";
        access.tank().extract(expected, false);
        host.graph.checkPortStorage(host);
        host.setChanged();
        return "mcpl.ok.dumped";
    }

    static String graphDrain(LineBlockEntity host, int selection, int towerId, ItemStack carried, Consumer<ItemStack> receive) {
        return drain(host, graphAccess(host, selection, towerId), carried, receive);
    }

    static String graphFeed(LineBlockEntity host, int selection, int towerId, ItemStack carried, Consumer<ItemStack> receive) {
        var access = graphAccess(host, selection, towerId);
        if (access == null || !access.input()) return "mcpl.error.selection";
        if (towerId == 0 && carried.isEmpty()) {
            var source = host.waterSources.remove(selection);
            if (source.isEmpty()) return "mcpl.error.container";
            receive.accept(source);
            host.setChanged();
            return "";
        }
        if (TankWaterSources.supports(carried)) {
            if (towerId != 0 || !TankWaterSources.accepts(host.graph.definition, access.definition(), access.port())) {
                return "mcpl.error.water_source_port";
            }
            if (!host.waterSources.stack(selection).isEmpty()) return "mcpl.error.water_source_occupied";
            host.waterSources.install(selection, carried);
            receive.accept(carried.copyWithCount(carried.getCount() - 1));
            host.setChanged();
            return "";
        }
        if (carried.getCount() != 1) return "mcpl.error.container";
        ItemStack container = carried.copy();
        ItemStack remainder = access.fluid() != null ? feedFluid(host, access, container) : feedChemical(host, access, container);
        if (remainder.isEmpty()) return "mcpl.error.feed_container";
        receive.accept(remainder);
        return "mcpl.ok.fed";
    }

    static void supplyWater(LineBlockEntity host, int selection) {
        var access = graphAccess(host, selection, 0);
        if (access != null && TankWaterSources.accepts(host.graph.definition, access.definition(), access.port())) {
            insert(host, access, WATER, access.tank().space(), false);
        }
    }

    private static ItemStack feedFluid(LineBlockEntity host, Access access, ItemStack container) {
        var handler = container.getCapability(Capabilities.FluidHandler.ITEM);
        if (handler == null) return ItemStack.EMPTY;
        for (int tank = 0; tank < handler.getTanks(); tank++) {
            FluidStack stock = handler.getFluidInTank(tank);
            if (stock.isEmpty() || !stock.getComponentsPatch().isEmpty()) continue;
            var material = new GraphMaterial(GraphMaterial.Medium.FLUID, BuiltInRegistries.FLUID.getKey(stock.getFluid()));
            int accepted = (int) insert(host, access, material, stock.getAmount(), true);
            if (accepted == 0) continue;
            FluidStack moved = handler.drain(stock.copyWithAmount(accepted), FluidAction.EXECUTE);
            if (moved.isEmpty() || !FluidStack.isSameFluidSameComponents(stock, moved) || moved.getAmount() > accepted) return ItemStack.EMPTY;
            ItemStack remainder = handler.getContainer();
            if (remainder.getCount() == 1 && insert(host, access, material, moved.getAmount(), false) == moved.getAmount()) return remainder;
            return ItemStack.EMPTY;
        }
        return ItemStack.EMPTY;
    }

    private static ItemStack feedChemical(LineBlockEntity host, Access access, ItemStack container) {
        var handler = container.getCapability(mekanism.common.capabilities.Capabilities.CHEMICAL.item());
        if (handler == null) return ItemStack.EMPTY;
        for (int tank = 0; tank < handler.getChemicalTanks(); tank++) {
            var stock = handler.getChemicalInTank(tank);
            if (stock.isEmpty() || !ChemicalDisposal.canDiscard(stock)) continue;
            var material = new GraphMaterial(GraphMaterial.Medium.CHEMICAL, MekanismAPI.CHEMICAL_REGISTRY.getKey(stock.getChemical()));
            long accepted = insert(host, access, material, stock.getAmount(), true);
            if (accepted == 0) continue;
            var moved = handler.extractChemical(tank, accepted, Action.EXECUTE);
            if (moved.isEmpty() || moved.getChemical() != stock.getChemical() || moved.getAmount() > accepted) return ItemStack.EMPTY;
            if (container.getCount() == 1 && insert(host, access, material, moved.getAmount(), false) == moved.getAmount()) return container;
            return ItemStack.EMPTY;
        }
        return ItemStack.EMPTY;
    }

    private static long insert(LineBlockEntity host, Access access, GraphMaterial material, long amount, boolean simulate) {
        return amount == 0 ? 0 : host.insertTankFeed(access.definition(), access.port(), access.tank(), material, amount, simulate);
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
        if (host.graph.nodes.get(access.node()).definition().kind() == GraphDefinition.Kind.OUTPUT) {
            host.graph.recordPortMovement(host, access.node(), access.tank(), moved);
        } else {
            host.graph.checkPortStorage(host);
        }
        host.graph.recordExtraction(access.node(), moved);
        receive.accept(container);
        host.setChanged();
        return "mcpl.ok.drained";
    }

    private static @Nullable Access graphAccess(LineBlockEntity host, int selection, int towerId) {
        if (selection <= 0) return null;
        var node = host.graph.nodes.get(selection >>> 4);
        var ports = node == null ? List.<GraphDefinition.Port>of() : node.definition().ports();
        int index = selection & 15;
        if (index >= ports.size()) return null;
        var port = ports.get(index);
        if (!node.definition().portEnabled(port.id())) return null;
        var material = port.material();
        if (material.medium() == GraphMaterial.Medium.ITEM) return null;
        Tank tank = host.graph.visibleTank(node, port.id());
        if (towerId != 0) {
            var bay = node.towers();
            var tower = bay == null ? null : bay.towers.get(towerId);
            if (tower == null) return null;
            tank = port.input() ? tower.input : tower.output;
        }
        return new Access(node.definition(), port, tank);
    }

}
