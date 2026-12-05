package cn.mcpl.game;

import cn.mcpl.McplMod;
import cn.mcpl.core.Battery;
import cn.mcpl.core.Tank;
import cn.mcpl.game.GraphMaterial.Medium;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Set;
import java.util.function.DoubleConsumer;
import mekanism.api.Action;
import mekanism.api.MekanismAPI;
import mekanism.api.chemical.ChemicalStack;
import mekanism.api.chemical.IChemicalHandler;
import mekanism.api.radiation.IRadiationManager;
import mekanism.common.config.MekanismConfig;
import mekanism.common.lib.transmitter.TransmissionType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.Nameable;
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
import net.neoforged.neoforge.items.IItemHandler;
import org.jetbrains.annotations.Nullable;

public final class LineBlockEntity extends BlockEntity implements MenuProvider, Nameable {
    public static final long BASE_CAPACITY = LinePort.ENERGY.initialCapacity();
    public static final int INPUT_FE_LIMIT = Integer.MAX_VALUE;
    private static final int STATE_VERSION = 11;
    final Battery battery = new Battery(BASE_CAPACITY);
    final TankContainerSlots containerSlots = new TankContainerSlots();
    final LineEjector ejector = new LineEjector();
    GraphRuntime graph = new GraphRuntime(this, GraphDefinition.EMPTY, (GraphRuntime) null);
    private long graphRevision;
    private BigDecimal jouleRemainder = BigDecimal.ZERO;
    private long intakeTick = Long.MIN_VALUE;
    private int receivedThisTick;
    private boolean paused;
    private boolean redstoneControl;
    private CompoundTag frozenState;
    private boolean packing;
    private @Nullable LineMenu activeMenu;
    private @Nullable GraphDraft.Problem feedProblem;
    private int failedInlet;

    public LineBlockEntity(BlockPos pos, BlockState state) {
        super(McplMod.LINE_ENTITY.get(), pos, state);
    }

    long graphRevision() { return graphRevision; }
    @Nullable GraphDraft.Problem feedProblem() { return feedProblem; }

    Tank tank(LinePort port) { return graph.tank(port); }
    List<LinePort> ports() { return graph.ports; }

    void replaceGraph(GraphDefinition next) {
        installGraph(prepareGraph(next, Set.of()));
    }

    void replaceGraph(GraphDefinition next, Set<Integer> forcedRemovals, Player player) {
        if (forcedRemovals.isEmpty()) {
            replaceGraph(next);
            return;
        }
        if (!graph.nodes.keySet().containsAll(forcedRemovals) || next.nodes().stream().anyMatch(node -> forcedRemovals.contains(node.id()))) {
            throw new IllegalArgumentException("Forced removal must refer to an existing node absent from the new graph");
        }
        var updated = prepareGraph(next, forcedRemovals);
        long capacity = deviceCapacity(updated);
        var recovery = new ForcedNodeRemoval(player);
        for (int id : forcedRemovals.stream().sorted().toList()) recovery.collect(graph.nodes.get(id));
        containerSlots.contents(forcedRemovals).forEach(recovery::give);

        containerSlots.removeNodes(forcedRemovals);
        discardEnergyAbove(capacity);
        battery.setCapacity(capacity);
        installGraph(updated);
        recovery.returnItems(player);
        if (recovery.radiation() > 0 && ChemicalDisposal.releasesRadiation()) {
            IRadiationManager.INSTANCE.radiate(level, worldPosition, recovery.radiation());
        }
    }

    private GraphRuntime prepareGraph(GraphDefinition next, Set<Integer> forcedRemovals) {
        if (frozen() || level == null) throw new IllegalArgumentException("Controller cannot edit graphs");
        int sourceNode = containerSlots.conflictingNode(graph.definition, next, forcedRemovals);
        if (sourceNode != 0) throw new GraphDraft.Problem("mcpl.graph.draft_remove_tank_container", sourceNode);
        return new GraphRuntime(this, next, graph, forcedRemovals);
    }

    private void installGraph(GraphRuntime next) {
        graph = next;
        feedProblem = null;
        graphRevision++;
        setChanged();
        level.invalidateCapabilities(worldPosition);
    }

    String setRotaryMode(int id, int selection) {
        var node = graph.nodes.get(id);
        var modes = GraphDefinition.RotaryMode.values();
        if (node == null || node.definition().rotaryMode() == null || selection < 0 || selection >= modes.length) return "mcpl.error.selection";
        if (node.definition().rotaryMode() == modes[selection]) return "";
        try {
            replaceGraph(GraphDraft.changeRotaryMode(level, graph.definition, id, modes[selection]));
            return "";
        } catch (GraphDraft.Problem issue) {
            if (issue.key().equals("mcpl.graph.draft_remove_tank_container")) return "mcpl.error.tank_slot_occupied";
            return issue.key().equals("mcpl.graph.retune_busy") ? "mcpl.error.rotary_busy" : "mcpl.error.rotary_connections";
        } catch (IllegalArgumentException issue) {
            return "mcpl.error.rotary_connections";
        }
    }

    void importBlueprint(LineBlueprint blueprint) {
        if (!graph.definition.nodes().isEmpty()) {
            throw new IllegalArgumentException("Import a blueprint into an empty controller");
        }
        replaceGraph(blueprint.graph());
    }

    int deviceCount() {
        return graph.deviceBays().stream().mapToInt(DeviceBay::count).sum();
    }

    int deviceSlotsUsed() { return graph.deviceBays().stream().mapToInt(DeviceBay::deviceSlotsUsed).sum(); }

    int deviceSlotsRemaining() { return Math.max(0, McplConfig.controllerDeviceLimit() - deviceSlotsUsed()); }

    long deviceCapacity() { return deviceCapacity(graph); }

    private static long deviceCapacity(GraphRuntime runtime) {
        long total = BASE_CAPACITY;
        for (var bay : runtime.deviceBays()) total = Math.addExact(total, bay.addedCapacity());
        return total;
    }

    FactoryInstallers installersFor(DeviceBay bay) {
        for (var node : graph.nodes.values()) if (node.devices() == bay) return node.installers();
        return null;
    }

    void writePortView(CompoundTag view) {
        LinePort.ENERGY.writeView(view, battery.stored(), battery.capacity());
        for (LinePort port : graph.ports) {
            var tank = graph.tank(port);
            port.writeView(view, tank.amount(), tank.capacity());
        }
    }

    public static void tick(Level level, BlockPos pos, BlockState state, LineBlockEntity line) {
        line.runTick(level);
    }

    private void runTick(Level level) {
        if (frozen()) return;
        if (!containerSlots.isEmpty() && canRun()) containerSlots.tick(this);
        graph.tick(this, level);
        if (level instanceof ServerLevel server && canRun()) ejector.tick(this, server);
    }

    String toggleEjector(int selection) {
        var types = TransmissionType.values();
        if (selection < 0 || selection >= types.length) return "mcpl.error.selection";
        var type = types[selection];
        if (ports().stream().noneMatch(port -> !port.input() && port.medium() == type)) return "mcpl.error.selection";
        ejector.toggle(type);
        setChanged();
        return "";
    }

    boolean energyFits(long capacity, long added) {
        return added >= 0 && capacity >= battery.stored() && added <= capacity - battery.stored()
              && (added < capacity - battery.stored() || jouleRemainder.signum() == 0);
    }

    long energyAbove(long capacity) {
        long excess = battery.stored() - capacity;
        if (excess < 0) return 0;
        return jouleRemainder.signum() == 0 || excess == Long.MAX_VALUE ? excess : excess + 1;
    }

    void discardEnergyAbove(long capacity) {
        long excess = battery.stored() - capacity;
        if (excess > 0) battery.spend(excess);
        if (excess >= 0) jouleRemainder = BigDecimal.ZERO;
    }

    boolean paused() { return paused; }
    boolean redstoneControl() { return redstoneControl; }
    boolean frozen() { return frozenState != null; }
    boolean canRun() { return !graph.definition.nodes().isEmpty()
          && !paused && !frozen() && level != null
          && (!redstoneControl || level.hasNeighborSignal(worldPosition)); }
    void togglePause() { paused = !paused; setChanged(); }
    void toggleRedstone() { redstoneControl = !redstoneControl; setChanged(); }
    boolean contains(Player player) { return !isRemoved() && level == player.level()
          && player.distanceToSqr(worldPosition.getCenter()) <= 64 && level.getBlockEntity(worldPosition) == this; }
    @Override public @Nullable Component getCustomName() {
        String name = graph.definition.name();
        return name.isBlank() ? null : Component.literal(name);
    }

    @Override public Component getName() {
        Component name = getCustomName();
        return name == null ? getBlockState().getBlock().getName() : name;
    }

    @Override public Component getDisplayName() { return getName(); }
    @Override
    public @Nullable LineMenu createMenu(int id, Inventory inventory, Player player) {
        if (!contains(player)) return null;
        if (hasOpenMenu()) {
            player.displayClientMessage(Component.translatable("mcpl.error.controller_in_use"), true);
            return null;
        }
        activeMenu = new LineMenu(id, inventory, this);
        return activeMenu;
    }

    boolean ownsMenu(LineMenu menu) { return activeMenu == menu; }
    boolean hasOpenMenu() { return activeMenu != null && activeMenu.isOpen(); }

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

    public IFluidHandler fluidPort(Direction side) {
        var port = externalPort(TransmissionType.FLUID, side);
        if (port == null) return null;
        var layout = graph.portLayout;
        return new IFluidHandler() {
            private LinePort activePort(int tank) { return tank == 0 ? activeMaterialPort(port, side, layout) : null; }

            private GraphMaterial material(FluidStack stack) {
                return new GraphMaterial(Medium.FLUID, BuiltInRegistries.FLUID.getKey(stack.getFluid()));
            }

            @Override public int getTanks() { return 1; }

            @Override public FluidStack getFluidInTank(int tank) {
                var current = activePort(tank);
                return current == null ? FluidStack.EMPTY : new FluidStack(current.fluid(), (int) Math.min(Integer.MAX_VALUE, tank(current).amount()));
            }

            @Override public int getTankCapacity(int tank) {
                var current = activePort(tank);
                return current == null ? 0 : (int) Math.min(Integer.MAX_VALUE, tank(current).capacity());
            }

            @Override public boolean isFluidValid(int tank, FluidStack stack) {
                var current = activePort(tank);
                return current != null && current.input() && !stack.isEmpty() && stack.getComponentsPatch().isEmpty()
                      && (stack.getFluid() == current.fluid() || matchAutomaticMaterial(nodeId(current), material(stack)) != null);
            }

            @Override public int fill(FluidStack stack, FluidAction action) {
                var current = activePort(0);
                if (current == null || !current.input() || stack.isEmpty() || !stack.getComponentsPatch().isEmpty()) return 0;
                if (stack.getFluid() != current.fluid()) {
                    return (int) insertAutomaticMaterial(nodeId(current), material(stack), stack.getAmount(), action.simulate());
                }
                return (int) insertPort(current, stack.getAmount(), action.simulate());
            }

            @Override public FluidStack drain(FluidStack stack, FluidAction action) {
                var current = activePort(0);
                return current != null && !stack.isEmpty() && stack.getFluid() == current.fluid() && stack.getComponentsPatch().isEmpty()
                      ? drain(current, stack.getAmount(), action) : FluidStack.EMPTY;
            }

            @Override public FluidStack drain(int amount, FluidAction action) {
                return drain(activePort(0), amount, action);
            }

            private FluidStack drain(LinePort current, int amount, FluidAction action) {
                if (current == null || current.input()) return FluidStack.EMPTY;
                int taken = (int) extractPort(current, amount, action.simulate());
                if (taken == 0) return FluidStack.EMPTY;
                return new FluidStack(current.fluid(), taken);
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
        private final Object layout = graph.portLayout;

        private ChemicalPort(Direction side, LinePort port) {
            this.side = side;
            this.port = port;
        }

        private LinePort activePort(int tank) { return tank == 0 ? activeMaterialPort(port, side, layout) : null; }

        private GraphMaterial material(ChemicalStack stack) {
            return new GraphMaterial(Medium.CHEMICAL, MekanismAPI.CHEMICAL_REGISTRY.getKey(stack.getChemical()));
        }

        @Override public int getChemicalTanks() { return 1; }
        @Override public ChemicalStack getChemicalInTank(int tank) {
            var current = activePort(tank);
            return current == null ? ChemicalStack.EMPTY : new ChemicalStack(current.chemical(), tank(current).amount());
        }

        @Override public void setChemicalInTank(int tank, ChemicalStack stack) { throw new UnsupportedOperationException("Use insert or extract"); }

        @Override public long getChemicalTankCapacity(int tank) {
            var current = activePort(tank);
            return current == null ? 0 : tank(current).capacity();
        }

        @Override public boolean isValid(int tank, ChemicalStack stack) {
            var current = activePort(tank);
            return current != null && current.input() && !stack.isEmpty()
                  && (stack.is(current.chemical()) || matchAutomaticMaterial(nodeId(current), material(stack)) != null);
        }

        @Override public ChemicalStack insertChemical(int tank, ChemicalStack stack, Action action) {
            var current = activePort(tank);
            if (current == null || !current.input() || stack.isEmpty()) return stack;
            long inserted;
            if (stack.is(current.chemical())) {
                inserted = insertPort(current, stack.getAmount(), action.simulate());
            } else {
                inserted = insertAutomaticMaterial(nodeId(current), material(stack), stack.getAmount(), action.simulate());
            }
            return stack.copyWithAmount(stack.getAmount() - inserted);
        }

        @Override public ChemicalStack extractChemical(int tank, long amount, Action action) {
            var current = activePort(tank);
            if (current == null || current.input()) return ChemicalStack.EMPTY;
            long taken = extractPort(current, amount, action.simulate());
            if (taken == 0) return ChemicalStack.EMPTY;
            return new ChemicalStack(current.chemical(), taken);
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
        if (level != null && !level.isClientSide) level.invalidateCapabilities(worldPosition);
    }

    private void restore(CompoundTag state, HolderLookup.Provider registries) {
        if (state.getInt("version") != STATE_VERSION || !state.contains("graph", net.minecraft.nbt.Tag.TAG_COMPOUND)) {
            throw new IllegalArgumentException("Unsupported controller state format");
        }
        long stored = state.getLong(LinePort.ENERGY.key());
        if (stored < 0) throw new IllegalArgumentException("Negative controller energy");
        var fraction = new BigDecimal(state.getString("energy_fraction"));
        if (fraction.signum() < 0 || fraction.compareTo(BigDecimal.ONE) >= 0) throw new IllegalArgumentException("Invalid fractional energy");

        var data = state.getCompound("graph");
        var definition = GraphDefinition.CODEC.parse(NbtOps.INSTANCE, data.getCompound("definition"))
              .getOrThrow(IllegalArgumentException::new);
        var restored = new GraphRuntime(this, definition, data);
        restored.load(data);
        if (restored.deviceBays().stream().mapToInt(DeviceBay::deviceSlotsUsed).sum() > McplConfig.HARD_CONTROLLER_DEVICE_LIMIT) {
            throw new IllegalArgumentException("Too many installed devices");
        }
        long capacity = deviceCapacity(restored);

        graph = restored;
        graphRevision = Math.max(0, state.getLong("graph_revision"));
        battery.restore(0);
        battery.setCapacity(capacity);
        battery.restore(stored);
        jouleRemainder = fraction;
        paused = state.getBoolean("paused");
        redstoneControl = state.getBoolean("redstone");
        ejector.load(state.getCompound("auto_eject"));
        containerSlots.load(state.getCompound(state.contains("feed_containers") ? "feed_containers" : "water_sources"), restored, registries);
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        if (frozen()) {
            tag.put("mcpl_state", frozenState.copy());
            return;
        }
        CompoundTag state = new CompoundTag();
        state.putInt("version", STATE_VERSION);
        state.putLong(LinePort.ENERGY.key(), battery.stored());
        state.putString("energy_fraction", jouleRemainder.toPlainString());
        state.putBoolean("paused", paused);
        state.putBoolean("redstone", redstoneControl);
        state.put("auto_eject", ejector.save());
        state.put("graph", graph.save());
        if (!containerSlots.isEmpty()) state.put("feed_containers", containerSlots.save(registries));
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
        graph.spillChemicals(state.getCompound("graph"), release);
        return saved;
    }

    private ItemStack packed(CompoundTag snapshot) {
        ItemStack stack = new ItemStack(McplMod.CONTROLLER_ITEM.get());
        stack.set(DataComponents.MAX_STACK_SIZE, 1);
        if (!graph.definition.name().isBlank()) {
            stack.set(DataComponents.ITEM_NAME, Component.translatable("mcpl.item.configured", Component.literal(graph.definition.name())));
        }
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(snapshot));
        return stack;
    }

    public IItemHandler itemPort(Direction side) {
        var items = ports().stream().filter(port -> port.medium() == TransmissionType.ITEM && port.isOn(facing(), side)).toList();
        if (items.isEmpty()) return null;
        var layout = graph.portLayout;
        return new IItemHandler() {
            @Override public int getSlots() { return items.size(); }

            private LinePort activePort(int slot) {
                if (slot < 0 || slot >= getSlots()) return null;
                return activeMaterialPort(items.get(slot), side, layout);
            }

            private boolean accepts(LinePort port, ItemStack stack) {
                return port != null && port.input() && ItemStack.isSameItemSameComponents(port.item(), stack);
            }

            @Override public ItemStack getStackInSlot(int slot) {
                var port = activePort(slot);
                if (port == null) return ItemStack.EMPTY;
                return port.item().copyWithCount((int) tank(port).amount());
            }
            @Override public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
                var port = activePort(slot);
                if (!accepts(port, stack)) {
                    return port == null || !port.input() ? stack
                          : stack.copyWithCount(stack.getCount() - insertAutomaticItem(nodeId(port), stack, simulate));
                }
                int inserted = (int) insertPort(port, stack.getCount(), simulate);
                return stack.copyWithCount(stack.getCount() - inserted);
            }
            @Override public ItemStack extractItem(int slot, int amount, boolean simulate) {
                var port = activePort(slot);
                if (port == null || port.input()) return ItemStack.EMPTY;
                ItemStack result = port.item();
                int taken = (int) extractPort(port, Math.min(amount, result.getMaxStackSize()), simulate);
                return result.copyWithCount(taken);
            }
            @Override public int getSlotLimit(int slot) {
                var port = activePort(slot);
                return port == null ? 0 : (int) tank(port).capacity();
            }
            @Override public boolean isItemValid(int slot, ItemStack stack) {
                var port = activePort(slot);
                return accepts(port, stack) || port != null && port.input() && !stack.isEmpty() && stack.getComponentsPatch().isEmpty()
                      && matchAutomaticMaterial(nodeId(port), itemMaterial(stack)) != null;
            }
        };
    }

    private long insertPort(LinePort port, long amount, boolean simulate) {
        Tank tank = tank(port);
        long inserted = tank.insert(amount, simulate);
        if (!simulate && inserted > 0) {
            graph.recordPortMovement(this, nodeId(port), tank, inserted);
            acceptedFeed(nodeId(port));
        }
        return inserted;
    }

    long insertTankFeed(GraphDefinition.Node node, GraphDefinition.Port port, Tank tank, GraphMaterial material, long amount, boolean simulate) {
        if (!port.material().equals(material)) {
            return node.kind() == GraphDefinition.Kind.INPUT ? insertAutomaticMaterial(node.id(), material, amount, simulate) : 0;
        }
        long inserted = tank.insert(amount, simulate);
        if (!simulate && inserted > 0) {
            if (node.external()) graph.recordPortMovement(this, node.id(), tank, inserted);
            acceptedFeed(node.id());
        }
        return inserted;
    }

    long extractPort(LinePort port, long amount, boolean simulate) {
        Tank tank = tank(port);
        long reserved = canRun() ? containerSlots.reservedForContainers(this, tank) : 0;
        long taken = tank.extract(reserved == 0 ? amount : Math.min(amount, tank.amount() - reserved), simulate);
        if (!simulate && taken > 0) {
            graph.recordPortMovement(this, nodeId(port), tank, taken);
            graph.recordExtraction(nodeId(port), taken);
            setChanged();
        }
        return taken;
    }

    void portStorageChanged() { graphRevision++; }

    boolean isAutomaticInput(int id) { return graph.automaticLine != null && graph.automaticLine.hasInput(id); }

    void acceptedFeed(int id) {
        if (failedInlet == id) feedProblem = null;
        setChanged();
    }

    private static int nodeId(LinePort port) { return Integer.parseInt(port.key()); }

    private static GraphMaterial itemMaterial(ItemStack stack) {
        return new GraphMaterial(Medium.ITEM, BuiltInRegistries.ITEM.getKey(stack.getItem()));
    }

    private GraphDefinition matchAutomaticMaterial(int id, GraphMaterial material) {
        return matchAutomaticMaterial(id, material, false);
    }

    private GraphDefinition matchAutomaticMaterial(int id, GraphMaterial material, boolean report) {
        if (!isAutomaticInput(id) || level == null || level.isClientSide) return null;
        var current = graph.nodes.get(id).definition().externalPort().material();
        if (current.medium() != material.medium()) return null;
        var match = graph.automaticLine.variant(level, id, material);
        if (report && match.problem() != null) {
            feedProblem = match.problem();
            failedInlet = id;
        }
        var variant = match.graph();
        return variant != null && containerSlots.conflictingNode(graph.definition, variant, Set.of()) == 0 && graph.canRetuneMaterials(variant) ? variant : null;
    }

    int insertAutomaticItem(int id, ItemStack stack, boolean simulate) {
        return stack.isEmpty() || !stack.getComponentsPatch().isEmpty() ? 0
              : (int) insertAutomaticMaterial(id, itemMaterial(stack), stack.getCount(), simulate);
    }

    private long insertAutomaticMaterial(int id, GraphMaterial material, long amount, boolean simulate) {
        var target = matchAutomaticMaterial(id, material, !simulate);
        if (target == null) return 0;
        if (amount <= 0) return 0;
        GraphRuntime next;
        try {
            next = new GraphRuntime(this, target, graph, true);
        } catch (IllegalArgumentException unavailableRecipe) {
            return 0;
        }
        var tank = next.portTank(id);
        long inserted = tank.insert(amount, simulate);
        if (simulate || inserted == 0) return inserted;
        graph = next;
        next.recordPortMovement(this, id, tank, inserted);
        feedProblem = null;
        graphRevision++;
        setChanged();
        level.invalidateCapabilities(worldPosition);
        return inserted;
    }

    private LinePort activeMaterialPort(LinePort port, Direction side, Object layout) {
        if (layout != graph.portLayout || !available() || !port.isOn(facing(), side)) return null;
        // An automatic material change keeps the node IDs, media and face bindings.
        return graph.ports.stream().filter(current -> port.key().equals(current.key())).findFirst().orElse(null);
    }

    private LinePort externalPort(TransmissionType medium, Direction side) {
        if (medium == TransmissionType.ENERGY) {
            return graph.energyPorts.stream().filter(port -> port.isOn(facing(), side)).findFirst().orElse(null);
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
