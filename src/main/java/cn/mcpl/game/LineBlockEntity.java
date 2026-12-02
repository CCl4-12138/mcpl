package cn.mcpl.game;

import cn.mcpl.McplMod;
import cn.mcpl.core.Battery;
import cn.mcpl.core.Tank;
import cn.mcpl.integration.MekDevices.Type;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.EnumMap;
import java.util.function.DoubleConsumer;
import mekanism.api.Action;
import mekanism.api.RelativeSide;
import mekanism.api.chemical.Chemical;
import mekanism.api.chemical.ChemicalStack;
import mekanism.api.chemical.IChemicalHandler;
import mekanism.api.radiation.IRadiationManager;
import mekanism.common.config.MekanismConfig;
import mekanism.common.lib.transmitter.TransmissionType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Holder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.MenuProvider;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import net.neoforged.neoforge.items.ItemStackHandler;
import net.neoforged.neoforge.items.IItemHandler;

public final class LineBlockEntity extends BlockEntity implements MenuProvider {
    public static final long BASE_CAPACITY = FusionPort.ENERGY.initialCapacity();
    public static final int INPUT_FE_LIMIT = 100_000;
    private final EnumMap<FusionPort, Tank> portTanks = new EnumMap<>(FusionPort.class);
    final Battery battery = new Battery(BASE_CAPACITY);
    final DeviceBay devices = new DeviceBay(this);
    final TowerBay towers = new TowerBay(this);
    final FusionRuntime runtime = new FusionRuntime(this);
    final EnrichmentRuntime workshop;
    private BigDecimal jouleRemainder = BigDecimal.ZERO;
    private long intakeTick = Long.MIN_VALUE;
    private int receivedThisTick;
    private boolean paused;
    private boolean redstoneControl;
    private CompoundTag frozenState;
    private boolean packing;

    public LineBlockEntity(BlockPos pos, BlockState state) {
        super(McplMod.LINE_ENTITY.get(), pos, state);
        workshop = state.is(McplMod.ENRICHMENT_LINE.get()) ? new EnrichmentRuntime(this) : null;
        for (FusionPort port : FusionPort.MATERIALS) {
            portTanks.put(port, port.chemical() == null ? new Tank(port.initialCapacity()) : new ChemicalStore(port.initialCapacity(), port::chemical));
        }
    }

    Tank tank(FusionPort port) { return portTanks.get(port); }

    public static void tick(Level level, BlockPos pos, BlockState state, LineBlockEntity line) {
        line.runTick(level);
    }

    private void runTick(Level level) {
        if (frozenState != null) return;
        devices.finishMaintenance();
        if (enrichment()) workshop.tick(level);
        else runtime.tick(level);
    }

    boolean energyFits(long capacity, long added) {
        return added >= 0 && capacity >= battery.stored() && added <= capacity - battery.stored()
              && (added < capacity - battery.stored() || jouleRemainder.signum() == 0);
    }

    void discardEnergyAbove(long capacity) {
        long excess = battery.stored() - capacity;
        if (excess > 0) battery.spend(excess);
        if (excess >= 0) jouleRemainder = BigDecimal.ZERO;
    }

    boolean paused() { return paused; }
    boolean redstoneControl() { return redstoneControl; }
    boolean frozen() { return frozenState != null; }
    boolean canRun() { return !paused && !frozen() && level != null && (!redstoneControl || level.hasNeighborSignal(worldPosition)); }
    void togglePause() { paused = !paused; setChanged(); }
    void toggleRedstone() { redstoneControl = !redstoneControl; setChanged(); }
    boolean contains(Player player) { return !isRemoved() && level == player.level()
          && player.distanceToSqr(worldPosition.getCenter()) <= 64 && level.getBlockEntity(worldPosition) == this; }
    boolean enrichment() { return workshop != null; }
    boolean accepts(Type type) { return type != Type.HEATER && enrichment() == (type == Type.ENRICHER); }
    @Override public Component getDisplayName() {
        return Component.translatable(enrichment() ? "block.mcpl.enrichment_line" : "block.mcpl.fusion_line");
    }
    @Override public LineMenu createMenu(int id, Inventory inventory, Player player) { return new LineMenu(id, inventory, this); }

    Direction facing() { return getBlockState().getValue(BlockStateProperties.HORIZONTAL_FACING); }
    private boolean available() { return level != null && !level.isClientSide && !isRemoved() && !frozen(); }

    public IEnergyStorage energyPort(Direction side) {
        if (!FusionPort.ENERGY.isOn(facing(), side)) return null;
        return new IEnergyStorage() {
            @Override public int receiveEnergy(int limit, boolean simulate) {
                return canReceive() ? receiveFe(limit, simulate) : 0;
            }
            @Override public int extractEnergy(int max, boolean simulate) { return 0; }
            @Override public int getEnergyStored() { return inFe(battery.stored()); }
            @Override public int getMaxEnergyStored() { return inFe(battery.capacity()); }
            @Override public boolean canExtract() { return false; }
            @Override public boolean canReceive() { return available() && FusionPort.ENERGY.isOn(facing(), side); }
        };
    }

    private static BigDecimal feRatio() { return BigDecimal.valueOf(MekanismConfig.general.forgeConversionRate.get()); }

    private static int inFe(long joules) {
        return BigDecimal.valueOf(joules).divide(feRatio(), 0, RoundingMode.DOWN)
              .min(BigDecimal.valueOf(Integer.MAX_VALUE)).intValue();
    }

    private int receiveFe(int limit, boolean simulate) {
        long now = level.getGameTime();
        int remaining = INPUT_FE_LIMIT - (now == intakeTick ? receivedThisTick : 0);
        BigDecimal ratio = feRatio();
        BigDecimal room = BigDecimal.valueOf(battery.capacity() - battery.stored()).subtract(jouleRemainder);
        int accepted = room.max(BigDecimal.ZERO).divide(ratio, 0, RoundingMode.DOWN)
              .min(BigDecimal.valueOf(Math.min(remaining, Math.max(0, limit)))).intValue();
        if (!simulate && accepted > 0) {
            BigDecimal joules = ratio.multiply(BigDecimal.valueOf(accepted)).add(jouleRemainder);
            long whole = joules.longValue();
            battery.add(whole, false);
            jouleRemainder = joules.subtract(BigDecimal.valueOf(whole));
            receivedThisTick = (now == intakeTick ? receivedThisTick : 0) + accepted;
            intakeTick = now;
            setChanged();
        }
        return accepted;
    }

    public IFluidHandler waterPort(Direction side) {
        if (enrichment()) return null;
        var port = FusionPort.forSide(TransmissionType.FLUID, facing(), side);
        if (port == null || !port.input()) return null;
        Tank water = tank(port);
        return new IFluidHandler() {
            @Override public int getTanks() { return 1; }
            @Override public FluidStack getFluidInTank(int tank) {
                return tank == 0 && water.amount() > 0 ? new FluidStack(port.fluid(), (int) water.amount()) : FluidStack.EMPTY;
            }
            @Override public int getTankCapacity(int tank) { return tank == 0 ? (int) water.capacity() : 0; }
            @Override public boolean isFluidValid(int tank, FluidStack stack) { return tank == 0 && stack.getFluid() == port.fluid() && stack.getComponentsPatch().isEmpty(); }
            @Override public int fill(FluidStack stack, FluidAction action) {
                if (!available() || !port.isOn(facing(), side) || !isFluidValid(0, stack)) return 0;
                int inserted = (int) water.insert(stack.getAmount(), action.simulate());
                if (inserted != 0 && action.execute()) setChanged();
                return inserted;
            }
            @Override public FluidStack drain(FluidStack stack, FluidAction action) { return FluidStack.EMPTY; }
            @Override public FluidStack drain(int amount, FluidAction action) { return FluidStack.EMPTY; }
        };
    }

    public IChemicalHandler chemicalPort(Direction side) {
        if (enrichment()) return null;
        var port = FusionPort.forSide(TransmissionType.CHEMICAL, facing(), side);
        return port == null || port.input() ? null : new OutputPort(side, port);
    }

    private final class OutputPort implements IChemicalHandler {
        private final Direction side;
        private final FusionPort port;
        private final Tank output;
        private final Holder<Chemical> chemical;

        private OutputPort(Direction side, FusionPort port) {
            this.side = side;
            this.port = port;
            this.output = tank(port);
            this.chemical = port.chemical();
        }

        @Override public int getChemicalTanks() { return 1; }
        @Override public ChemicalStack getChemicalInTank(int tank) {
            return tank == 0 && output.amount() > 0 ? new ChemicalStack(chemical, output.amount()) : ChemicalStack.EMPTY;
        }
        @Override public void setChemicalInTank(int tank, ChemicalStack stack) { throw new UnsupportedOperationException("Extraction only"); }
        @Override public long getChemicalTankCapacity(int tank) { return tank == 0 ? output.capacity() : 0; }
        @Override public boolean isValid(int tank, ChemicalStack stack) { return false; }
        @Override public ChemicalStack insertChemical(int tank, ChemicalStack stack, Action action) { return stack; }
        @Override public ChemicalStack extractChemical(int tank, long amount, Action action) {
            if (tank != 0 || !available() || !port.isOn(facing(), side)) return ChemicalStack.EMPTY;
            long taken = output.extract(amount, action.simulate());
            if (taken == 0) return ChemicalStack.EMPTY;
            if (action.execute()) setChanged();
            return new ChemicalStack(chemical, taken);
        }
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        if (!tag.contains("mcpl_state")) return;
        CompoundTag state = tag.getCompound("mcpl_state");
        try {
            restore(state, registries);
            frozenState = null;
        } catch (IllegalArgumentException | ArithmeticException error) {
            frozenState = state.copy();
            com.mojang.logging.LogUtils.getLogger().warn("Preserving invalid MCPL state at {}", worldPosition, error);
        }
    }

    private void restore(CompoundTag state, HolderLookup.Provider registries) {
        int version = state.getInt("version");
        if (version != 1 && version != 2) throw new IllegalArgumentException("Unsupported controller state version");
        if (state.getBoolean("enrichment") != enrichment()) throw new IllegalArgumentException("Controller mode mismatch");
        for (FusionPort port : FusionPort.MATERIALS) tank(port).restore(state.getLong(port.key()));
        long stored = state.getLong(FusionPort.ENERGY.key());
        if (stored < 0) throw new IllegalArgumentException("Negative controller energy");
        devices.load(registries, state.getCompound("devices"));
        towers.load(state.getCompound("towers"));
        if (enrichment()) workshop.load(state.getCompound("workshop"));
        else runtime.load(state.getCompound("runtime"));
        battery.spend(battery.stored());
        battery.setCapacity(Math.max(devices.capacity(), stored));
        battery.add(stored, false);
        jouleRemainder = new BigDecimal(state.getString("energy_fraction").isEmpty() ? "0" : state.getString("energy_fraction"));
        if (jouleRemainder.signum() < 0 || jouleRemainder.compareTo(BigDecimal.ONE) >= 0) throw new IllegalArgumentException("Invalid fractional energy");
        paused = state.getBoolean("paused");
        redstoneControl = state.getBoolean("redstone");
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        if (frozen()) {
            tag.put("mcpl_state", frozenState.copy());
            return;
        }
        CompoundTag state = new CompoundTag();
        state.putInt("version", 2);
        for (FusionPort port : FusionPort.MATERIALS) state.putLong(port.key(), tank(port).amount());
        state.putLong(FusionPort.ENERGY.key(), battery.stored());
        state.putString("energy_fraction", jouleRemainder.toPlainString());
        state.putBoolean("paused", paused);
        state.putBoolean("redstone", redstoneControl);
        state.put("devices", devices.save(registries));
        state.put("towers", towers.save());
        if (enrichment()) {
            state.putBoolean("enrichment", true);
            state.put("workshop", workshop.save());
        } else {
            state.put("runtime", runtime.save());
        }
        tag.put("mcpl_state", state);
    }

    ItemStack packed(HolderLookup.Provider registries) {
        return packed(saveCustomOnly(registries));
    }

    ItemStack brokenDrop(HolderLookup.Provider registries) {
        return packed(brokenSnapshot(registries, ignored -> {}));
    }

    void releaseOnBreak() {
        if (!packing && !frozen() && ChemicalDisposal.releasesRadiation()) {
            brokenSnapshot(level.registryAccess(), magnitude -> IRadiationManager.INSTANCE.radiate(level, worldPosition, magnitude));
        }
    }

    private CompoundTag brokenSnapshot(HolderLookup.Provider registries, DoubleConsumer release) {
        CompoundTag saved = saveCustomOnly(registries);
        if (frozen() || !ChemicalDisposal.releasesRadiation()) return saved;
        CompoundTag state = saved.getCompound("mcpl_state");
        portTanks.forEach((port, tank) -> ChemicalDisposal.spillStore(state, port.key(), tank, release));
        if (!enrichment()) runtime.spillChemicals(state.getCompound("runtime"), release);
        var items = new ItemStackHandler(DeviceBay.SLOTS);
        for (int slot = 0; slot < items.getSlots(); slot++) {
            items.setStackInSlot(slot, ChemicalDisposal.spillContainer(devices.items.getStackInSlot(slot), release));
        }
        state.getCompound("devices").put("items", items.serializeNBT(registries));
        return saved;
    }

    private ItemStack packed(CompoundTag snapshot) {
        ItemStack stack = new ItemStack(enrichment() ? McplMod.ENRICHMENT_ITEM.get() : McplMod.LINE_ITEM.get());
        stack.set(DataComponents.MAX_STACK_SIZE, 1);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(snapshot));
        return stack;
    }

    public IItemHandler itemPort(Direction side) {
        if (!enrichment() || side == null) return null;
        boolean input = side == RelativeSide.LEFT.getDirection(facing());
        if (!input && side != RelativeSide.RIGHT.getDirection(facing())) return null;
        return new IItemHandler() {
            @Override public int getSlots() { return 1; }
            @Override public ItemStack getStackInSlot(int slot) {
                if (slot != 0 || !available()) return ItemStack.EMPTY;
                Tank tank = input ? workshop.input : workshop.output;
                ItemStack stack = EnrichmentRuntime.prototype(input);
                return stack.copyWithCount((int) Math.min(tank.amount(), stack.getMaxStackSize()));
            }
            @Override public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
                if (!available() || !isItemValid(slot, stack)) return stack;
                int inserted = (int) workshop.input.insert(stack.getCount(), simulate);
                if (!simulate && inserted != 0) setChanged();
                return stack.copyWithCount(stack.getCount() - inserted);
            }
            @Override public ItemStack extractItem(int slot, int amount, boolean simulate) {
                if (slot != 0 || input || !available()) return ItemStack.EMPTY;
                ItemStack result = EnrichmentRuntime.prototype(false);
                int taken = (int) workshop.output.extract(Math.min(amount, result.getMaxStackSize()), simulate);
                if (!simulate && taken != 0) setChanged();
                return result.copyWithCount(taken);
            }
            @Override public int getSlotLimit(int slot) { return slot == 0 ? 64 : 0; }
            @Override public boolean isItemValid(int slot, ItemStack stack) {
                return slot == 0 && input && ItemStack.isSameItemSameComponents(EnrichmentRuntime.prototype(true), stack);
            }
        };
    }

    String pack(Player player) {
        int slot = player.getInventory().getFreeSlot();
        if (slot < 0 || level == null || !player.containerMenu.getCarried().isEmpty()) return "mcpl.error.return";
        ItemStack snapshot = packed(level.registryAccess());
        packing = true;
        try {
            if (!level.removeBlock(worldPosition, false)) return "mcpl.error.selection";
        } finally {
            packing = false;
        }
        player.getInventory().setItem(slot, snapshot);
        player.closeContainer();
        return "mcpl.ok.packed";
    }
}
