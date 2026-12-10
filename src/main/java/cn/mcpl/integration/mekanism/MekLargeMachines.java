package cn.mcpl.integration.mekanism;

import cn.mcpl.integration.mekanism.MekDevices.Type;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

final class MekLargeMachines {
    private MekLargeMachines() {}

    static Item item(Type type) {
        return switch (type) {
            case SEPARATOR, ROTARY, ACTIVATOR, INFUSER, PIGMENT_MIXER, NUCLEOSYNTHESIZER ->
                  BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath(MekAddonFactories.MORE_MACHINE, "large_" + type.key()));
            default -> Items.AIR;
        };
    }

    static long tankCapacity(Type type, boolean input) {
        return switch (type) {
            case SEPARATOR -> 24_000_000;
            case ROTARY, ACTIVATOR -> 10_000_000;
            case INFUSER -> input ? 5_000_000 : 10_000_000;
            case PIGMENT_MIXER -> input ? 10_000_000 : 20_000_000;
            case NUCLEOSYNTHESIZER -> 10_000;
            default -> throw new IllegalArgumentException("Unavailable large machine variant");
        };
    }
}
