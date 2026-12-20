package cn.mcpl.line.tower;

import cn.mcpl.core.Batch;
import cn.mcpl.core.Tank;
import org.jetbrains.annotations.Nullable;

/** 让 GameTest 构造指定容量、温度和在制批次的蒸馏塔，保持生产状态对外封装。 */
public final class TowerTestAccess {
    private TowerTestAccess() {}

    public static TowerFixture firstTower(TowerRuntime runtime) {
        return new TowerFixture(runtime.bay().towers.firstEntry().getValue());
    }

    public static TowerFixture towerAt(TowerRuntime runtime, int id) {
        return new TowerFixture(runtime.bay().towers.get(id));
    }

    public static void putTower(TowerRuntime runtime, TowerFixture tower) {
        runtime.bay().towers.put(tower.id(), tower.tower);
    }

    /** 指向测试中的单座塔，允许布置和检查运行中的同一份状态。 */
    public static final class TowerFixture {
        private final TowerBay.Tower tower;

        public TowerFixture(int id, int height, double heatCapacity, long inputCapacity, long outputCapacity) {
            this(new TowerBay.Tower(id, height, heatCapacity, inputCapacity, outputCapacity));
        }

        private TowerFixture(TowerBay.Tower tower) { this.tower = tower; }

        public int id() { return tower.id; }
        public int height() { return tower.height; }
        public Tank input() { return tower.input; }
        public Tank output() { return tower.output; }
        public double heat() { return tower.heat; }
        public double heaterHeat() { return tower.heaterHeat; }
        public boolean hasHeater() { return tower.heater != null; }
        public long power() { return tower.power; }
        public long supplied() { return tower.supplied; }
        public void setTemperature(double temperature) { tower.heat = tower.heatCapacity * temperature; }
        public void setHeaterHeat(double heat) { tower.heaterHeat = heat; }
        public boolean hasBatch() { return tower.batch != null; }
        public void setBatch(@Nullable Batch batch) { tower.batch = batch; }
    }
}
