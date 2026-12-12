package cn.mcpl.core;

/** 同一工序下的设备身份。特殊设备没有工厂等级，不能参与普通机器的等级安装。 */
public record DeviceIdentity(Variant variant, int factoryTier) {
    /** 存档使用稳定的字符串标识，不依赖枚举次序。 */
    public enum Variant {
        STANDARD("standard"), LARGE("large"), ADVANCED_PUMP("advanced_pump");

        private final String key;
        Variant(String key) { this.key = key; }
        public String key() { return key; }

        public static Variant fromKey(String key) {
            for (var variant : values()) if (variant.key.equals(key)) return variant;
            throw new IllegalArgumentException("Unknown device variant: " + key);
        }
    }

    public static final DeviceIdentity BASE = new DeviceIdentity(Variant.STANDARD, 0);
    public static final DeviceIdentity LARGE = new DeviceIdentity(Variant.LARGE, 0);
    public static final DeviceIdentity ADVANCED_PUMP = new DeviceIdentity(Variant.ADVANCED_PUMP, 0);

    public DeviceIdentity {
        if (variant == null || factoryTier < 0 || factoryTier > 8 || variant != Variant.STANDARD && factoryTier != 0) {
            throw new IllegalArgumentException("Invalid device identity: " + variant + "/" + factoryTier);
        }
    }

    public static DeviceIdentity standard(int tier) {
        return tier == 0 ? BASE : new DeviceIdentity(Variant.STANDARD, tier);
    }

    public boolean large() { return variant == Variant.LARGE; }
    public boolean advancedPump() { return variant == Variant.ADVANCED_PUMP; }
    public boolean base() { return variant == Variant.STANDARD && factoryTier == 0; }
    public boolean matchesFactorySource(int tier) { return variant == Variant.STANDARD && factoryTier == tier; }
    public int channels() { return 1 + 2 * factoryTier; }
    public int weight() { return large() ? 4 : 1; }
}
