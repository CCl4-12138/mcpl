package cn.mcpl.core;

import java.util.Map;

/** 记录一次加工会从控制器的哪些库存取料，以及把产物放入哪些库存。 */
public record Process(Map<Tank, Long> inputs, Map<Tank, Long> outputs) {
    public Process {
        inputs = Map.copyOf(inputs);
        outputs = Map.copyOf(outputs);
        // 每次构造都要验证数量和输入输出隔离，直接遍历小表以减少高频加工时的临时对象。
        if (outputs.isEmpty()) throw new IllegalArgumentException("Invalid process stores or amounts");
        for (var entry : inputs.entrySet()) {
            if (entry.getValue() <= 0 || outputs.containsKey(entry.getKey())) {
                throw new IllegalArgumentException("Invalid process stores or amounts");
            }
        }
        for (long amount : outputs.values()) {
            if (amount <= 0) throw new IllegalArgumentException("Invalid process stores or amounts");
        }
    }

    /** 把给定上限按各原料存量和产物剩余空间继续收紧，返回最多可执行的加工次数。 */
    public long limit(long maximum) {
        long result = maximum;
        for (var entry : inputs.entrySet()) result = Math.min(result, entry.getKey().amount() / entry.getValue());
        for (var entry : outputs.entrySet()) result = Math.min(result, entry.getKey().space() / entry.getValue());
        return result;
    }

    /** 立即完成指定次数的加工；物料或电量不足时返回 false，库存保持原状。 */
    public boolean execute(long count, long expense, Battery energy) {
        if (count <= 0 || count > limit(count) || !energy.spend(expense)) return false;
        inputs.forEach((tank, amount) -> tank.extract(amount * count, false));
        outputs.forEach((tank, amount) -> tank.insert(amount * count, false));
        return true;
    }

    /** 开始耗时加工时先预留产物空间，再扣除原料，成品由批次完成时交付。 */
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

    /** 取消在制操作时先检查全部原料能否退回，再释放产物预留并退料。 */
    public boolean refund(long count) {
        for (var entry : inputs.entrySet()) {
            if (count < 0 || count > entry.getKey().space() / entry.getValue()) return false;
        }
        outputs.forEach((tank, amount) -> tank.release(Math.multiplyExact(amount, count), false));
        inputs.forEach((tank, amount) -> tank.insert(amount * count, false));
        return true;
    }
}
