package cn.mcpl.integration.mekanism;

import mekanism.api.chemical.ChemicalStack;
import mekanism.common.registries.MekanismChemicals;

/** 图校验与库存操作共用的化学品保护规则，避免编辑器允许销毁运行时受保护的物料。 */
public final class MekChemicals {
    private MekChemicals() {}

    public static boolean canDiscard(ChemicalStack stack) {
        // 即使整合包移除了辐射属性，两种核废料仍需保护。
        return stack.isEmpty() || !(stack.isRadioactive() || stack.is(MekanismChemicals.NUCLEAR_WASTE)
              || stack.is(MekanismChemicals.SPENT_NUCLEAR_WASTE));
    }
}
