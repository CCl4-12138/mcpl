package cn.mcpl.game;

import java.util.function.Supplier;
import mekanism.api.RelativeSide;
import mekanism.api.chemical.Chemical;
import mekanism.common.lib.transmitter.TransmissionType;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluid;
import org.jetbrains.annotations.Nullable;

/** An externally accessible inventory and its relative face binding. */
public record LinePort(String key, TransmissionType medium, RelativeSide face, boolean input, long initialCapacity,
                       @Nullable Supplier<Fluid> fluidType, @Nullable Supplier<Holder<Chemical>> chemicalType,
                       @Nullable Supplier<ItemStack> itemType, @Nullable String rateKey) {
    public static final LinePort ENERGY = new LinePort("energy", TransmissionType.ENERGY, RelativeSide.BACK,
          true, 1_000_000, null, null, null, null);

    public @Nullable Fluid fluid() { return fluidType == null ? null : fluidType.get(); }
    public @Nullable Holder<Chemical> chemical() { return chemicalType == null ? null : chemicalType.get(); }
    public ItemStack item() { return itemType == null ? ItemStack.EMPTY : itemType.get(); }

    boolean isOn(Direction front, @Nullable Direction side) { return side == face.getDirection(front); }

    private String capacityKey() { return medium == TransmissionType.ENERGY ? "capacity" : key + "_capacity"; }
    public long amount(CompoundTag view) { return view.getLong(key); }
    public long capacity(CompoundTag view) { return view.getLong(capacityKey()); }
    public double outputRate(CompoundTag view) {
        return rateKey == null ? 0 : view.getCompound("flows").getCompound(rateKey).getDouble("average");
    }

    void writeView(CompoundTag view, long amount, long capacity) {
        view.putLong(key, amount);
        view.putLong(capacityKey(), capacity);
    }
}
