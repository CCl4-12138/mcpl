package cn.mcpl.line;

import cn.mcpl.core.Tank;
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
    private Tank sending;
    private int itemCooldown;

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
        itemCooldown = 0;
    }

    void tick(LineBlockEntity host, ServerLevel level) {
        if (enabled.isEmpty()) return;
        // 与加工共用控制器时钟，额外 tick 也推进冷却，暂停时不补发。
        boolean ejectItems = enabled.contains(TransmissionType.ITEM) && itemCooldown == 0;
        if (ejectItems) itemCooldown = MekanismUtils.TICKS_PER_HALF_SECOND - 1;
        else if (itemCooldown > 0) itemCooldown--;
        for (var port : host.ports()) {
            if (port.input() || !enabled.contains(port.medium()) || port.medium() == TransmissionType.ITEM && !ejectItems
                  || host.tank(port).amount() == 0) continue;
            var side = port.face().getDirection(host.facing());
            var target = host.getBlockPos().relative(side);
            if (!level.hasChunkAt(target)) continue;
            long limit = switch (port.medium()) {
                case ITEM -> port.item().getMaxStackSize();
                case FLUID -> MekanismConfig.general.fluidAutoEjectRate.get();
                case CHEMICAL -> MekanismConfig.general.chemicalAutoEjectRate.get();
                default -> 0;
            };
            transfer(host, port, limit, offered -> eject(level, port, target, side.getOpposite(), offered));
        }
    }

    boolean sending(Tank tank) { return sending == tank; }

    /** 邻居查询能力或接收时可能同步反抽。按库存身份保护直连别名，回调结束后只扣实收量。 */
    void transfer(LineBlockEntity host, LinePort port, long limit, java.util.function.LongUnaryOperator receive) {
        if (sending != null) return;
        long offered = host.extractPort(port, limit, true);
        if (offered <= 0) return;
        sending = host.tank(port);
        long accepted;
        try {
            accepted = Math.clamp(receive.applyAsLong(offered), 0, offered);
        } finally {
            sending = null;
        }
        if (accepted > 0) host.extractPort(port, accepted, false);
    }

    private static long eject(ServerLevel level, LinePort port, BlockPos target, Direction incoming, long offered) {
        return switch (port.medium()) {
            case ITEM -> {
                var stack = port.item();
                var handler = level.getCapability(Capabilities.ItemHandler.BLOCK, target, incoming);
                if (stack.isEmpty() || handler == null) yield 0;
                var remaining = ItemHandlerHelper.insertItemStacked(handler, stack.copyWithCount((int) offered), false);
                yield offered - remaining.getCount();
            }
            case FLUID -> {
                var handler = level.getCapability(Capabilities.FluidHandler.BLOCK, target, incoming);
                if (handler == null || port.fluid() == null) yield 0;
                yield handler.fill(new FluidStack(port.fluid(), (int) offered), FluidAction.EXECUTE);
            }
            case CHEMICAL -> {
                var handler = level.getCapability(mekanism.common.capabilities.Capabilities.CHEMICAL.block(), target, incoming);
                if (handler == null || port.chemical() == null) yield 0;
                var remaining = handler.insertChemical(new ChemicalStack(port.chemical(), offered), Action.EXECUTE);
                yield offered - remaining.getAmount();
            }
            default -> 0;
        };
    }
}
