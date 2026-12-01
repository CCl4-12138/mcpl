package cn.mcpl.core;

/** One heat edge is accounted for once using the temperatures at the start of the tick. */
public final class TowerHeat {
    public static final double HEATER_CAPACITY = 100;
    private static final double REFERENCE_AMBIENT = 300;

    public record Delta(double tower, double heater, double transferred, double towerToEnvironment) {}

    private TowerHeat() {}

    public static double rate(int height, double temperature, double multiplier) {
        return Math.max(0, Math.min(3_000, temperature) - REFERENCE_AMBIENT) * multiplier * height / 18;
    }

    public static Delta delta(double towerHeat, double towerCapacity, double ambient, double dissipation,
          boolean hasHeater, double heaterHeat, long energy, double efficiency) {
        double towerDifference = towerHeat / towerCapacity - ambient;
        double environment = Math.abs(towerDifference) < 0.001 ? towerHeat - ambient * towerCapacity
              : Math.copySign(Math.sqrt(Math.abs(towerDifference)) * dissipation * towerCapacity, towerDifference);
        // Large modded dissipation must not send a passive tank past the ambient temperature.
        if (Math.abs(environment) > Math.abs(towerDifference * towerCapacity)) {
            environment = towerHeat - ambient * towerCapacity;
        }
        if (!hasHeater) return new Delta(-environment, 0, 0, environment);
        double heaterDifference = heaterHeat / HEATER_CAPACITY - ambient;
        double towardTower = HEATER_CAPACITY * heaterDifference / 6;
        double heaterEnvironment = 6 * HEATER_CAPACITY * heaterDifference / 10_015;
        return new Delta(towardTower - environment, energy * efficiency - towardTower - heaterEnvironment,
              towardTower, environment);
    }
}
