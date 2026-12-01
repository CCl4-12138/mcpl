package cn.mcpl.core;

import java.util.Map;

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
    }

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
