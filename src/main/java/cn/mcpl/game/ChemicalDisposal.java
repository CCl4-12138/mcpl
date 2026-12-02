package cn.mcpl.game;

import cn.mcpl.core.Batch;
import cn.mcpl.core.Tank;
import java.util.function.DoubleConsumer;
import mekanism.api.chemical.ChemicalStack;
import mekanism.api.radiation.IRadiationManager;
import mekanism.common.attachments.containers.chemical.ComponentBackedChemicalHandler;
import mekanism.common.capabilities.Capabilities;
import mekanism.common.registries.MekanismChemicals;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;

final class ChemicalDisposal {
    // MCPL applies this rate per mB when Mek does not supply a waste radioactivity value.
    private static final double WASTE_RADIATION = 0.001;

    private ChemicalDisposal() {}

    static boolean canDiscard(Batch batch) {
        return heldRadiation(batch) == 0;
    }

    static boolean canDiscard(Tank tank) {
        return !(tank instanceof ChemicalStore store) || !protectedMaterial(store.stack(store.amount()));
    }

    static boolean canDiscard(ChemicalStack stack) { return !protectedMaterial(stack); }

    private static boolean protectedMaterial(ChemicalStack stack) {
        return !stack.isEmpty() && (stack.isRadioactive() || stack.is(MekanismChemicals.NUCLEAR_WASTE)
              || stack.is(MekanismChemicals.SPENT_NUCLEAR_WASTE));
    }

    static double radiation(ChemicalStack stack) {
        if (!protectedMaterial(stack)) return 0;
        double radioactivity = stack.getRadioactivity();
        return radioactivity > 0 ? radioactivity : WASTE_RADIATION * stack.getAmount();
    }

    static boolean releasesRadiation() { return IRadiationManager.INSTANCE.isRadiationEnabled(); }

    static double heldRadiation(Batch batch) {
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

    static void spillStore(CompoundTag snapshot, String key, Tank tank, DoubleConsumer release) {
        if (!(tank instanceof ChemicalStore store)) return;
        double magnitude = radiation(store.stack(store.amount()));
        if (magnitude <= 0) return;
        snapshot.putLong(key, 0);
        release.accept(magnitude);
    }

    // The copied item is also used for drops, so a released chemical cannot remain in a packed controller.
    static ItemStack spillContainer(ItemStack original, DoubleConsumer release) {
        if (original.isEmpty()) return original;
        ItemStack copy = original.copy();
        if (!(copy.getCapability(Capabilities.CHEMICAL.item()) instanceof ComponentBackedChemicalHandler handler)) return original;
        for (int i = 0; i < handler.getChemicalTanks(); i++) {
            double magnitude = radiation(handler.getChemicalInTank(i));
            if (magnitude <= 0) continue;
            handler.setChemicalInTank(i, ChemicalStack.EMPTY);
            if (handler.getChemicalInTank(i).isEmpty()) release.accept(magnitude * original.getCount());
        }
        return copy;
    }
}
