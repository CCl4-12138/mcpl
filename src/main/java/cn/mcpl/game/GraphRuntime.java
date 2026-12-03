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
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;

final class GraphRuntime {
    record NodeState(Node definition, Map<String, Tank> tanks, ItemMachineRuntime machine, GraphMachine processor) {
        Tank input() { return tanks.get(GraphDefinition.IN); }
        Tank output() { return tanks.get(GraphDefinition.OUT); }
        DeviceBay devices() { return machine != null ? machine.devices : processor == null ? null : processor.devices; }
        TowerBay towers() { return processor == null ? null : processor.towers; }
        boolean acceptsInput() {
            if (machine != null) return !machine.devices.groups().isEmpty();
            return processor == null || processor.acceptsInput();
        }
    }

    final GraphDefinition definition;
    final TreeMap<Integer, NodeState> nodes = new TreeMap<>();
    final List<LinePort> ports;
    final List<LinePort> energyPorts;
    private final List<ItemMachineRuntime> machines;
    private final List<NodeState> processors;
    private final List<List<Integer>> routes;
    private final List<Tank> overflowOutputs;
    private final EnergyScheduler energy = new EnergyScheduler();
    private int transportCursor;
    private final long[] moved;
    private final long[] average;
    private boolean hadWork;
    private boolean hadOutput;

    GraphRuntime(LineBlockEntity host, GraphDefinition definition) {
        this(host, definition, null);
    }

    GraphRuntime(LineBlockEntity host, GraphDefinition definition, GraphRuntime previous) {
        this.definition = definition;
        for (Node node : definition.nodes()) {
            var old = previous == null ? null : previous.nodes.get(node.id());
            if (old != null && compatible(old.definition(), node)) {
                nodes.put(node.id(), new NodeState(node, old.tanks(), old.machine(), old.processor()));
                continue;
            }
            var type = node.machine().device();
            boolean itemMachine = node.kind() == Kind.MACHINE && type != null && type.supportsFactories();
            var machine = itemMachine ? new ItemMachineRuntime(host, new DeviceBay(host, type),
                  node.id(), type, ResourceLocation.parse(node.recipe()), node.inputItem(), node.outputItem()) : null;
            var processor = node.kind() == Kind.MACHINE && !itemMachine ? new GraphMachine(host, node) : null;
            Map<String, Tank> tanks = new LinkedHashMap<>();
            for (var port : node.ports()) {
                long baseCapacity = GraphDefinition.bufferCapacity(port.material());
                Tank tank;
                if (machine != null) tank = port.input() ? machine.input : machine.output;
                else if (processor == null) tank = port.material().newTank(baseCapacity);
                else if (processor.towers != null && !port.input()) tank = new TowerOutputs(processor.towers);
                else tank = port.material().newTank(() -> processor.bufferCapacity(baseCapacity), Integer.MAX_VALUE);
                tanks.put(port.id(), tank);
            }
            nodes.put(node.id(), new NodeState(node, tanks, machine, processor));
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
        ports = definition.materialPorts();
        energyPorts = definition.energyPorts();
        moved = new long[definition.links().size()];
        average = new long[moved.length];
        if (previous != null) {
            for (var old : previous.nodes.values()) {
                var retained = nodes.get(old.definition().id());
                if ((retained == null || !compatible(old.definition(), retained.definition())) && hasAssets(old)) {
                    throw new IllegalArgumentException("Clear equipment, upgrades and buffers at node " + old.definition().id());
                }
            }
            energy.restore(previous.energy.cursor(), previous.energy.waiting());
            transportCursor = previous.transportCursor;
        }
    }

    private static boolean compatible(Node a, Node b) {
        return a.kind() == b.kind() && a.machine() == b.machine() && a.recipe().equals(b.recipe()) && a.ports().size() == b.ports().size()
              && a.ports().stream().allMatch(port -> {
                  var other = b.port(port.id());
                  return other != null && other.input() == port.input() && other.material().equals(port.material());
              });
    }

    private static boolean hasAssets(NodeState node) {
        if (node.tanks().values().stream().anyMatch(tank -> tank.amount() > 0 || tank.reserved() > 0)) return true;
        var bay = node.devices();
        return node.machine() != null && node.machine().installers.stock() > 0
              || bay != null && (bay.count() > 0 || !bay.upgrades.save().isEmpty() || bay.hasMaintenance())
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
        for (var node : processors) node.processor().collect(node.definition(), node.tanks(), level, power);
        power.apply(host, energy);
        for (var node : processors) node.processor().finish(level);
        hadWork = hadOutput = false;
        for (int i = 0; i < moved.length; i++) {
            average[i] = (average[i] * 19 + moved[i] * 100) / 20;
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

    CompoundTag save(HolderLookup.Provider registries) {
        var tag = new CompoundTag();
        tag.put("definition", GraphDefinition.CODEC.encodeStart(NbtOps.INSTANCE, definition).getOrThrow());
        var state = new CompoundTag();
        nodes.forEach((id, node) -> {
            var entry = new CompoundTag();
            if (node.machine() != null) {
                entry.put("machine", node.machine().save());
                entry.put("devices", node.machine().devices.save(registries));
            } else if (node.processor() != null) {
                var inventory = new CompoundTag();
                node.tanks().forEach((key, tank) -> {
                    if (!(tank instanceof TowerOutputs)) inventory.putLong(key, tank.amount());
                });
                entry.put("inventory", inventory);
                entry.put("processor", node.processor().save(registries, node.tanks()));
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

    void load(HolderLookup.Provider registries, CompoundTag tag) {
        var state = tag.getCompound("nodes");
        nodes.forEach((id, node) -> {
            var entry = state.getCompound(Integer.toString(id));
            if (node.machine() != null) {
                node.machine().devices.load(registries, entry.getCompound("devices"));
                node.machine().load(entry.getCompound("machine"));
            } else if (node.processor() != null) {
                var inventory = entry.getCompound("inventory");
                node.tanks().forEach((key, tank) -> {
                    if (!(tank instanceof TowerOutputs)) tank.restore(inventory.getLong(key));
                });
                node.processor().load(registries, node.definition(), node.tanks(), entry.getCompound("processor"));
            } else if (node.input() != null) node.input().restore(entry.getLong("amount"));
            else node.output().restore(entry.getLong("amount"));
        });
        if (towerCount() > TowerAssembly.MAX_PER_STAGE * 2) throw new IllegalArgumentException("Too many installed towers");
        transportCursor = Math.max(0, tag.getInt("transport"));
        energy.restore(tag.getLong("power_cursor"), tag.contains("power_waiting") ? tag.getLong("power_waiting") : -1);
    }

    long moved(int link) { return moved[link]; }
    long average(int link) { return average[link]; }
    boolean hadWork() { return hadWork; }
    boolean hadOutput() { return hadOutput; }
}
