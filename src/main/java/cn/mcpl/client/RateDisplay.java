package cn.mcpl.client;

import cn.mcpl.graph.GraphMaterial.Medium;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/** 物料与加工速率的显示规则。同步值以百分之一为单位，展开时保留原始精度。 */
public final class RateDisplay {
    private static final String PREFIX = "KMGTPE";
    private static final MathContext THREE = new MathContext(3, RoundingMode.HALF_UP);

    private RateDisplay() {}

    /** 理论值按与实测流量相同的窗口折算。已按世界刻累计的实测值不能再乘倍率。 */
    public static double multiplier(net.minecraft.nbt.CompoundTag view) {
        return Math.max(1, view.getLong("work_clock") / 100.0);
    }

    public static String theoretical(long hundredths, Medium medium, boolean full, net.minecraft.nbt.CompoundTag view) {
        double factor = multiplier(view);
        if (factor == 1) return material(hundredths, medium, full);
        return estimate(hundredths / 100.0 * factor, full) + (medium == Medium.ITEM ? "/t" : " mB/t");
    }

    public static String material(long hundredths, Medium medium, boolean full) {
        return number(BigDecimal.valueOf(hundredths, 2), full) + (medium == Medium.ITEM ? "/t" : " mB/t");
    }

    public static String measured(long hundredths, boolean full) {
        return number(BigDecimal.valueOf(hundredths, 2), full);
    }

    public static String estimate(double rate, boolean full) {
        return number(BigDecimal.valueOf(rate).setScale(2, RoundingMode.HALF_UP), full);
    }

    private static String number(BigDecimal value, boolean full) {
        if (full || value.compareTo(BigDecimal.valueOf(1000)) < 0) return value.stripTrailingZeros().toPlainString();
        // 先舍入后分级，让 999500 进位为 1M，避免出现 1000K。
        var rounded = value.round(THREE);
        int group = Math.min(PREFIX.length(), (rounded.precision() - rounded.scale() - 1) / 3);
        return rounded.movePointLeft(group * 3).stripTrailingZeros().toPlainString() + PREFIX.charAt(group - 1);
    }
}
