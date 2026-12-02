package cn.mcpl.game;

import cn.mcpl.game.LineFlow.Edge;
import java.util.List;
import mekanism.api.RelativeSide;
import mekanism.common.lib.transmitter.TransmissionType;
import mekanism.common.registries.MekanismChemicals;
import mekanism.generators.common.registries.GeneratorsChemicals;
import net.minecraft.world.level.material.Fluids;

final class FusionPort {
    static final LinePort WATER = new LinePort("water", TransmissionType.FLUID, RelativeSide.LEFT, true,
          1_000_000, () -> Fluids.WATER, null, null, null);
    static final LinePort FUEL = new LinePort("fuel", TransmissionType.CHEMICAL, RelativeSide.FRONT, false,
          128_000, null, () -> GeneratorsChemicals.FUSION_FUEL, null, Edge.INFUSION_FUEL.key());
    static final LinePort OXYGEN = new LinePort("oxygen", TransmissionType.CHEMICAL, RelativeSide.BOTTOM, false,
          128_000, null, () -> MekanismChemicals.OXYGEN, null, Edge.SEPARATION_OXYGEN.key());
    static final List<LinePort> ALL = List.of(WATER, FUEL, OXYGEN, LinePort.ENERGY);

    private FusionPort() {}
}
