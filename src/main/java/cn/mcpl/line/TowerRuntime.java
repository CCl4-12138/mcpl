package cn.mcpl.line;

import cn.mcpl.core.Batch;
import cn.mcpl.core.LinePower;
import cn.mcpl.core.Process;
import cn.mcpl.core.TankDistributor;
import cn.mcpl.core.TowerHeat;
import cn.mcpl.core.Work;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphRecipes.Operation;
import mekanism.api.heat.HeatAPI;
import mekanism.common.config.MekanismConfig;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

/** 负责蒸馏塔节点每 tick 的分料、蒸馏结算和热交换。 */
final class TowerRuntime {
    private final LineBlockEntity host;
    private final TowerBay bay;
    private final TankDistributor feed = new TankDistributor();

    TowerRuntime(LineBlockEntity host, int node) {
        this.host = host;
        bay = new TowerBay(host, node);
    }

    TowerBay bay() { return bay; }

    boolean hasWorkingTemperature() {
        return bay.towers.values().stream().anyMatch(tower -> tower.rate > 0);
    }

    void collect(int node, TowerInputs input, @Nullable Operation operation, LinePower power) {
        var general = MekanismConfig.general;
        var inlet = input.pending();
        if (host.canRun() && operation != null && feed.distribute(inlet,
              bay.towers.values().stream().map(tower -> tower.input).toList(), inlet.amount()) > 0) host.setChanged();
        for (var tower : bay.towers.values()) {
            tower.supplied = 0;
            tower.produced = 0;
            tower.rate = TowerHeat.rate(tower.height, tower.temperature(), general.evaporationTempMultiplier.get());
            if (!host.canRun()) continue;
            long before = tower.output.amount();
            runTower(tower, operation);
            tower.produced = tower.output.amount() - before;
            if (tower.heater != null && tower.power > 0) {
                power.request(node, tower.id, 1, (int) tower.power, grant -> {
                    if (host.battery.spend(grant)) tower.supplied = grant;
                });
            }
        }
    }

    private void runTower(TowerBay.Tower tower, @Nullable Operation operation) {
        if (tower.rate <= 0) return;
        if (tower.batch != null) {
            tower.batch.advance(1, Work.ticks(tower.rate));
            if (tower.batch.finished()) tower.batch = null;
            host.setChanged();
        } else if (operation != null) {
            Process process = Work.pair(tower.input, operation.inputs().get(GraphDefinition.IN),
                  tower.output, operation.outputs().get(GraphDefinition.OUT));
            if (tower.rate >= 1) {
                long count = process.limit(Work.operations(tower.rate, 1));
                if (count > 0 && process.execute(count, 0, host.battery)) host.setChanged();
            } else if (process.limit(1) > 0) {
                int period = Work.ticks(tower.rate);
                tower.batch = Batch.start(process, 1, period, 0);
                tower.batch.advance(1, period);
                host.setChanged();
            }
        }
    }

    void finish(Level level) {
        // 等供电结算后再传热，下一 tick 按更新后的温度计算速率。暂停时也会继续换热。
        var general = MekanismConfig.general;
        double ambient = HeatAPI.getAmbientTemp(level, host.getBlockPos());
        for (var tower : bay.towers.values()) {
            double oldTower = tower.heat, oldHeater = tower.heaterHeat;
            tower.applyHeat(ambient, general.evaporationHeatDissipation.get(), general.resistiveHeaterEfficiency.get());
            if (tower.heat != oldTower || tower.heaterHeat != oldHeater || tower.supplied != 0) host.setChanged();
        }
    }

    CompoundTag save() {
        var state = new CompoundTag();
        state.put("towers", bay.save());
        state.putInt("tower_feed", feed.cursor());
        return state;
    }

    void load(CompoundTag state) {
        bay.load(state.getCompound("towers"));
        feed.restore(state.getInt("tower_feed"));
    }
}
