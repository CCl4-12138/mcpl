package cn.mcpl.client;

import cn.mcpl.graph.GraphMaterial.Medium;
import net.minecraft.nbt.CompoundTag;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/** 物料与加工速率的显示规则。同步值以百分之一为单位，展开时保留原始精度。 */
public final class RateDisplay {
    private static final String PREFIX = "KMGTPE";
    private static final MathContext THREE = new MathContext(3, RoundingMode.HALF_UP);

    private RateDisplay() {}

    /** 理论值按与实测流量相同的窗口折算。已按世界刻累计的实测值不能再乘倍率。 */
    public static double multiplier(CompoundTag view) {
        return Math.max(1, view.getLong("work_clock") / 100.0);
    }

    /** 老服务端只有百分之一精度的读数。新快照优先使用未舍入的值，利用率也用同一分母。 */
    public static double forecast(CompoundTag data, String key, CompoundTag view) {
        String raw = key + "_raw";
        double base = data.contains(raw) ? data.getDouble(raw) : data.getLong(key) / 100.0;
        return base * multiplier(view);
    }

    public static String theoretical(CompoundTag data, String key, Medium medium, boolean full, CompoundTag view) {
        return estimate(forecast(data, key, view), full) + (medium == Medium.ITEM ? "/t" : " mB/t");
    }

    public static String material(long hundredths, Medium medium, boolean full) {
        return number(BigDecimal.valueOf(hundredths, 2), full) + (medium == Medium.ITEM ? "/t" : " mB/t");
    }

    public static String measured(long hundredths, boolean full) {
        return number(BigDecimal.valueOf(hundredths, 2), full);
    }

    public static String estimate(double rate, boolean full) {
        if (rate > 0 && rate < 0.01) return full ? BigDecimal.valueOf(rate).stripTrailingZeros().toPlainString() : "<0.01";
        return number(BigDecimal.valueOf(rate).setScale(2, RoundingMode.HALF_UP), full);
    }

    /** 规划需求可能远低于百分之一，保留有效位以免把非零消耗显示成零。 */
    public static String planned(BigDecimal value, boolean full) {
        return number(full ? value : value.round(new MathContext(5, RoundingMode.HALF_UP)), full);
    }

    private static String number(BigDecimal value, boolean full) {
        if (full || value.compareTo(BigDecimal.valueOf(1000)) < 0) return value.stripTrailingZeros().toPlainString();
        // 先舍入后分级，让 999500 进位为 1M，避免出现 1000K。
        var rounded = value.round(THREE);
        int group = Math.min(PREFIX.length(), (rounded.precision() - rounded.scale() - 1) / 3);
        return rounded.movePointLeft(group * 3).stripTrailingZeros().toPlainString() + PREFIX.charAt(group - 1);
    }
}
