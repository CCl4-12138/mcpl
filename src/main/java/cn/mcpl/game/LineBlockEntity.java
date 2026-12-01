package cn.mcpl.game;

import cn.mcpl.McplMod;
import cn.mcpl.core.Battery;
import cn.mcpl.core.Tank;
import java.math.BigDecimal;
import java.math.RoundingMode;
import mekanism.api.Action;
import mekanism.api.chemical.Chemical;
import mekanism.api.chemical.ChemicalStack;
import mekanism.api.chemical.IChemicalHandler;
import mekanism.common.config.MekanismConfig;
import mekanism.common.registries.MekanismChemicals;
import mekanism.generators.common.registries.GeneratorsChemicals;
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
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;

public final class LineBlockEntity extends BlockEntity implements MenuProvider {
    public static final long BASE_CAPACITY = 1_000_000;
    public static final int INPUT_FE_LIMIT = 100_000;
    final Tank water = new Tank(1_000_000);
    final Tank fuel = new Tank(128_000);
    final Tank oxygen = new Tank(128_000);
    final Battery battery = new Battery(BASE_CAPACITY);
    final DeviceBay devices = new DeviceBay(this);
    final TowerBay towers = new TowerBay(this);
    final FusionRuntime runtime = new FusionRuntime(this);
    private BigDecimal jouleRemainder = BigDecimal.ZERO;
    private long intakeTick = Long.MIN_VALUE;
    private int receivedThisTick;
    private boolean paused;
    private boolean redstoneControl;
    private CompoundTag frozenState;

    public LineBlockEntity(BlockPos pos, BlockState state) { super(McplMod.LINE_ENTITY.get(), pos, state); }

    public static void tick(Level level, BlockPos pos, BlockState state, LineBlockEntity line) {
        line.runTick(level);
    }

    private void runTick(Level level) {
        if (frozenState != null) return;
        devices.finishMaintenance();
        runtime.tick(level);
    }

    boolean energyFits(long capacity, long added) {
        return added >= 0 && capacity >= battery.stored() && added <= capacity - battery.stored()
              && (added < capacity - battery.stored() || jouleRemainder.signum() == 0);
    }

    boolean paused() { return paused; }
    boolean redstoneControl() { return redstoneControl; }
    boolean frozen() { return frozenState != null; }
    boolean canRun() { return !paused && !frozen() && level != null && (!redstoneControl || level.hasNeighborSignal(worldPosition)); }
    void togglePause() { paused = !paused; setChanged(); }
    void toggleRedstone() { redstoneControl = !redstoneControl; setChanged(); }
    boolean contains(Player player) { return !isRemoved() && level == player.level()
          && player.distanceToSqr(worldPosition.getCenter()) <= 64 && level.getBlockEntity(worldPosition) == this; }
    @Override public Component getDisplayName() { return Component.translatable("block.mcpl.fusion_line"); }
    @Override public LineMenu createMenu(int id, Inventory inventory, Player player) { return new LineMenu(id, inventory, this); }

    Direction facing() { return getBlockState().getValue(BlockStateProperties.HORIZONTAL_FACING); }
    private boolean available() { return level != null && !level.isClientSide && !isRemoved() && !frozen(); }

    public IEnergyStorage energyPort(Direction side) {
        if (side != LineSide.BACK.direction(facing())) return null;
        return new IEnergyStorage() {
            @Override public int receiveEnergy(int limit, boolean simulate) {
                return available() && side == LineSide.BACK.direction(facing()) ? receiveFe(limit, simulate) : 0;
            }
            @Override public int extractEnergy(int max, boolean simulate) { return 0; }
            @Override public int getEnergyStored() { return inFe(battery.stored()); }
            @Override public int getMaxEnergyStored() { return inFe(battery.capacity()); }
            @Override public boolean canExtract() { return false; }
            @Override public boolean canReceive() { return available() && side == LineSide.BACK.direction(facing()); }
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
        if (side != LineSide.LEFT.direction(facing())) return null;
        return new IFluidHandler() {
            @Override public int getTanks() { return 1; }
            @Override public FluidStack getFluidInTank(int tank) {
                return tank == 0 && water.amount() > 0 ? new FluidStack(Fluids.WATER, (int) water.amount()) : FluidStack.EMPTY;
            }
            @Override public int getTankCapacity(int tank) { return tank == 0 ? (int) water.capacity() : 0; }
            @Override public boolean isFluidValid(int tank, FluidStack stack) { return tank == 0 && stack.getFluid() == Fluids.WATER && stack.getComponentsPatch().isEmpty(); }
            @Override public int fill(FluidStack stack, FluidAction action) {
                if (!available() || side != LineSide.LEFT.direction(facing()) || !isFluidValid(0, stack)) return 0;
                int inserted = (int) water.insert(stack.getAmount(), action.simulate());
                if (inserted != 0 && action.execute()) setChanged();
                return inserted;
            }
            @Override public FluidStack drain(FluidStack stack, FluidAction action) { return FluidStack.EMPTY; }
            @Override public FluidStack drain(int amount, FluidAction action) { return FluidStack.EMPTY; }
        };
    }

    public IChemicalHandler chemicalPort(Direction side) {
        if (side == LineSide.FRONT.direction(facing())) return new OutputPort(side, LineSide.FRONT, fuel, GeneratorsChemicals.FUSION_FUEL);
        if (side == LineSide.BOTTOM.direction(facing())) return new OutputPort(side, LineSide.BOTTOM, oxygen, MekanismChemicals.OXYGEN);
        return null;
    }

    private final class OutputPort implements IChemicalHandler {
        private final Direction side;
        private final LineSide face;
        private final Tank output;
        private final Holder<Chemical> chemical;

        private OutputPort(Direction side, LineSide face, Tank output, Holder<Chemical> chemical) {
            this.side = side;
            this.face = face;
            this.output = output;
            this.chemical = chemical;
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
            if (tank != 0 || !available() || side != face.direction(facing())) return ChemicalStack.EMPTY;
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
        if (state.getInt("version") != 1) throw new IllegalArgumentException("Unsupported controller state version");
        water.restore(state.getLong("water"));
        fuel.restore(state.getLong("fuel"));
        oxygen.restore(state.getLong("oxygen"));
        long stored = state.getLong("energy");
        if (stored < 0) throw new IllegalArgumentException("Negative controller energy");
        devices.load(registries, state.getCompound("devices"));
        towers.load(state.getCompound("towers"));
        runtime.load(state.getCompound("runtime"));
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
        state.putInt("version", 1);
        state.putLong("water", water.amount());
        state.putLong("fuel", fuel.amount());
        state.putLong("oxygen", oxygen.amount());
        state.putLong("energy", battery.stored());
        state.putString("energy_fraction", jouleRemainder.toPlainString());
        state.putBoolean("paused", paused);
        state.putBoolean("redstone", redstoneControl);
        state.put("devices", devices.save(registries));
        state.put("towers", towers.save());
        state.put("runtime", runtime.save());
        tag.put("mcpl_state", state);
    }

    ItemStack packed(HolderLookup.Provider registries) {
        ItemStack stack = new ItemStack(McplMod.LINE_ITEM.get());
        stack.set(DataComponents.MAX_STACK_SIZE, 1);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(saveCustomOnly(registries)));
        return stack;
    }

    String pack(Player player) {
        int slot = player.getInventory().getFreeSlot();
        if (slot < 0 || level == null || !player.containerMenu.getCarried().isEmpty()) return "mcpl.error.return";
        ItemStack snapshot = packed(level.registryAccess());
        if (!level.removeBlock(worldPosition, false)) return "mcpl.error.selection";
        player.getInventory().setItem(slot, snapshot);
        player.closeContainer();
        return "mcpl.ok.packed";
    }
}
