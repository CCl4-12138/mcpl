package cn.mcpl.core;

import java.util.Map;

/** An operation over distinct typed stores. The stores are owned by one controller. */
public record Process(Map<Tank, Long> inputs, Map<Tank, Long> outputs) {
    public Process {
        inputs = Map.copyOf(inputs);
        outputs = Map.copyOf(outputs);
        if (inputs.isEmpty() || outputs.isEmpty()
              || inputs.values().stream().anyMatch(n -> n <= 0)
              || outputs.values().stream().anyMatch(n -> n <= 0)
              || inputs.keySet().stream().anyMatch(outputs::containsKey)) {
            throw new IllegalArgumentException("Invalid process stores or amounts");
        }
    }

    public long limit(long maximum) {
        long result = maximum;
        for (var entry : inputs.entrySet()) result = Math.min(result, entry.getKey().amount() / entry.getValue());
        for (var entry : outputs.entrySet()) result = Math.min(result, entry.getKey().space() / entry.getValue());
        return result;
    }

    public boolean execute(long count, long expense, Battery energy) {
        if (count <= 0 || count > limit(count) || !energy.spend(expense)) return false;
        inputs.forEach((tank, amount) -> tank.extract(amount * count, false));
        outputs.forEach((tank, amount) -> tank.insert(amount * count, false));
        return true;
    }

    public boolean hold(long count) {
        if (count <= 0 || count > limit(count)) return false;
        reserveOutputs(count);
        inputs.forEach((tank, amount) -> tank.extract(amount * count, false));
        return true;
    }

    void restoreReservation(long count) {
        for (var entry : outputs.entrySet()) {
            if (count < 0 || count > entry.getKey().restoreSpace() / entry.getValue()) {
                throw new IllegalArgumentException("Invalid restored output reservation");
            }
        }
        reserveOutputs(count);
    }

    private void reserveOutputs(long count) {
        outputs.forEach((tank, amount) -> tank.reserve(amount * count));
    }

    public void deliver(long count) {
        outputs.forEach((tank, amount) -> tank.release(Math.multiplyExact(amount, count), true));
    }

    public boolean refund(long count) {
        for (var entry : inputs.entrySet()) {
            if (count < 0 || count > entry.getKey().space() / entry.getValue()) return false;
        }
        outputs.forEach((tank, amount) -> tank.release(Math.multiplyExact(amount, count), false));
        inputs.forEach((tank, amount) -> tank.insert(amount * count, false));
        return true;
    }
}
