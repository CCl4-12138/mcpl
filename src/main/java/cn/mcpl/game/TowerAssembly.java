package cn.mcpl.game;

import java.util.List;
import mekanism.common.registries.MekanismBlocks;
import mekanism.common.registries.MekanismFluids;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;

public final class TowerAssembly {
    public static final int MIN_HEIGHT = 3;
    public static final int MAX_HEIGHT = 18;
    public static final int MAX_PER_STAGE = 16;
    public static final int MAX_POWER = 250_000;

    private TowerAssembly() {}

    public record Part(Item item, int count) {}

    public static List<Part> parts(int height, int count) {
        return List.of(new Part(MekanismBlocks.THERMAL_EVAPORATION_BLOCK.asItem(), (12 * height - 3) * count),
              new Part(MekanismBlocks.THERMAL_EVAPORATION_CONTROLLER.asItem(), count),
              new Part(MekanismBlocks.THERMAL_EVAPORATION_VALVE.asItem(), 2 * count));
    }

    public static Fluid fluid(int stage, boolean input) {
        if (stage == 0 && input) return Fluids.WATER;
        return stage == 1 && !input ? MekanismFluids.LITHIUM.get() : MekanismFluids.BRINE.get();
    }
}
