package cn.mcpl.game;

import cn.mcpl.game.LineFlow.Edge;
import java.util.List;
import java.util.function.Supplier;
import mekanism.api.RelativeSide;
import mekanism.api.chemical.Chemical;
import mekanism.common.lib.transmitter.TransmissionType;
import mekanism.common.registries.MekanismChemicals;
import mekanism.generators.common.registries.GeneratorsChemicals;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import org.jetbrains.annotations.Nullable;

public enum FusionPort {
    WATER("water", TransmissionType.FLUID, RelativeSide.LEFT, true, 1_000_000, () -> Fluids.WATER, null),
    FUEL("fuel", TransmissionType.CHEMICAL, RelativeSide.FRONT, false, 128_000, null, () -> GeneratorsChemicals.FUSION_FUEL),
    OXYGEN("oxygen", TransmissionType.CHEMICAL, RelativeSide.BOTTOM, false, 128_000, null, () -> MekanismChemicals.OXYGEN),
    ENERGY("energy", TransmissionType.ENERGY, RelativeSide.BACK, true, 1_000_000, null, null);

    static final List<FusionPort> ALL = List.of(values());
    static final List<FusionPort> MATERIALS = ALL.stream().filter(port -> port.medium() != TransmissionType.ENERGY).toList();

    public static List<FusionPort> materialPorts() { return MATERIALS; }

    private final String key;
    private final TransmissionType medium;
    private final RelativeSide face;
    private final boolean input;
    private final long capacity;
    private final Supplier<Fluid> fluid;
    private final Supplier<Holder<Chemical>> chemical;

    FusionPort(String key, TransmissionType medium, RelativeSide face, boolean input, long capacity,
          @Nullable Supplier<Fluid> fluid, @Nullable Supplier<Holder<Chemical>> chemical) {
        this.key = key;
        this.medium = medium;
        this.face = face;
        this.input = input;
        this.capacity = capacity;
        this.fluid = fluid;
        this.chemical = chemical;
    }

    public String key() { return key; }
    public TransmissionType medium() { return medium; }
    public RelativeSide face() { return face; }
    public boolean input() { return input; }
    long initialCapacity() { return capacity; }
    public @Nullable Fluid fluid() { return fluid == null ? null : fluid.get(); }
    public @Nullable Holder<Chemical> chemical() { return chemical == null ? null : chemical.get(); }

    boolean isOn(Direction front, @Nullable Direction side) { return side == face.getDirection(front); }

    static @Nullable FusionPort forSide(TransmissionType type, Direction front, @Nullable Direction side) {
        for (FusionPort port : ALL) {
            if (port.medium == type && port.isOn(front, side)) return port;
        }
        return null;
    }

    public static @Nullable FusionPort forFace(RelativeSide face) {
        for (FusionPort port : ALL) {
            if (port.face == face) return port;
        }
        return null;
    }

    private String capacityKey() { return this == ENERGY ? "capacity" : key + "_capacity"; }
    public long amount(CompoundTag view) { return view.getLong(key); }
    public long capacity(CompoundTag view) { return view.getLong(capacityKey()); }

    public double outputRate(CompoundTag view) {
        var flows = view.getCompound("flows");
        return switch (this) {
            case FUEL -> flows.getCompound(Edge.INFUSION_FUEL.key()).getDouble("average");
            case OXYGEN -> flows.getCompound(Edge.SEPARATION_OXYGEN.key()).getDouble("average");
            default -> 0;
        };
    }

    void writeView(LineBlockEntity line, CompoundTag view) {
        view.putLong(key, this == ENERGY ? line.battery.stored() : line.tank(this).amount());
        view.putLong(capacityKey(), this == ENERGY ? line.battery.capacity() : line.tank(this).capacity());
    }
}
