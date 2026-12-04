package cn.mcpl.integration;

import cn.mcpl.core.DeviceGroup.Spec;
import java.util.EnumMap;
import java.util.Map;
import java.util.Set;
import mekanism.api.Upgrade;
import mekanism.api.security.SecurityMode;
import mekanism.common.attachments.component.UpgradeAware;
import mekanism.common.block.attribute.Attribute;
import mekanism.common.block.attribute.AttributeEnergy;
import mekanism.common.config.MekanismConfig;
import mekanism.common.tile.prefab.TileEntityElectricMachine;
import mekanism.common.content.blocktype.FactoryType;
import mekanism.common.registries.MekanismBlocks;
import mekanism.common.registries.MekanismDataComponents;
import mekanism.common.registries.MekanismItems;
import mekanism.common.tier.FactoryTier;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

public final class MekDevices {
    public static final int MAX_FACTORY_CHANNELS = 1 + 2 * MekAddonFactories.MAX_TIER;

    private MekDevices() {}

    public enum Type {
        PUMP("electric_pump", true, true, false),
        SEPARATOR("electrolytic_separator", true, false, true),
        ROTARY("rotary_condensentrator", true, false, true),
        ACTIVATOR("solar_neutron_activator", false, false, false),
        INFUSER("chemical_infuser", true, false, true),
        HEATER("resistive_heater", false, false, true),
        ENRICHER("enrichment_chamber", true, false, true),
        OXIDIZER("chemical_oxidizer", true, false, true),
        DISSOLUTION("chemical_dissolution_chamber", true, false, true),
        CENTRIFUGE("isotopic_centrifuge", true, false, true),
        CRUSHER("crusher", true, false, true),
        REACTION_CHAMBER("pressurized_reaction_chamber", true, false, true),
        PURIFIER("purification_chamber", true, false, true),
        INJECTOR("chemical_injection_chamber", true, false, true),
        WASHER("chemical_washer", true, false, true),
        CRYSTALLIZER("chemical_crystallizer", true, false, true),
        SMELTER("energized_smelter", true, false, true),
        COMPRESSOR("osmium_compressor", true, false, true),
        METALLURGIC_INFUSER("metallurgic_infuser", true, false, true),
        COMBINER("combiner", true, false, true),
        SAWMILL("precision_sawmill", true, false, true),
        PIGMENT_EXTRACTOR("pigment_extractor", true, false, true),
        PIGMENT_MIXER("pigment_mixer", true, false, true),
        PAINTER("painting_machine", true, false, true),
        NUCLEOSYNTHESIZER("antiprotonic_nucleosynthesizer", false, false, true);

        private final String path;
        private final boolean standard;
        private final boolean filter;
        private final boolean muffling;

        Type(String path, boolean standard, boolean filter, boolean muffling) {
            this.path = path;
            this.standard = standard;
            this.filter = filter;
            this.muffling = muffling;
        }

        public String key() { return path; }
        public Item item() { return BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("mekanism", path)); }
        private FactoryType factoryType() {
            return switch (this) {
                case ENRICHER -> FactoryType.ENRICHING;
                case CRUSHER -> FactoryType.CRUSHING;
                case PURIFIER -> FactoryType.PURIFYING;
                case INJECTOR -> FactoryType.INJECTING;
                case SMELTER -> FactoryType.SMELTING;
                case COMPRESSOR -> FactoryType.COMPRESSING;
                case METALLURGIC_INFUSER -> FactoryType.INFUSING;
                case COMBINER -> FactoryType.COMBINING;
                case SAWMILL -> FactoryType.SAWING;
                default -> null;
            };
        }
        public boolean supportsFactories() { return factoryItem(1) != Items.AIR; }

        private Item factoryItem(int tier) {
            FactoryType nativeFactory = factoryType();
            if (tier <= MekAddonFactories.STANDARD_COUNT && nativeFactory != null) {
                return MekanismBlocks.getFactory(FactoryTier.values()[tier - 1], nativeFactory).asItem();
            }
            return MekAddonFactories.factory(this, nativeFactory, tier);
        }

        public Item item(int tier) {
            if (tier == 0) return item();
            Item factory = tier > 0 && tier <= MekAddonFactories.MAX_TIER ? factoryItem(tier) : Items.AIR;
            if (factory == Items.AIR) throw new IllegalArgumentException("Unavailable factory tier");
            return factory;
        }

        int tierOf(ItemStack stack) {
            if (stack.is(item())) return 0;
            for (int tier = 1; tier <= MekAddonFactories.MAX_TIER; tier++) {
                Item factory = factoryItem(tier);
                if (factory == Items.AIR) break;
                if (stack.is(factory)) return tier;
            }
            return -1;
        }

        public int tierCount() {
            int tier = 1;
            while (tier <= MekAddonFactories.MAX_TIER && factoryItem(tier) != Items.AIR) tier++;
            return tier;
        }

        public int channels(int tier) {
            return 1 + tier * 2;
        }

        public int installerSource(ItemStack stack) {
            for (int from = 0, last = tierCount() - 1; from < last; from++) {
                Item installer = factoryInstaller(from);
                if (installer != Items.AIR && ItemStack.isSameItemSameComponents(new ItemStack(installer), stack)) return from;
            }
            return -1;
        }
        public boolean supports(Upgrade upgrade) {
            return switch (upgrade) {
                case SPEED, ENERGY -> standard;
                case CHEMICAL -> this == DISSOLUTION || this == PURIFIER || this == INJECTOR;
                case FILTER -> filter;
                case MUFFLING -> muffling;
                default -> false;
            };
        }
        public boolean valid(Spec spec) {
            return path.equals(spec.type()) && (spec.tier() == 0 || factoryItem(spec.tier()) != Items.AIR) && (standard || spec.speed() == 0 && spec.energy() == 0)
                  && (supports(Upgrade.CHEMICAL) || spec.chemical() == 0) && (filter || !spec.filter()) && (muffling || !spec.muffling());
        }

        public Spec spec(int speed, int energy, boolean filtering, boolean quiet) {
            return new Spec(path, speed, energy, filtering, quiet);
        }

        public long capacity(Spec spec) {
            if (spec.tier() != 0) {
                return checked(factoryEnergy(spec).getStorage() * Math.pow(multiplier(), spec.energy() / 8.0));
            }
            long base = switch (this) {
                case PUMP -> MekanismConfig.storage.electricPump.get();
                case SEPARATOR -> MekanismConfig.storage.electrolyticSeparator.get();
                case ROTARY -> MekanismConfig.storage.rotaryCondensentrator.get();
                case INFUSER -> MekanismConfig.storage.chemicalInfuser.get();
                case ENRICHER -> MekanismConfig.storage.enrichmentChamber.get();
                case OXIDIZER -> MekanismConfig.storage.chemicalOxidizer.get();
                case DISSOLUTION -> MekanismConfig.storage.chemicalDissolutionChamber.get();
                case CENTRIFUGE -> MekanismConfig.storage.isotopicCentrifuge.get();
                case CRUSHER -> MekanismConfig.storage.crusher.get();
                case REACTION_CHAMBER -> MekanismConfig.storage.pressurizedReactionBase.get();
                case PURIFIER -> MekanismConfig.storage.purificationChamber.get();
                case INJECTOR -> MekanismConfig.storage.chemicalInjectionChamber.get();
                case WASHER -> MekanismConfig.storage.chemicalWasher.get();
                case CRYSTALLIZER -> MekanismConfig.storage.chemicalCrystallizer.get();
                case SMELTER -> MekanismConfig.storage.energizedSmelter.get();
                case COMPRESSOR -> MekanismConfig.storage.osmiumCompressor.get();
                case METALLURGIC_INFUSER -> MekanismConfig.storage.metallurgicInfuser.get();
                case COMBINER -> MekanismConfig.storage.combiner.get();
                case SAWMILL -> MekanismConfig.storage.precisionSawmill.get();
                case PIGMENT_EXTRACTOR -> MekanismConfig.storage.pigmentExtractor.get();
                case PIGMENT_MIXER -> MekanismConfig.storage.pigmentMixer.get();
                case PAINTER -> MekanismConfig.storage.paintingMachine.get();
                case NUCLEOSYNTHESIZER -> MekanismConfig.storage.antiprotonicNucleosynthesizer.get();
                default -> 0;
            };
            return checked(base * Math.pow(multiplier(), spec.energy() / 8.0));
        }

        private AttributeEnergy factoryEnergy(Spec spec) {
            var block = ((BlockItem) item(spec.tier())).getBlock();
            return Attribute.get(block, AttributeEnergy.class);
        }
    }

    public record Admission(Type type, Spec spec, long energy, long power) {}

    public static Type type(String key) {
        for (Type type : Type.values()) if (type.path.equals(key)) return type;
        throw new IllegalArgumentException("Unsupported machine");
    }

    public static Admission read(ItemStack stack) {
        Type type = null;
        int tier = 0;
        for (Type candidate : Type.values()) {
            int candidateTier = candidate.tierOf(stack);
            if (candidateTier >= 0) {
                type = candidate;
                tier = candidateTier;
                break;
            }
        }
        if (type == null) throw new IllegalArgumentException("mcpl.error.machine");
        if (stack.has(MekanismDataComponents.OWNER)
              || stack.getOrDefault(MekanismDataComponents.SECURITY, SecurityMode.PUBLIC) != SecurityMode.PUBLIC) {
            throw new IllegalArgumentException("mcpl.error.security");
        }
        requireSupportedComponents(stack, tier);
        var items = stack.get(MekanismDataComponents.ATTACHED_ITEMS);
        var fluids = stack.get(MekanismDataComponents.ATTACHED_FLUIDS);
        var chemicals = stack.get(MekanismDataComponents.ATTACHED_CHEMICALS);
        var heat = stack.get(MekanismDataComponents.ATTACHED_HEAT);
        if (items != null && items.containers().stream().anyMatch(item -> !item.isEmpty())
              || fluids != null && fluids.containers().stream().anyMatch(fluid -> !fluid.isEmpty())
              || chemicals != null && chemicals.containers().stream().anyMatch(chemical -> !chemical.isEmpty())
              || heat != null && heat.containers().stream().anyMatch(capacitor -> capacitor.heat().isPresent())) {
            throw new IllegalArgumentException("mcpl.error.contents");
        }
        UpgradeAware upgrade = stack.getOrDefault(MekanismDataComponents.UPGRADES, UpgradeAware.EMPTY);
        if (!upgrade.inputSlot().isEmpty() || !upgrade.outputSlot().isEmpty()) throw new IllegalArgumentException("mcpl.error.contents");
        for (var entry : upgrade.upgrades().entrySet()) {
            if (!upgradeItems().containsKey(entry.getKey()) || entry.getValue() <= 0 || entry.getValue() > entry.getKey().getMax()) {
                throw new IllegalArgumentException("mcpl.error.upgrades");
            }
        }
        Spec spec = new Spec(type.key(), upgrade.getUpgradeCount(Upgrade.SPEED), upgrade.getUpgradeCount(Upgrade.ENERGY),
              upgrade.getUpgradeCount(Upgrade.FILTER) != 0, upgrade.getUpgradeCount(Upgrade.MUFFLING) != 0, tier,
              upgrade.getUpgradeCount(Upgrade.CHEMICAL));
        if (!type.valid(spec)) throw new IllegalArgumentException("mcpl.error.upgrades");
        long energy = 0;
        var attached = stack.get(MekanismDataComponents.ATTACHED_ENERGY);
        if (attached != null) {
            for (long amount : attached.containers()) {
                if (amount < 0) throw new IllegalArgumentException("mcpl.error.contents");
                energy = Math.addExact(energy, amount);
            }
        }
        long power = stack.getOrDefault(MekanismDataComponents.ENERGY_USAGE, 100L);
        return new Admission(type, spec, energy, power);
    }

    private static void requireSupportedComponents(ItemStack stack, int tier) {
        Set<DataComponentType<?>> allowed = Set.of(DataComponents.CUSTOM_NAME, DataComponents.ITEM_NAME,
              MekanismDataComponents.SIDE_CONFIG.get(), MekanismDataComponents.EJECTOR.get(),
              MekanismDataComponents.SECURITY.get(), MekanismDataComponents.REDSTONE_CONTROL.get(),
              MekanismDataComponents.DUMP_MODE.get(), MekanismDataComponents.SECONDARY_DUMP_MODE.get(),
              MekanismDataComponents.ROTARY_MODE.get(), MekanismDataComponents.ENERGY_USAGE.get(),
              MekanismDataComponents.UPGRADES.get(), MekanismDataComponents.ATTACHED_ENERGY.get(),
              MekanismDataComponents.ATTACHED_ITEMS.get(), MekanismDataComponents.ATTACHED_FLUIDS.get(),
              MekanismDataComponents.ATTACHED_CHEMICALS.get(), MekanismDataComponents.ATTACHED_HEAT.get());
        for (var entry : stack.getComponentsPatch().entrySet()) {
            if (tier > 0 && entry.getKey() == MekanismDataComponents.SORTING.get()) continue;
            if (!allowed.contains(entry.getKey())) throw new IllegalArgumentException("mcpl.error.components");
        }
    }

    public static ItemStack make(Spec spec, int count) {
        ItemStack stack = new ItemStack(type(spec.type()).item(spec.tier()), count);
        Map<Upgrade, Integer> upgrades = counts(spec);
        if (!upgrades.isEmpty()) stack.set(MekanismDataComponents.UPGRADES, new UpgradeAware(upgrades, ItemStack.EMPTY, ItemStack.EMPTY));
        return stack;
    }

    public static Map<Upgrade, Integer> counts(Spec spec) {
        var map = new EnumMap<Upgrade, Integer>(Upgrade.class);
        if (spec.speed() > 0) map.put(Upgrade.SPEED, spec.speed());
        if (spec.energy() > 0) map.put(Upgrade.ENERGY, spec.energy());
        if (spec.chemical() > 0) map.put(Upgrade.CHEMICAL, spec.chemical());
        if (spec.filter()) map.put(Upgrade.FILTER, 1);
        if (spec.muffling()) map.put(Upgrade.MUFFLING, 1);
        return map;
    }

    public static int upgradeLimit(Upgrade upgrade) {
        return switch (upgrade) {
            case SPEED, ENERGY, CHEMICAL -> upgrade.getMax();
            case FILTER, MUFFLING -> 1;
            default -> 0;
        };
    }

    public static Spec withUpgrade(Spec spec, Upgrade upgrade, int level) {
        return switch (upgrade) {
            case SPEED -> new Spec(spec.type(), level, spec.energy(), spec.filter(), spec.muffling(), spec.tier(), spec.chemical());
            case ENERGY -> new Spec(spec.type(), spec.speed(), level, spec.filter(), spec.muffling(), spec.tier(), spec.chemical());
            case CHEMICAL -> new Spec(spec.type(), spec.speed(), spec.energy(), spec.filter(), spec.muffling(), spec.tier(), level);
            case FILTER -> new Spec(spec.type(), spec.speed(), spec.energy(), level != 0, spec.muffling(), spec.tier(), spec.chemical());
            case MUFFLING -> new Spec(spec.type(), spec.speed(), spec.energy(), spec.filter(), level != 0, spec.tier(), spec.chemical());
            default -> throw new IllegalArgumentException("Unsupported node upgrade");
        };
    }

    public static Map<Upgrade, Item> upgradeItems() {
        return Map.of(Upgrade.SPEED, MekanismItems.SPEED_UPGRADE.get(), Upgrade.ENERGY, MekanismItems.ENERGY_UPGRADE.get(),
              Upgrade.CHEMICAL, MekanismItems.CHEMICAL_UPGRADE.get(), Upgrade.FILTER, MekanismItems.FILTER_UPGRADE.get(),
              Upgrade.MUFFLING, MekanismItems.MUFFLING_UPGRADE.get());
    }

    public static int pumpPeriod(Spec spec) {
        return Math.max(1, (int) (19 * Math.pow(multiplier(), -spec.speed() / 8.0)));
    }

    public static int itemProcessingPeriod(Spec spec) {
        return progressPeriod(spec, TileEntityElectricMachine.BASE_TICKS_REQUIRED);
    }

    public static Item factoryInstaller(int fromTier) {
        return switch (fromTier) {
            case 0 -> MekanismItems.BASIC_TIER_INSTALLER.asItem();
            case 1 -> MekanismItems.ADVANCED_TIER_INSTALLER.asItem();
            case 2 -> MekanismItems.ELITE_TIER_INSTALLER.asItem();
            case 3 -> MekanismItems.ULTIMATE_TIER_INSTALLER.asItem();
            default -> {
                if (fromTier < MekAddonFactories.STANDARD_COUNT || fromTier >= MekAddonFactories.MAX_TIER) {
                    throw new IllegalArgumentException("Invalid factory installer tier");
                }
                yield MekAddonFactories.installer(fromTier);
            }
        };
    }

    public static int itemProcessingOperations(Spec spec) {
        return progressOperations(spec, TileEntityElectricMachine.BASE_TICKS_REQUIRED);
    }

    public static int progressPeriod(Spec spec, int baseTicks) {
        return Math.max(1, (int) (baseTicks * Math.pow(multiplier(), -spec.speed() / 8.0)));
    }

    public static int progressOperations(Spec spec, int baseTicks) {
        return Math.max(1, (int) (Math.pow(multiplier(), spec.speed() / 8.0) / baseTicks));
    }

    public static long chemicalCharge(Type type, Spec spec, long amount, int period, int baseTicks) {
        if (type == Type.COMPRESSOR || type == Type.METALLURGIC_INFUSER || type == Type.PAINTER || type == Type.NUCLEOSYNTHESIZER) {
            return Math.multiplyExact(amount, baseTicks);
        }
        double mean = Math.pow(multiplier(), (2 * spec.speed() - spec.chemical()) / 8.0);
        return checked(Math.max(1, Math.ceil(amount * (double) period * mean)));
    }

    public static long stepCost(Type type, Spec spec) {
        return stepCost(type, spec, 0);
    }

    public static long stepCost(Type type, Spec spec, long recipeEnergy) {
        long base = spec.tier() == 0 ? baseUsage(type) : type.factoryEnergy(spec).getUsage();
        return checked(Math.ceil(Math.addExact(base, recipeEnergy)
              * Math.pow(multiplier(), (2 * spec.speed() - spec.energy()) / 8.0)));
    }

    private static long baseUsage(Type type) {
        return switch (type) {
            case PUMP -> MekanismConfig.usage.electricPump.get();
            case ROTARY -> MekanismConfig.usage.rotaryCondensentrator.get();
            case INFUSER -> MekanismConfig.usage.chemicalInfuser.get();
            case OXIDIZER -> MekanismConfig.usage.chemicalOxidizer.get();
            case DISSOLUTION -> MekanismConfig.usage.chemicalDissolutionChamber.get();
            case CENTRIFUGE -> MekanismConfig.usage.isotopicCentrifuge.get();
            case CRUSHER -> MekanismConfig.usage.crusher.get();
            case ENRICHER -> MekanismConfig.usage.enrichmentChamber.get();
            case REACTION_CHAMBER -> MekanismConfig.usage.pressurizedReactionBase.get();
            case PURIFIER -> MekanismConfig.usage.purificationChamber.get();
            case INJECTOR -> MekanismConfig.usage.chemicalInjectionChamber.get();
            case WASHER -> MekanismConfig.usage.chemicalWasher.get();
            case CRYSTALLIZER -> MekanismConfig.usage.chemicalCrystallizer.get();
            case SMELTER -> MekanismConfig.usage.energizedSmelter.get();
            case COMPRESSOR -> MekanismConfig.usage.osmiumCompressor.get();
            case METALLURGIC_INFUSER -> MekanismConfig.usage.metallurgicInfuser.get();
            case COMBINER -> MekanismConfig.usage.combiner.get();
            case SAWMILL -> MekanismConfig.usage.precisionSawmill.get();
            case PIGMENT_EXTRACTOR -> MekanismConfig.usage.pigmentExtractor.get();
            case PIGMENT_MIXER -> MekanismConfig.usage.pigmentMixer.get();
            case PAINTER -> MekanismConfig.usage.paintingMachine.get();
            case NUCLEOSYNTHESIZER -> MekanismConfig.usage.antiprotonicNucleosynthesizer.get();
            default -> 0;
        };
    }

    private static double multiplier() { return MekanismConfig.general.maxUpgradeMultiplier.get(); }

    private static long checked(double value) {
        if (!Double.isFinite(value) || value < 0 || value >= Long.MAX_VALUE) throw new ArithmeticException("Mek energy overflow");
        return (long) value;
    }
}
