package cn.mcpl.storage;

import cn.mcpl.core.Batch;
import cn.mcpl.core.Tank;
import java.util.function.DoubleConsumer;
import mekanism.api.chemical.ChemicalStack;
import mekanism.api.radiation.IRadiationManager;
import mekanism.common.registries.MekanismChemicals;
import net.minecraft.nbt.CompoundTag;

/** 统一判断哪些化学品可以销毁，并在拆除时计算受保护化学品的辐射。 */
public final class ChemicalDisposal {
    // Mek 没有提供废料辐射值时，用这个每毫桶系数计算。
    private static final double WASTE_RADIATION = 0.001;

    private ChemicalDisposal() {}

    public static boolean canDiscard(Batch batch) {
        return heldRadiation(batch) == 0;
    }

    public static boolean canDiscard(Tank tank) {
        return !(tank instanceof ChemicalStore store) || !protectedMaterial(store.stack(store.amount()));
    }

    public static boolean canDiscard(ChemicalStack stack) { return !protectedMaterial(stack); }

    private static boolean protectedMaterial(ChemicalStack stack) {
        return !stack.isEmpty() && (stack.isRadioactive() || stack.is(MekanismChemicals.NUCLEAR_WASTE)
              || stack.is(MekanismChemicals.SPENT_NUCLEAR_WASTE));
    }

    public static double radiation(ChemicalStack stack) {
        if (!protectedMaterial(stack)) return 0;
        double radioactivity = stack.getRadioactivity();
        return radioactivity > 0 ? radioactivity : WASTE_RADIATION * stack.getAmount();
    }

    public static boolean releasesRadiation() { return IRadiationManager.INSTANCE.isRadiationEnabled(); }

    /** 计算仍在加工、已经从输入罐扣除的原料辐射。 */
    public static double heldRadiation(Batch batch) {
        if (batch == null) return 0;
        int remaining = batch.remaining();
        double total = 0;
        for (var entry : batch.process().inputs().entrySet()) {
            if (entry.getKey() instanceof ChemicalStore store) {
                total += radiation(store.stack(Math.multiplyExact(entry.getValue(), remaining)));
            }
        }
        return total;
    }

    public static void spillStore(CompoundTag snapshot, String key, Tank tank, DoubleConsumer release) {
        if (!(tank instanceof ChemicalStore store)) return;
        double magnitude = radiation(store.stack(store.amount()));
        if (magnitude <= 0) return;
        snapshot.putLong(key, 0);
        release.accept(magnitude);
    }

}
