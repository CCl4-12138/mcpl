package cn.mcpl.game;

import cn.mcpl.core.EnergyScheduler;
import cn.mcpl.core.Tank;
import cn.mcpl.core.Work;
import cn.mcpl.game.GraphDefinition.Kind;
import cn.mcpl.game.GraphDefinition.Node;
import cn.mcpl.integration.MekDevices.Type;
import java.util.List;
import java.util.TreeMap;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;

final class GraphRuntime {
    record NodeState(Node definition, Tank input, Tank output, EnrichmentRuntime machine) {}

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
                nodes.put(node.id(), new NodeState(node, old.input(), old.output(), old.machine()));
                continue;
            }
            var machine = node.kind() == Kind.MACHINE ? new EnrichmentRuntime(host, new DeviceBay(host, Type.ENRICHER),
                  node.id(), ResourceLocation.parse(node.recipe()), node.inputItem(), node.outputItem()) : null;
            nodes.put(node.id(), switch (node.kind()) {
                case INPUT -> new NodeState(node, null, new Tank(EnrichmentRuntime.BUFFER_CAPACITY), null);
                case OUTPUT -> new NodeState(node, new Tank(EnrichmentRuntime.BUFFER_CAPACITY), null, null);
                case MACHINE -> new NodeState(node, machine.input, machine.output, machine);
            });
        }
        machines = nodes.values().stream().map(NodeState::machine).filter(java.util.Objects::nonNull).toList();
        ports = definition.itemPorts();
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
        return a.kind() == b.kind() && a.input().equals(b.input()) && a.output().equals(b.output()) && a.recipe().equals(b.recipe());
    }

    private static boolean hasAssets(NodeState node) {
        if (node.input() != null && (node.input().amount() > 0 || node.input().reserved() > 0)
              || node.output() != null && (node.output().amount() > 0 || node.output().reserved() > 0)) return true;
        var machine = node.machine();
        return machine != null && (machine.devices.count() > 0 || machine.installers.stock() > 0
              || !machine.devices.upgrades.save().isEmpty() || machine.devices.hasMaintenance());
    }

    List<EnrichmentRuntime> machines() { return machines; }

    Tank tank(LinePort port) {
        NodeState node = nodes.get(Integer.parseInt(port.key()));
        return port.input() ? node.output() : node.input();
    }

    void tick(LineBlockEntity host, Level level) {
        for (var machine : machines) machine.devices.finishMaintenance();
        java.util.Arrays.fill(moved, 0);
        if (host.canRun()) {
            var links = definition.links();
            for (int i = 0; i < links.size(); i++) {
                int index = (transportCursor + i) % links.size();
                var link = links.get(index);
                moved[index] = Work.move(nodes.get(link.from()).output(), nodes.get(link.to()).input(), EnrichmentRuntime.BUFFER_CAPACITY);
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
