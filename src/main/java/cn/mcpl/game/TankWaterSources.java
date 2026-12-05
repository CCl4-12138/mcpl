package cn.mcpl.game;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluids;

final class TankWaterSources {
    private static final ResourceLocation JUST_SINK = ResourceLocation.fromNamespaceAndPath("just_sink", "sink");
    private static final ResourceLocation KITCHEN_SINK = ResourceLocation.fromNamespaceAndPath("cookingforblockheads", "sink");
    private final Map<Integer, ItemStack> installed = new HashMap<>();

    static boolean accepts(GraphDefinition definition, GraphDefinition.Node node, GraphDefinition.Port port) {
        boolean input = node.external() ? node.kind() == GraphDefinition.Kind.INPUT && !definition.inferredPorts().contains(node.id()) : port.input();
        return input && node.portEnabled(port.id()) && port.material().fluid() == Fluids.WATER;
    }

    static boolean supports(ItemStack stack) {
        if (!(stack.getItem() instanceof BlockItem item)) return false;
        var id = BuiltInRegistries.ITEM.getKey(item);
        if (id.equals(JUST_SINK) || id.equals(KITCHEN_SINK)) return true;
        if (!id.getNamespace().equals(KITCHEN_SINK.getNamespace())) return false;
        for (DyeColor color : DyeColor.values()) if (id.getPath().equals(color.getName() + "_sink")) return true;
        return false;
    }

    boolean isEmpty() { return installed.isEmpty(); }

    int conflictingNode(GraphDefinition oldGraph, GraphDefinition next) {
        for (int selection : installed.keySet()) {
            int id = selection >>> 4;
            int index = selection & 15;
            var oldNode = oldGraph.nodes().stream().filter(node -> node.id() == id).findFirst().orElseThrow();
            var node = next.nodes().stream().filter(candidate -> candidate.id() == id).findFirst().orElse(null);
            if (node == null || node.kind() != oldNode.kind() || node.machine() != oldNode.machine() || index >= node.ports().size()) return id;
            var port = node.ports().get(index);
            if (!oldNode.ports().get(index).id().equals(port.id()) || !accepts(next, node, port)) return id;
        }
        return 0;
    }

    ItemStack stack(int id) {
        return installed.getOrDefault(id, ItemStack.EMPTY);
    }

    ItemStack remove(int id) {
        var source = installed.remove(id);
        return source == null ? ItemStack.EMPTY : source;
    }

    void install(int id, ItemStack stack) { installed.put(id, stack.copyWithCount(1)); }

    void forEach(java.util.function.IntConsumer supply) { installed.keySet().forEach(supply::accept); }

    CompoundTag save(HolderLookup.Provider registries) {
        var tag = new CompoundTag();
        installed.forEach((id, source) -> tag.put(Integer.toString(id), source.save(registries)));
        return tag;
    }

    void load(CompoundTag tag, GraphDefinition graph, HolderLookup.Provider registries) {
        installed.clear();
        for (var node : graph.nodes()) {
            for (var port : node.ports()) {
                if (!accepts(graph, node, port)) continue;
                int selection = node.portSelection(port);
                if (!tag.contains(Integer.toString(selection))) continue;
                var stack = ItemStack.parseOptional(registries, tag.getCompound(Integer.toString(selection)));
                if (supports(stack)) install(selection, stack);
            }
        }
    }
}
