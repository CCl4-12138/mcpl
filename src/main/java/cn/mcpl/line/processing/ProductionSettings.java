package cn.mcpl.line.processing;

import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.core.DeviceIdentity;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDefinition.Node;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.integration.mekanism.MekDevices;
import java.math.BigDecimal;
import java.math.MathContext;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import mekanism.api.Upgrade;

/** 一次规划的全局偏好。仅生成候选配置，不修改节点和玩家库存。 */
public record ProductionSettings(int outlet, String amount, Unit unit, int tier, boolean large, Map<Upgrade, Integer> levels) {
    public ProductionSettings {
        levels = Map.copyOf(levels);
    }

    /** 以常速世界刻换算。草稿保留原始单位，避免每分钟的小数在反复打开时累积误差。 */
    public enum Unit {
        ITEMS("items", 1, 1), ITEMS_SECOND("items_s", 1, 20), ITEMS_MINUTE("items_min", 1, 1200),
        MB("mb", 1, 1), MB_SECOND("mb_s", 1, 20), BUCKET_SECOND("bucket_s", 1000, 20), BUCKET_MINUTE("bucket_min", 1000, 1200);

        private final String key;
        private final int scale;
        private final int ticks;

        Unit(String key, int scale, int ticks) {
            this.key = key;
            this.scale = scale;
            this.ticks = ticks;
        }

        public String key() { return "mcpl.production." + key; }

        public static List<Unit> choices(Medium medium) {
            return medium == Medium.ITEM ? List.of(ITEMS, ITEMS_SECOND, ITEMS_MINUTE)
                  : List.of(MB, MB_SECOND, BUCKET_SECOND, BUCKET_MINUTE);
        }

        public BigDecimal perTick(String input) {
            if (input.length() > 18 || !input.matches("[0-9]*[.]?[0-9]+")) return null;
            var value = new BigDecimal(input);
            return value.signum() == 0 ? null : value.multiply(BigDecimal.valueOf(scale))
                  .divide(BigDecimal.valueOf(ticks), MathContext.DECIMAL128).stripTrailingZeros();
        }
    }

    /** 保持产线定义中的出口次序，同物料的不同出口仍按节点编号区分。 */
    public static List<Node> outlets(GraphDefinition graph) {
        return graph.nodes().stream().filter(n -> n.kind() == GraphDefinition.Kind.OUTPUT).toList();
    }

    public static DeviceIdentity identity(Node node, int tier, boolean large) {
        var type = node.machine().device();
        if (GraphRecipes.usesMembrane(node)) return DeviceIdentity.ADVANCED_PUMP;
        if (large && type.available(DeviceIdentity.LARGE)) return DeviceIdentity.LARGE;
        return DeviceIdentity.standard(Math.min(tier, type.tierCount() - 1));
    }

    /** 选强化件自动补满普通件，降低普通件则清除相应强化件。 */
    public static void adjust(EnumMap<Upgrade, Integer> levels, Upgrade upgrade, int value) {
        int count = Math.clamp(value, 0, MekDevices.upgradeLimit(upgrade));
        levels.put(upgrade, count);
        var required = MekDevices.empoweredPrerequisite(upgrade);
        if (required != null && count > 0) levels.put(required, required.getMax());
        if (count < upgrade.getMax()) levels.keySet().removeIf(u -> MekDevices.empoweredPrerequisite(u) == upgrade);
    }

    /** 仅用于有设备槽的工序。按实际型号过滤不支持的升级，泵的功能升级由配方决定。 */
    public Spec candidate(Node node) {
        var type = node.machine().device();
        var id = identity(node, tier, large);
        var spec = type.spec(0, 0, GraphRecipes.isHeavyWaterPump(node), false).withIdentity(id);
        for (var entry : levels.entrySet()) {
            var upgrade = entry.getKey();
            if (type.supports(id, upgrade) && upgrade != Upgrade.FILTER && !MekDevices.isMembraneUpgrade(upgrade)) {
                spec = MekDevices.withUpgrade(spec, upgrade, entry.getValue());
            }
        }
        if (GraphRecipes.usesMembrane(node)) {
            var membrane = MekDevices.upgradeItems().keySet().stream().filter(MekDevices::isMembraneUpgrade).findFirst();
            if (membrane.isPresent()) spec = MekDevices.withUpgrade(spec, membrane.get(), 1);
        }
        return spec;
    }
}
