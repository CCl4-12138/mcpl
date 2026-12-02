package cn.mcpl.game;

import cn.mcpl.game.GraphDefinition.Node;
import cn.mcpl.game.GraphDefinition.Port;
import java.util.Map;
import mekanism.api.recipes.FluidToFluidRecipe;
import mekanism.common.config.MekanismConfig;
import mekanism.common.recipe.MekanismRecipeType;
import mekanism.common.registries.MekanismFluids;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;

public final class GraphRecipes {
    public static final ResourceLocation FILTERED_PUMP = ResourceLocation.fromNamespaceAndPath("mcpl", "pump/heavy_water");

    record Operation(Map<String, Long> inputs, Map<String, Long> outputs, long energyMultiplier) {}

    private GraphRecipes() {}

    static Operation resolve(Level level, Node node) {
        if (node.ports().size() != 2) return null;
        Port input = node.port(GraphDefinition.IN), output = node.port(GraphDefinition.OUT);
        if (input == null || output == null || !input.input() || output.input() || output.discard()) return null;
        ResourceLocation id = ResourceLocation.parse(node.recipe());
        if (node.machine() == GraphDefinition.Machine.PUMP) {
            long amount = MekanismConfig.general.pumpHeavyWaterAmount.get();
            return id.equals(FILTERED_PUMP) && input.material().fluid() == Fluids.WATER
                  && output.material().fluid() == MekanismFluids.HEAVY_WATER.get() && amount > 0 ? pair(1_000, amount) : null;
        }
        var found = level.getRecipeManager().byKey(id).map(holder -> holder.value()).orElse(null);
        if (!(found instanceof FluidToFluidRecipe recipe) || recipe.getType() != MekanismRecipeType.EVAPORATING.get()
              || input.material().fluid() == Fluids.EMPTY || output.material().fluid() == Fluids.EMPTY) return null;
        FluidStack source = new FluidStack(input.material().fluid(), 1);
        long needed = recipe.getInput().getNeededAmount(source);
        if (needed <= 0 || needed > Integer.MAX_VALUE) return null;
        FluidStack result = recipe.getOutput(source.copyWithAmount((int) needed));
        return result.getFluid() == output.material().fluid() && !result.isEmpty() && result.getComponentsPatch().isEmpty()
              ? pair(needed, result.getAmount()) : null;
    }

    private static Operation pair(long input, long output) {
        return new Operation(Map.of(GraphDefinition.IN, input), Map.of(GraphDefinition.OUT, output), 1);
    }
}
