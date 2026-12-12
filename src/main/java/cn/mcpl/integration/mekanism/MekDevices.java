package cn.mcpl.integration.mekanism;

import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.core.DeviceIdentity;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import java.util.function.IntSupplier;
import mekanism.api.Upgrade;
import mekanism.common.block.attribute.Attribute;
import mekanism.common.block.attribute.AttributeEnergy;
import mekanism.common.block.attribute.AttributeUpgradeSupport;
import mekanism.common.config.MekanismConfig;
import mekanism.common.content.blocktype.FactoryType;
import mekanism.common.registries.MekanismBlocks;
import mekanism.common.registries.MekanismItems;
import mekanism.common.tier.FactoryTier;
import mekanism.common.tile.prefab.TileEntityElectricMachine;
import mekanism.common.util.ChemicalUtil;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** 管理受支持的设备类型、工厂等级、升级规则和原机计算公式。 */
public final class MekDevices {
    private MekDevices() {}

    /** 设备物品、原生工厂及升级能力。可选附属的物品在注册完成后按需查询。 */
    public enum Type {
        PUMP("electric_pump", true, true, false),
        SEPARATOR("electrolytic_separator", true, false, true),
        ROTARY("rotary_condensentrator", true, false, true),
        ACTIVATOR("solar_neutron_activator", false, false, false),
        INFUSER("chemical_infuser", true, false, true),
        HEATER("resistive_heater", false, false, true),
        ENRICHER("enrichment_chamber", true, false, true, FactoryType.ENRICHING),
        OXIDIZER("chemical_oxidizer", true, false, true),
        DISSOLUTION("chemical_dissolution_chamber", true, false, true),
        CENTRIFUGE("isotopic_centrifuge", true, false, true),
        CRUSHER("crusher", true, false, true, FactoryType.CRUSHING),
        REACTION_CHAMBER("pressurized_reaction_chamber", true, false, true),
        PURIFIER("purification_chamber", true, false, true, FactoryType.PURIFYING),
        INJECTOR("chemical_injection_chamber", true, false, true, FactoryType.INJECTING),
        WASHER("chemical_washer", true, false, true),
        CRYSTALLIZER("chemical_crystallizer", true, false, true),
        SMELTER("energized_smelter", true, false, true, FactoryType.SMELTING),
        COMPRESSOR("osmium_compressor", true, false, true, FactoryType.COMPRESSING),
        METALLURGIC_INFUSER("metallurgic_infuser", true, false, true, FactoryType.INFUSING),
        COMBINER("combiner", true, false, true, FactoryType.COMBINING),
        SAWMILL("precision_sawmill", true, false, true, FactoryType.SAWING),
        PIGMENT_EXTRACTOR("pigment_extractor", true, false, true),
        PIGMENT_MIXER("pigment_mixer", true, false, true),
        PAINTER("painting_machine", true, false, true),
        NUCLEOSYNTHESIZER("antiprotonic_nucleosynthesizer", false, false, true);

        private final String path;
        private final boolean standard;
        private final boolean filter;
        private final boolean muffling;

        private final FactoryType factoryType;

        Type(String path, boolean standard, boolean filter, boolean muffling) {
            this(path, standard, filter, muffling, null);
        }

        Type(String path, boolean standard, boolean filter, boolean muffling, FactoryType factoryType) {
            this.factoryType = factoryType;
            this.path = path;
            this.standard = standard;
            this.filter = filter;
            this.muffling = muffling;
        }

        public String key() { return path; }
        public Item item() { return BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("mekanism", path)); }
        public boolean supportsFactories() { return factoryItem(1) != Items.AIR; }

        private Item factoryItem(int tier) {
            FactoryType nativeFactory = factoryType;
            if (tier <= MekAddonFactories.STANDARD_COUNT && nativeFactory != null) {
                return MekanismBlocks.getFactory(FactoryTier.values()[tier - 1], nativeFactory).asItem();
            }
            return MekAddonFactories.factory(this, nativeFactory, tier);
        }

        public Item item(int factoryTier) { return item(DeviceIdentity.standard(factoryTier)); }

        public Item item(DeviceIdentity identity) {
            Item result = variant(identity);
            if (result == Items.AIR) throw new IllegalArgumentException("Unavailable machine variant");
            return result;
        }

        private Item variant(DeviceIdentity identity) {
            return switch (identity.variant()) {
                case LARGE -> MekLargeMachines.item(this);
                case ADVANCED_PUMP -> this == PUMP ? MekAddonFactories.advancedPump() : Items.AIR;
                case STANDARD -> identity.base() ? item() : factoryItem(identity.factoryTier());
            };
        }

        public boolean available(DeviceIdentity identity) { return variant(identity) != Items.AIR; }

        /** 物品识别和设备页共用同一组可用变体，附属缺失时不生成占位槽。 */
        public java.util.List<DeviceIdentity> identities() {
            var result = new java.util.ArrayList<DeviceIdentity>();
            for (int tier = 0, end = tierCount(); tier < end; tier++) result.add(DeviceIdentity.standard(tier));
            if (available(DeviceIdentity.LARGE)) result.add(DeviceIdentity.LARGE);
            if (available(DeviceIdentity.ADVANCED_PUMP)) result.add(DeviceIdentity.ADVANCED_PUMP);
            return result;
        }

        @org.jetbrains.annotations.Nullable
        public DeviceIdentity identityOf(ItemStack stack) {
            if (stack.isEmpty()) return null;
            if (stack.is(item())) return DeviceIdentity.BASE;
            if (stack.is(variant(DeviceIdentity.LARGE))) return DeviceIdentity.LARGE;
            if (stack.is(variant(DeviceIdentity.ADVANCED_PUMP))) return DeviceIdentity.ADVANCED_PUMP;
            for (int tier = 1; tier <= MekAddonFactories.MAX_TIER; tier++) {
                Item factory = factoryItem(tier);
                if (factory == Items.AIR) break;
                if (stack.is(factory)) return DeviceIdentity.standard(tier);
            }
            return null;
        }

        public int tierCount() {
            int tier = 1;
            while (tier <= MekAddonFactories.MAX_TIER && factoryItem(tier) != Items.AIR) tier++;
            return tier;
        }

        public int installerSource(ItemStack stack) {
            for (int from = 0, last = tierCount() - 1; from < last; from++) {
                Item installer = factoryInstaller(from);
                if (installer != Items.AIR && ItemStack.isSameItemSameComponents(new ItemStack(installer), stack)) return from;
            }
            return -1;
        }
        public boolean supports(Upgrade upgrade) {
            return supports(0, upgrade) || supports(DeviceIdentity.LARGE, upgrade) || supports(DeviceIdentity.ADVANCED_PUMP, upgrade)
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

        public boolean supports(int tier, Upgrade upgrade) { return supports(DeviceIdentity.standard(tier), upgrade); }

        public boolean supports(DeviceIdentity identity, Upgrade upgrade) {
            Upgrade prerequisite = empoweredPrerequisite(upgrade);
            if (prerequisite != null) {
                if (!available(identity) || !supports(identity, prerequisite) || !(item(identity) instanceof BlockItem block)) return false;
                var attributes = Attribute.get(block.getBlock(), AttributeUpgradeSupport.class);
                return attributes != null && attributes.supportedUpgrades().contains(upgrade);
            }
            if (identity.advancedPump()) {
                return available(identity) && (upgrade == Upgrade.SPEED || upgrade == Upgrade.ENERGY || upgrade == Upgrade.FILTER
                      || isMembraneUpgrade(upgrade));
            }
            if (identity.large()) {
                if (!standardSupports(upgrade) && !(this == ACTIVATOR && (upgrade == Upgrade.SPEED || upgrade == Upgrade.MUFFLING))) return false;
                if (!(variant(identity) instanceof BlockItem block)) return false;
                var attributes = Attribute.get(block.getBlock(), AttributeUpgradeSupport.class);
                return attributes != null && attributes.supportedUpgrades().contains(upgrade);
            }
            if (!isStackingUpgrade(upgrade)) return standardSupports(upgrade);
            // These two immediate factory classes only read Speed for their operations per tick.
            if (identity.factoryTier() <= MekAddonFactories.STANDARD_COUNT || this == WASHER || this == CENTRIFUGE) return false;
            Item factory = factoryItem(identity.factoryTier());
            if (!(factory instanceof BlockItem block)) return false;
            var attributes = Attribute.get(block.getBlock(), AttributeUpgradeSupport.class);
            return attributes != null && attributes.supportedUpgrades().contains(upgrade);
        }

        public boolean valid(Spec spec) {
            return path.equals(spec.type()) && available(spec.identity())
                  && validLevel(spec.identity(), Upgrade.SPEED, spec.speed()) && validLevel(spec.identity(), Upgrade.ENERGY, spec.energy())
                  && validLevel(spec.identity(), Upgrade.CHEMICAL, spec.chemical())
                  && validLevel(spec.identity(), empoweredSpeed(), spec.empoweredSpeed())
                  && validLevel(spec.identity(), empoweredEnergy(), spec.empoweredEnergy())
                  && (!spec.filter() || supports(spec.identity(), Upgrade.FILTER)) && (!spec.muffling() || supports(spec.identity(), Upgrade.MUFFLING))
                  && (!spec.membrane() || supports(spec.identity(), UpgradeItems.MEMBRANE))
                  && (spec.stack() == 0 || stackingUpgrade() != null && spec.stack() <= upgradeLimit(stackingUpgrade())
                        && supports(spec.identity(), stackingUpgrade()));
        }

        private boolean validLevel(DeviceIdentity identity, Upgrade upgrade, int level) {
            return level == 0 || upgrade != null && level <= upgradeLimit(upgrade) && supports(identity, upgrade);
        }

        public Spec spec(int speed, int energy, boolean filtering, boolean quiet) {
            return new Spec(path, speed, energy, filtering, quiet);
        }

        public long capacity(Spec spec) {
            if (!spec.identity().base()) {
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
            var block = ((BlockItem) item(spec.identity())).getBlock();
            return Attribute.get(block, AttributeEnergy.class);
        }
    }

    public static Type type(String key) {
        for (Type type : Type.values()) if (type.path.equals(key)) return type;
        throw new IllegalArgumentException("Unsupported machine");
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
            case SPEED -> new Spec(spec.type(), level, spec.energy(), spec.filter(), spec.muffling(), spec.identity(), spec.chemical(), spec.stack(), spec.membrane());
            case ENERGY -> new Spec(spec.type(), spec.speed(), level, spec.filter(), spec.muffling(), spec.identity(), spec.chemical(), spec.stack(), spec.membrane());
            case CHEMICAL -> new Spec(spec.type(), spec.speed(), spec.energy(), spec.filter(), spec.muffling(), spec.identity(), level, spec.stack(), spec.membrane());
            case FILTER -> new Spec(spec.type(), spec.speed(), spec.energy(), level != 0, spec.muffling(), spec.identity(), spec.chemical(), spec.stack(), spec.membrane());
            case MUFFLING -> new Spec(spec.type(), spec.speed(), spec.energy(), spec.filter(), level != 0, spec.identity(), spec.chemical(), spec.stack(), spec.membrane());
            default -> {
                if (isMembraneUpgrade(upgrade)) {
                    yield new Spec(spec.type(), spec.speed(), spec.energy(), spec.filter(), spec.muffling(), spec.identity(), spec.chemical(), spec.stack(), level != 0);
                }
                if (!isStackingUpgrade(upgrade)) throw new IllegalArgumentException("Unsupported node upgrade");
                yield new Spec(spec.type(), spec.speed(), spec.energy(), spec.filter(), spec.muffling(), spec.identity(), spec.chemical(), level, spec.membrane());
            }
        };
        return updated.withEmpowered(spec.empoweredSpeed(), spec.empoweredEnergy());
    }

    public static Map<Upgrade, Item> upgradeItems() {
        return UpgradeItems.ALL;
    }

    public static boolean isStackingUpgrade(Upgrade upgrade) { return upgrade != null && upgrade == stackingUpgrade(); }
    public static boolean isMembraneUpgrade(Upgrade upgrade) { return upgrade != null && upgrade == UpgradeItems.MEMBRANE; }
    static Upgrade membraneUpgrade() { return UpgradeItems.MEMBRANE; }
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

    static Upgrade stackingUpgrade() { return UpgradeItems.STACK; }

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
        if (MekUpgradeMath.unleashed() && spec.identity().base()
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
        // MekMM 大型即时设备先放大基础并行量，再应用速度倍率，避免在 int 中提前相乘。
        double base = spec.large() ? 4.0 * Math.max(1, spec.speed()) : 1;
        if (MekEmpowered.LOADED) return (long) base * MekEmpowered.operationBaseline(spec);
        return (long) Math.scalb(base, spec.speed());
    }

    public static long solarParallelism(Spec spec) {
        if (!spec.large()) return 1;
        return MekEmpowered.LOADED ? MekEmpowered.operationBaseline(spec) : (long) Math.scalb(1.0, spec.speed());
    }

    public static long largeTankCapacity(Type type, boolean input) { return MekLargeMachines.tankCapacity(type, input); }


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
        var energy = spec.identity().base() ? null : type.variantEnergy(spec);
        long base = spec.identity().base() ? baseUsage(type) : energy == null ? 0 : energy.getUsage();
        long cost = MekUpgradeMath.stepCost(Math.addExact(base, recipeEnergy), spec);
        return MekEmpowered.LOADED ? empoweredStepCost(type, spec, cost) : cost;
    }

    /** 电解的固定单次费用取自氢气能量密度和当前配方倍率，不能套用普通升级耗电公式。 */
    public static long immediateCost(Type type, Spec spec, long multiplier) {
        return type == Type.SEPARATOR ? separatorStepCost(spec,
                  Math.multiplyExact(Math.multiplyExact(2L, ChemicalUtil.hydrogenEnergyDensity()), multiplier))
                  : stepCost(type, spec);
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
