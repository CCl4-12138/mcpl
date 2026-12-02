package cn.mcpl.game;

import cn.mcpl.core.EnergyScheduler;
import cn.mcpl.core.Tank;
import cn.mcpl.core.Work;
import cn.mcpl.game.GraphDefinition.Kind;
import cn.mcpl.game.GraphDefinition.Node;
import cn.mcpl.integration.MekDevices.Type;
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
    record NodeState(Node definition, Map<String, Tank> tanks, EnrichmentRuntime machine) {
        Tank input() { return tanks.get(GraphDefinition.IN); }
        Tank output() { return tanks.get(GraphDefinition.OUT); }
    }

    final GraphDefinition definition;
    final TreeMap<Integer, NodeState> nodes = new TreeMap<>();
    final List<LinePort> ports;
    private final List<EnrichmentRuntime> machines;
    private final EnergyScheduler energy = new EnergyScheduler();
    private int transportCursor;
    private final long[] moved;

    GraphRuntime(LineBlockEntity host, GraphDefinition definition) {
        this(host, definition, null);
    }

    GraphRuntime(LineBlockEntity host, GraphDefinition definition, GraphRuntime previous) {
        this.definition = definition;
        for (Node node : definition.nodes()) {
            var old = previous == null ? null : previous.nodes.get(node.id());
            if (old != null && compatible(old.definition(), node)) {
                nodes.put(node.id(), new NodeState(node, old.tanks(), old.machine()));
                continue;
            }
            var machine = node.kind() == Kind.MACHINE ? new EnrichmentRuntime(host, new DeviceBay(host, Type.ENRICHER),
                  node.id(), ResourceLocation.parse(node.recipe()), node.inputItem(), node.outputItem()) : null;
            Map<String, Tank> tanks = new LinkedHashMap<>();
            for (var port : node.ports()) {
                Tank tank = machine == null ? port.material().newTank(GraphDefinition.bufferCapacity(port.material()))
                      : port.input() ? machine.input : machine.output;
                tanks.put(port.id(), tank);
            }
            nodes.put(node.id(), new NodeState(node, tanks, machine));
        }
        machines = nodes.values().stream().map(NodeState::machine).filter(java.util.Objects::nonNull).toList();
        ports = definition.materialPorts();
        moved = new long[definition.links().size()];
        if (previous != null) {
            for (var old : previous.nodes.values()) {
                var retained = nodes.get(old.definition().id());
                if ((retained == null || !compatible(old.definition(), retained.definition())) && hasAssets(old)) {
                    throw new IllegalArgumentException("Clear equipment, upgrades and buffers at node " + old.definition().id());
                }
            }
            energy.restore(previous.energy.cursor(), previous.energy.waiting());
        }
    }

    private static boolean compatible(Node a, Node b) {
        return a.kind() == b.kind() && a.ports().equals(b.ports()) && a.recipe().equals(b.recipe());
    }

    private static boolean hasAssets(NodeState node) {
        if (node.tanks().values().stream().anyMatch(tank -> tank.amount() > 0 || tank.reserved() > 0)) return true;
        var machine = node.machine();
        return machine != null && (machine.devices.count() > 0 || machine.installers.stock() > 0
              || !machine.devices.upgrades.save().isEmpty() || machine.devices.hasMaintenance());
    }

    List<EnrichmentRuntime> machines() { return machines; }

    Tank tank(LinePort port) {
        NodeState node = nodes.get(Integer.parseInt(port.key()));
        return node.tanks().get(node.definition().externalPort().id());
    }

    void tick(LineBlockEntity host, Level level) {
        for (var machine : machines) machine.devices.finishMaintenance();
        java.util.Arrays.fill(moved, 0);
        if (host.canRun()) {
            var links = definition.links();
            for (int i = 0; i < links.size(); i++) {
                int index = (transportCursor + i) % links.size();
                var link = links.get(index);
                var source = nodes.get(link.from()).tanks().get(link.fromPort());
                var target = nodes.get(link.to()).tanks().get(link.toPort());
                moved[index] = Work.move(source, target, Math.min(source.capacity(), target.capacity()));
                if (moved[index] > 0) host.setChanged();
            }
            if (links.size() > 1) transportCursor = (transportCursor + 1) % links.size();
        }
        EnrichmentRuntime.schedule(host, level, machines, energy);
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
            if (node.definition().external()) {
                String key = node.definition().externalPort().id();
                ChemicalDisposal.spillStore(state.getCompound(Integer.toString(id)), "amount", node.tanks().get(key), release);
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
            } else if (node.input() != null) node.input().restore(entry.getLong("amount"));
            else node.output().restore(entry.getLong("amount"));
        });
        transportCursor = Math.floorMod(tag.getInt("transport"), Math.max(1, definition.links().size()));
        energy.restore(tag.getLong("power_cursor"), tag.contains("power_waiting") ? tag.getLong("power_waiting") : -1);
    }

    long moved(int link) { return moved[link]; }
}
