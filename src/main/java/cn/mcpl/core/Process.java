package cn.mcpl.core;

import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;

/** An operation over distinct typed stores. The stores are owned by one controller. */
public record Process(Map<Tank, Long> inputs, Map<Tank, Long> outputs, Map<Tank, Double> chances) {
    public Process(Map<Tank, Long> inputs, Map<Tank, Long> outputs) {
        this(inputs, outputs, Map.of());
    }

    public Process {
        inputs = Map.copyOf(inputs);
        outputs = Map.copyOf(outputs);
        chances = Map.copyOf(chances);
        if (inputs.isEmpty() || outputs.isEmpty()
              || inputs.values().stream().anyMatch(n -> n <= 0)
              || outputs.values().stream().anyMatch(n -> n <= 0)
              || inputs.keySet().stream().anyMatch(outputs::containsKey) || !outputs.keySet().containsAll(chances.keySet())
              || chances.values().stream().anyMatch(chance -> !(chance > 0 && chance < 1))) {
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
        return execute(count, expense, energy, ThreadLocalRandom.current()::nextDouble);
    }

    boolean execute(long count, long expense, Battery energy, DoubleSupplier random) {
        if (count <= 0 || count > limit(count) || !energy.spend(expense)) return false;
        inputs.forEach((tank, amount) -> tank.extract(amount * count, false));
        outputs.forEach((tank, amount) -> tank.insert(amount * successes(tank, count, random), false));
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
        deliver(count, ThreadLocalRandom.current()::nextDouble);
    }

    void deliver(long count, DoubleSupplier random) {
        outputs.forEach((tank, amount) -> {
            long completed = successes(tank, count, random);
            tank.release(Math.multiplyExact(amount, completed), true);
            if (completed < count) tank.release(Math.multiplyExact(amount, count - completed), false);
        });
    }

    private long successes(Tank tank, long count, DoubleSupplier random) {
        Double chance = chances.get(tank);
        if (chance == null) return count;
        long successes = 0;
        for (long operation = 0; operation < count; operation++) {
            if (random.getAsDouble() < chance) successes++;
        }
        return successes;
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
