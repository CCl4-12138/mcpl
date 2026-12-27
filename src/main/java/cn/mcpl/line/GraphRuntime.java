package cn.mcpl.line;

import cn.mcpl.line.diagnostics.GraphDiagnostics;
import cn.mcpl.line.diagnostics.FlowWindow;
import cn.mcpl.line.transport.GraphTransport;
import cn.mcpl.line.processing.NodeStorage;
import cn.mcpl.line.processing.GraphMachine;
import cn.mcpl.line.processing.ItemMachineRuntime;
import cn.mcpl.line.processing.NodeState;
import cn.mcpl.core.LimitWindow;
import cn.mcpl.line.diagnostics.ProductionMeter;
import cn.mcpl.line.device.DeviceBay;
import cn.mcpl.line.device.FactoryInstallers;
import cn.mcpl.core.LinePower;
import cn.mcpl.core.EnergyScheduler;
import cn.mcpl.core.Tank;
import cn.mcpl.graph.AutomaticMaterialLine;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDefinition.Kind;
import cn.mcpl.graph.GraphDefinition.Link;
import cn.mcpl.graph.GraphDefinition.Node;
import cn.mcpl.graph.GraphDefinition.Port;
import cn.mcpl.graph.GraphDraft;
import cn.mcpl.graph.GraphMaterial;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.graph.LinePort;
import cn.mcpl.line.tower.TowerRuntime;
import cn.mcpl.machine.TowerAssembly;
import cn.mcpl.storage.ChemicalDisposal;
import cn.mcpl.storage.GraphPortStorage;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;

/** 持有已应用产线的节点状态，并调度物流、加工和供电结算。 */
final class GraphRuntime implements GraphDiagnostics.Source {
    final GraphDefinition definition;
    private CompoundTag definitionTag;
    final TreeMap<Integer, NodeState> nodes = new TreeMap<>();
    final List<LinePort> ports;
    final List<LinePort> energyPorts;
    final AutomaticMaterialLine automaticLine;
    final Object portLayout;
    private final List<Link> activeLinks;
    private final GraphDraft.MaterialTopology materialTopology;
    final List<ProductionMeter> meters;
    final FlowWindow workClock = new FlowWindow();
    private final List<ItemMachineRuntime> machines;
    private final List<NodeState> processors;
    private final GraphPortStorage portStorage = new GraphPortStorage();
    private final GraphTransport transport;
    private final List<Tank> overflowOutputs;
    private final EnergyScheduler energy = new EnergyScheduler();
    private final long[] moved;
    private final long[] directMoved;
    private final FlowWindow[] flows;
    private final Map<Integer, OutletFlow> outlets = new LinkedHashMap<>();
    private java.util.Set<Integer> powerLimited = java.util.Set.of();
    private final Map<Integer, Long> energyUsed = new HashMap<>();
    private long sampleTick = Long.MIN_VALUE;
    private int executions;
    private long totalEnergyUsed;
    private boolean hadWork;
    private boolean hadOutput;

    /** 记录一个出口在本 tick 的抽取量及平滑后的对外流量。 */
    private static final class OutletFlow {
        long extracted;
        final FlowWindow flow = new FlowWindow();
    }

    /** 用保存时解析出的配方重建运行图，再恢复库存、设备和调度状态。 */
    static GraphRuntime restore(LineBlockEntity host, CompoundTag saved) {
        var definition = GraphDefinition.CODEC.parse(NbtOps.INSTANCE, saved.getCompound("definition"))
              .getOrThrow(IllegalArgumentException::new);
        var runtime = new GraphRuntime(host, definition, null, false, saved, Set.of());
        runtime.load(saved);
        return runtime;
    }

    GraphRuntime(LineBlockEntity host, GraphDefinition definition, GraphRuntime previous) {
        this(host, definition, previous, false);
    }

    GraphRuntime(LineBlockEntity host, GraphDefinition definition, GraphRuntime previous, boolean automaticMaterialChange) {
        this(host, definition, previous, automaticMaterialChange, null, Set.of());
    }

    GraphRuntime(LineBlockEntity host, GraphDefinition definition, GraphRuntime previous, Set<Integer> removed) {
        this(host, definition, previous, false, null, removed);
    }

    private GraphRuntime(LineBlockEntity host, GraphDefinition definition, GraphRuntime previous, boolean automaticMaterialChange,
          CompoundTag saved, Set<Integer> removed) {
        this.definition = definition;
        activeLinks = definition.links().stream().filter(definition::linkEnabled).toList();
        // 应用草稿和自动换料都会创建新运行图，旧模式下的连线不会进入新索引。
        materialTopology = new GraphDraft.MaterialTopology(definition.nodes(), activeLinks);
        automaticLine = definition.automaticInputs().isEmpty() ? null : new AutomaticMaterialLine(definition, activeLinks);
        // 自动换料保留同一端口布局标识，让已取得侧面能力的管路继续使用原来的槽位顺序。
        portLayout = automaticMaterialChange ? previous.portLayout : new Object();
        // 只改供电顺序时保留自动进料已经匹配的配方，避免让在制批次重新选方。
        boolean sameRecipeLayout = automaticMaterialChange || previous != null
              && definition.nodes().size() == previous.nodes.size()
              && definition.nodes().stream().allMatch(node -> sameRecipeNode(previous.nodes.get(node.id()), node));
        for (Node node : definition.nodes()) {
            var old = previous == null ? null : previous.nodes.get(node.id());
            var execution = saved != null ? restoreRecipe(node, saved)
                  : sameRecipeLayout && sameRecipeNode(old, node) ? old.execution().withPowerPriority(node.powerPriority())
                  : GraphRecipes.executionNode(host.getLevel(), node);
            boolean retain = old != null && sameDevice(old.definition(), node);
            boolean sameStores = retain && sameMaterials(old.definition(), node);
            boolean modeChanged = retain && old.definition().rotaryMode() != node.rotaryMode();
            if (modeChanged && old.tanks().values().stream().anyMatch(GraphRuntime::occupied)) {
                throw new GraphDraft.Problem("mcpl.graph.retune_busy", node.id());
            }
            // 配方和端口都兼容时直接复用运行对象，原库存、加工进度和产物预留会一起保留。
            if (!node.external() && !modeChanged && sameStores && old.execution().recipe().equals(execution.recipe())) {
                nodes.put(node.id(), new NodeState(node, execution, old.tanks(), old.storage(), old.machine(), old.processor(), new LimitWindow()));
                continue;
            }
            if (retain) requireRetuneReady(old, node, sameStores);
            boolean itemMachine = !node.external() && node.machine().itemProcessor();
            var processor = node.kind() == Kind.MACHINE && !itemMachine ? retain ? old.processor() : new GraphMachine(host.processingHost(), host.deviceHost(), node) : null;
            var devices = itemMachine ? retain ? old.devices() : new DeviceBay(host.deviceHost(), node.machine().device())
                  : processor == null ? null : processor.devices();
            var towers = processor == null ? null : processor.towers();
            var storage = devices == null ? null : new NodeStorage(host.processingHost(), execution, devices);
            Map<String, Tank> tanks = new LinkedHashMap<>();
            for (var port : node.ports()) {
                Tank tank;
                var oldPort = retain ? old.definition().port(port.id()) : null;
                if (node.external()) {
                    tank = GraphPortStorage.newTank(port.material(), () -> portStorage.capacity(node.id()), Integer.MAX_VALUE);
                    if (sameStores) tank.restore(old.tanks().get(port.id()).amount());
                } else if (towers != null) {
                    if (sameMaterial(port, oldPort)) tank = old.tanks().get(port.id());
                    else tank = towers.createPort(port.input());
                } else {
                    tank = GraphPortStorage.newTank(port.material(), () -> storage.capacity(port), Integer.MAX_VALUE);
                    if (sameMaterial(port, oldPort)) tank.restore(old.tanks().get(port.id()).amount());
                }
                tanks.put(port.id(), tank);
            }
            var machine = itemMachine ? new ItemMachineRuntime(host.processingHost(), devices, node.id(), node.machine(),
                  execution.recipe().isEmpty() ? null : ResourceLocation.parse(execution.recipe()), node.inputItem(),
                  node.outputItem(), tanks.get(GraphDefinition.IN), tanks.get(GraphDefinition.OUT), retain ? old.machine() : null) : null;
            nodes.put(node.id(), new NodeState(node, execution, tanks, storage, machine, processor, new LimitWindow()));
        }
        meters = nodes.values().stream().filter(n -> n.devices() != null && n.towers() == null)
              .map(ProductionMeter::new).toList();
        machines = nodes.values().stream().map(NodeState::machine).filter(java.util.Objects::nonNull).toList();
        processors = nodes.values().stream().filter(node -> node.processor() != null).toList();
        portStorage.bind(definition, (id, port) -> nodes.get(id).tanks().get(port));
        transport = new GraphTransport(definition, nodes, portStorage);
        overflowOutputs = nodes.values().stream().flatMap(node -> node.definition().ports().stream()
              .filter(GraphDefinition.Port::overflow).map(port -> node.tanks().get(port.id()))).toList();
        for (var node : definition.nodes()) if (node.kind() == Kind.OUTPUT) outlets.put(node.id(), new OutletFlow());
        ports = definition.materialPorts();
        energyPorts = definition.energyPorts();
        moved = new long[definition.links().size()];
        directMoved = new long[moved.length];
        flows = new FlowWindow[moved.length];
        java.util.Arrays.setAll(flows, index -> new FlowWindow());
        if (previous != null) {
            for (var old : previous.nodes.values()) {
                var retained = nodes.get(old.definition().id());
                if (retained == null && removed.contains(old.definition().id())) continue;
                if ((retained == null || !sameDevice(old.definition(), retained.definition())) && hasAssets(old)) {
                    if (definition.nodes().isEmpty()) throw new GraphDraft.Problem("mcpl.graph.clear_busy", old.definition().id());
                    throw new IllegalArgumentException("Clear equipment, upgrades and buffers at node " + old.definition().id());
                }
            }
            var workers = new HashMap<>(previous.energy.workers());
            workers.keySet().retainAll(nodes.keySet());
            energy.restore(previous.energy.cursor(), previous.energy.waiting(), workers);
            if (definition.links().equals(previous.definition.links())) transport.loadRotation(previous.transport.saveRotation());
        }
    }

    private static Node restoreRecipe(Node node, CompoundTag saved) {
        if (node.kind() != Kind.MACHINE || !node.recipe().isEmpty() || node.waitingForMaterial()) return node;
        String id = saved.getCompound("nodes").getCompound(Integer.toString(node.id())).getString("resolved_recipe");
        if (id.isEmpty() || ResourceLocation.tryParse(id) == null) throw new IllegalArgumentException("Invalid saved automatic recipe");
        return node.withRecipe(id);
    }

    Map<Integer, Map<String, GraphMaterial>> knownMaterials() {
        var fed = automaticLine == null ? Set.<Integer>of() : automaticLine.fedInputs(this::hasBranchWorkOrStock);
        return materialTopology.knownMaterials(definition.inferredPorts(), (node, port) ->
              fed.contains(node.id()) || hasPortStock(nodes.get(node.id()), port));
    }

    private boolean hasBranchWorkOrStock(int id, Set<Integer> branch) {
        var node = nodes.get(id);
        for (var port : node.definition().ports()) {
            if (!node.definition().portEnabled(port.id())) continue;
            if (port.input() && !belongsToBranch(id, port.id(), branch)) continue;
            if (hasPortStock(node, port)) return true;
        }
        if (node.towers() != null && node.towers().blocksRecipeChange(false)) return true;
        return node.devices() != null && node.devices().groups().stream().anyMatch(group -> group.batch() != null);
    }

    /** 未接线的输入也可能有手动存料。只有全部来源都在其他分支时才排除这个口。 */
    private boolean belongsToBranch(int id, String port, Set<Integer> branch) {
        boolean connected = false;
        for (var link : materialTopology.incoming(id)) {
            if (!link.toPort().equals(port)) continue;
            if (branch.contains(link.from())) return true;
            connected = true;
        }
        return !connected;
    }

    private static boolean hasPortStock(NodeState node, Port port) {
        return occupied(node.tanks().get(port.id()));
    }

    private static boolean sameDevice(Node a, Node b) {
        return a.kind() == b.kind() && a.machine() == b.machine();
    }

    private static boolean sameMaterials(Node a, Node b) {
        return a.ports().size() == b.ports().size() && a.ports().stream().allMatch(port -> sameMaterial(port, b.port(port.id())));
    }

    private static boolean sameRecipeNode(NodeState old, Node node) {
        return old != null && old.definition().withPowerPriority(node.powerPriority()).equals(node);
    }

    private static boolean sameMaterial(GraphDefinition.Port a, GraphDefinition.Port b) {
        return b != null && a.input() == b.input() && a.material().equals(b.material());
    }

    /** 同一台设备换料前检查在制批次和受影响的储罐。产物预留也算占用。 */
    private static void requireRetuneReady(NodeState old, Node next, boolean sameStores) {
        var devices = old.devices();
        boolean working = devices != null && devices.groups().stream().anyMatch(group -> group.batch() != null);
        var towers = old.towers();
        boolean towerBusy = towers != null && towers.blocksRecipeChange(!sameStores);
        boolean changedStock = !sameStores && old.definition().ports().stream().anyMatch(port ->
              !sameMaterial(port, next.port(port.id())) && occupied(old.tanks().get(port.id())));
        if (working || towerBusy || changedStock) throw new GraphDraft.Problem("mcpl.graph.retune_busy", next.id());
    }

    boolean canRetuneMaterials(GraphDefinition next) {
        try {
            for (var node : next.nodes()) {
                var current = nodes.get(node.id());
                if (!sameMaterials(current.definition(), node)) requireRetuneReady(current, node, false);
            }
            return true;
        } catch (GraphDraft.Problem busy) {
            return false;
        }
    }

    private static boolean occupied(Tank tank) { return tank.amount() > 0 || tank.reserved() > 0; }

    private static boolean hasAssets(NodeState node) {
        if (node.tanks().values().stream().anyMatch(GraphRuntime::occupied)) return true;
        var bay = node.devices();
        return node.installers() != null && node.installers().stock() > 0
              || bay != null && (bay.count() > 0 || bay.hasUnassignedUpgrades())
              || node.towers() != null && node.towers().count() != 0;
    }

    List<DeviceBay> deviceBays() { return nodes.values().stream().map(NodeState::devices).filter(java.util.Objects::nonNull).toList(); }
    int towerCount() { return processors.stream().filter(node -> node.towers() != null).mapToInt(node -> node.towers().count()).sum(); }

    Map<Tank, Long> deviceTankCapacities(DeviceBay bay, Map<DeviceBay.Group, Integer> removals) {
        var tanks = new LinkedHashMap<Tank, Long>();
        for (var node : nodes.values()) {
            if (node.devices() != bay) continue;
            for (var port : node.definition().ports()) {
                long capacity = node.storage().capacity(port, removals);
                tanks.put(node.tanks().get(port.id()), Math.min(Integer.MAX_VALUE, capacity));
            }
            portStorage.addBufferCapacities(tanks, ports);
            break;
        }
        return tanks;
    }

    Component bufferShortfall(Tank tank, long excess) {
        for (var node : nodes.values()) {
            for (var port : node.definition().ports()) {
                if (node.tanks().get(port.id()) != tank) continue;
                var material = port.material();
                String role = node.definition().external() ? node.definition().kind() == Kind.INPUT ? "mcpl.dashboard.inputs" : "mcpl.dashboard.outputs"
                      : port.input() ? "mcpl.machine.material_input" : "mcpl.machine.material_output";
                var name = Component.translatable(role).append(" · ").append(material.name());
                String amount = Long.toString(excess) + (material.medium() == GraphMaterial.Medium.ITEM ? "" : " mB");
                return Component.translatable("mcpl.error.remove_buffer_detail", name, amount);
            }
        }
        return Component.translatable("mcpl.error.remove_buffer_detail", Component.translatable("mcpl.buffer.title"), excess);
    }

    Tank tank(LinePort port) { return portTank(Integer.parseInt(port.key())); }
    @Override public Tank portTank(int node) { return portStorage.tank(node); }
    Tank visibleTank(NodeState node, String port) {
        return node.definition().external() ? portTank(node.definition().id()) : node.tanks().get(port);
    }
    GraphPortStorage.Direct directPort(int node) { return portStorage.direct(node); }

    void recordPortMovement(LineBlockEntity host, int node, Tank tank, long amount) {
        if (amount <= 0) return;
        var direct = directPort(node);
        if (direct != null && direct.tank() == tank) directMoved[direct.link()] += amount;
        checkPortStorage(host);
    }

    void checkPortStorage(LineBlockEntity host) {
        if (portStorage.refresh()) host.portStorageChanged();
    }

    void tick(LineBlockEntity host, Level level) {
        tick(host, level, level.getGameTime());
    }

    void tick(LineBlockEntity host, Level level, long gameTime) {
        for (var machine : machines) machine.devices().finishMaintenance();
        System.arraycopy(directMoved, 0, moved, 0, moved.length);
        java.util.Arrays.fill(directMoved, 0);
        if (host.canRun()) {
            var waitingForBuckets = host.containerSlots.waitingForBuckets(host);
            if (transport.transfer(level, moved, waitingForBuckets)) host.setChanged();
            checkPortStorage(host);
            for (var output : overflowOutputs) {
                if (!waitingForBuckets.contains(output) && ChemicalDisposal.canDiscard(output) && output.extract(output.amount(), false) != 0) host.setChanged();
            }
        }
        // 汇总当 tick 各节点的供电请求后再统一结算，使遍历顺序不直接决定供电结果。
        for (var meter : meters) meter.begin();
        var power = new LinePower();
        for (var node : definition.nodes()) power.priority(node.id(), node.powerPriority());
        for (var machine : machines) machine.collect(level, power);
        for (var node : processors) node.processor().collect(node.execution(), node.tanks(), level, power, executions == 0 || gameTime != sampleTick);
        if (power.apply(host.battery, energy)) host.setChanged();
        powerLimited = power.limitedNodes();
        // 时间道具会在同一世界刻重复调用控制器。加工照常执行，仪表按世界刻合并实际扣款。
        long elapsed = executions == 0 ? 1 : gameTime - sampleTick;
        if (elapsed != 0) {
            sampleTick = gameTime;
            executions = 0;
            energyUsed.clear();
            totalEnergyUsed = 0;
            hadOutput = false;
            hadWork = false;
        }
        workClock.sample(1, elapsed);
        for (var meter : meters) meter.finish(elapsed);
        for (var state : nodes.values()) if (state.devices() != null) {
            for (var group : state.devices().groups()) group.sampleWork(elapsed);
        }
        executions++;
        power.energyUsed().forEach((id, amount) -> energyUsed.merge(id, amount, GraphRuntime::sumUsage));
        totalEnergyUsed = sumUsage(totalEnergyUsed, power.totalEnergyUsed());
        for (var outlet : outlets.values()) {
            outlet.flow.sample(outlet.extracted, elapsed);
            outlet.extracted = 0;
        }
        for (var node : processors) node.processor().finish(level);
        // 在全部设备结算之后采样，避免额外解析配方或生成整图菜单快照。
        boolean running = host.canRun();
        for (var node : nodes.values()) if (!node.definition().external()) {
            node.sampleLimits(elapsed, running, powerLimited(node.definition().id()));
        }
        for (var node : nodes.values()) if (node.advanced()) {
            hadWork = true;
            break;
        }
        for (int i = 0; i < moved.length; i++) {
            flows[i].sample(moved[i], elapsed);
            // 工作指示只看当前事件，停机后速率窗口仍可保留历史。
            if (moved[i] > 0) {
                hadWork = true;
                if (nodes.get(definition.links().get(i).to()).definition().kind() == Kind.OUTPUT) hadOutput = true;
            }
        }
    }

    CompoundTag definitionTag() {
        if (definitionTag == null) definitionTag = (CompoundTag) GraphDefinition.CODEC.encodeStart(NbtOps.INSTANCE, definition).getOrThrow();
        return definitionTag;
    }

    CompoundTag save() {
        var tag = new CompoundTag();
        tag.put("definition", definitionTag().copy());
        var state = new CompoundTag();
        nodes.forEach((id, node) -> {
            var entry = new CompoundTag();
            if (node.definition().kind() == Kind.MACHINE && node.definition().recipe().isEmpty()) {
                entry.putString("resolved_recipe", node.execution().recipe());
            }
            if (node.machine() != null) {
                entry.put("machine", node.machine().save());
                entry.put("devices", node.devices().save());
            } else if (node.processor() != null) {
                var inventory = new CompoundTag();
                var towers = node.towers();
                node.tanks().forEach((key, tank) -> {
                    if (towers == null) inventory.putLong(key, tank.amount());
                    else towers.savePort(inventory, key, tank);
                });
                entry.put("inventory", inventory);
                entry.put("processor", node.processor().save(node.tanks()));
            } else if (node.input() != null) entry.putLong("amount", node.input().amount());
            else entry.putLong("amount", node.output().amount());
            state.put(Integer.toString(id), entry);
        });
        tag.put("nodes", state);
        tag.putIntArray("transport_rotation", transport.saveRotation());
        tag.putLong("power_node_cursor", energy.cursor());
        tag.putLong("power_waiting", energy.waiting());
        var workers = new CompoundTag();
        energy.workers().forEach((node, worker) -> workers.putInt(Integer.toString(node), worker));
        tag.put("power_workers", workers);
        return tag;
    }

    void spillChemicals(CompoundTag snapshot, java.util.function.DoubleConsumer release) {
        var state = snapshot.getCompound("nodes");
        nodes.forEach((id, node) -> {
            var entry = state.getCompound(Integer.toString(id));
            if (node.definition().external()) {
                String key = node.definition().externalPort().id();
                ChemicalDisposal.spillStore(entry, "amount", node.tanks().get(key), release);
            } else if (node.processor() != null) {
                var inventory = entry.getCompound("inventory");
                node.tanks().forEach((key, tank) -> ChemicalDisposal.spillStore(inventory, key, tank, release));
                node.processor().spillChemicals(entry.getCompound("processor"), release);
            }
        });
    }

    private void load(CompoundTag tag) {
        var state = tag.getCompound("nodes");
        nodes.forEach((id, node) -> {
            var entry = state.getCompound(Integer.toString(id));
            if (node.machine() != null) {
                node.devices().load(entry.getCompound("devices"));
                node.machine().load(entry.getCompound("machine"));
            } else if (node.processor() != null) {
                var inventory = entry.getCompound("inventory");
                var towers = node.towers();
                node.tanks().forEach((key, tank) -> {
                    long amount = inventory.getLong(key);
                    if (towers == null) tank.restore(amount);
                    else towers.loadPort(tank, amount);
                });
                node.processor().load(node.definition(), node.tanks(), entry.getCompound("processor"));
            } else if (node.input() != null) node.input().restore(entry.getLong("amount"));
            else node.output().restore(entry.getLong("amount"));
        });
        // 装机和旧缓存都恢复后再检查直连状态，此时才能判断管路实际访问哪个储罐。
        portStorage.refresh();
        if (towerCount() > TowerAssembly.MAX_PER_CONTROLLER) throw new IllegalArgumentException("Too many installed towers");
        transport.loadRotation(tag.getIntArray("transport_rotation"));
        if (!tag.contains("power_node_cursor", Tag.TAG_LONG) || !tag.contains("power_waiting", Tag.TAG_LONG)
              || !tag.contains("power_workers", Tag.TAG_COMPOUND)) {
            throw new IllegalArgumentException("Invalid saved power scheduling state");
        }
        var savedWorkers = tag.getCompound("power_workers");
        var workers = new HashMap<Integer, Integer>();
        nodes.keySet().forEach(node -> {
            var key = Integer.toString(node);
            if (savedWorkers.contains(key)) workers.put(node, savedWorkers.getInt(key));
        });
        energy.restore(tag.getLong("power_node_cursor"), tag.getLong("power_waiting"), workers);
    }

    CompoundTag diagnostics(LineBlockEntity host) {
        return GraphDiagnostics.snapshot(this, host.getLevel(), host.canRun(), host.feedProblem(), host.battery.stored());
    }

    @Override public List<Link> activeLinks() { return activeLinks; }
    @Override public java.util.Collection<NodeState> states() { return java.util.Collections.unmodifiableCollection(nodes.values()); }
    @Override public NodeState node(int id) { return nodes.get(id); }

    void recordExtraction(int node, long amount) {
        var outlet = outlets.get(node);
        if (outlet != null) outlet.extracted += amount;
    }

    @Override public long extractionRate(int node) { return outlets.get(node).flow.rate(); }
    @Override public boolean powerLimited(int node) { return powerLimited.contains(node); }
    long energyUsed(int node) { return energyUsed.getOrDefault(node, 0L); }
    private static long sumUsage(long a, long b) {
        return a > Long.MAX_VALUE - b ? Long.MAX_VALUE : a + b;
    }

    int executions() { return executions; }
    long totalEnergyUsed() { return totalEnergyUsed; }

    long moved(int link) { return moved[link]; }
    long average(int link) { return flows[link].rate(); }
    boolean hadWork() { return hadWork; }
    boolean hadOutput() { return hadOutput; }
}
