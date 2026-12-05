package cn.mcpl.core;

public final class Work {
    private Work() {}

    public static Process pair(Tank input, long perInput, Tank output, long perOutput) {
        return new Process(java.util.Map.of(input, perInput), java.util.Map.of(output, perOutput));
    }

    public static long move(Tank source, Tank target, long budget) {
        long amount = Math.min(source.amount(), Math.min(target.space(), budget));
        if (amount > 0) {
            source.extract(amount, false);
            target.insert(amount, false);
        }
        return amount;
    }

    public static int ticks(double rate) {
        if (!Double.isFinite(rate) || rate <= 0) return 0;
        return (int) Math.min(Integer.MAX_VALUE, Math.ceil(1 / rate));
    }

    public static int operations(double rate, int machines) {
        if (!Double.isFinite(rate) || rate < 1 || machines <= 0) return 0;
        return (int) Math.min(Integer.MAX_VALUE, (long) Math.min(Integer.MAX_VALUE, Math.floor(rate)) * machines);
    }

    public static long scaleOperations(long operations, long lanes) {
        if (operations <= 0 || lanes <= 0) return 0;
        return operations > Long.MAX_VALUE / lanes ? Long.MAX_VALUE : operations * lanes;
    }
}
