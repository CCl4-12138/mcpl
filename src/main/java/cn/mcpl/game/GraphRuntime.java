package cn.mcpl.game;

import cn.mcpl.core.EnergyScheduler;
import cn.mcpl.core.Tank;
import cn.mcpl.core.Work;
import cn.mcpl.game.GraphDefinition.Kind;
import cn.mcpl.game.GraphDefinition.Node;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;

final class GraphRuntime {
    record NodeState(Node definition, Node execution, Map<String, Tank> tanks, ItemMachineRuntime machine, GraphMachine processor) {
        Tank input() { return tanks.get(GraphDefinition.IN); }
        Tank output() { return tanks.get(GraphDefinition.OUT); }
        DeviceBay devices() { return machine != null ? machine.devices : processor == null ? null : processor.devices; }
        TowerBay towers() { return processor == null ? null : processor.towers; }
        FactoryInstallers installers() { return machine != null ? machine.installers : processor == null ? null : processor.installers; }
        boolean acceptsInput() {
            if (machine != null) return !machine.devices.groups().isEmpty();
            return processor == null || processor.acceptsInput();
        }
    }

    final GraphDefinition definition;
    private CompoundTag definitionTag;
    final TreeMap<Integer, NodeState> nodes = new TreeMap<>();
    final List<LinePort> ports;
    final List<LinePort> energyPorts;
    final OreLine oreLine;
    final Object itemPortLayout;
    private final List<ItemMachineRuntime> machines;
    private final List<NodeState> processors;
    private final List<List<Integer>> routes;
    private final List<Tank> overflowOutputs;
    private final EnergyScheduler energy = new EnergyScheduler();
    private int transportCursor;
    private final long[] moved;
    private final long[] average;
    private final Map<Integer, OutletFlow> outlets = new LinkedHashMap<>();
    private java.util.Set<Integer> powerLimited = java.util.Set.of();
    private boolean hadWork;
    private boolean hadOutput;

    private static final class OutletFlow {
        long extracted;
        long average;
    }

    GraphRuntime(LineBlockEntity host, GraphDefinition definition, CompoundTag saved) {
        this(host, definition, null, false, saved);
    }

    GraphRuntime(LineBlockEntity host, GraphDefinition definition, GraphRuntime previous) {
        this(host, definition, previous, false);
    }

    GraphRuntime(LineBlockEntity host, GraphDefinition definition, GraphRuntime previous, boolean oreSwitch) {
        this(host, definition, previous, oreSwitch, null);
    }

    private GraphRuntime(LineBlockEntity host, GraphDefinition definition, GraphRuntime previous, boolean oreSwitch, CompoundTag saved) {
        this.definition = definition;
        oreLine = definition.autoOreInput() == 0 ? null : new OreLine(definition);
        itemPortLayout = oreSwitch ? previous.itemPortLayout : new Object();
        for (Node node : definition.nodes()) {
            var old = previous == null ? null : previous.nodes.get(node.id());
            var execution = saved == null ? GraphRecipes.executionNode(host.getLevel(), node) : restoreRecipe(node, saved);
            boolean retain = old != null && sameDevice(old.definition(), node);
            boolean sameStores = retain && sameMaterials(old.definition(), node);
            if (sameStores && old.execution().recipe().equals(execution.recipe())) {
                nodes.put(node.id(), new NodeState(node, execution, old.tanks(), old.machine(), old.processor()));
                continue;
            }
            if (retain && !oreSwitch) requireRetuneReady(old, node, sameStores);
            var type = node.machine().device();
            boolean itemMachine = node.kind() == Kind.MACHINE && node.machine().itemProcessor();
            var machine = itemMachine ? new ItemMachineRuntime(host, retain ? old.devices() : new DeviceBay(host, type),
                  node.id(), type, ResourceLocation.parse(execution.recipe()), node.inputItem(), node.outputItem(),
                  retain ? old.machine() : null, sameStores) : null;
            var processor = node.kind() == Kind.MACHINE && !itemMachine ? retain ? old.processor() : new GraphMachine(host, node) : null;
            Map<String, Tank> tanks = new LinkedHashMap<>();
            for (var port : node.ports()) {
                long baseCapacity = GraphDefinition.bufferCapacity(port.material());
                Tank tank;
                var oldPort = retain ? old.definition().port(port.id()) : null;
                if (machine != null) tank = port.input() ? machine.input : machine.output;
                else if (oldPort != null && oldPort.material().equals(port.material())) tank = old.tanks().get(port.id());
                else if (processor == null) tank = port.material().newTank(baseCapacity);
                else if (processor.towers != null && !port.input()) tank = new TowerOutputs(processor.towers);
                else tank = port.material().newTank(() -> processor.bufferCapacity(baseCapacity), Integer.MAX_VALUE);
                tanks.put(port.id(), tank);
            }
            nodes.put(node.id(), new NodeState(node, execution, tanks, machine, processor));
        }
        machines = nodes.values().stream().map(NodeState::machine).filter(java.util.Objects::nonNull).toList();
        processors = nodes.values().stream().filter(node -> node.processor() != null).toList();
        var bySource = new LinkedHashMap<Tank, List<Integer>>();
        for (int i = 0; i < definition.links().size(); i++) {
            var link = definition.links().get(i);
            bySource.computeIfAbsent(nodes.get(link.from()).tanks().get(link.fromPort()), key -> new ArrayList<>()).add(i);
        }
        routes = List.copyOf(bySource.values());
        overflowOutputs = nodes.values().stream().flatMap(node -> node.definition().ports().stream()
              .filter(GraphDefinition.Port::overflow).map(port -> node.tanks().get(port.id()))).toList();
        for (var node : definition.nodes()) if (node.kind() == Kind.OUTPUT) outlets.put(node.id(), new OutletFlow());
        ports = definition.materialPorts();
        energyPorts = definition.energyPorts();
        moved = new long[definition.links().size()];
        average = new long[moved.length];
        if (previous != null) {
            for (var old : previous.nodes.values()) {
                var retained = nodes.get(old.definition().id());
                if ((retained == null || !sameDevice(old.definition(), retained.definition())) && hasAssets(old)) {
                    if (definition.nodes().isEmpty()) throw new GraphDraft.Problem("mcpl.graph.clear_busy", old.definition().id());
                    throw new IllegalArgumentException("Clear equipment, upgrades and buffers at node " + old.definition().id());
                }
            }
            energy.restore(previous.energy.cursor(), previous.energy.waiting());
            transportCursor = previous.transportCursor;
        }
    }

    private static Node restoreRecipe(Node node, CompoundTag saved) {
        if (node.kind() != Kind.MACHINE || !node.recipe().isEmpty()) return node;
        String id = saved.getCompound("nodes").getCompound(Integer.toString(node.id())).getString("resolved_recipe");
        if (id.isEmpty() || ResourceLocation.tryParse(id) == null) throw new IllegalArgumentException("Invalid saved automatic recipe");
        return node.withRecipe(id);
    }

    private static boolean sameDevice(Node a, Node b) {
        return a.kind() == b.kind() && a.machine() == b.machine();
    }

    private static boolean sameMaterials(Node a, Node b) {
        return a.ports().size() == b.ports().size() && a.ports().stream().allMatch(port -> sameMaterial(port, b.port(port.id())));
    }

    private static boolean sameMaterial(GraphDefinition.Port a, GraphDefinition.Port b) {
        return b != null && a.input() == b.input() && a.material().equals(b.material());
    }

    private static void requireRetuneReady(NodeState old, Node next, boolean sameStores) {
        var devices = old.devices();
        boolean working = devices != null && devices.groups().stream().anyMatch(group -> group.batch != null);
        var towers = old.towers();
        boolean towerBusy = towers != null && towers.towers.values().stream().anyMatch(tower -> tower.batch != null
              || !sameStores && (occupied(tower.input) || occupied(tower.output)));
        boolean changedStock = !sameStores && old.definition().ports().stream().anyMatch(port ->
              (old.machine() != null || !sameMaterial(port, next.port(port.id()))) && occupied(old.tanks().get(port.id())));
        if (working || towerBusy || changedStock) throw new GraphDraft.Problem("mcpl.graph.retune_busy", next.id());
    }

    private static boolean occupied(Tank tank) { return tank.amount() > 0 || tank.reserved() > 0; }

    private static boolean hasAssets(NodeState node) {
        if (node.tanks().values().stream().anyMatch(GraphRuntime::occupied)) return true;
        var bay = node.devices();
        return node.installers() != null && node.installers().stock() > 0
              || bay != null && (bay.count() > 0 || !bay.upgrades.save().isEmpty())
              || node.towers() != null && !node.towers().towers.isEmpty();
    }

    List<DeviceBay> deviceBays() { return nodes.values().stream().map(NodeState::devices).filter(java.util.Objects::nonNull).toList(); }
    int towerCount() { return processors.stream().filter(node -> node.towers() != null).mapToInt(node -> node.towers().towers.size()).sum(); }

    Tank tank(LinePort port) {
        NodeState node = nodes.get(Integer.parseInt(port.key()));
        return node.tanks().get(node.definition().externalPort().id());
    }

    void tick(LineBlockEntity host, Level level) {
        for (var machine : machines) machine.devices.finishMaintenance();
        java.util.Arrays.fill(moved, 0);
        if (host.canRun()) {
            for (var route : routes) transfer(host, route);
            for (var output : overflowOutputs) {
                if (ChemicalDisposal.canDiscard(output) && output.extract(output.amount(), false) != 0) host.setChanged();
            }
            if (!routes.isEmpty()) transportCursor = (transportCursor + 1) % Integer.MAX_VALUE;
        }
        var power = new LinePower();
        for (var machine : machines) machine.collect(level, power);
        for (var node : processors) node.processor().collect(node.execution(), node.tanks(), level, power);
        power.apply(host, energy);
        powerLimited = power.limitedNodes();
        for (var outlet : outlets.values()) {
            outlet.average = smooth(outlet.average, outlet.extracted);
            outlet.extracted = 0;
        }
        for (var node : processors) node.processor().finish(level);
        hadWork = hadOutput = false;
        for (int i = 0; i < moved.length; i++) {
            average[i] = smooth(average[i], moved[i]);
            if (average[i] > 0) {
                hadWork = true;
                if (nodes.get(definition.links().get(i).to()).definition().kind() == Kind.OUTPUT) hadOutput = true;
            }
        }
    }

    private void transfer(LineBlockEntity host, List<Integer> route) {
        var first = definition.links().get(route.getFirst());
        Tank source = nodes.get(first.from()).tanks().get(first.fromPort());
        long budget = source.amount();
        if (budget == 0) return;
        var available = new ArrayList<Integer>(route.size());
        for (int i = 0; i < route.size(); i++) {
            int index = route.get((transportCursor % route.size() + i) % route.size());
            var link = definition.links().get(index);
            var node = nodes.get(link.to());
            if (node.acceptsInput() && node.tanks().get(link.toPort()).space() > 0) {
                available.add(index);
            }
        }
        while (budget > 0 && !available.isEmpty()) {
            long share = Math.max(1, budget / available.size());
            var destinations = available.iterator();
            while (destinations.hasNext() && budget > 0) {
                int index = destinations.next();
                var link = definition.links().get(index);
                Tank target = nodes.get(link.to()).tanks().get(link.toPort());
                long amount = Work.move(source, target, Math.min(share, budget));
                moved[index] += amount;
                budget -= amount;
                if (target.space() == 0) destinations.remove();
            }
        }
        if (route.stream().anyMatch(i -> moved[i] > 0)) host.setChanged();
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
                entry.put("devices", node.machine().devices.save());
            } else if (node.processor() != null) {
                var inventory = new CompoundTag();
                node.tanks().forEach((key, tank) -> {
                    if (!(tank instanceof TowerOutputs)) inventory.putLong(key, tank.amount());
                });
                entry.put("inventory", inventory);
                entry.put("processor", node.processor().save(node.tanks()));
            } else if (node.input() != null) entry.putLong("amount", node.input().amount());
            else entry.putLong("amount", node.output().amount());
            state.put(Integer.toString(id), entry);
        });
        tag.put("nodes", state);
        tag.putInt("transport", transportCursor);
        tag.putLong("power_cursor", energy.cursor());
        tag.putLong("power_waiting", energy.waiting());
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

    void load(CompoundTag tag) {
        var state = tag.getCompound("nodes");
        nodes.forEach((id, node) -> {
            var entry = state.getCompound(Integer.toString(id));
            if (node.machine() != null) {
                node.machine().devices.load(entry.getCompound("devices"));
                node.machine().load(entry.getCompound("machine"));
            } else if (node.processor() != null) {
                var inventory = entry.getCompound("inventory");
                node.tanks().forEach((key, tank) -> {
                    if (!(tank instanceof TowerOutputs)) tank.restore(inventory.getLong(key));
                });
                node.processor().load(node.definition(), node.tanks(), entry.getCompound("processor"));
            } else if (node.input() != null) node.input().restore(entry.getLong("amount"));
            else node.output().restore(entry.getLong("amount"));
        });
        if (towerCount() > TowerAssembly.MAX_PER_CONTROLLER) throw new IllegalArgumentException("Too many installed towers");
        transportCursor = Math.max(0, tag.getInt("transport"));
        energy.restore(tag.getLong("power_cursor"), tag.contains("power_waiting") ? tag.getLong("power_waiting") : -1);
    }

    private static long smooth(long previous, long amount) {
        return (previous * 19 + amount * 100) / 20;
    }

    void recordExtraction(int node, long amount) {
        var outlet = outlets.get(node);
        if (outlet != null) outlet.extracted += amount;
    }

    long extractionRate(int node) { return outlets.get(node).average; }
    boolean powerLimited(int node) { return powerLimited.contains(node); }

    long moved(int link) { return moved[link]; }
    long average(int link) { return average[link]; }
    boolean hadWork() { return hadWork; }
    boolean hadOutput() { return hadOutput; }
}
