package cn.mcpl.game;

import cn.mcpl.core.Tank;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.function.LongSupplier;
import mekanism.api.MekanismAPI;
import mekanism.api.chemical.Chemical;
import mekanism.api.chemical.ChemicalStack;
import mekanism.common.lib.transmitter.TransmissionType;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;

public record GraphMaterial(Medium medium, ResourceLocation id) {
    public enum Medium {
        ITEM(TransmissionType.ITEM), FLUID(TransmissionType.FLUID), CHEMICAL(TransmissionType.CHEMICAL);

        final TransmissionType transmission;
        Medium(TransmissionType transmission) { this.transmission = transmission; }

        public Component nameLabel() { return Component.translatable(transmission.getTranslationKey()); }
    }

    static final Codec<GraphMaterial> CODEC = RecordCodecBuilder.create(builder -> builder.group(
          Codec.STRING.xmap(Medium::valueOf, Medium::name).fieldOf("medium").forGetter(GraphMaterial::medium),
          ResourceLocation.CODEC.fieldOf("material").forGetter(GraphMaterial::id)
    ).apply(builder, GraphMaterial::new));

    public ItemStack item() {
        return medium == Medium.ITEM ? new ItemStack(BuiltInRegistries.ITEM.get(id)) : ItemStack.EMPTY;
    }

    public Fluid fluid() { return medium == Medium.FLUID ? BuiltInRegistries.FLUID.get(id) : Fluids.EMPTY; }

    public Holder<Chemical> chemical() {
        return medium == Medium.CHEMICAL
              ? MekanismAPI.CHEMICAL_REGISTRY.getHolder(id).orElseThrow(() -> new IllegalArgumentException("Unknown chemical " + id)) : null;
    }

    void validate() {
        boolean present = switch (medium) {
            case ITEM -> !item().isEmpty();
            case FLUID -> fluid() != Fluids.EMPTY;
            case CHEMICAL -> !new ChemicalStack(chemical(), 1).isEmpty();
        };
        if (!present) throw new IllegalArgumentException("Unknown material " + id);
    }

    public Component name() {
        return switch (medium) {
            case ITEM -> item().getHoverName();
            case FLUID -> new FluidStack(fluid(), 1).getHoverName();
            case CHEMICAL -> new ChemicalStack(chemical(), 1).getTextComponent();
        };
    }

    public boolean canDump() {
        return switch (medium) {
            case ITEM -> false;
            case FLUID -> true;
            case CHEMICAL -> ChemicalDisposal.canDiscard(new ChemicalStack(chemical(), 1));
        };
    }

    Tank newTank(long capacity) {
        return medium == Medium.CHEMICAL ? new ChemicalStore(capacity, this::chemical) : new Tank(capacity);
    }

    Tank newTank(LongSupplier capacity, long restoreLimit) {
        return medium == Medium.CHEMICAL ? new ChemicalStore(capacity, restoreLimit, this::chemical) : new Tank(capacity, restoreLimit);
    }
}
