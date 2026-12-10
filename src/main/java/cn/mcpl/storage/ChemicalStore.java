package cn.mcpl.storage;

import cn.mcpl.core.Tank;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import mekanism.api.chemical.Chemical;
import mekanism.api.chemical.ChemicalStack;
import net.minecraft.core.Holder;

public final class ChemicalStore extends Tank {
    private final Supplier<Holder<Chemical>> chemical;

    public ChemicalStore(long capacity, Supplier<Holder<Chemical>> chemical) {
        super(capacity);
        this.chemical = chemical;
    }

    public ChemicalStore(LongSupplier capacity, long restoreLimit, Supplier<Holder<Chemical>> chemical) {
        super(capacity, restoreLimit);
        this.chemical = chemical;
    }

    public ChemicalStack stack(long amount) {
        return new ChemicalStack(chemical.get(), amount);
    }
}
