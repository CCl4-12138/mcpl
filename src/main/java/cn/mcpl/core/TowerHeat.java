package cn.mcpl.core;

/** 依据本轮开始时的热量计算蒸馏速率、加热和散热。 */
public final class TowerHeat {
    public static final double HEATER_CAPACITY = 100;
    private static final double REFERENCE_AMBIENT = 300;

    /** 保存塔身与加热器的热量净变化，以及用于诊断的传热量和向环境散热量。 */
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
        // 限制单轮与环境交换的热量，避免高散热配置把塔温推过环境温度。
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
