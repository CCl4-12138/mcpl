package cn.mcpl.game;

import cn.mcpl.core.Tank;
import java.util.List;
import java.util.function.Consumer;
import mekanism.api.Action;
import mekanism.api.chemical.Chemical;
import mekanism.api.chemical.ChemicalStack;
import net.minecraft.core.Holder;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluid;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction;
import org.jetbrains.annotations.Nullable;

final class LineRecovery {
    private record Access(int node, Tank tank, @Nullable Fluid fluid, @Nullable Holder<Chemical> chemical) {}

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
        return new Access(node.definition().id(), tank, material.medium() == GraphMaterial.Medium.FLUID ? material.fluid() : null, material.chemical());
    }

}
