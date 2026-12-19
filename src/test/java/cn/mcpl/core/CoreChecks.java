package cn.mcpl.core;

import java.util.Map;
import java.util.List;

/** 不启动游戏即可检查加工、库存预留和能源调度的核心约束。 */
public final class CoreChecks {
    public static void main(String[] args) {
        checkLimits();
        Tank water = new Tank(100);
        Tank gas = new Tank(16);
        Tank oxygen = new Tank(10);
        Battery energy = new Battery(120);
        water.insert(100, false);
        energy.add(50, false);
        Process recipe = new Process(Map.of(water, 2L), Map.of(gas, 2L, oxygen, 1L));
        oxygen.insert(10, false);
        check(!recipe.execute(3, 15, energy), "Full byproduct must block the entire operation");
        check(water.amount() == 100 && gas.amount() == 0 && energy.stored() == 50, "Blocked process mutated the ledger");
        oxygen.extract(10, false);
        check(recipe.hold(5), "Input and space reservation should succeed");
        check(gas.insert(16, false) == 6, "Reserved space was exposed");
        recipe.deliver(2);
        check(gas.amount() == 10 && gas.reserved() == 6, "Incorrect partial delivery");
        check(recipe.refund(3) && water.amount() == 96 && gas.reserved() == 0 && oxygen.amount() == 2,
              "Cancellation failed to restore only unfinished work");
        check(!energy.setCapacity(49) && energy.capacity() == 120, "Shrinking lost energy");
        var group = new DeviceGroup(1, new DeviceGroup.Spec("pump", 0, 0, true, false), 2);
        group.changeCount(-1);
        check(group.count() == 1, "Device count was not reduced");
        checkInvalidProcess(Map.of(water, 1L), Map.of());
        checkInvalidProcess(Map.of(water, 0L), Map.of(gas, 1L));
        checkInvalidProcess(Map.of(water, 1L), Map.of(gas, 1L, oxygen, -1L));
        checkInvalidProcess(Map.of(water, 1L), Map.of(gas, 1L, water, 1L));
        checkPartialBatch();
        checkEnergyFairness();
        checkFusionRear();
        checkWaterAndHeat();
    }

    private static void checkInvalidProcess(Map<Tank, Long> inputs, Map<Tank, Long> outputs) {
        try {
            new Process(inputs, outputs);
            throw new AssertionError("Accepted invalid process stores or amounts");
        } catch (IllegalArgumentException expected) {
            // 非法配置必须在构造阶段拦截，不能等到操作库存时才失败。
        }
    }

    /** 同刻各原因取并集，暂停只推动窗口，时间跳变不能复用旧数据。 */
    private static void checkLimits() {
        var window = new LimitWindow();
        window.sample(1, true, LimitWindow.INPUT);
        for (int i = 0; i < 32; i++) window.sample(0, true, LimitWindow.POWER | LimitWindow.OUTPUT);
        window.sample(1, false, LimitWindow.INPUT);
        window.sample(98, true, 0);
        check(java.util.Arrays.equals(window.counts(), new int[]{2, 1, 1, 1}), "Repeated or paused tick counted");
        window.sample(1, true, LimitWindow.INPUT);
        check(java.util.Arrays.equals(window.counts(), new int[]{2, 1, 0, 0}), "Old limits did not expire");
        window.sample(100, false, 0);
        check(window.counts()[0] == 0, "Gap retained old samples");
        window.sample(1, true, LimitWindow.INPUT);
        window.sample(-1, true, LimitWindow.POWER);
        check(java.util.Arrays.equals(window.counts(), new int[]{1, 0, 0, 1}), "Time reversal retained samples");
    }

    private static void checkPartialBatch() {
        Tank water = new Tank(100);
        Tank gas = new Tank(20);
        water.insert(100, false);
        Process process = new Process(Map.of(water, 2L), Map.of(gas, 1L));
        Batch batch = Batch.start(process, 10, 19, 10);
        for (int tick = 0; tick < 10; tick++) batch.advance(10, 19);
        batch.advance(6, 19);
        check(batch.state().buckets().equals(Map.of(10, 4, 11, 6)), "Partial power moved the wrong number");
        Tank restoredWater = new Tank(100);
        Tank restoredGas = new Tank(20);
        restoredWater.restore(water.amount());
        Process restoredProcess = new Process(Map.of(restoredWater, 2L), Map.of(restoredGas, 1L));
        Batch restored = Batch.restore(restoredProcess, batch.state());
        for (int tick = 0; tick < 8; tick++) restored.advance(10, 19);
        check(restoredGas.amount() == 6 && restored.remaining() == 4, "Partial completion did not settle independently");
        check(restored.cancel() && restoredGas.amount() == 6 && restoredWater.amount() == 88,
              "Cancellation must preserve delivered products and return only unfinished inputs");
    }

    private static void checkEnergyFairness() {
        // 两组共享一百份原料，第二组空出的电量必须在本刻交给另一节点。
        var battery = new Battery(2_000);
        battery.restore(2_000);
        var power = new LinePower();
        int[] stock = {100};
        for (int worker = 1; worker <= 2; worker++) {
            power.request(1, worker, 10, 100, grant -> {
                int used = Math.min(stock[0], grant);
                stock[0] -= used;
                battery.spend(10L * used);
            });
        }
        power.request(2, 1, 10, 100, grant -> battery.spend(10L * grant));
        power.apply(battery, new EnergyScheduler());
        check(battery.stored() == 0 && power.energyUsed().get(2) == 1_000, "Unused shared-stock quota stranded " + battery.stored());

        // 高优先级先消耗，余量留给低优先级，不能让低优先级先占一个保底步。
        // 首刻只付一份电时，两份原料已全部预扣，不能用剩余库存判断本刻是否限电。
        for (int energy : new int[]{0, 10, 20}) {
            var cell = new Battery(20);
            cell.restore(energy);
            var tick = new LinePower();
            int[] batchStock = {2};
            tick.priority(1, 1);
            tick.request(1, 0, 10, 2, 5, 1, false, () -> batchStock[0], grant -> {
                batchStock[0] = 0;
                cell.spend(10L * grant);
            });
            tick.request(2, 0, 10, 1, grant -> cell.spend(10));
            tick.apply(cell, new EnergyScheduler());
            check(tick.limitedNodes().contains(1) == (energy < 20) && tick.limitedNodes().contains(2)
                  && tick.totalEnergyUsed() == energy && cell.stored() == 0, "Incorrect first-tick power limit");
        }
        var ranked = new LinePower();
        battery.restore(50);
        ranked.priority(2, 10);
        ranked.priority(1, -5);
        ranked.request(1, 0, 10, 10, grant -> battery.spend(10L * grant));
        ranked.request(2, 0, 10, 4, grant -> battery.spend(10L * grant));
        ranked.apply(battery, new EnergyScheduler());
        check(ranked.energyUsed().equals(java.util.Map.of(1, 10L, 2, 40L)), "Priority spill failed");

        var mixed = new LinePower();
        battery.restore(12);
        int[] paid = new int[4];
        for (int worker = 0; worker < 4; worker++) {
            int id = worker;
            long cost = new long[]{1, 4, 6, 2}[id];
            mixed.request(1, id, cost, 1, id == 0 ? 20 : 1, id == 2 ? 10 : 1, id == 3,
                  () -> 1, grant -> {
                      paid[id] += grant;
                      battery.spend(cost * grant);
                  });
        }
        mixed.apply(battery, new EnergyScheduler());
        check(java.util.Arrays.equals(paid, new int[]{0, 1, 1, 1}), "Full cost or output normalization ignored");
        // 同一节点既有普通泵又有先进泵时，单次耗电高但单位出水更省的设备应优先。
        var pumps = new LinePower();
        battery.restore(6);
        pumps.request(1, 0, 4, 1, 1, 1, false, () -> 1, grant -> { throw new AssertionError("Wrong pump"); });
        pumps.request(1, 1, 6, 1, 1, 10, false, () -> 1, grant -> battery.spend(6L * grant));
        pumps.apply(battery, new EnergyScheduler());
        check(battery.stored() == 0, "Pump output normalization failed");

        var ongoing = new LinePower();
        battery.restore(5);
        ongoing.request(1, 0, 1, 10, grant -> { throw new AssertionError("New work preempted batch"); });
        ongoing.request(1, 1, 5, 1, 10, 1, true, () -> 1, grant -> battery.spend(5L * grant));
        ongoing.apply(battery, new EnergyScheduler());
        check(!ongoing.limitedNodes().isEmpty() && battery.stored() == 0, "In-flight work lost its grant");

        var scheduler = new EnergyScheduler();
        var requests = List.of(new EnergyScheduler.Request(1, 1, 5, 10), new EnergyScheduler.Request(2, 1, 10, 10));
        check(scheduler.allocate(requests, 5, 100, i -> Integer.MAX_VALUE, (i, grant) -> grant)[0] == 1, "Affordable request should advance");
        check(scheduler.allocate(requests, 5, 100, i -> Integer.MAX_VALUE, (i, grant) -> grant)[0] == 0, "Expensive request must be able to accumulate one step");
        check(scheduler.allocate(requests, 10, 100, i -> Integer.MAX_VALUE, (i, grant) -> grant)[1] == 1, "Accumulated energy did not advance the expensive request");

        var split = new EnergyScheduler();
        var splitRequests = List.of(new EnergyScheduler.Request(1, 1, 1, 5),
              new EnergyScheduler.Request(1, 2, 1, 5), new EnergyScheduler.Request(2, 1, 1, 10));
        int[] totaled = new int[3];
        for (int tick = 0; tick < 120; tick++) {
            if (tick == 33) {
                var saved = split;
                split = new EnergyScheduler();
                split.restore(saved.cursor(), saved.waiting(), saved.workers());
            }
            int[] grants = split.allocate(splitRequests, 1, 100, i -> Integer.MAX_VALUE, (i, grant) -> grant);
            for (int i = 0; i < grants.length; i++) totaled[i] += grants[i];
        }
        check(totaled[0] + totaled[1] == 60 && totaled[2] == 60,
              "A split node received " + (totaled[0] + totaled[1]) + " grants versus " + totaled[2]);
        check(totaled[0] == totaled[1], "Groups in one node must also rotate");
    }

    private static void checkFusionRear() {
        Tank heavy = new Tank(2);
        Tank liquid = new Tank(2);
        Tank lithium = new Tank(2);
        Tank d = new Tank(2);
        Tank t = new Tank(2);
        Tank oxygen = new Tank(1);
        Tank fuel = new Tank(4);
        Battery battery = new Battery(5_000);
        battery.add(5_000, false);
        heavy.insert(2, false);
        liquid.insert(2, false);
        check(new Process(Map.of(heavy, 2L), Map.of(d, 2L, oxygen, 1L)).execute(1, 800, battery), "Separate heavy water");
        check(Work.pair(liquid, 1, lithium, 1).execute(2, 100, battery), "Decondensentrate lithium");
        Batch lowSolar = Batch.start(Work.pair(lithium, 1, t, 1), 2, Work.ticks(0.25), 0);
        lowSolar.advance(2, 4);
        lowSolar.advance(2, Work.ticks(0));
        check(t.amount() == 0 && lowSolar.state().buckets().equals(Map.of(1, 2)), "Darkness must preserve process progress");
        check(lowSolar.advance(2, Work.ticks(5)) == 2 && t.amount() == 2, "Switch to the high rate should complete only reserved operations");
        check(new Process(Map.of(d, 1L, t, 1L), Map.of(fuel, 2L)).execute(2, 400, battery), "Infuse fusion fuel");
        check(fuel.amount() == 4 && oxygen.amount() == 1 && battery.stored() == 3_700, "Rear chain total is incorrect");
    }

    private static void checkWaterAndHeat() {
        Tank water = new Tank(100);
        Tank pump = new Tank(100);
        Tank tower = new Tank(100);
        var routes = new TankDistributor();
        water.insert(1, false);
        routes.distribute(water, List.of(pump, tower), 1);
        water.insert(1, false);
        routes.distribute(water, List.of(pump, tower), 1);
        check(pump.amount() == 1 && tower.amount() == 1, "Low-flow water split must rotate");
        pump.insert(99, false);
        water.insert(10, false);
        routes.distribute(water, List.of(pump, tower), 10);
        check(tower.amount() == 11 && water.amount() == 0, "A full branch must not block the other branch");
        var initial = TowerHeat.delta(300 * 1_800, 1_800, 300, 0.02, true, 300 * 100, 5_000, 0.6);
        check(initial.tower() == 0 && initial.heater() == 3_000, "Heat was delivered before the tick snapshot advanced");
        var followUp = TowerHeat.delta(300 * 1_800, 1_800, 300, 0.02, true, 330 * 100, 0, 0.6);
        check(followUp.tower() == 500 && followUp.heater() < -500, "Residual heat transfer after power loss");
        check(TowerHeat.rate(18, 3_000, 0.4) == 1080, "Full-height maximum tower operation count");
    }

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
