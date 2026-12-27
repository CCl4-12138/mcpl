package cn.mcpl.line.tower;

import cn.mcpl.machine.ProcessingHost;
import cn.mcpl.core.Batch;
import cn.mcpl.core.Battery;
import cn.mcpl.core.LinePower;
import cn.mcpl.core.Process;
import cn.mcpl.core.LimitWindow;
import cn.mcpl.core.Tank;
import cn.mcpl.core.TankDistributor;
import cn.mcpl.core.TowerHeat;
import cn.mcpl.core.Work;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphRecipes.Operation;
import cn.mcpl.machine.TowerAssembly;
import cn.mcpl.storage.ItemPlan;
import cn.mcpl.line.blueprint.BalancedBlueprint;
import cn.mcpl.persistence.DeviceSpecSaves;
import java.util.Collections;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import mekanism.api.heat.HeatAPI;
import mekanism.common.config.MekanismConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

/** 提供蒸馏塔节点的运行、端口和维护入口，并保管各塔的实际状态。 */
public final class TowerRuntime {
    /** 蒸馏塔使用的控制器环境、供电与装机校验。 */
    public interface Host extends ProcessingHost {
        boolean acceptHeaterEnergy(long energy);
        int towerCount();
        boolean hasTowerContainer(int node, int tower);
    }

    /** 提供单塔的原始速率、在库原料和剩余产物空间，供图层估算批次需求。 */
    @FunctionalInterface
    public interface CapacitySample {
        void accept(double rate, long input, long outputSpace);
    }

    private final Host host;
    private int materialLimits;
    public int materialLimits() { return materialLimits; }

    private boolean advanced;

    /** 仅计实际蒸馏进度，加热器耗电本身不代表发生加工。 */
    public boolean advanced() { return advanced; }
    private final TowerBay bay;
    private final TankDistributor feed = new TankDistributor();

    public TowerRuntime(Host host, int node) {
        this.host = host;
        bay = new TowerBay(host, node);
    }

    TowerBay bay() { return bay; }

    public int count() { return bay.towers.size(); }

    /** 仅复制建造与加热设置。拆掉加热器后留下的功率值不属于新塔目标。 */
    public BalancedBlueprint.TowerBank blueprintTarget(int node) {
        var units = bay.towers.values().stream().map(tower -> new BalancedBlueprint.Tower(tower.height,
              Optional.ofNullable(tower.heater).map(spec -> new BalancedBlueprint.Heater(spec, Math.toIntExact(tower.power))))).toList();
        return new BalancedBlueprint.TowerBank(node, bay.defaultPower, units);
    }
    public Set<Integer> ids() { return Collections.unmodifiableSet(bay.towers.navigableKeySet()); }
    public int assemblySlotsRemaining() { return bay.assemblySlotsRemaining(); }

    /** 保留在制批次；物料更换时也要求相关塔罐已排空。 */
    public boolean blocksRecipeChange(boolean changingMaterial) {
        return bay.towers.values().stream().anyMatch(tower -> tower.batch != null
              || changingMaterial && (occupied(tower.input) || occupied(tower.output)));
    }

    private static boolean occupied(Tank tank) { return tank.amount() > 0 || tank.reserved() > 0; }

    public String assemble(int height, int count, @Nullable ItemPlan plan) { return bay.assemble(height, count, plan); }
    /** 恢复默认功率时只改继承设置，不用批量调功覆盖各座塔的独立值。 */
    public String loadBlueprint(BalancedBlueprint.TowerBank target, Inventory inventory) {
        String status = TowerLoader.load(bay, target, inventory);
        if (!"mcpl.plan.conflict".equals(status) && bay.defaultPower != target.defaultPower()) {
            bay.defaultPower = target.defaultPower();
            host.setChanged();
        }
        return status;
    }

    public int defaultPower() { return bay.defaultPower; }
    public String assembleHeated(int height, int count, ItemPlan plan, int power) { return bay.assemble(height, count, plan, power); }
    public String powerAll(int amount, boolean inherit) { return bay.powerAll(amount, inherit); }
    public String returnAll(ItemPlan plan) { return bay.returnHeaters(plan, false); }
    public String returnHalf(ItemPlan plan) { return bay.returnHeaters(plan, true); }
    public boolean hasHeater(int id) { return bay.towers.containsKey(id) && bay.towers.get(id).heater != null; }

    public String dismantle(int id, ItemPlan plan, boolean force) { return bay.dismantle(id, plan, force); }
    public String attach(int id, ItemStack source) { return bay.attach(id, source); }
    public String detach(int id, Consumer<ItemStack> receiver, @Nullable ItemPlan backpack) { return bay.detach(id, receiver, backpack); }
    public String power(int id, int amount) { return bay.power(id, amount); }

    /** 返回新节点端口使用的汇总储罐。换图保留同物料端口时由运行图复用原罐。 */
    public Tank createPort(boolean input) { return input ? new TowerInputs(bay) : new TowerOutputs(bay); }

    public @Nullable Tank tank(int id, boolean input) {
        var tower = bay.towers.get(id);
        return tower == null ? null : input ? tower.input : tower.output;
    }

    public long pendingInput(Tank inlet) { return ((TowerInputs) inlet).pending().amount(); }

    /** 节点只保存尚未分配的进料，单塔原料和产物由各塔存档独立保存。 */
    public void savePort(CompoundTag inventory, String key, Tank tank) {
        if (tank instanceof TowerInputs input) inventory.putLong(key, input.pending().amount());
    }

    /** 产物端口直接映射单塔库存，恢复时只读入待分配的进料。 */
    public void loadPort(Tank tank, long amount) {
        if (tank instanceof TowerInputs) tank.restore(amount);
    }

    public void forEachCapacitySample(CapacitySample sample) {
        bay.towers.values().forEach(tower -> sample.accept(tower.rate, tower.input.amount(), tower.output.space()));
    }

    /** 预演整组塔回收并返回塔体和加热器预计散失的余热，不改变库存、热量或批次。 */
    public double collectRemoval(BiConsumer<ItemStack, Integer> give, Consumer<Batch> batch) {
        double ambient = bay.towers.isEmpty() ? 0 : HeatAPI.getAmbientTemp(host.level(), host.position());
        double excess = 0;
        for (var tower : bay.towers.values()) {
            for (var part : TowerAssembly.parts(tower.height, 1)) give.accept(new ItemStack(part.item()), part.count());
            if (tower.heater != null) give.accept(TowerBay.heaterStack(tower), 1);
            batch.accept(tower.batch);
            excess += tower.towerExcess(ambient) + tower.heaterExcess(ambient);
        }
        return excess;
    }

    /** 采集各塔的物料和热状态，控制器在此基础上补充容器槽信息。 */
    public ListTag snapshot() {
        var entries = new ListTag();
        // 重装时从环境温度开始，只有超过环境基线的热量属于可用余热。
        double ambient = bay.towers.isEmpty() ? 0 : HeatAPI.getAmbientTemp(host.level(), host.position());
        for (var tower : bay.towers.values()) {
            var entry = new CompoundTag();
            entry.putInt("id", tower.id);
            entry.putInt("height", tower.height);
            entry.putLong("input", tower.input.amount());
            entry.putLong("output", tower.output.amount());
            entry.putLong("input_capacity", tower.input.capacity());
            entry.putLong("output_capacity", tower.output.capacity());
            entry.putBoolean("busy", tower.batch != null);
            entry.putDouble("temperature", tower.temperature());
            entry.putDouble("tower_excess", tower.towerExcess(ambient));
            entry.putDouble("heater_excess", tower.heaterExcess(ambient));
            entry.putLong("power", tower.power);
            entry.putLong("supplied", tower.supplied);
            entry.putLong("requested_tick", host.canRun() ? tower.requestedTick : 0);
            entry.putLong("paid_tick", host.canRun() ? tower.paidTick : 0);
            entry.putBoolean("heater", tower.heater != null);
            if (tower.heater != null) entry.put("heater_spec", DeviceSpecSaves.menuEntry(tower.heater));
            entry.putDouble("transfer", tower.transfer);
            entry.putDouble("loss", tower.loss);
            entry.putDouble("rate", tower.rate);
            entry.putLong("produced", tower.produced);
            entries.add(entry);
        }
        return entries;
    }

    public boolean hasWorkingTemperature() {
        return bay.towers.values().stream().anyMatch(tower -> tower.rate > 0);
    }

    /** 先把节点待分配的进料送入各塔，再用各塔当前温度推进加工并收集加热请求。 */
    public void collect(int node, Tank input, @Nullable Operation operation, LinePower power, boolean newWorldTick) {
        var general = MekanismConfig.general;
        advanced = false;
        materialLimits = 0;
        var inlet = ((TowerInputs) input).pending();
        if (host.canRun() && operation != null && feed.distribute(inlet,
              bay.towers.values().stream().map(tower -> tower.input).toList(), inlet.amount()) > 0) host.setChanged();
        for (var tower : bay.towers.values()) {
            tower.supplied = 0;
            // 同一世界刻可能被时间道具重复推进，跨刻才清零。每次单独计量以排除两次加工间的抽取。
            if (newWorldTick) tower.produced = tower.requestedTick = tower.paidTick = 0;
            tower.rate = TowerHeat.rate(tower.height, tower.temperature(), general.evaporationTempMultiplier.get());
            if (!host.canRun()) continue;
            long before = tower.output.amount();
            runTower(tower, operation);
            long delta = tower.output.amount() - before;
            tower.produced += delta;
            advanced |= delta > 0 || tower.rate > 0 && tower.batch != null;
            if (tower.heater != null && tower.power > 0) {
                // 按每次实际请求累计，不能用末次配置倒推本刻中途改过的功率。
                tower.requestedTick += Math.min(Long.MAX_VALUE - tower.requestedTick, tower.power);
                power.request(node, tower.id, 1, (int) tower.power, grant -> {
                    if (host.battery().spend(grant)) tower.supplied = grant;
                });
            }
        }
    }

    private void runTower(TowerBay.Tower tower, @Nullable Operation operation) {
        if (tower.rate <= 0) return;
        if (tower.batch != null) {
            // 温度每 tick 变化，在制批次用最新速率换算完成所需的时间。
            tower.batch.advance(1, Work.ticks(tower.rate));
            if (tower.batch.finished()) tower.batch = null;
            host.setChanged();
        } else if (operation != null) {
            Process process = Work.pair(tower.input, operation.inputs().get(GraphDefinition.IN),
                  tower.output, operation.outputs().get(GraphDefinition.OUT));
            if (tower.input.amount() < process.inputs().get(tower.input)) materialLimits |= LimitWindow.INPUT;
            if (tower.output.space() < process.outputs().get(tower.output)) materialLimits |= LimitWindow.OUTPUT;
            if (tower.rate >= 1) {
                long count = process.limit(Work.operations(tower.rate, 1));
                if (count > 0 && process.execute(count, 0, host.battery())) host.setChanged();
            } else if (process.limit(1) > 0) {
                int period = Work.ticks(tower.rate);
                tower.batch = Batch.start(process, 1, period, 0);
                tower.batch.advance(1, period);
                host.setChanged();
            }
        }
    }

    public void finish(Level level) {
        // 等供电结算后再传热，下一 tick 按更新后的温度计算速率。暂停时也会继续换热。
        var general = MekanismConfig.general;
        double ambient = HeatAPI.getAmbientTemp(level, host.position());
        // 同一节点的塔共用控制器。逐塔结算热量，本轮传热结束后只需标记一次变更。
        boolean dirty = false;
        for (var tower : bay.towers.values()) {
            double oldTower = tower.heat, oldHeater = tower.heaterHeat;
            tower.paidTick += Math.min(Long.MAX_VALUE - tower.paidTick, tower.supplied);
            tower.applyHeat(ambient, general.evaporationHeatDissipation.get(), general.resistiveHeaterEfficiency.get());
            if (tower.heat != oldTower || tower.heaterHeat != oldHeater || tower.supplied != 0) dirty = true;
        }
        if (dirty) host.setChanged();
    }

    public CompoundTag save() {
        var state = new CompoundTag();
        state.put("towers", bay.save());
        state.putInt("tower_feed", feed.cursor());
        return state;
    }

    public void load(CompoundTag state) {
        bay.load(state.getCompound("towers"));
        feed.restore(state.getInt("tower_feed"));
    }
}
