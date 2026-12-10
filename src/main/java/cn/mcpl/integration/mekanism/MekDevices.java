package cn.mcpl.integration.mekanism;

import cn.mcpl.core.DeviceGroup;
import cn.mcpl.core.DeviceGroup.Spec;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import java.util.Set;
import java.util.function.IntSupplier;
import mekanism.api.Upgrade;
import mekanism.api.security.SecurityMode;
import mekanism.common.attachments.component.UpgradeAware;
import mekanism.common.block.attribute.Attribute;
import mekanism.common.block.attribute.AttributeEnergy;
import mekanism.common.block.attribute.AttributeUpgradeSupport;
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
            Item variant = variant(tier);
            if (variant == Items.AIR) throw new IllegalArgumentException("Unavailable machine variant");
            return variant;
        }

        private Item variant(int tier) {
            if (tier == DeviceGroup.LARGE_VARIANT) return MekLargeMachines.item(this);
            if (tier == DeviceGroup.ADVANCED_PUMP_VARIANT) return this == PUMP ? MekAddonFactories.advancedPump() : Items.AIR;
            return tier > 0 && tier <= MekAddonFactories.MAX_TIER ? factoryItem(tier) : Items.AIR;
        }

        public boolean available(int tier) { return tier == 0 || variant(tier) != Items.AIR; }

        public int tierOf(ItemStack stack) {
            if (stack.is(item())) return 0;
            if (!stack.isEmpty() && stack.is(MekLargeMachines.item(this))) return DeviceGroup.LARGE_VARIANT;
            if (!stack.isEmpty() && stack.is(variant(DeviceGroup.ADVANCED_PUMP_VARIANT))) return DeviceGroup.ADVANCED_PUMP_VARIANT;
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
            return tier == DeviceGroup.LARGE_VARIANT || tier == DeviceGroup.ADVANCED_PUMP_VARIANT ? 1 : 1 + tier * 2;
        }

        public int installerSource(ItemStack stack) {
            for (int from = 0, last = tierCount() - 1; from < last; from++) {
                Item installer = factoryInstaller(from);
                if (installer != Items.AIR && ItemStack.isSameItemSameComponents(new ItemStack(installer), stack)) return from;
            }
            return -1;
        }
        public boolean supports(Upgrade upgrade) {
            return supports(0, upgrade) || supports(DeviceGroup.LARGE_VARIANT, upgrade) || supports(DeviceGroup.ADVANCED_PUMP_VARIANT, upgrade)
                  || isStackingUpgrade(upgrade) && supports(tierCount() - 1, upgrade);
        }

        private boolean standardSupports(Upgrade upgrade) {
            return switch (upgrade) {
                case SPEED, ENERGY -> standard;
                case CHEMICAL -> this == DISSOLUTION || this == PURIFIER || this == INJECTOR;
                case FILTER -> filter;
                case MUFFLING -> muffling;
                default -> false;
            };
        }

        public boolean supports(int tier, Upgrade upgrade) {
            Upgrade prerequisite = empoweredPrerequisite(upgrade);
            if (prerequisite != null) {
                if (!available(tier) || !supports(tier, prerequisite) || !(item(tier) instanceof BlockItem block)) return false;
                var attributes = Attribute.get(block.getBlock(), AttributeUpgradeSupport.class);
                return attributes != null && attributes.supportedUpgrades().contains(upgrade);
            }
            if (tier == DeviceGroup.ADVANCED_PUMP_VARIANT) {
                return available(tier) && (upgrade == Upgrade.SPEED || upgrade == Upgrade.ENERGY || upgrade == Upgrade.FILTER
                      || isMembraneUpgrade(upgrade));
            }
            if (tier == DeviceGroup.LARGE_VARIANT) {
                if (!standardSupports(upgrade) && !(this == ACTIVATOR && (upgrade == Upgrade.SPEED || upgrade == Upgrade.MUFFLING))) return false;
                if (!(variant(tier) instanceof BlockItem block)) return false;
                var attributes = Attribute.get(block.getBlock(), AttributeUpgradeSupport.class);
                return attributes != null && attributes.supportedUpgrades().contains(upgrade);
            }
            if (!isStackingUpgrade(upgrade)) return standardSupports(upgrade);
            // These two immediate factory classes only read Speed for their operations per tick.
            if (tier <= MekAddonFactories.STANDARD_COUNT || this == WASHER || this == CENTRIFUGE) return false;
            Item factory = factoryItem(tier);
            if (!(factory instanceof BlockItem block)) return false;
            var attributes = Attribute.get(block.getBlock(), AttributeUpgradeSupport.class);
            return attributes != null && attributes.supportedUpgrades().contains(upgrade);
        }

        public boolean valid(Spec spec) {
            return path.equals(spec.type()) && available(spec.tier())
                  && validLevel(spec.tier(), Upgrade.SPEED, spec.speed()) && validLevel(spec.tier(), Upgrade.ENERGY, spec.energy())
                  && validLevel(spec.tier(), Upgrade.CHEMICAL, spec.chemical())
                  && validLevel(spec.tier(), empoweredSpeed(), spec.empoweredSpeed())
                  && validLevel(spec.tier(), empoweredEnergy(), spec.empoweredEnergy())
                  && (!spec.filter() || supports(spec.tier(), Upgrade.FILTER)) && (!spec.muffling() || supports(spec.tier(), Upgrade.MUFFLING))
                  && (!spec.membrane() || supports(spec.tier(), UpgradeItems.MEMBRANE))
                  && (spec.stack() == 0 || stackingUpgrade() != null && spec.stack() <= upgradeLimit(stackingUpgrade())
                        && supports(spec.tier(), stackingUpgrade()));
        }

        private boolean validLevel(int tier, Upgrade upgrade, int level) {
            return level == 0 || upgrade != null && level <= upgradeLimit(upgrade) && supports(tier, upgrade);
        }

        public Spec spec(int speed, int energy, boolean filtering, boolean quiet) {
            return new Spec(path, speed, energy, filtering, quiet);
        }

        public long capacity(Spec spec) {
            if (spec.tier() != 0) {
                var energy = variantEnergy(spec);
                return energy == null ? 0 : MekUpgradeMath.capacity(energy.getStorage(), spec);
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
            return MekUpgradeMath.capacity(base, spec);
        }

        private AttributeEnergy variantEnergy(Spec spec) {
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
        Upgrade stacking = stackingUpgrade();
        Upgrade membrane = UpgradeItems.MEMBRANE;
        Spec spec = new Spec(type.key(), upgrade.getUpgradeCount(Upgrade.SPEED), upgrade.getUpgradeCount(Upgrade.ENERGY),
              upgrade.getUpgradeCount(Upgrade.FILTER) != 0, upgrade.getUpgradeCount(Upgrade.MUFFLING) != 0, tier,
              upgrade.getUpgradeCount(Upgrade.CHEMICAL), stacking == null ? 0 : upgrade.getUpgradeCount(stacking),
              membrane != null && upgrade.getUpgradeCount(membrane) != 0,
              empoweredSpeed() == null ? 0 : upgrade.getUpgradeCount(empoweredSpeed()),
              empoweredEnergy() == null ? 0 : upgrade.getUpgradeCount(empoweredEnergy()));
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
            if (tier > 0 && tier <= MekAddonFactories.MAX_TIER && entry.getKey() == MekanismDataComponents.SORTING.get()) continue;
            if (MekEmpowered.isInserterConfig(entry.getKey())) continue;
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
        if (spec.stack() > 0) map.put(stackingUpgrade(), spec.stack());
        if (spec.membrane()) map.put(UpgradeItems.MEMBRANE, 1);
        if (spec.empoweredSpeed() > 0) map.put(empoweredSpeed(), spec.empoweredSpeed());
        if (spec.empoweredEnergy() > 0) map.put(empoweredEnergy(), spec.empoweredEnergy());
        return map;
    }

    public static int upgradeLimit(Upgrade upgrade) {
        return switch (upgrade) {
            case SPEED, ENERGY, CHEMICAL -> upgrade.getMax();
            case FILTER, MUFFLING -> 1;
            default -> empoweredPrerequisite(upgrade) != null ? upgrade.getMax()
                  : isStackingUpgrade(upgrade) ? Math.min(8, upgrade.getMax()) : isMembraneUpgrade(upgrade) ? 1 : 0;
        };
    }

    public static Spec withUpgrade(Spec spec, Upgrade upgrade, int level) {
        if (upgrade == empoweredSpeed()) return spec.withEmpowered(level, spec.empoweredEnergy());
        if (upgrade == empoweredEnergy()) return spec.withEmpowered(spec.empoweredSpeed(), level);
        Spec updated = switch (upgrade) {
            case SPEED -> new Spec(spec.type(), level, spec.energy(), spec.filter(), spec.muffling(), spec.tier(), spec.chemical(), spec.stack(), spec.membrane());
            case ENERGY -> new Spec(spec.type(), spec.speed(), level, spec.filter(), spec.muffling(), spec.tier(), spec.chemical(), spec.stack(), spec.membrane());
            case CHEMICAL -> new Spec(spec.type(), spec.speed(), spec.energy(), spec.filter(), spec.muffling(), spec.tier(), level, spec.stack(), spec.membrane());
            case FILTER -> new Spec(spec.type(), spec.speed(), spec.energy(), level != 0, spec.muffling(), spec.tier(), spec.chemical(), spec.stack(), spec.membrane());
            case MUFFLING -> new Spec(spec.type(), spec.speed(), spec.energy(), spec.filter(), level != 0, spec.tier(), spec.chemical(), spec.stack(), spec.membrane());
            default -> {
                if (isMembraneUpgrade(upgrade)) {
                    yield new Spec(spec.type(), spec.speed(), spec.energy(), spec.filter(), spec.muffling(), spec.tier(), spec.chemical(), spec.stack(), level != 0);
                }
                if (!isStackingUpgrade(upgrade)) throw new IllegalArgumentException("Unsupported node upgrade");
                yield new Spec(spec.type(), spec.speed(), spec.energy(), spec.filter(), spec.muffling(), spec.tier(), spec.chemical(), level, spec.membrane());
            }
        };
        return updated.withEmpowered(spec.empoweredSpeed(), spec.empoweredEnergy());
    }

    public static Map<Upgrade, Item> upgradeItems() {
        return UpgradeItems.ALL;
    }

    public static boolean isStackingUpgrade(Upgrade upgrade) { return upgrade != null && upgrade == stackingUpgrade(); }
    public static boolean isMembraneUpgrade(Upgrade upgrade) { return upgrade != null && upgrade == UpgradeItems.MEMBRANE; }
    public static Upgrade empoweredSpeed() { return MekEmpowered.speed(); }
    public static Upgrade empoweredEnergy() { return MekEmpowered.energy(); }

    public static Upgrade empoweredPrerequisite(Upgrade upgrade) {
        if (upgrade == null || !MekEmpowered.LOADED) return null;
        if (upgrade == empoweredSpeed()) return Upgrade.SPEED;
        return upgrade == empoweredEnergy() ? Upgrade.ENERGY : null;
    }

    public static boolean eligibleForEmpowered(Spec spec, Upgrade upgrade) {
        Upgrade prerequisite = empoweredPrerequisite(upgrade);
        return prerequisite == null || (prerequisite == Upgrade.SPEED ? spec.speed() : spec.energy()) >= prerequisite.getMax();
    }

    public static Spec clearIneligibleEmpowered(Spec spec) {
        if (!MekEmpowered.LOADED) return spec;
        int speed = MekEmpowered.effectiveSpeed(spec), energy = MekEmpowered.effectiveEnergy(spec);
        return speed == spec.empoweredSpeed() && energy == spec.empoweredEnergy() ? spec : spec.withEmpowered(speed, energy);
    }

    private static Upgrade stackingUpgrade() { return UpgradeItems.STACK; }

    private static final class UpgradeItems {
        private static final Upgrade STACK = Arrays.stream(Upgrade.values())
              .filter(upgrade -> upgrade.getSerializedName().equals("stack")).findFirst().orElse(null);
        private static final Upgrade MEMBRANE = Arrays.stream(Upgrade.values())
              .filter(upgrade -> upgrade.getSerializedName().equals("ionic_membrane")).findFirst().orElse(null);
        private static final Map<Upgrade, Item> ALL = registeredItems();

        private static Map<Upgrade, Item> registeredItems() {
            var items = new EnumMap<Upgrade, Item>(Upgrade.class);
            items.put(Upgrade.SPEED, MekanismItems.SPEED_UPGRADE.get());
            items.put(Upgrade.ENERGY, MekanismItems.ENERGY_UPGRADE.get());
            items.put(Upgrade.CHEMICAL, MekanismItems.CHEMICAL_UPGRADE.get());
            items.put(Upgrade.FILTER, MekanismItems.FILTER_UPGRADE.get());
            items.put(Upgrade.MUFFLING, MekanismItems.MUFFLING_UPGRADE.get());
            if (STACK != null && MekAddonFactories.stackingItem() != Items.AIR) items.put(STACK, MekAddonFactories.stackingItem());
            if (MEMBRANE != null && MekAddonFactories.ionicMembraneItem() != Items.AIR) items.put(MEMBRANE, MekAddonFactories.ionicMembraneItem());
            if (MekEmpowered.LOADED) {
                items.put(empoweredSpeed(), BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath(MekEmpowered.ID, "upgrade_empowered_speed")));
                items.put(empoweredEnergy(), BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath(MekEmpowered.ID, "upgrade_empowered_energy")));
            }
            return Map.copyOf(items);
        }
    }

    public static int pumpPeriod(Spec spec) {
        return progressPeriod(spec, 19);
    }

    public static long pumpOperations(Spec spec) {
        if (!MekUpgradeMath.unleashed() || spec.advancedPump()) return 1;
        double ticks = MekUpgradeMath.ticks(spec, 19);
        if (MekEmpowered.LOADED) return ticks < 1 ? Math.min(1L + MekEmpowered.pumpExtraOperations(), (long) (1 / ticks)) : 1;
        // The base Mek pump performs the normal update before Unleashed runs its extra updates.
        return ticks < 1 ? 1 + (long) Math.min(Integer.MAX_VALUE, 1 / ticks) : 1;
    }

    public static int pumpHeavyWaterAmount(Spec spec) {
        int amount = spec.advancedPump() ? AdvancedPumpConfig.HEAVY_WATER.getAsInt() : MekanismConfig.general.pumpHeavyWaterAmount.get();
        int level = MekEmpowered.LOADED ? MekEmpowered.effectiveSpeed(spec) : 0;
        return level == 0 ? amount : (int) (amount * (1 + 8.0 * level / empoweredSpeed().getMax()));
    }

    private static final class AdvancedPumpConfig {
        private static final IntSupplier HEAVY_WATER = heavyWaterSetting();

        private static IntSupplier heavyWaterSetting() {
            try {
                var config = Class.forName("com.jerry.mekextras.common.config.ExtraConfig");
                var general = config.getField("extraGeneralConfig").get(null);
                return (IntSupplier) general.getClass().getField("pumpHeavyWaterAmount").get(general);
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("Cannot read Mekanism Extras advanced pump configuration", error);
            }
        }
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

    public static long itemProcessingOperations(Spec spec) {
        return progressOperations(spec, TileEntityElectricMachine.BASE_TICKS_REQUIRED);
    }

    public static int progressPeriod(Spec spec, int baseTicks) {
        return Math.max(1, (int) MekUpgradeMath.ticks(spec, baseTicks));
    }

    public static long progressOperations(Spec spec, int baseTicks) {
        Type type = type(spec.type());
        if (MekUpgradeMath.unleashed() && spec.tier() == 0
              && (type == Type.ENRICHER || type == Type.CRUSHER || type == Type.SMELTER || type == Type.OXIDIZER)) {
            // These single machines calculate the shorter period but their recipe cache keeps one operation.
            return 1;
        }
        return MekUpgradeMath.progressOperations(spec, baseTicks, timedBatchOperations(spec));
    }

    public static int stackingOperations(Spec spec) { return 1 << spec.stack(); }

    public static int timedBatchOperations(Spec spec) {
        if (spec.large() && Type.NUCLEOSYNTHESIZER.key().equals(spec.type())) return 64;
        return stackingOperations(spec);
    }

    public static long immediateOperations(Spec spec) {
        double base = spec.large() ? 4.0 * Math.max(1, spec.speed()) : 1;
        if (MekEmpowered.LOADED) return (long) base * MekEmpowered.operationBaseline(spec);
        return (long) Math.scalb(base, spec.speed());
    }

    public static long solarParallelism(Spec spec) {
        if (!spec.large()) return 1;
        return MekEmpowered.LOADED ? MekEmpowered.operationBaseline(spec) : (long) Math.scalb(1.0, spec.speed());
    }

    public static long largeTankCapacity(Type type, boolean input) { return MekLargeMachines.tankCapacity(type, input); }

    public static int deviceWeight(int tier) { return tier == DeviceGroup.LARGE_VARIANT ? 4 : 1; }

    public static long chemicalCharge(Type type, Spec spec, long amount, int period, int baseTicks) {
        if (type == Type.COMPRESSOR || type == Type.METALLURGIC_INFUSER || type == Type.PAINTER || type == Type.NUCLEOSYNTHESIZER) {
            return Math.multiplyExact(amount, baseTicks);
        }
        // Unleashed leaves Mekanism's reagent curve based on the installed upgrade limits.
        double mean = Math.pow(MekUpgradeMath.multiplier(),
              2.0 * spec.speed() / Upgrade.SPEED.getMax() - spec.chemical() / (double) Upgrade.CHEMICAL.getMax());
        return MekUpgradeMath.checkedEnergy(Math.max(1, Math.ceil(amount * (double) period * mean)));
    }

    public static long stepCost(Type type, Spec spec) {
        return stepCost(type, spec, 0);
    }

    public static long stepCost(Type type, Spec spec, long recipeEnergy) {
        var energy = spec.tier() == 0 ? null : type.variantEnergy(spec);
        long base = spec.tier() == 0 ? baseUsage(type) : energy == null ? 0 : energy.getUsage();
        long cost = MekUpgradeMath.stepCost(Math.addExact(base, recipeEnergy), spec);
        return MekEmpowered.LOADED ? empoweredStepCost(type, spec, cost) : cost;
    }

    public static long separatorStepCost(Spec spec, long base) {
        return MekEmpowered.LOADED && spec.large() ? empoweredStepCost(Type.SEPARATOR, spec, base) : base;
    }

    private static long empoweredStepCost(Type type, Spec spec, long cost) {
        if (cost == 0) return 0;
        if (spec.large()) {
            long tank = switch (type) {
                case SEPARATOR -> 24_000_000;
                case ROTARY -> 10_000_000;
                case INFUSER -> 5_000_000;
                case PIGMENT_MIXER -> 1_000;
                default -> 0;
            };
            if (tank > 0) cost = (long) MekEmpowered.largeEnergyCost(spec, cost, tank, immediateOperations(spec));
        }
        long capacity = type.capacity(spec);
        return capacity > 0 ? Math.min(cost, capacity) : cost;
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

}
