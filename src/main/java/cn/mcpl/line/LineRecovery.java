package cn.mcpl.line;

import cn.mcpl.core.Tank;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphMaterial;
import cn.mcpl.storage.ChemicalDisposal;
import cn.mcpl.storage.ItemPlan;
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
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluid;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.FluidType;
import net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction;
import org.jetbrains.annotations.Nullable;

/** 处理容器与储罐间的物料交换、容器回收和经确认的排空。 */
final class LineRecovery {
    private static final GraphMaterial WATER = new GraphMaterial(GraphMaterial.Medium.FLUID, ResourceLocation.withDefaultNamespace("water"));
    /** 将菜单选中的节点和端口解析为实际读写的储罐及其物料。 */
    private record Access(GraphDefinition.Node definition, GraphDefinition.Port port, Tank tank) {
        int node() { return definition.id(); }
        @Nullable Fluid fluid() { return port.material().medium() == GraphMaterial.Medium.FLUID ? port.material().fluid() : null; }
        @Nullable Holder<Chemical> chemical() { return port.material().chemical(); }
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

    static String graphContainer(LineBlockEntity host, int selection, int towerId, ItemStack carried, Consumer<ItemStack> receive) {
        return graphContainer(host, selection, towerId, carried, receive, null);
    }

    static String graphContainer(LineBlockEntity host, int selection, int towerId, ItemStack carried, Consumer<ItemStack> receive,
          @Nullable ItemPlan backpack) {
        var access = graphAccess(host, selection, towerId);
        if (access == null || !TankContainerSlots.accepts(access.definition(), access.port())) return "mcpl.error.selection";
        var slot = new TankContainerSlots.Slot(selection, towerId);
        if (carried.isEmpty()) {
            var source = host.containerSlots.stack(slot);
            if (source.isEmpty()) return "";
            if (backpack != null && !backpack.give(source, source.getCount())) return "mcpl.error.backpack";
            host.containerSlots.remove(slot);
            if (backpack == null) receive.accept(source);
            else backpack.commit();
            host.setChanged();
            return "";
        }
        if (!host.containerSlots.stack(slot).isEmpty()) return "mcpl.error.tank_slot_occupied";
        var container = carried.copyWithCount(1);
        if (!TankContainerSlots.input(access.definition(), access.port())) {
            if (!canLoadOutputContainer(access, container)) return "mcpl.error.output_container";
        } else if (TankContainerSlots.isSink(container)) {
            if (towerId != 0 || !TankContainerSlots.acceptsSink(host.graph.definition, access.definition(), access.port())) {
                return "mcpl.error.water_source_port";
            }
        } else if (!hasFeedMaterial(host, access, container)) {
            return "mcpl.error.feed_container";
        }
        host.containerSlots.install(slot, container);
        receive.accept(carried.copyWithCount(carried.getCount() - 1));
        host.setChanged();
        return "";
    }

    /** 处理容器侧的自动进料或收料。普通容器在物品副本上操作，交换成功后才替换槽里的容器。 */
    static ItemStack transferContainer(LineBlockEntity host, TankContainerSlots.Slot slot, ItemStack stored, boolean inputs) {
        var access = graphAccess(host, slot.selection(), slot.tower());
        if (access == null || TankContainerSlots.input(access.definition(), access.port()) != inputs) return stored;
        if (!inputs) {
            ItemStack filled = fillContainer(host, access, stored);
            return filled.isEmpty() ? stored : filled;
        }
        if (access.tank().space() == 0) return stored;
        if (TankContainerSlots.isSink(stored)) {
            if (TankContainerSlots.acceptsSink(host.graph.definition, access.definition(), access.port())) {
                insert(host, access, WATER, access.tank().space(), false);
            }
            return stored;
        }
        if (!hasFeedMaterial(host, access, stored)) return stored;
        var copy = stored.copy();
        ItemStack remainder = access.fluid() != null ? feedFluid(host, access, copy) : feedChemical(host, access, copy);
        return remainder.isEmpty() ? stored : remainder;
    }

    private static @Nullable Access outputAccess(LineBlockEntity host, TankContainerSlots.Slot slot) {
        var access = graphAccess(host, slot.selection(), slot.tower());
        return access != null && !TankContainerSlots.input(access.definition(), access.port()) && access.port().material().known() ? access : null;
    }

    private static boolean waitsForBucket(Access access, ItemStack container, long stock) {
        return container.is(Items.BUCKET) && stock < FluidType.BUCKET_VOLUME && access.fluid() != null
              && access.tank().capacity() >= FluidType.BUCKET_VOLUME
              && simulateContainerFill(access, container, FluidType.BUCKET_VOLUME) == FluidType.BUCKET_VOLUME;
    }

    static @Nullable Tank waitingForBucket(LineBlockEntity host, TankContainerSlots.Slot slot, ItemStack container) {
        var access = outputAccess(host, slot);
        return access != null && waitsForBucket(access, container, access.tank().amount()) ? access.tank() : null;
    }

    static long reserveForContainer(LineBlockEntity host, TankContainerSlots.Slot slot, ItemStack container, Tank tank, long stock) {
        var access = outputAccess(host, slot);
        if (access == null || access.tank() != tank || stock <= 0) return 0;
        if (waitsForBucket(access, container, stock)) return stock;
        return Math.clamp(simulateContainerFill(access, container, stock), 0, stock);
    }

    private static boolean hasFeedMaterial(LineBlockEntity host, Access access, ItemStack container) {
        if (access.fluid() != null) {
            var handler = container.getCapability(Capabilities.FluidHandler.ITEM);
            if (handler == null) return false;
            for (int tank = 0; tank < handler.getTanks(); tank++) {
                if (matchesFeed(host, access, material(handler.getFluidInTank(tank)))) return true;
            }
        } else {
            var handler = container.getCapability(mekanism.common.capabilities.Capabilities.CHEMICAL.item());
            if (handler == null) return false;
            for (int tank = 0; tank < handler.getChemicalTanks(); tank++) {
                if (matchesFeed(host, access, material(handler.getChemicalInTank(tank)))) return true;
            }
        }
        return false;
    }

    private static boolean matchesFeed(LineBlockEntity host, Access access, @Nullable GraphMaterial material) {
        return material != null && (material.equals(access.port().material()) || !access.port().material().known() || host.isAutomaticInput(access.node()));
    }

    private static @Nullable GraphMaterial material(FluidStack stock) {
        return stock.isEmpty() || !stock.getComponentsPatch().isEmpty() ? null
              : new GraphMaterial(GraphMaterial.Medium.FLUID, BuiltInRegistries.FLUID.getKey(stock.getFluid()));
    }

    private static @Nullable GraphMaterial material(ChemicalStack stock) {
        return stock.isEmpty() || !ChemicalDisposal.canDiscard(stock) ? null
              : new GraphMaterial(GraphMaterial.Medium.CHEMICAL, MekanismAPI.CHEMICAL_REGISTRY.getKey(stock.getChemical()));
    }

    private static ItemStack feedFluid(LineBlockEntity host, Access access, ItemStack container) {
        var handler = container.getCapability(Capabilities.FluidHandler.ITEM);
        if (handler == null) return ItemStack.EMPTY;
        for (int tank = 0; tank < handler.getTanks(); tank++) {
            FluidStack stock = handler.getFluidInTank(tank);
            var material = material(stock);
            if (material == null) continue;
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
            var material = material(stock);
            if (material == null) continue;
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
        ItemStack filled = fillContainer(host, access, carried);
        if (filled.isEmpty()) return "mcpl.error.container";
        receive.accept(filled);
        return "mcpl.ok.drained";
    }

    private static boolean canLoadOutputContainer(Access access, ItemStack container) {
        if (access.port().material().known()) return simulateContainerFill(access, container, Long.MAX_VALUE) > 0;
        if (access.fluid() != null) {
            var handler = container.getCapability(Capabilities.FluidHandler.ITEM);
            if (handler == null) return false;
            for (int tank = 0; tank < handler.getTanks(); tank++) {
                if (handler.getFluidInTank(tank).getAmount() < handler.getTankCapacity(tank)) return true;
            }
        } else {
            var handler = container.getCapability(mekanism.common.capabilities.Capabilities.CHEMICAL.item());
            if (handler == null) return false;
            for (int tank = 0; tank < handler.getChemicalTanks(); tank++) {
                if (handler.getChemicalInTank(tank).getAmount() < handler.getChemicalTankCapacity(tank)) return true;
            }
        }
        return false;
    }

    private static long simulateContainerFill(Access access, ItemStack container, long offered) {
        if (access.fluid() != null) {
            var handler = container.getCapability(Capabilities.FluidHandler.ITEM);
            return handler == null ? 0 : handler.fill(new FluidStack(access.fluid(), (int) Math.min(offered, Integer.MAX_VALUE)), FluidAction.SIMULATE);
        }
        var handler = container.getCapability(mekanism.common.capabilities.Capabilities.CHEMICAL.item());
        return handler == null ? 0 : offered - handler.insertChemical(new ChemicalStack(access.chemical(), offered), Action.SIMULATE).getAmount();
    }

    private static ItemStack fillContainer(LineBlockEntity host, Access access, ItemStack carried) {
        long available = access.tank().amount();
        if (available == 0 || !access.port().material().known()) return ItemStack.EMPTY;
        long offered = simulateContainerFill(access, carried, available);
        if (offered <= 0 || offered > available) return ItemStack.EMPTY;
        ItemStack container = carried.copy();
        long moved;
        if (access.fluid() != null) {
            var handler = container.getCapability(Capabilities.FluidHandler.ITEM);
            if (handler == null) return ItemStack.EMPTY;
            moved = handler.fill(new FluidStack(access.fluid(), (int) offered), FluidAction.EXECUTE);
            container = handler.getContainer();
        } else {
            var handler = container.getCapability(mekanism.common.capabilities.Capabilities.CHEMICAL.item());
            if (handler == null) return ItemStack.EMPTY;
            moved = offered - handler.insertChemical(new ChemicalStack(access.chemical(), offered), Action.EXECUTE).getAmount();
        }
        // 容器可能要求整桶或拒绝装填，按实际装入量扣减储罐。
        if (moved <= 0 || moved > offered || container.getCount() != 1) return ItemStack.EMPTY;
        access.tank().extract(moved, false);
        if (host.graph.nodes.get(access.node()).definition().kind() == GraphDefinition.Kind.OUTPUT) {
            host.graph.recordPortMovement(host, access.node(), access.tank(), moved);
        } else {
            host.graph.checkPortStorage(host);
        }
        host.graph.recordExtraction(access.node(), moved);
        host.setChanged();
        return container;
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
            tank = bay == null ? null : bay.tank(towerId, port.input());
            if (tank == null) return null;
        }
        return new Access(node.definition(), port, tank);
    }

}
