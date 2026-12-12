package cn.mcpl.integration.mekanism;

import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.core.DeviceIdentity;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import java.util.Map;
import java.util.Set;
import mekanism.api.Upgrade;
import mekanism.api.security.SecurityMode;
import mekanism.common.attachments.component.UpgradeAware;
import mekanism.common.registries.MekanismDataComponents;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;

/** 将 Mek 及受支持附属的设备物品转换为节点可用的配置，或重建标准设备物品。 */
public final class MekMachineItems {
    private MekMachineItems() {}

    /** 记录待装机的设备类型、升级配置、可转入的电量和加热器功率。 */
    public record Admission(Type type, Spec spec, long energy, long power) {}

    /**
     * 读取装机所需的数据。设备带物料、处于保护状态或包含无法保管的组件时拒绝受理。
     * 这里不修改物品，也不扣除电量或升级件，由节点通过全部校验后统一结算。
     */
    public static Admission read(ItemStack stack) {
        Type type = null;
        DeviceIdentity identity = DeviceIdentity.BASE;
        for (Type candidate : Type.values()) {
            var candidateIdentity = candidate.identityOf(stack);
            if (candidateIdentity != null) {
                type = candidate;
                identity = candidateIdentity;
                break;
            }
        }
        if (type == null) throw new IllegalArgumentException("mcpl.error.machine");
        if (stack.has(MekanismDataComponents.OWNER)
              || stack.getOrDefault(MekanismDataComponents.SECURITY, SecurityMode.PUBLIC) != SecurityMode.PUBLIC) {
            throw new IllegalArgumentException("mcpl.error.security");
        }
        requireSupportedComponents(stack, identity);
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
            if (!MekDevices.upgradeItems().containsKey(entry.getKey()) || entry.getValue() <= 0 || entry.getValue() > entry.getKey().getMax()) {
                throw new IllegalArgumentException("mcpl.error.upgrades");
            }
        }
        Upgrade stacking = MekDevices.stackingUpgrade();
        Upgrade membrane = MekDevices.membraneUpgrade();
        Spec spec = new Spec(type.key(), upgrade.getUpgradeCount(Upgrade.SPEED), upgrade.getUpgradeCount(Upgrade.ENERGY),
              upgrade.getUpgradeCount(Upgrade.FILTER) != 0, upgrade.getUpgradeCount(Upgrade.MUFFLING) != 0, identity,
              upgrade.getUpgradeCount(Upgrade.CHEMICAL), stacking == null ? 0 : upgrade.getUpgradeCount(stacking),
              membrane != null && upgrade.getUpgradeCount(membrane) != 0,
              MekDevices.empoweredSpeed() == null ? 0 : upgrade.getUpgradeCount(MekDevices.empoweredSpeed()),
              MekDevices.empoweredEnergy() == null ? 0 : upgrade.getUpgradeCount(MekDevices.empoweredEnergy()));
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

    private static void requireSupportedComponents(ItemStack stack, DeviceIdentity identity) {
        Set<DataComponentType<?>> allowed = Set.of(DataComponents.CUSTOM_NAME, DataComponents.ITEM_NAME,
              MekanismDataComponents.SIDE_CONFIG.get(), MekanismDataComponents.EJECTOR.get(),
              MekanismDataComponents.SECURITY.get(), MekanismDataComponents.REDSTONE_CONTROL.get(),
              MekanismDataComponents.DUMP_MODE.get(), MekanismDataComponents.SECONDARY_DUMP_MODE.get(),
              MekanismDataComponents.ROTARY_MODE.get(), MekanismDataComponents.ENERGY_USAGE.get(),
              MekanismDataComponents.UPGRADES.get(), MekanismDataComponents.ATTACHED_ENERGY.get(),
              MekanismDataComponents.ATTACHED_ITEMS.get(), MekanismDataComponents.ATTACHED_FLUIDS.get(),
              MekanismDataComponents.ATTACHED_CHEMICALS.get(), MekanismDataComponents.ATTACHED_HEAT.get());
        for (var entry : stack.getComponentsPatch().entrySet()) {
            if (identity.factoryTier() > 0 && entry.getKey() == MekanismDataComponents.SORTING.get()) continue;
            if (MekEmpowered.isInserterConfig(entry.getKey())) continue;
            if (!allowed.contains(entry.getKey())) throw new IllegalArgumentException("mcpl.error.components");
        }
    }

    /** 生成带指定升级件的设备物品，供调试装机及需要保留配置的设备复用。 */
    public static ItemStack withUpgrades(Spec spec, int count) {
        ItemStack stack = standard(MekDevices.type(spec.type()), spec.identity(), count);
        Map<Upgrade, Integer> upgrades = MekDevices.counts(spec);
        if (!upgrades.isEmpty()) stack.set(MekanismDataComponents.UPGRADES, new UpgradeAware(upgrades, ItemStack.EMPTY, ItemStack.EMPTY));
        return stack;
    }

    /** 用默认物品组件重建设备，恢复合成时的配置并使同类设备可以堆叠。 */
    public static ItemStack standard(Type type, DeviceIdentity identity, int count) {
        return new ItemStack(type.item(identity), count);
    }

    /** 重建独立取回的电阻加热器，并恢复其设定功率。 */
    public static ItemStack heater(Spec spec, long power) {
        var stack = withUpgrades(spec, 1);
        stack.set(MekanismDataComponents.ENERGY_USAGE, power);
        return stack;
    }
}
