package cn.mcpl.core;

/** A normalized group is an asset count. Devices admitted during a round do not join that round. */
public final class DeviceGroup {
    public static final int LARGE_VARIANT = 9;

    public record Spec(String type, int speed, int energy, boolean filter, boolean muffling, int tier, int chemical, int stack) {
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
            if (type.isBlank() || speed < 0 || energy < 0 || tier < 0 || tier > LARGE_VARIANT || chemical < 0 || stack < 0 || stack > 8) {
                throw new IllegalArgumentException("Invalid device specification");
            }
        }

        public Spec withTier(int tier) { return new Spec(type, speed, energy, filter, muffling, tier, chemical, stack); }
        public boolean large() { return tier == LARGE_VARIANT; }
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
