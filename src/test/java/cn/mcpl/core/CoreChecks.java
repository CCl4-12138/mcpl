package cn.mcpl.core;

import java.util.Map;
import java.util.List;

public final class CoreChecks {
    public static void main(String[] args) {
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
        checkPartialBatch();
        checkEnergyFairness();
        checkFusionRear();
        checkWaterAndHeat();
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
        var scheduler = new EnergyScheduler();
        var requests = List.of(new EnergyScheduler.Request(1, 1, 5, 10), new EnergyScheduler.Request(2, 1, 10, 10));
        check(scheduler.allocate(requests, 5, 100).grants()[0] == 1, "Affordable request should advance");
        check(scheduler.allocate(requests, 5, 100).grants()[0] == 0, "Expensive request must be able to accumulate one step");
        check(scheduler.allocate(requests, 10, 100).grants()[1] == 1, "Accumulated energy did not advance the expensive request");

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
            int[] grants = split.allocate(splitRequests, 1, 100).grants();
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
