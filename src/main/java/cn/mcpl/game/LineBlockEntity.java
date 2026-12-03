package cn.mcpl.game;

import cn.mcpl.McplMod;
import cn.mcpl.core.Battery;
import cn.mcpl.core.Tank;
import cn.mcpl.integration.MekDevices.Type;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.List;
import java.util.function.DoubleConsumer;
import mekanism.api.Action;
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
import net.minecraft.nbt.NbtOps;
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
import org.jetbrains.annotations.Nullable;

public final class LineBlockEntity extends BlockEntity implements MenuProvider {
    public static final long BASE_CAPACITY = LinePort.ENERGY.initialCapacity();
    public static final int INPUT_FE_LIMIT = 100_000;
    private static final List<LinePort> DEFAULT_ENERGY_PORTS = GraphDefinition.EMPTY.energyPorts();
    private final HashMap<String, Tank> portTanks = new HashMap<>();
    final Battery battery = new Battery(BASE_CAPACITY);
    final DeviceBay devices = new DeviceBay(this);
    final TowerBay towers = new TowerBay(this);
    private LineDefinition definition;
    FusionRuntime runtime;
    ItemMachineRuntime workshop;
    GraphRuntime graph;
    private FusionLayout fusionLayout;
    private List<LinePort> fusionPorts = List.of();
    private long graphRevision;
    private BigDecimal jouleRemainder = BigDecimal.ZERO;
    private long intakeTick = Long.MIN_VALUE;
    private int receivedThisTick;
    private boolean paused;
    private boolean redstoneControl;
    private CompoundTag frozenState;
    private boolean packing;
    private @Nullable LineMenu activeMenu;

    public LineBlockEntity(BlockPos pos, BlockState state) {
        super(McplMod.LINE_ENTITY.get(), pos, state);
        configure(LineDefinition.EMPTY);
    }

    private void configure(LineDefinition definition) {
        if (this.definition == definition) return;
        this.definition = definition;
        runtime = definition == LineDefinition.FUSION ? new FusionRuntime(this) : null;
        setFusionLayout(definition == LineDefinition.FUSION ? FusionLayout.builtin() : null);
        workshop = definition == LineDefinition.ENRICHMENT ? new ItemMachineRuntime(this) : null;
        portTanks.clear();
        for (LinePort port : definition.ports()) {
            switch (port.medium()) {
                case FLUID -> portTanks.put(port.key(), new Tank(port.initialCapacity()));
                case CHEMICAL -> portTanks.put(port.key(), new ChemicalStore(port.initialCapacity(), port::chemical));
                case ITEM -> portTanks.put(port.key(), port.input() ? workshop.input : workshop.output);
                default -> { }
            }
        }
    }

    public LineDefinition definition() { return definition; }
    long graphRevision() { return graphRevision; }

    Tank tank(LinePort port) {
        return graph == null || port.medium() == TransmissionType.ENERGY ? portTanks.get(port.key()) : graph.tank(port);
    }

    List<LinePort> ports() { return graph != null ? graph.ports : fusionLayout != null ? fusionPorts : definition.ports(); }
    FusionLayout fusionLayout() { return fusionLayout; }
    boolean discardsOxygen() {
        return fusionLayout != null && fusionLayout.discardOxygen()
              && ChemicalDisposal.canDiscard(new ChemicalStack(FusionPort.OXYGEN.chemical(), 1));
    }

    private void setFusionLayout(FusionLayout layout) {
        fusionLayout = layout;
        fusionPorts = layout == null ? List.of() : layout.ports();
    }

    void editFusionLayout(FusionLayout layout) {
        if (runtime == null || frozen() || level == null) throw new IllegalArgumentException("Not a D-T controller");
        setFusionLayout(layout);
        graphRevision++;
        setChanged();
        level.invalidateCapabilities(worldPosition);
    }

    void replaceGraph(GraphDefinition next) {
        if (definition != LineDefinition.EMPTY || frozen() || level == null) throw new IllegalArgumentException("Controller cannot edit graphs");
        graph = new GraphRuntime(this, next, graph);
        graphRevision++;
        setChanged();
        level.invalidateCapabilities(worldPosition);
    }

    void importBlueprint(LineBlueprint blueprint) {
        if (definition != LineDefinition.EMPTY || (graph != null && !graph.definition.nodes().isEmpty())) {
            throw new IllegalArgumentException("Import a blueprint into an empty controller");
        }
        replaceGraph(blueprint.graph());
    }

    int deviceCount() {
        return devices.count() + (graph == null ? 0 : graph.deviceBays().stream().mapToInt(DeviceBay::count).sum());
    }

    long deviceCapacity() {
        long total = Math.addExact(BASE_CAPACITY, devices.addedCapacity());
        if (graph != null) for (var bay : graph.deviceBays()) total = Math.addExact(total, bay.addedCapacity());
        return total;
    }

    FactoryInstallers installersFor(DeviceBay bay) {
        if (workshop != null && bay == devices) return workshop.installers;
        if (graph != null) for (var node : graph.nodes.values()) if (node.devices() == bay) return node.installers();
        return null;
    }

    void writePortView(CompoundTag view) {
        LinePort.ENERGY.writeView(view, battery.stored(), battery.capacity());
        for (LinePort port : definition.ports()) {
            var storage = tank(port);
            if (storage != null) port.writeView(view, storage.amount(), storage.capacity());
        }
        if (graph != null) for (LinePort port : graph.ports) {
            var tank = graph.tank(port);
            port.writeView(view, tank.amount(), tank.capacity());
        }
    }

    public static void tick(Level level, BlockPos pos, BlockState state, LineBlockEntity line) {
        line.runTick(level);
    }

    private void runTick(Level level) {
        if (frozenState != null) return;
        devices.finishMaintenance();
        if (workshop != null) workshop.tick(level);
        if (runtime != null) runtime.tick(level);
        if (graph != null) graph.tick(this, level);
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
    boolean canRun() { return (definition != LineDefinition.EMPTY || graph != null && !graph.definition.nodes().isEmpty())
          && !paused && !frozen() && level != null
          && (!redstoneControl || level.hasNeighborSignal(worldPosition)); }
    void togglePause() { paused = !paused; setChanged(); }
    void toggleRedstone() { redstoneControl = !redstoneControl; setChanged(); }
    boolean contains(Player player) { return !isRemoved() && level == player.level()
          && player.distanceToSqr(worldPosition.getCenter()) <= 64 && level.getBlockEntity(worldPosition) == this; }
    boolean enrichment() { return workshop != null; }
    boolean accepts(Type type) { return definition.cards().stream().anyMatch(card -> card.node().device() == type); }
    @Override public Component getDisplayName() {
        if (graph != null && !graph.definition.name().isBlank()) return Component.literal(graph.definition.name());
        if (fusionLayout != null && !fusionLayout.name().isBlank()) return Component.literal(fusionLayout.name());
        return definition.title();
    }
    @Override
    public @Nullable LineMenu createMenu(int id, Inventory inventory, Player player) {
        if (!contains(player)) return null;
        if (activeMenu != null && activeMenu.isOpen()) {
            player.displayClientMessage(Component.translatable("mcpl.error.controller_in_use"), true);
            return null;
        }
        activeMenu = new LineMenu(id, inventory, this);
        return activeMenu;
    }

    boolean ownsMenu(LineMenu menu) { return activeMenu == menu; }

    void closeMenu(LineMenu menu) {
        if (ownsMenu(menu)) activeMenu = null;
    }

    Direction facing() { return getBlockState().getValue(BlockStateProperties.HORIZONTAL_FACING); }
    private boolean available() { return level != null && !level.isClientSide && !isRemoved() && !frozen(); }

    public IEnergyStorage energyPort(Direction side) {
        var port = externalPort(TransmissionType.ENERGY, side);
        if (port == null) return null;
        return new IEnergyStorage() {
            @Override public int receiveEnergy(int limit, boolean simulate) {
                return canReceive() ? receiveFe(limit, simulate) : 0;
            }
            @Override public int extractEnergy(int max, boolean simulate) { return 0; }
            @Override public int getEnergyStored() { return inFe(battery.stored()); }
            @Override public int getMaxEnergyStored() { return inFe(battery.capacity()); }
            @Override public boolean canExtract() { return false; }
            @Override public boolean canReceive() { return available() && port == externalPort(port.medium(), side); }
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
        var port = externalPort(TransmissionType.FLUID, side);
        if (port == null) return null;
        Tank storage = tank(port);
        return new IFluidHandler() {
            @Override public int getTanks() { return 1; }
            @Override public FluidStack getFluidInTank(int tank) {
                return tank == 0 && bound(port, side) && storage.amount() > 0 ? new FluidStack(port.fluid(), (int) storage.amount()) : FluidStack.EMPTY;
            }
            @Override public int getTankCapacity(int tank) { return tank == 0 ? (int) storage.capacity() : 0; }
            @Override public boolean isFluidValid(int tank, FluidStack stack) { return tank == 0 && port.input() && stack.getFluid() == port.fluid() && stack.getComponentsPatch().isEmpty(); }
            @Override public int fill(FluidStack stack, FluidAction action) {
                if (!bound(port, side) || !isFluidValid(0, stack)) return 0;
                int inserted = (int) storage.insert(stack.getAmount(), action.simulate());
                if (inserted != 0 && action.execute()) setChanged();
                return inserted;
            }
            @Override public FluidStack drain(FluidStack stack, FluidAction action) {
                return stack.getFluid() == port.fluid() && stack.getComponentsPatch().isEmpty()
                      ? drain(stack.getAmount(), action) : FluidStack.EMPTY;
            }
            @Override public FluidStack drain(int amount, FluidAction action) {
                if (port.input() || !bound(port, side)) return FluidStack.EMPTY;
                int taken = (int) storage.extract(amount, action.simulate());
                if (taken == 0) return FluidStack.EMPTY;
                if (action.execute()) setChanged();
                return new FluidStack(port.fluid(), taken);
            }
        };
    }

    public IChemicalHandler chemicalPort(Direction side) {
        var port = externalPort(TransmissionType.CHEMICAL, side);
        return port == null ? null : new ChemicalPort(side, port);
    }

    private final class ChemicalPort implements IChemicalHandler {
        private final Direction side;
        private final LinePort port;
        private final Tank output;
        private final Holder<Chemical> chemical;

        private ChemicalPort(Direction side, LinePort port) {
            this.side = side;
            this.port = port;
            this.output = tank(port);
            this.chemical = port.chemical();
        }

        @Override public int getChemicalTanks() { return 1; }
        @Override public ChemicalStack getChemicalInTank(int tank) {
            return tank == 0 && bound(port, side) && output.amount() > 0 ? new ChemicalStack(chemical, output.amount()) : ChemicalStack.EMPTY;
        }
        @Override public void setChemicalInTank(int tank, ChemicalStack stack) { throw new UnsupportedOperationException("Use insert or extract"); }
        @Override public long getChemicalTankCapacity(int tank) { return tank == 0 ? output.capacity() : 0; }
        @Override public boolean isValid(int tank, ChemicalStack stack) { return tank == 0 && port.input() && stack.is(chemical); }
        @Override public ChemicalStack insertChemical(int tank, ChemicalStack stack, Action action) {
            if (!bound(port, side) || !isValid(tank, stack)) return stack;
            long inserted = output.insert(stack.getAmount(), action.simulate());
            if (inserted > 0 && action.execute()) setChanged();
            return stack.copyWithAmount(stack.getAmount() - inserted);
        }
        @Override public ChemicalStack extractChemical(int tank, long amount, Action action) {
            if (tank != 0 || port.input() || !bound(port, side)) return ChemicalStack.EMPTY;
            long taken = output.extract(amount, action.simulate());
            if (taken == 0) return ChemicalStack.EMPTY;
            if (action.execute()) setChanged();
            return new ChemicalStack(chemical, taken);
        }
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        if (!tag.contains("mcpl_state") && !tag.contains(LineBlock.DEFINITION_TAG)) return;
        CompoundTag state = tag.getCompound("mcpl_state");
        if (!tag.contains("mcpl_state")) {
            state.putInt("version", 4);
            state.putString("definition", tag.getString(LineBlock.DEFINITION_TAG));
        }
        try {
            restore(FusionMigration.needed(state) ? FusionMigration.upgrade(state) : state, registries);
            frozenState = null;
        } catch (IllegalArgumentException | ArithmeticException error) {
            frozenState = state.copy();
            com.mojang.logging.LogUtils.getLogger().warn("Preserving invalid MCPL state at {}", worldPosition, error);
        }
        if (level != null && !level.isClientSide) level.invalidateCapabilities(worldPosition);
    }

    void restore(CompoundTag state, HolderLookup.Provider registries) {
        int version = state.getInt("version");
        if (version < 1 || version > FusionMigration.VERSION) throw new IllegalArgumentException("Unsupported controller state version");
        graph = null;
        configure(version >= 4 ? LineDefinition.byId(state.getString("definition"))
              : state.getBoolean("enrichment") ? LineDefinition.ENRICHMENT : LineDefinition.FUSION);
        if (version == FusionMigration.VERSION && runtime != null) throw new IllegalArgumentException("Expected a graph for D-T state");
        if (runtime != null) setFusionLayout(state.contains("fusion_layout")
              ? FusionLayout.CODEC.parse(NbtOps.INSTANCE, state.get("fusion_layout")).getOrThrow(IllegalArgumentException::new) : FusionLayout.builtin());
        for (LinePort port : definition.ports()) {
            if (port.medium() == TransmissionType.FLUID || port.medium() == TransmissionType.CHEMICAL) tank(port).restore(state.getLong(port.key()));
        }
        long stored = state.getLong(LinePort.ENERGY.key());
        if (stored < 0) throw new IllegalArgumentException("Negative controller energy");
        devices.load(registries, state.getCompound("devices"));
        towers.load(state.getCompound("towers"));
        if (workshop != null) workshop.load(state.getCompound("workshop"));
        if (runtime != null) runtime.load(state.getCompound("runtime"));
        graphRevision = Math.max(0, state.getLong("graph_revision"));
        if (state.contains("graph")) {
            if (version < 5 || definition != LineDefinition.EMPTY) throw new IllegalArgumentException("Invalid graph controller");
            var data = state.getCompound("graph");
            var definition = GraphDefinition.CODEC.parse(NbtOps.INSTANCE, data.get("definition"))
                  .getOrThrow(IllegalArgumentException::new);
            graph = new GraphRuntime(this, definition, data);
            graph.load(registries, data);
            graphRevision = Math.max(1, state.getLong("graph_revision"));
        }
        if (deviceCount() > DeviceBay.MAX_DEVICES) throw new IllegalArgumentException("Too many installed devices");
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
        state.putInt("version", runtime == null ? FusionMigration.VERSION : 6);
        state.putString("definition", definition.id());
        for (LinePort port : definition.ports()) {
            if (port.medium() == TransmissionType.FLUID || port.medium() == TransmissionType.CHEMICAL) state.putLong(port.key(), tank(port).amount());
        }
        state.putLong(LinePort.ENERGY.key(), battery.stored());
        state.putString("energy_fraction", jouleRemainder.toPlainString());
        state.putBoolean("paused", paused);
        state.putBoolean("redstone", redstoneControl);
        state.put("devices", devices.save(registries));
        state.put("towers", towers.save());
        if (workshop != null) state.put("workshop", workshop.save());
        if (runtime != null) state.put("runtime", runtime.save());
        if (fusionLayout != null) state.put("fusion_layout", FusionLayout.CODEC.encodeStart(NbtOps.INSTANCE, fusionLayout).getOrThrow());
        if (graph != null) {
            state.put("graph", graph.save(registries));
        }
        state.putLong("graph_revision", graphRevision);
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
        portTanks.forEach((key, tank) -> ChemicalDisposal.spillStore(state, key, tank, release));
        if (runtime != null) runtime.spillChemicals(state.getCompound("runtime"), release);
        if (graph != null) graph.spillChemicals(state.getCompound("graph"), release);
        var items = new ItemStackHandler(DeviceBay.SLOTS);
        for (int slot = 0; slot < items.getSlots(); slot++) {
            items.setStackInSlot(slot, ChemicalDisposal.spillContainer(devices.items.getStackInSlot(slot), release));
        }
        state.getCompound("devices").put("items", items.serializeNBT(registries));
        return saved;
    }

    private ItemStack packed(CompoundTag snapshot) {
        ItemStack stack = LineBlock.controllerItem(definition);
        stack.set(DataComponents.MAX_STACK_SIZE, 1);
        if (graph != null && !graph.definition.name().isBlank()) {
            stack.set(DataComponents.ITEM_NAME, Component.translatable("mcpl.item.configured", Component.literal(graph.definition.name())));
        }
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(snapshot));
        return stack;
    }

    public IItemHandler itemPort(Direction side) {
        var items = ports().stream().filter(port -> port.medium() == TransmissionType.ITEM && port.isOn(facing(), side)).toList();
        if (items.isEmpty()) return null;
        var itemLayout = graph == null ? null : graph.itemPortLayout;
        return new IItemHandler() {
            @Override public int getSlots() { return items.size(); }

            private LinePort activePort(int slot) {
                if (slot < 0 || slot >= getSlots()) return null;
                var port = items.get(slot);
                if (bound(port, side)) return port;
                if (graph == null || itemLayout != graph.itemPortLayout || !available() || !port.isOn(facing(), side)) return null;
                // An automatic material change keeps the node IDs and face bindings.
                return graph.ports.stream().filter(current -> port.key().equals(current.key())).findFirst().orElse(null);
            }

            private boolean accepts(LinePort port, ItemStack stack) {
                return port != null && port.input() && ItemStack.isSameItemSameComponents(port.item(), stack);
            }

            @Override public ItemStack getStackInSlot(int slot) {
                var port = activePort(slot);
                if (port == null) return ItemStack.EMPTY;
                ItemStack stack = port.item();
                return stack.copyWithCount((int) Math.min(tank(port).amount(), stack.getMaxStackSize()));
            }
            @Override public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
                var port = activePort(slot);
                if (!accepts(port, stack)) {
                    int id = autoOrePort(port);
                    return id == 0 ? stack : stack.copyWithCount(stack.getCount() - insertOre(id, stack, simulate));
                }
                int inserted = (int) tank(port).insert(stack.getCount(), simulate);
                if (!simulate && inserted != 0) setChanged();
                return stack.copyWithCount(stack.getCount() - inserted);
            }
            @Override public ItemStack extractItem(int slot, int amount, boolean simulate) {
                var port = activePort(slot);
                if (port == null || port.input()) return ItemStack.EMPTY;
                ItemStack result = port.item();
                int taken = (int) tank(port).extract(Math.min(amount, result.getMaxStackSize()), simulate);
                if (!simulate && taken != 0) setChanged();
                return result.copyWithCount(taken);
            }
            @Override public int getSlotLimit(int slot) { return slot >= 0 && slot < getSlots() ? 64 : 0; }
            @Override public boolean isItemValid(int slot, ItemStack stack) {
                var port = activePort(slot);
                int ore = autoOrePort(port);
                return accepts(port, stack) || ore != 0 && chooseOre(ore, stack) != null;
            }
        };
    }

    boolean isAutoOreInput(int id) { return graph != null && graph.definition.autoOreInput() == id && id != 0; }

    private int autoOrePort(LinePort port) {
        if (port == null || !port.input() || graph == null) return 0;
        int id = graph.definition.autoOreInput();
        return id != 0 && port.key().equals(Integer.toString(id)) ? id : 0;
    }

    private GraphDefinition chooseOre(int id, ItemStack stack) {
        if (!isAutoOreInput(id) || level == null || level.isClientSide || !graph.oreLine.idle(graph)) return null;
        return graph.oreLine.variant(level, stack);
    }

    int insertOre(int id, ItemStack stack, boolean simulate) {
        var target = chooseOre(id, stack);
        if (target == null) return 0;
        int inserted = Math.min(stack.getCount(), ItemMachineRuntime.BUFFER_CAPACITY);
        if (simulate || inserted == 0) return inserted;
        GraphRuntime next;
        try {
            next = new GraphRuntime(this, target, graph, true);
        } catch (IllegalArgumentException unavailableRecipe) {
            return 0;
        }
        inserted = (int) next.nodes.get(id).output().insert(inserted, false);
        graph = next;
        graphRevision++;
        setChanged();
        level.invalidateCapabilities(worldPosition);
        return inserted;
    }

    private boolean bound(LinePort port, Direction side) {
        return available() && port.isOn(facing(), side) && ports().stream().anyMatch(candidate -> candidate == port);
    }

    private LinePort externalPort(TransmissionType medium, Direction side) {
        if (definition == LineDefinition.EMPTY && medium == TransmissionType.ENERGY) {
            var power = graph == null ? DEFAULT_ENERGY_PORTS : graph.energyPorts;
            return power.stream().filter(port -> port.isOn(facing(), side)).findFirst().orElse(null);
        }
        return ports().stream().filter(candidate -> candidate.medium() == medium && candidate.isOn(facing(), side)).findFirst().orElse(null);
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
