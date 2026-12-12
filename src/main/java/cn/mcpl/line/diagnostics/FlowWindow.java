package cn.mcpl.line.diagnostics;

/** 最近 100 个世界 tick 的实际流量。仅随运行图采样，查看菜单不会推进窗口。 */
public final class FlowWindow {
    private final long[] samples = new long[100];
    private int cursor;
    private int size;
    private long total;

    public void sample(long amount, long elapsed) {
        // 同一世界刻内新加入的设备组还没有上一格，首次运行必须先建立样本。
        if (elapsed == 0 && size > 0) {
            samples[(cursor + samples.length - 1) % samples.length] += amount;
            total += amount;
            return;
        }
        // 暂停后只补窗口能覆盖的空刻，避免长暂停产生无界循环。
        for (long gap = Math.min(elapsed, samples.length); gap > 1; gap--) push(0);
        push(amount);
    }

    private void push(long amount) {
        total += amount - samples[cursor];
        samples[cursor] = amount;
        cursor = (cursor + 1) % samples.length;
        if (size < samples.length) size++;
    }

    // 保持菜单的百分之一单位。窗口填满后，累计量恰好就是编码值。
    public long rate() {
        if (size == samples.length) return total;
        return size == 0 ? 0 : Math.round(total * 100.0 / size);
    }
}
