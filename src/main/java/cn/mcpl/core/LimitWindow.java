package cn.mcpl.core;

import java.util.Arrays;

/** 节点近百个世界刻的受限记录。每个槽只存运行标记和三种可同时发生的原因。 */
public final class LimitWindow {
    public static final int INPUT = 1, OUTPUT = 2, POWER = 4;
    private static final int ACTIVE = 8;
    private final byte[] samples = new byte[100];
    private int cursor;

    /** 暂停也推进窗口。加速产生的同刻多次调用合并到当前槽，缺失的世界刻留空。 */
    public void sample(long elapsed, boolean running, int flags) {
        if (elapsed < 0 || elapsed >= samples.length) {
            Arrays.fill(samples, (byte) 0);
            cursor = 0;
        } else {
            for (int i = 0; i < elapsed; i++) {
                cursor = (cursor + 1) % samples.length;
                samples[cursor] = 0;
            }
        }
        if (running) samples[cursor] |= ACTIVE | flags;
    }

    /** 仅生成菜单时统计，按有效刻、缺料、满仓、缺电的顺序同步四个计数。 */
    public int[] counts() {
        int[] result = new int[4];
        for (byte sample : samples) {
            if ((sample & ACTIVE) != 0) result[0]++;
            if ((sample & INPUT) != 0) result[1]++;
            if ((sample & OUTPUT) != 0) result[2]++;
            if ((sample & POWER) != 0) result[3]++;
        }
        return result;
    }
}
