package cn.mcpl.line;

import cn.mcpl.line.recovery.ForcedNodeRemoval;
import cn.mcpl.McplMod;
import cn.mcpl.config.McplConfig;
import cn.mcpl.core.Battery;
import cn.mcpl.core.Tank;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDraft;
import cn.mcpl.graph.GraphMaterial;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.graph.LinePort;
import cn.mcpl.line.blueprint.BalancedBlueprint;
import cn.mcpl.line.device.DeviceBay;
import cn.mcpl.line.menu.LineMenu;
import cn.mcpl.line.tower.TowerRuntime;
import cn.mcpl.network.LinePackets;
import cn.mcpl.network.ProductionPackets;
import cn.mcpl.line.processing.ProductionReport;
import cn.mcpl.persistence.ControllerSaves;
import cn.mcpl.persistence.PackedControllerItem;
import cn.mcpl.storage.ChemicalDisposal;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.DoubleConsumer;
import mekanism.api.chemical.IChemicalHandler;
import mekanism.api.radiation.IRadiationManager;
import mekanism.common.config.MekanismConfig;
import mekanism.common.lib.transmitter.TransmissionType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentUtils;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.Nameable;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import net.neoforged.neoforge.items.IItemHandler;
import org.jetbrains.annotations.Nullable;

/** 持有控制器的产线运行状态、电池和容器槽，提供存档、菜单和对外接入入口。 */
public final class LineBlockEntity extends BlockEntity implements MenuProvider, Nameable {
    public static final long BASE_CAPACITY = 1_000_000;
    public static final int INPUT_FE_LIMIT = Integer.MAX_VALUE;
    final Battery battery = new Battery(BASE_CAPACITY);
    final TankContainerSlots containerSlots = new TankContainerSlots();
    final LineEjector ejector = new LineEjector();
    private final LineCapabilities capabilities = new LineCapabilities(this);
    private final DeviceBay.Host deviceHost = new DeviceHost();
    private final TowerRuntime.Host processingHost = new ProcessingHostAdapter();
    GraphRuntime graph = new GraphRuntime(this, GraphDefinition.EMPTY, null);
    private long graphRevision;
    private String equipmentTarget = "";

    String equipmentTarget() { return equipmentTarget; }

    /** 两次都校验当前空图和配方，预览不提交运行图，确认也不能替换已有产线。 */
    void importTarget(BalancedBlueprint target, boolean apply) {
        if (!graph.definition.nodes().isEmpty() || !equipmentTarget.isEmpty() || target.graph().nodes().isEmpty()) {
            throw new IllegalArgumentException("Balanced blueprint requires an empty controller and a nonempty layout");
        }
        var next = prepareGraph(target.graph(), Set.of());
        if (apply) {
            equipmentTarget = target.encode();
            installGraph(next);
        }
    }

    /** 清除目标不经过拆机或换图流程，保留实体设备、库存和在制批次。 */
    void clearTarget() {
        if (equipmentTarget.isEmpty()) throw new IllegalArgumentException("No equipment target");
        equipmentTarget = "";
        graphRevision++;
        setChanged();
    }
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

    /** 先验证新运行图，再回收被强制删除的节点。候选图校验失败时保留现有设备与库存。 */
    ForcedNodeRemoval replaceGraph(GraphDefinition next, Set<Integer> forcedRemovals, Player player, ForcedNodeRemoval approved) {
        if (forcedRemovals.isEmpty()) {
            replaceGraph(next);
            return null;
        }
        if (!graph.nodes.keySet().containsAll(forcedRemovals) || next.nodes().stream().anyMatch(node -> forcedRemovals.contains(node.id()))) {
            throw new IllegalArgumentException("Forced removal must refer to an existing node absent from the new graph");
        }
        var updated = prepareGraph(next, forcedRemovals);
        long capacity = deviceCapacity(updated);
        var recovery = new ForcedNodeRemoval(player);
        for (int id : forcedRemovals.stream().sorted().toList()) recovery.collect(graph.nodes.get(id));
        containerSlots.contents(forcedRemovals).forEach(recovery::give);

        recovery.energy(battery.stored(), capacity, jouleRemainder.signum() > 0);
        // 预览、背包空间改变或产线继续加工时都不提交。仅执行刚重新计算的计划。
        if (!recovery.sameImpact(approved)) return recovery;
        containerSlots.removeNodes(forcedRemovals);
        discardEnergyAbove(capacity);
        battery.setCapacity(capacity);
        installGraph(updated);
        recovery.returnItems(player);
        if (recovery.radiation() > 0 && ChemicalDisposal.releasesRadiation()) {
            IRadiationManager.INSTANCE.radiate(level, worldPosition, recovery.radiation());
        }
        return null;
    }

    private GraphRuntime prepareGraph(GraphDefinition next, Set<Integer> forcedRemovals) {
        if (frozen() || level == null) throw new IllegalArgumentException("Controller cannot edit graphs");
        int sourceNode = containerSlots.conflictingNode(graph.definition, next, forcedRemovals);
        if (sourceNode != 0) throw new GraphDraft.Problem("mcpl.graph.draft_remove_tank_container", sourceNode);
        return new GraphRuntime(this, next, graph, forcedRemovals);
    }

    private void installGraph(GraphRuntime next) {
        // 清空整条产线时清除关联目标。局部改图保留清单，由清单明确标注无法匹配的工序。
        if (next.definition.nodes().isEmpty()) equipmentTarget = "";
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

    /** 只读取已应用的布局和生效设备，自动换料时不把运行中的临时配方锁进蓝图。 */
    BalancedBlueprint exportBalancedBlueprint() {
        var groups = new ArrayList<BalancedBlueprint.Group>();
        var towers = new ArrayList<BalancedBlueprint.TowerBank>();
        for (var state : graph.nodes.values()) {
            int id = state.definition().id();
            if (state.towers() != null) {
                towers.add(state.towers().blueprintTarget(id));
            } else if (state.devices() != null) {
                // 加工批次不影响配置，排队的升级和工厂转换则会改变下一批设备。
                if (state.devices().upgradeMaintenancePending() || state.installers() != null && state.installers().busy()) {
                    throw new IllegalStateException("Wait for pending maintenance at node " + id);
                }
                for (var group : state.devices().groups()) {
                    groups.add(new BalancedBlueprint.Group(id, group.spec(), group.count()));
                }
            }
        }
        return new BalancedBlueprint(graph.definition, groups, towers);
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

    void writePortView(CompoundTag view) {
        LinePort.ENERGY.writeView(view, battery.stored(), battery.capacity());
        // 字段存在表示服务端支持缩容退件，值用于提示不足一焦耳的余量。
        view.putBoolean("upgrade_energy_fraction", jouleRemainder.signum() > 0);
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
        // 容器优先供料和收料，图内转运与加工随后结算，主动弹出最后处理剩余库存。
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

    DeviceBay.Host deviceHost() { return deviceHost; }

    /** 为设备仓提供控制器级额度、供电和缩容校验，运行图与菜单状态留在控制器侧。 */
    private final class DeviceHost implements DeviceBay.Host {
        @Override public BlockPos position() { return getBlockPos(); }
        @Override public int deviceSlotsRemaining() { return LineBlockEntity.this.deviceSlotsRemaining(); }
        @Override public long deviceCapacity() { return LineBlockEntity.this.deviceCapacity(); }
        @Override public long batteryCapacity() { return battery.capacity(); }
        @Override public boolean energyFits(long capacity, long added) { return LineBlockEntity.this.energyFits(capacity, added); }
        @Override public void setChanged() { LineBlockEntity.this.setChanged(); }

        @Override public void updateBattery(long capacity, long added) {
            battery.setCapacity(capacity);
            if (added != 0) battery.add(added, false);
        }

        @Override public void shrinkBatteryAfterRemoval(long capacity) {
            discardEnergyAbove(capacity);
            battery.setCapacity(capacity);
        }

        @Override public boolean factoryConversionPending(DeviceBay bay) {
            for (var node : graph.nodes.values()) {
                if (node.devices() == bay) {
                    var installers = node.installers();
                    return installers != null && installers.busy();
                }
            }
            return false;
        }

        @Override public Map<Tank, Long> deviceTankCapacities(DeviceBay bay, Map<DeviceBay.Group, Integer> removals) {
            return graph.deviceTankCapacities(bay, removals);
        }

        @Override public Component bufferShortfall(Tank tank, long excess) { return graph.bufferShortfall(tank, excess); }
    }

    TowerRuntime.Host processingHost() { return processingHost; }

    /** 为所有加工节点提供运行环境，并为蒸馏塔接入装机检查，产线运行图仍由控制器管理。 */
    private final class ProcessingHostAdapter implements TowerRuntime.Host {
        @Override public Level level() { return getLevel(); }
        @Override public BlockPos position() { return getBlockPos(); }
        @Override public Battery battery() { return battery; }
        @Override public boolean canRun() { return LineBlockEntity.this.canRun(); }
        @Override public int towerCount() { return graph.towerCount(); }
        @Override public boolean hasTowerContainer(int node, int tower) { return containerSlots.hasTower(node, tower); }
        @Override public void setChanged() { LineBlockEntity.this.setChanged(); }

        @Override public boolean acceptHeaterEnergy(long energy) {
            if (!energyFits(battery.capacity(), energy)) return false;
            battery.add(energy, false);
            return true;
        }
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
        activeMenu = new LineMenu(id, inventory, new MenuAccess());
        return activeMenu;
    }

    boolean hasOpenMenu() { return activeMenu != null && activeMenu.isOpen(); }

    void closeMenu(LineMenu menu) {
        if (activeMenu == menu) activeMenu = null;
    }

    /** 连接当前控制器和菜单会话，保留设备仓、运行图和储罐的包内访问。 */
    private final class MenuAccess implements LineMenu.ServerAccess {
        @Override public boolean owns(LineMenu menu, Player player) { return activeMenu == menu && contains(player); }
        @Override public void close(LineMenu menu) { closeMenu(menu); }
        @Override public boolean frozen() { return LineBlockEntity.this.frozen(); }
        @Override public long revision() { return graphRevision(); }
        @Override public CompoundTag production(ProductionPackets.Request request) {
            return ProductionReport.calculate(level, graph.definition, graph.nodes, request, deviceSlotsRemaining(),
                  LineBlockEntity.this::exportBalancedBlueprint);
        }

        @Override public void applyProduction(String target) {
            // 只替换物资清单。绝不走空控制器的蓝图导入流程，避免重建运行图和正在加工的批次。
            equipmentTarget = target;
            graphRevision++;
            setChanged();
        }

        @Override public ForcedNodeRemoval replaceGraph(GraphDefinition graph, Set<Integer> forcedRemovals, Player player, ForcedNodeRemoval approved) {
            return LineBlockEntity.this.replaceGraph(graph, forcedRemovals, player, approved);
        }

        @Override public String copyTarget() { return exportBalancedBlueprint().encode(); }
        @Override public void target(BalancedBlueprint plan, boolean apply) { importTarget(plan, apply); }
        @Override public void clearTarget() { LineBlockEntity.this.clearTarget(); }

        @Override public void importBlueprint(LineBlueprint blueprint) {
            LineBlockEntity.this.importBlueprint(blueprint);
        }

        @Override public LineMenu.Feedback command(LineMenu menu, Player player, LinePackets.Command packet, int options) {
            return new ControllerInventory(LineBlockEntity.this, menu).command(player, packet, options);
        }

        @Override public LineMenu.Feedback quickMove(LineMenu menu, Player player, LinePackets.Command packet, Slot source) {
            return new ControllerInventory(LineBlockEntity.this, menu).quickMove(player, packet, source);
        }

        @Override public LineMenu.Feedback applyUpgrades(LineMenu menu, LinePackets.UpgradePlan request) {
            return new ControllerInventory(LineBlockEntity.this, menu).planUpgrades(request.node(), request.targets());
        }

        @Override public List<Component> debugFill(Player player, LinePackets.DebugFill packet) {
            if (!LineDebugCommands.enabled(player)) return List.of(Component.translatable("mcpl.debug.required"));
            if (packet.revision() != graphRevision()) return List.of(Component.translatable("mcpl.graph.stale"));
            var messages = new ArrayList<Component>();
            try {
                var result = LineDebugCommands.fillController(LineBlockEntity.this, packet.loadout(), messages::add);
                messages.addFirst(result.summary());
            } catch (CommandSyntaxException error) {
                messages.add(ComponentUtils.fromMessage(error.getRawMessage()));
            }
            return messages;
        }

        @Override public CompoundTag snapshot(Player owner) { return ControllerMenuSnapshot.capture(LineBlockEntity.this, owner); }
    }

    Direction facing() { return getBlockState().getValue(BlockStateProperties.HORIZONTAL_FACING); }
    boolean capabilitiesAvailable() { return level != null && !level.isClientSide && !isRemoved() && !frozen(); }

    public @Nullable IEnergyStorage energyPort(Direction side) { return capabilities.energyPort(side); }
    public @Nullable IFluidHandler fluidPort(Direction side) { return capabilities.fluidPort(side); }
    public @Nullable IChemicalHandler chemicalPort(Direction side) { return capabilities.chemicalPort(side); }
    public @Nullable IItemHandler itemPort(Direction side) { return capabilities.itemPort(side); }

    private static BigDecimal feRatio() { return BigDecimal.valueOf(MekanismConfig.general.forgeConversionRate.get()); }

    static int inFe(long joules) {
        return BigDecimal.valueOf(joules).divide(feRatio(), 0, RoundingMode.DOWN)
              .min(BigDecimal.valueOf(Integer.MAX_VALUE)).intValue();
    }

    int receiveFe(int limit, boolean simulate) {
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

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        var state = ControllerSaves.payload(tag);
        if (state == null) return;
        try {
            restore(ControllerSaves.read(state), registries);
            frozenState = null;
        } catch (IllegalArgumentException | ArithmeticException error) {
            // 恢复失败时冻结控制器并保留原始数据，避免下次保存覆盖故障存档。
            frozenState = state.copy();
            com.mojang.logging.LogUtils.getLogger().warn("Preserving invalid MCPL state at {}", worldPosition, error);
        }
        if (level != null && !level.isClientSide) level.invalidateCapabilities(worldPosition);
    }

    private void restore(ControllerSaves.State state, HolderLookup.Provider registries) {
        var restored = GraphRuntime.restore(this, state.graph());
        if (restored.deviceBays().stream().mapToInt(DeviceBay::deviceSlotsUsed).sum() > McplConfig.HARD_CONTROLLER_DEVICE_LIMIT) {
            throw new IllegalArgumentException("Too many installed devices");
        }
        long capacity = deviceCapacity(restored);
        containerSlots.load(state.containers(), restored, registries);

        graph = restored;
        graphRevision = state.graphRevision();
        equipmentTarget = state.equipmentTarget();
        // 充电上限取当前设备容量，存档里的超额电量仍可继续消耗。
        battery.restore(0);
        battery.setCapacity(capacity);
        battery.restore(state.storedEnergy());
        jouleRemainder = state.energyFraction();
        paused = state.paused();
        redstoneControl = state.redstoneControl();
        ejector.load(state.autoEject());
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        if (frozen()) {
            ControllerSaves.writeFrozen(tag, frozenState);
            return;
        }
        ControllerSaves.write(tag, new ControllerSaves.State(battery.stored(), jouleRemainder, paused, redstoneControl,
              graphRevision, ejector.save(), graph.save(), containerSlots.save(registries), equipmentTarget));
    }

    /** 主动打包不释放化学品，非默认状态完整保留。 */
    ItemStack packed(HolderLookup.Provider registries) {
        return controllerItem(registries, saveCustomOnly(registries));
    }

    /** 掉落计算只清理快照中将释放的化学品，实际辐射由方块移除时释放。 */
    ItemStack brokenDrop(HolderLookup.Provider registries) {
        return controllerItem(registries, brokenSnapshot(registries, ignored -> {}));
    }

    /** 仅回收时比较完整快照。空图只是快速筛选，不能据此丢弃电量、配置或附加数据。 */
    private ItemStack controllerItem(HolderLookup.Provider registries, CompoundTag snapshot) {
        if (!frozen() && graph.definition.equals(GraphDefinition.EMPTY) && jouleRemainder.signum() == 0) {
            var fresh = new LineBlockEntity(worldPosition, getBlockState());
            // 只在参照物上对齐编辑次数、零电量的小数位数和已无节点可指向的调度位置。
            // 不修改待回收的快照，新增字段默认参与比较。
            fresh.graphRevision = graphRevision;
            fresh.jouleRemainder = jouleRemainder;
            var expected = fresh.saveCustomOnly(registries);
            var emptyGraph = ControllerSaves.graphPayload(expected);
            var savedGraph = ControllerSaves.graphPayload(snapshot);
            emptyGraph.putLong("power_node_cursor", savedGraph.getLong("power_node_cursor"));
            emptyGraph.putLong("power_waiting", savedGraph.getLong("power_waiting"));
            if (snapshot.equals(expected)) return new ItemStack(McplMod.CONTROLLER_ITEM.get());
        }
        return PackedControllerItem.create(snapshot, graph.definition.name());
    }

    void releaseOnBreak() {
        if (!packing && !frozen() && ChemicalDisposal.releasesRadiation()) {
            brokenSnapshot(level.registryAccess(), magnitude -> IRadiationManager.INSTANCE.radiate(level, worldPosition, magnitude));
        }
    }

    private CompoundTag brokenSnapshot(HolderLookup.Provider registries, DoubleConsumer release) {
        CompoundTag saved = saveCustomOnly(registries);
        if (frozen() || !ChemicalDisposal.releasesRadiation()) return saved;
        graph.spillChemicals(ControllerSaves.graphPayload(saved), release);
        return saved;
    }

    boolean matchesPortMaterial(LinePort port, GraphMaterial material) {
        return graph.nodes.get(nodeId(port)).definition().externalPort().material().equals(material);
    }

    boolean canInsertPortMaterial(LinePort port, GraphMaterial material) {
        return matchesPortMaterial(port, material) || matchAutomaticMaterial(nodeId(port), material, false) != null;
    }

    long insertPortMaterial(LinePort port, GraphMaterial material, long amount, boolean simulate) {
        if (!matchesPortMaterial(port, material)) return insertAutomaticMaterial(nodeId(port), material, amount, simulate);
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

    /** 对外抽取时给已安装的收料容器留出装填所需的产物。 */
    long extractPort(LinePort port, long amount, boolean simulate) {
        Tank tank = tank(port);
        if (ejector.sending(tank)) return 0;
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

    static int nodeId(LinePort port) { return Integer.parseInt(port.key()); }

    static GraphMaterial itemMaterial(ItemStack stack) {
        return new GraphMaterial(Medium.ITEM, BuiltInRegistries.ITEM.getKey(stack.getItem()));
    }

    /** 检查新物料的推断配置能否接管当前节点状态，必要时记录匹配失败的原因。 */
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

    int insertAutomaticItem(int id, ItemStack stack, boolean reportMismatch) {
        return stack.isEmpty() || !stack.getComponentsPatch().isEmpty() ? 0
              : (int) insertAutomaticMaterial(id, itemMaterial(stack), stack.getCount(), false, reportMismatch);
    }

    private long insertAutomaticMaterial(int id, GraphMaterial material, long amount, boolean simulate) {
        return insertAutomaticMaterial(id, material, amount, simulate, !simulate);
    }

    /** 在候选运行图上计算进料量，只有实际收料后才应用换料结果。 */
    private long insertAutomaticMaterial(int id, GraphMaterial material, long amount, boolean simulate, boolean report) {
        var target = matchAutomaticMaterial(id, material, report);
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
        // 管道的模拟查询只返回接收量；未能接收物料的尝试也不触发换图。
        if (simulate || inserted == 0) return inserted;
        graph = next;
        next.recordPortMovement(this, id, tank, inserted);
        feedProblem = null;
        graphRevision++;
        setChanged();
        level.invalidateCapabilities(worldPosition);
        return inserted;
    }

    String pack(Player player) {
        if (level == null || !player.containerMenu.getCarried().isEmpty()) return "mcpl.error.return";
        ItemStack snapshot = packed(level.registryAccess());
        var inventory = player.getInventory();
        // 移除方块前先确定接收槽。整机快照不可堆叠，只有新品才能并入已有物品。
        int slot = inventory.getSlotWithRemainingSpace(snapshot);
        if (slot < 0) slot = inventory.getFreeSlot();
        if (slot < 0) return "mcpl.error.return";
        packing = true;
        try {
            if (!level.removeBlock(worldPosition, false)) return "mcpl.error.selection";
        } finally {
            packing = false;
        }
        if (inventory.getItem(slot).isEmpty()) inventory.setItem(slot, snapshot);
        else inventory.getItem(slot).grow(1);
        inventory.setChanged();
        player.closeContainer();
        return "mcpl.ok.packed";
    }
}
