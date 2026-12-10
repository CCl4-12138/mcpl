package cn.mcpl.line;

import cn.mcpl.graph.LinePort;
import java.util.EnumSet;
import mekanism.api.Action;
import mekanism.api.chemical.ChemicalStack;
import mekanism.common.config.MekanismConfig;
import mekanism.common.lib.transmitter.TransmissionType;
import mekanism.common.util.MekanismUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler.FluidAction;
import net.neoforged.neoforge.items.ItemHandlerHelper;

/** 按介质和绑定面将出口库存主动传给邻接设备，并按对方实收量扣除库存。 */
final class LineEjector {
    private static final EnumSet<TransmissionType> MATERIALS = EnumSet.of(TransmissionType.ITEM, TransmissionType.FLUID, TransmissionType.CHEMICAL);
    private final EnumSet<TransmissionType> enabled = EnumSet.noneOf(TransmissionType.class);
    private long nextItemEject = Long.MIN_VALUE;

    void toggle(TransmissionType type) {
        if (!enabled.remove(type)) enabled.add(type);
    }

    CompoundTag save() {
        var state = new CompoundTag();
        for (var type : enabled) state.putBoolean(type.getTransmission(), true);
        return state;
    }

    void load(CompoundTag state) {
        enabled.clear();
        for (var type : MATERIALS) {
            if (state.getBoolean(type.getTransmission())) enabled.add(type);
        }
        nextItemEject = Long.MIN_VALUE;
    }

    void tick(LineBlockEntity host, ServerLevel level) {
        if (enabled.isEmpty()) return;
        long now = level.getGameTime();
        boolean ejectItems = enabled.contains(TransmissionType.ITEM) && now >= nextItemEject;
        if (ejectItems) nextItemEject = now + MekanismUtils.TICKS_PER_HALF_SECOND;
        for (var port : host.ports()) {
            if (port.input() || !enabled.contains(port.medium()) || port.medium() == TransmissionType.ITEM && !ejectItems
                  || host.tank(port).amount() == 0) continue;
            var side = port.face().getDirection(host.facing());
            var target = host.getBlockPos().relative(side);
            if (!level.hasChunkAt(target)) continue;
            long accepted = eject(host, level, port, target, side.getOpposite());
            if (accepted > 0) host.extractPort(port, accepted, false);
        }
    }

    private static long eject(LineBlockEntity host, ServerLevel level, LinePort port, BlockPos target, Direction incoming) {
        return switch (port.medium()) {
            case ITEM -> {
                var stack = port.item();
                var handler = level.getCapability(Capabilities.ItemHandler.BLOCK, target, incoming);
                if (stack.isEmpty() || handler == null) yield 0;
                int offered = (int) host.extractPort(port, stack.getMaxStackSize(), true);
                if (offered == 0) yield 0;
                var remaining = ItemHandlerHelper.insertItemStacked(handler, stack.copyWithCount(offered), false);
                yield Math.clamp(offered - remaining.getCount(), 0, offered);
            }
            case FLUID -> {
                var handler = level.getCapability(Capabilities.FluidHandler.BLOCK, target, incoming);
                if (handler == null || port.fluid() == null) yield 0;
                int offered = (int) host.extractPort(port, MekanismConfig.general.fluidAutoEjectRate.get(), true);
                if (offered == 0) yield 0;
                yield Math.clamp(handler.fill(new FluidStack(port.fluid(), offered), FluidAction.EXECUTE), 0, offered);
            }
            case CHEMICAL -> {
                var handler = level.getCapability(mekanism.common.capabilities.Capabilities.CHEMICAL.block(), target, incoming);
                if (handler == null || port.chemical() == null) yield 0;
                long offered = host.extractPort(port, MekanismConfig.general.chemicalAutoEjectRate.get(), true);
                if (offered == 0) yield 0;
                var remaining = handler.insertChemical(new ChemicalStack(port.chemical(), offered), Action.EXECUTE);
                yield Math.clamp(offered - remaining.getAmount(), 0, offered);
            }
            default -> 0;
        };
    }
}
