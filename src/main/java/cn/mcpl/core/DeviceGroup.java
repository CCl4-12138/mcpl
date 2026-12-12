package cn.mcpl.core;

/** 按相同配置汇总设备台数，在制批次另行记录其开工时的参与数量。 */
public final class DeviceGroup {
    /** 保存影响设备分组、并行通道和加工倍率的标准化配置。 */
    public record Spec(String type, int speed, int energy, boolean filter, boolean muffling, DeviceIdentity identity, int chemical, int stack,
                       boolean membrane, int empoweredSpeed, int empoweredEnergy) {
        public Spec(String type, int speed, int energy, boolean filter, boolean muffling, DeviceIdentity identity, int chemical, int stack, boolean membrane) {
            this(type, speed, energy, filter, muffling, identity, chemical, stack, membrane, 0, 0);
        }

        public Spec(String type, int speed, int energy, boolean filter, boolean muffling, int tier, int chemical, int stack) {
            this(type, speed, energy, filter, muffling, DeviceIdentity.standard(tier), chemical, stack, false);
        }

        public Spec(String type, int speed, int energy, boolean filter, boolean muffling) {
            this(type, speed, energy, filter, muffling, 0);
        }

        public Spec(String type, int speed, int energy, boolean filter, boolean muffling, int tier) {
            this(type, speed, energy, filter, muffling, tier, 0);
        }

        public Spec(String type, int speed, int energy, boolean filter, boolean muffling, int tier, int chemical) {
            this(type, speed, energy, filter, muffling, tier, chemical, 0);
        }

        public Spec {
            if (type.isBlank() || speed < 0 || energy < 0 || empoweredSpeed < 0 || empoweredEnergy < 0
                  || identity == null || chemical < 0 || stack < 0 || stack > 8) {
                throw new IllegalArgumentException("Invalid device specification");
            }
        }

        public Spec withTier(int tier) { return withIdentity(DeviceIdentity.standard(tier)); }

        public Spec withIdentity(DeviceIdentity identity) {
            return new Spec(type, speed, energy, filter, muffling, identity, chemical, stack, membrane, empoweredSpeed, empoweredEnergy);
        }
        public Spec withEmpowered(int speed, int energy) {
            return new Spec(type, this.speed, this.energy, filter, muffling, identity, chemical, stack, membrane, speed, energy);
        }
        public boolean large() { return identity.large(); }
        public boolean advancedPump() { return identity.advancedPump(); }
    }

    private final int id;
    private final Spec spec;
    private int count;

    public DeviceGroup(int id, Spec spec, int count) {
        if (id <= 0 || count <= 0) throw new IllegalArgumentException("Invalid device group");
        this.id = id;
        this.spec = spec;
        this.count = count;
    }

    public int id() { return id; }
    public Spec spec() { return spec; }
    public int count() { return count; }

    public void changeCount(int delta) {
        int result = Math.addExact(count, delta);
        if (result < 0) throw new IllegalArgumentException("Negative device count");
        count = result;
    }
}
