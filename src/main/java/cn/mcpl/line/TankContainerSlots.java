package cn.mcpl.line;

import cn.mcpl.core.Tank;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDefinition.Kind;
import cn.mcpl.graph.GraphMaterial;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluids;

/** 保存装在储罐端口上的供料和收料容器，并在物流结算前处理容器交换。 */
final class TankContainerSlots {
    /** 通过端口选择编号和可选的单塔 ID 定位容器槽。 */
    record Slot(int selection, int tower) {
        int node() { return selection >>> 4; }
        String key() { return tower == 0 ? Integer.toString(selection) : selection + "_" + tower; }
    }

    private static final ResourceLocation JUST_SINK = ResourceLocation.fromNamespaceAndPath("just_sink", "sink");
    private static final ResourceLocation KITCHEN_SINK = ResourceLocation.fromNamespaceAndPath("cookingforblockheads", "sink");
    private final Map<Slot, ItemStack> installed = new LinkedHashMap<>();

    static boolean accepts(GraphDefinition.Node node, GraphDefinition.Port port) {
        return node.portEnabled(port.id()) && port.material().medium() != GraphMaterial.Medium.ITEM;
    }

    static boolean input(GraphDefinition.Node node, GraphDefinition.Port port) {
        return node.external() ? node.kind() == GraphDefinition.Kind.INPUT : port.input();
    }

    static boolean acceptsSink(GraphDefinition definition, GraphDefinition.Node node, GraphDefinition.Port port) {
        return accepts(node, port) && input(node, port) && (!node.external() || !definition.inferredPorts().contains(node.id()))
              && port.material().fluid() == Fluids.WATER;
    }

    static boolean isSink(ItemStack stack) {
        if (!(stack.getItem() instanceof BlockItem item)) return false;
        var id = BuiltInRegistries.ITEM.getKey(item);
        if (id.equals(JUST_SINK) || id.equals(KITCHEN_SINK)) return true;
        if (!id.getNamespace().equals(KITCHEN_SINK.getNamespace())) return false;
        for (DyeColor color : DyeColor.values()) if (id.getPath().equals(color.getName() + "_sink")) return true;
        return false;
    }

    boolean isEmpty() { return installed.isEmpty(); }

    int conflictingNode(GraphDefinition oldGraph, GraphDefinition next, Set<Integer> removed) {
        for (var entry : installed.entrySet()) {
            var slot = entry.getKey();
            int id = slot.node();
            if (removed.contains(id)) continue;
            int index = slot.selection() & 15;
            var oldNode = oldGraph.nodes().stream().filter(node -> node.id() == id).findFirst().orElseThrow();
            var node = next.nodes().stream().filter(candidate -> candidate.id() == id).findFirst().orElse(null);
            if (node == null || node.kind() != oldNode.kind() || node.machine() != oldNode.machine() || index >= node.ports().size()) return id;
            var port = node.ports().get(index);
            var previous = oldNode.ports().get(index);
            if (!previous.id().equals(port.id()) || previous.material().medium() != port.material().medium()
                  || input(oldNode, previous) != input(node, port) || !accepts(node, port)
                  || isSink(entry.getValue()) && !acceptsSink(next, node, port)) return id;
        }
        return 0;
    }

    ItemStack stack(Slot slot) { return installed.getOrDefault(slot, ItemStack.EMPTY); }

    ItemStack remove(Slot slot) {
        var source = installed.remove(slot);
        return source == null ? ItemStack.EMPTY : source;
    }

    void install(Slot slot, ItemStack stack) { installed.put(slot, stack.copyWithCount(1)); }

    boolean hasTower(int node, int tower) {
        return installed.keySet().stream().anyMatch(slot -> slot.node() == node && slot.tower() == tower);
    }

    List<ItemStack> contents(Set<Integer> nodes) {
        return installed.entrySet().stream().filter(entry -> nodes.contains(entry.getKey().node())).map(Map.Entry::getValue).toList();
    }

    void removeNodes(Set<Integer> nodes) {
        installed.keySet().removeIf(slot -> nodes.contains(slot.node()));
    }

    void tick(LineBlockEntity host) {
        installed.replaceAll((slot, container) -> LineRecovery.transferContainer(host, slot, container, true));
        collectOutputs(host, Kind.MACHINE);
        collectOutputs(host, Kind.OUTPUT);
    }

    private void collectOutputs(LineBlockEntity host, Kind kind) {
        installed.replaceAll((slot, container) -> host.graph.nodes.get(slot.node()).definition().kind() == kind
              ? LineRecovery.transferContainer(host, slot, container, false) : container);
    }

    Set<Tank> waitingForBuckets(LineBlockEntity host) {
        if (installed.isEmpty()) return Set.of();
        var waiting = new HashSet<Tank>();
        installed.forEach((slot, container) -> {
            if (!container.is(Items.BUCKET)) return;
            Tank tank = LineRecovery.waitingForBucket(host, slot, container);
            if (tank != null) waiting.add(tank);
        });
        return waiting;
    }

    long reservedForContainers(LineBlockEntity host, Tank tank) {
        long stock = tank.amount();
        if (stock == 0 || installed.isEmpty()) return 0;
        long reserved = 0;
        for (var entry : installed.entrySet()) {
            reserved += LineRecovery.reserveForContainer(host, entry.getKey(), entry.getValue(), tank, stock - reserved);
            if (reserved == stock) break;
        }
        return reserved;
    }

    CompoundTag save(HolderLookup.Provider registries) {
        var tag = new CompoundTag();
        installed.forEach((slot, source) -> tag.put(slot.key(), source.save(registries)));
        return tag;
    }

    /** 所有槽位均可恢复后才替换现有容器。缺少附属时交由控制器冻结并保存原始快照。 */
    void load(CompoundTag tag, GraphRuntime graph, HolderLookup.Provider registries) {
        if (tag.isEmpty()) {
            installed.clear();
            return;
        }
        var restored = new TankContainerSlots();
        for (var runtime : graph.nodes.values()) {
            var node = runtime.definition();
            for (var port : node.ports()) {
                if (!accepts(node, port)) continue;
                int selection = node.portSelection(port);
                restored.loadSlot(tag, new Slot(selection, 0), registries);
                if (runtime.towers() != null) {
                    for (int tower : runtime.towers().ids()) restored.loadSlot(tag, new Slot(selection, tower), registries);
                }
            }
        }
        installed.clear();
        installed.putAll(restored.installed);
    }

    private void loadSlot(CompoundTag tag, Slot slot, HolderLookup.Provider registries) {
        if (!tag.contains(slot.key())) return;
        var saved = tag.getCompound(slot.key());
        // 空复合标签表示空槽。非空记录解析失败时不能按空槽重存，否则装回附属也无法恢复。
        if (saved.isEmpty() && tag.contains(slot.key(), Tag.TAG_COMPOUND)) return;
        var stack = ItemStack.parseOptional(registries, saved);
        if (stack.isEmpty()) throw new IllegalArgumentException("Unreadable tank container in slot " + slot.key());
        install(slot, stack);
    }
}
