package cn.mcpl.game;

import cn.mcpl.game.LineFlow.Node;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;

/** Reads the controller layout and assets written by the fixed D-T implementation. */
final class FusionMigration {
    static final int VERSION = 7;
    private static final int WATER = 1, PUMP = 2, SEPARATOR = 3, OXYGEN = 4, BRINE = 5, DISTILL = 6,
          ROTARY = 7, ACTIVATOR = 8, INFUSER = 9, FUEL = 10;

    private static final Map<Integer, Node> LEGACY_ROLES = Map.of(
          WATER, Node.WATER, PUMP, Node.PUMP, SEPARATOR, Node.SEPARATE, OXYGEN, Node.OXYGEN, BRINE, Node.BRINE,
          DISTILL, Node.DISTILL, ROTARY, Node.ROTARY, ACTIVATOR, Node.ACTIVATE, INFUSER, Node.INFUSE, FUEL, Node.FUEL);

    private FusionMigration() {}

    static GraphDefinition definition(FusionLayout layout) {
        var base = Defaults.GRAPH;
        var sides = new HashMap<String, String>();
        for (var binding : layout.bindings()) sides.put(binding.port(), binding.side());
        var cards = new HashMap<Node, FusionLayout.Card>();
        for (var card : layout.cards()) cards.put(card.node(), card);
        var nodes = base.nodes().stream().map(node -> {
            Node role = LEGACY_ROLES.get(node.id());
            var card = cards.get(role);
            var ports = node.ports().stream().map(port -> layout.discardOxygen() && node.id() == SEPARATOR && port.id().equals(GraphRecipes.SECONDARY)
                  ? new GraphDefinition.Port(port.id(), port.input(), port.material(), true) : port).toList();
            return new GraphDefinition.Node(node.id(), node.kind(), ports, node.recipe(),
                  node.external() ? sides.get(role.key()) : "", card.x(), card.y(), node.machine());
        }).toList();
        return new GraphDefinition(layout.name().isBlank() ? base.name() : layout.name(), nodes, base.links(), sides.get("energy"));
    }

    static boolean needed(CompoundTag state) {
        int version = state.getInt("version");
        return version >= 1 && version < VERSION && !state.contains("graph")
              && (version >= 4 ? LineDefinition.FUSION.id().equals(state.getString("definition")) : !state.getBoolean("enrichment"));
    }

    static CompoundTag upgrade(CompoundTag original) {
        var layout = original.contains("fusion_layout")
              ? FusionLayout.CODEC.parse(NbtOps.INSTANCE, original.get("fusion_layout")).getOrThrow(IllegalArgumentException::new)
              : FusionLayout.builtin();
        var definition = definition(layout);
        var graph = new CompoundTag();
        graph.put("definition", GraphDefinition.CODEC.encodeStart(NbtOps.INSTANCE, definition).getOrThrow(IllegalArgumentException::new));
        var nodes = new CompoundTag();
        for (var node : definition.nodes()) {
            var state = new CompoundTag();
            if (!node.external()) {
                state.put("inventory", new CompoundTag());
                var processor = new CompoundTag();
                state.put("processor", processor);
                if (node.machine().device() == null) {
                    var towers = new CompoundTag();
                    towers.put("towers", new ListTag());
                    processor.put("towers", towers);
                } else {
                    var devices = new CompoundTag();
                    devices.put("groups", new ListTag());
                    processor.put("devices", devices);
                    processor.put("batches", new ListTag());
                }
            }
            nodes.put(Integer.toString(node.id()), state);
        }
        graph.put("nodes", nodes);
        node(nodes, WATER).putLong("amount", original.getLong("water"));
        node(nodes, FUEL).putLong("amount", original.getLong("fuel"));
        node(nodes, OXYGEN).putLong("amount", original.getLong("oxygen"));
        var runtime = original.getCompound("runtime");
        inventory(nodes, PUMP, runtime, "input", "pump_water", "output", "pump_output");
        inventory(nodes, BRINE, runtime, "input", "tower_water", "output", "brine");
        inventory(nodes, SEPARATOR, runtime, "input", "heavy", "output", "deuterium", "secondary", "oxygen");
        inventory(nodes, ROTARY, runtime, "input", "liquid", "output", "lithium");
        inventory(nodes, ACTIVATOR, runtime, "input", "activation", "output", "tritium");
        inventory(nodes, INFUSER, runtime, "input", "fuel_d", "second_input", "fuel_t", "output", "fuel");
        var powerKeys = new HashMap<Long, Long>();
        var devices = original.getCompound("devices");
        splitDevices(nodes, devices, runtime, powerKeys);
        splitTowers(nodes, original.getCompound("towers"), runtime, powerKeys);
        graph.putInt("transport", runtime.getInt("water_split"));
        long cursor = runtime.getLong("power_cursor");
        long previous = powerKeys.getOrDefault(cursor - 1, -1L);
        graph.putLong("power_cursor", previous == -1 ? 0 : previous + 1);
        graph.putLong("power_waiting", powerKeys.getOrDefault(runtime.getLong("power_waiting"), -1L));
        var result = new CompoundTag();
        result.putInt("version", VERSION);
        result.putString("definition", LineDefinition.EMPTY.id());
        result.putLong("graph_revision", Math.max(1, original.getLong("graph_revision")));
        result.put("graph", graph);
        for (String key : new String[]{"energy", "energy_fraction", "paused", "redstone"}) {
            Tag tag = original.get(key);
            if (tag != null) result.put(key, tag.copy());
        }
        if (devices.contains("items")) {
            var staging = new CompoundTag();
            staging.put("items", devices.get("items").copy());
            result.put("devices", staging);
        }
        return result;
    }

    private static void splitDevices(CompoundTag nodes, CompoundTag devices, CompoundTag runtime, Map<Long, Long> powerKeys) {
        var groups = new HashMap<Integer, Integer>();
        for (var raw : devices.getList("groups", Tag.TAG_COMPOUND)) {
            var group = (CompoundTag) raw;
            int id = group.getInt("id");
            int node = forDevice(group.getString("type"));
            if (groups.putIfAbsent(id, node) != null) throw new IllegalArgumentException("Duplicate old device group");
            processor(nodes, node).getCompound("devices").getList("groups", Tag.TAG_COMPOUND).add(group.copy());
            powerKeys.put((long) id, powerKey(node, id));
        }
        for (var raw : runtime.getList("batches", Tag.TAG_COMPOUND)) {
            var batch = (CompoundTag) raw;
            int node = groupNode(groups, batch.getInt("group"));
            if (node != PUMP && node != ACTIVATOR) throw new IllegalArgumentException("Invalid old batch type");
            processor(nodes, node).getList("batches", Tag.TAG_COMPOUND).add(batch.copy());
        }
        for (String key : new String[]{"upgrade_pool", "upgrade_targets"}) {
            var old = devices.getCompound(key);
            for (String type : old.getAllKeys()) {
                var bay = processor(nodes, forDevice(type)).getCompound("devices");
                if (!bay.contains(key)) bay.put(key, new CompoundTag());
                bay.getCompound(key).put(type, old.get(type).copy());
            }
        }
        var pending = devices.getCompound("maintenance");
        if (!pending.isEmpty() && !pending.getBoolean("local")) {
            int node = groupNode(groups, pending.getInt("group"));
            processor(nodes, node).getCompound("devices").put("maintenance", pending.copy());
        }
        for (int node : new int[]{PUMP, SEPARATOR, ROTARY, ACTIVATOR, INFUSER}) {
            processor(nodes, node).getCompound("devices").putInt("next", devices.getInt("next"));
        }
    }

    private static void splitTowers(CompoundTag nodes, CompoundTag towers, CompoundTag runtime, Map<Long, Long> powerKeys) {
        for (var raw : towers.getList("towers", Tag.TAG_COMPOUND)) {
            var tower = ((CompoundTag) raw).copy();
            int node = switch (tower.getInt("stage")) {
                case 0 -> BRINE;
                case 1 -> DISTILL;
                default -> throw new IllegalArgumentException("Invalid old tower stage");
            };
            int id = tower.getInt("id");
            long previousKey = (long) Integer.MAX_VALUE + id;
            if (powerKeys.putIfAbsent(previousKey, powerKey(node, id)) != null) throw new IllegalArgumentException("Duplicate old tower ID");
            tower.putInt("stage", 0);
            processor(nodes, node).getCompound("towers").getList("towers", Tag.TAG_COMPOUND).add(tower);
        }
        for (int node : new int[]{BRINE, DISTILL}) {
            var processor = processor(nodes, node);
            processor.getCompound("towers").putInt("next", towers.getInt("next"));
            processor.putInt("tower_feed", runtime.getInt(node == BRINE ? "tower_water_split" : "brine_split"));
        }
    }

    private static int forDevice(String type) {
        return switch (type) {
            case "electric_pump" -> PUMP;
            case "electrolytic_separator" -> SEPARATOR;
            case "rotary_condensentrator" -> ROTARY;
            case "solar_neutron_activator" -> ACTIVATOR;
            case "chemical_infuser" -> INFUSER;
            default -> throw new IllegalArgumentException("Unknown old device " + type);
        };
    }

    private static int groupNode(Map<Integer, Integer> groups, int id) {
        var node = groups.get(id);
        if (node == null) throw new IllegalArgumentException("Unknown old device group");
        return node;
    }

    private static final class Defaults {
        static final GraphDefinition GRAPH = LineBlueprint.builtin("fusion_fuel").items().orElseThrow();
    }

    private static long powerKey(int node, int worker) { return (long) node << 32 | Integer.toUnsignedLong(worker); }
    private static CompoundTag node(CompoundTag nodes, int id) { return nodes.getCompound(Integer.toString(id)); }
    private static CompoundTag processor(CompoundTag nodes, int id) { return node(nodes, id).getCompound("processor"); }

    private static void inventory(CompoundTag nodes, int id, CompoundTag old, String... mapping) {
        var inventory = node(nodes, id).getCompound("inventory");
        for (int i = 0; i < mapping.length; i += 2) inventory.putLong(mapping[i], old.getLong(mapping[i + 1]));
    }
}
