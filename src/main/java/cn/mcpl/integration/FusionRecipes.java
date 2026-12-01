package cn.mcpl.integration;

import java.util.Objects;
import mekanism.api.chemical.Chemical;
import mekanism.api.chemical.ChemicalStack;
import mekanism.api.recipes.ChemicalChemicalToChemicalRecipe;
import mekanism.api.recipes.ChemicalToChemicalRecipe;
import mekanism.api.recipes.ElectrolysisRecipe;
import mekanism.api.recipes.FluidToFluidRecipe;
import mekanism.api.recipes.RotaryRecipe;
import mekanism.api.recipes.ingredients.ChemicalStackIngredient;
import mekanism.api.recipes.ingredients.FluidStackIngredient;
import mekanism.common.registries.MekanismChemicals;
import mekanism.common.registries.MekanismFluids;
import mekanism.generators.common.registries.GeneratorsChemicals;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;

/** Resolve only recipes with the fixed material roles of this preset. */
public final class FusionRecipes {
    private static final ResourceLocation SEPARATE = id("mekanismgenerators", "separator/heavy_water");
    private static final ResourceLocation ROTATE = id("mekanism", "rotary/lithium");
    private static final ResourceLocation ACTIVATE = id("mekanismgenerators", "activating/tritium");
    private static final ResourceLocation INFUSE = id("mekanismgenerators", "chemical_infusing/fusion_fuel");
    private static final ResourceLocation BRINE = id("mekanism", "evaporating/brine");
    private static final ResourceLocation LITHIUM = id("mekanism", "evaporating/lithium");

    public record Pair(long input, long output) {}
    public record Separation(long input, long deuterium, long oxygen, long multiplier) {}
    public record Infusion(long deuterium, long tritium, long output) {}
    public record Catalog(Separation separation, Pair rotary, Pair activation, Infusion infusion, Pair brine, Pair lithium) {}

    private record Recipes(Recipe<?> separate, Recipe<?> rotary, Recipe<?> activate, Recipe<?> infuse,
                           Recipe<?> brine, Recipe<?> lithium) {}
    private Recipes last;
    private Catalog resolved;

    public Catalog resolve(RecipeManager manager) {
        Recipes source = new Recipes(get(manager, SEPARATE), get(manager, ROTATE), get(manager, ACTIVATE),
              get(manager, INFUSE), get(manager, BRINE), get(manager, LITHIUM));
        if (!source.equals(last)) {
            resolved = new Catalog(separate(source.separate()), rotate(source.rotary()), activate(source.activate()),
                  infuse(source.infuse()), evaporate(source.brine(), Fluids.WATER, MekanismFluids.BRINE.get()),
                  evaporate(source.lithium(), MekanismFluids.BRINE.get(), MekanismFluids.LITHIUM.get()));
            last = source;
        }
        return Objects.requireNonNull(resolved);
    }

    private static Recipe<?> get(RecipeManager manager, ResourceLocation id) {
        return manager.byKey(id).map(holder -> holder.value()).orElse(null);
    }

    private static Separation separate(Recipe<?> raw) {
        if (!(raw instanceof ElectrolysisRecipe recipe)) return null;
        FluidStack input = fluid(recipe.getInput(), MekanismFluids.HEAVY_WATER.get());
        if (input.isEmpty()) return null;
        var output = recipe.getOutput(input);
        if (output.left().is(GeneratorsChemicals.DEUTERIUM) && output.right().is(MekanismChemicals.OXYGEN)) {
            return new Separation(input.getAmount(), output.left().getAmount(), output.right().getAmount(), recipe.getEnergyMultiplier());
        }
        return null;
    }

    private static Pair rotate(Recipe<?> raw) {
        if (!(raw instanceof RotaryRecipe recipe) || !recipe.hasFluidToChemical()) return null;
        FluidStack input = fluid(recipe.getFluidInput(), MekanismFluids.LITHIUM.get());
        if (input.isEmpty()) return null;
        ChemicalStack output = recipe.getChemicalOutput(input);
        return output.is(MekanismChemicals.LITHIUM) ? new Pair(input.getAmount(), output.getAmount()) : null;
    }

    private static Pair activate(Recipe<?> raw) {
        if (!(raw instanceof ChemicalToChemicalRecipe recipe)) return null;
        ChemicalStack input = chemical(recipe.getInput(), MekanismChemicals.LITHIUM);
        if (input.isEmpty()) return null;
        ChemicalStack output = recipe.getOutput(input);
        return output.is(GeneratorsChemicals.TRITIUM) ? new Pair(input.getAmount(), output.getAmount()) : null;
    }

    private static Infusion infuse(Recipe<?> raw) {
        if (!(raw instanceof ChemicalChemicalToChemicalRecipe recipe)) return null;
        ChemicalStack left = chemical(recipe.getLeftInput(), GeneratorsChemicals.DEUTERIUM);
        ChemicalStack right = chemical(recipe.getRightInput(), GeneratorsChemicals.TRITIUM);
        boolean swapped = left.isEmpty() || right.isEmpty();
        if (swapped) {
            left = chemical(recipe.getLeftInput(), GeneratorsChemicals.TRITIUM);
            right = chemical(recipe.getRightInput(), GeneratorsChemicals.DEUTERIUM);
        }
        if (left.isEmpty() || right.isEmpty()) return null;
        ChemicalStack output = recipe.getOutput(left, right);
        if (!output.is(GeneratorsChemicals.FUSION_FUEL)) return null;
        return new Infusion(swapped ? right.getAmount() : left.getAmount(), swapped ? left.getAmount() : right.getAmount(), output.getAmount());
    }

    private static Pair evaporate(Recipe<?> raw, Fluid source, Fluid destination) {
        if (!(raw instanceof FluidToFluidRecipe recipe)) return null;
        FluidStack input = fluid(recipe.getInput(), source);
        if (input.isEmpty()) return null;
        FluidStack output = recipe.getOutput(input);
        return output.getFluid() == destination && output.getComponentsPatch().isEmpty()
              ? new Pair(input.getAmount(), output.getAmount()) : null;
    }

    private static FluidStack fluid(FluidStackIngredient ingredient, Fluid type) {
        long needed = ingredient.getNeededAmount(new FluidStack(type, 1));
        return needed > 0 && needed <= Integer.MAX_VALUE ? new FluidStack(type, (int) needed) : FluidStack.EMPTY;
    }

    private static ChemicalStack chemical(ChemicalStackIngredient ingredient, Holder<Chemical> type) {
        long needed = ingredient.getNeededAmount(new ChemicalStack(type, 1));
        return needed > 0 ? new ChemicalStack(type, needed) : ChemicalStack.EMPTY;
    }

    private static ResourceLocation id(String namespace, String path) {
        return ResourceLocation.fromNamespaceAndPath(namespace, path);
    }
}
