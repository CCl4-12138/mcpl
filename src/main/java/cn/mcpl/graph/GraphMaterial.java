package cn.mcpl.graph;

import cn.mcpl.core.Tank;
import cn.mcpl.storage.ChemicalDisposal;
import cn.mcpl.storage.ChemicalStore;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.Optional;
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
import org.jetbrains.annotations.Nullable;

/** 用介质和注册 ID 标识端口物料，允许自动选料端口暂时只有介质。 */
public record GraphMaterial(Medium medium, @Nullable ResourceLocation id) {
    /** 区分物品、流体和化学品，并对应其 Mek 传输类型。 */
    public enum Medium {
        ITEM(TransmissionType.ITEM), FLUID(TransmissionType.FLUID), CHEMICAL(TransmissionType.CHEMICAL);

        final TransmissionType transmission;
        Medium(TransmissionType transmission) { this.transmission = transmission; }

        public Component nameLabel() { return Component.translatable(transmission.getTranslationKey()); }
    }

    static final Codec<GraphMaterial> CODEC = RecordCodecBuilder.create(builder -> builder.group(
          Codec.STRING.xmap(Medium::valueOf, Medium::name).fieldOf("medium").forGetter(GraphMaterial::medium),
          ResourceLocation.CODEC.optionalFieldOf("material").forGetter(material -> Optional.ofNullable(material.id()))
    ).apply(builder, (medium, id) -> new GraphMaterial(medium, id.orElse(null))));

    public boolean known() { return id != null; }

    public ItemStack item() {
        return medium == Medium.ITEM && known() ? new ItemStack(BuiltInRegistries.ITEM.get(id)) : ItemStack.EMPTY;
    }

    public Fluid fluid() { return medium == Medium.FLUID && known() ? BuiltInRegistries.FLUID.get(id) : Fluids.EMPTY; }

    public Holder<Chemical> chemical() {
        if (medium != Medium.CHEMICAL) return null;
        if (!known()) return MekanismAPI.EMPTY_CHEMICAL_HOLDER;
        return MekanismAPI.CHEMICAL_REGISTRY.getHolder(id).orElseThrow(() -> new IllegalArgumentException("Unknown chemical " + id));
    }

    void validate() {
        if (!known()) return;
        boolean present = switch (medium) {
            case ITEM -> !item().isEmpty();
            case FLUID -> fluid() != Fluids.EMPTY;
            case CHEMICAL -> !new ChemicalStack(chemical(), 1).isEmpty();
        };
        if (!present) throw new IllegalArgumentException("Unknown material " + id);
    }

    public Component name() {
        if (!known()) return Component.translatable("mcpl.graph.waiting_match");
        return switch (medium) {
            case ITEM -> item().getHoverName();
            case FLUID -> new FluidStack(fluid(), 1).getHoverName();
            case CHEMICAL -> new ChemicalStack(chemical(), 1).getTextComponent();
        };
    }

    public boolean canDump() {
        if (!known()) return false;
        return switch (medium) {
            case ITEM -> false;
            case FLUID -> true;
            case CHEMICAL -> ChemicalDisposal.canDiscard(new ChemicalStack(chemical(), 1));
        };
    }

    public Tank newTank(LongSupplier capacity, long restoreLimit) {
        return medium == Medium.CHEMICAL ? new ChemicalStore(capacity, restoreLimit, this::chemical) : new Tank(capacity, restoreLimit);
    }
}
