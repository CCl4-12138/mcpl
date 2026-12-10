package cn.mcpl.integration.mekanism;

import cn.mcpl.integration.mekanism.MekDevices.Type;
import java.util.List;
import mekanism.common.content.blocktype.FactoryType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

/** Resolve optional factory items by registry name without loading any add-on classes. */
final class MekAddonFactories {
    static final String EXTRA = "mekanism_extras";
    static final String MORE_MACHINE = "mekmm";
    private static final List<String> STANDARD_GRADES = List.of("basic", "advanced", "elite", "ultimate");
    private static final List<String> EXTRA_GRADES = List.of("absolute", "supreme", "cosmic", "infinite");
    static final int STANDARD_COUNT = STANDARD_GRADES.size();
    static final int MAX_TIER = STANDARD_COUNT + EXTRA_GRADES.size();

    private MekAddonFactories() {}

    static Item factory(Type type, FactoryType nativeFactory, int tier) {
        String moreMachine = moreMachineFactory(type);
        if (tier <= STANDARD_COUNT) {
            return moreMachine == null ? Items.AIR
                  : item(MORE_MACHINE, STANDARD_GRADES.get(tier - 1) + '_' + moreMachine + "_factory");
        }
        String path = nativeFactory == null ? moreMachine : nativeFactory.getRegistryNameComponent();
        return path == null ? Items.AIR : item(EXTRA, EXTRA_GRADES.get(tier - STANDARD_COUNT - 1) + '_' + path + "_factory");
    }

    static Item installer(int from) {
        return item(EXTRA, EXTRA_GRADES.get(from - STANDARD_COUNT) + "_tier_installer");
    }

    static Item stackingItem() { return item(EXTRA, "upgrade_stack"); }
    static Item advancedPump() { return item(EXTRA, "advanced_electric_pump"); }
    static Item ionicMembraneItem() { return item(EXTRA, "upgrade_ionic_membrane"); }

    private static String moreMachineFactory(Type type) {
        return switch (type) {
            case OXIDIZER -> "oxidizing";
            case DISSOLUTION -> "dissolving";
            case WASHER -> "washing";
            case REACTION_CHAMBER -> "pressurised_reacting";
            case CRYSTALLIZER -> "crystallizing";
            case CENTRIFUGE -> "centrifuging";
            case PIGMENT_EXTRACTOR -> "pigment_extracting";
            case PAINTER -> "painting";
            default -> null;
        };
    }

    private static Item item(String namespace, String path) {
        return BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath(namespace, path));
    }
}
