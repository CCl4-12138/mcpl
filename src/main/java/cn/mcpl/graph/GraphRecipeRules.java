package cn.mcpl.graph;

import mekanism.api.chemical.ChemicalStack;
import mekanism.api.recipes.ChemicalChemicalToChemicalRecipe;
import mekanism.api.recipes.ChemicalCrystallizerRecipe;
import mekanism.api.recipes.ChemicalDissolutionRecipe;
import mekanism.api.recipes.ChemicalToChemicalRecipe;
import mekanism.api.recipes.ElectrolysisRecipe;
import mekanism.api.recipes.FluidChemicalToChemicalRecipe;
import mekanism.api.recipes.ItemStackChemicalToItemStackRecipe;
import mekanism.api.recipes.ItemStackToChemicalRecipe;
import mekanism.api.recipes.PressurizedReactionRecipe;
import mekanism.api.recipes.RotaryRecipe;
import mekanism.api.recipes.SawmillRecipe;
import mekanism.api.recipes.basic.BasicSawmillRecipe;
import mekanism.common.registries.MekanismChemicals;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;

/** Shared recipe filters used by both recipe selection and processing. */
final class GraphRecipeRules {
    private GraphRecipeRules() {}

    record SawProducts(ItemStack main, ItemStack secondary) {}

    static boolean fixedSawOutputs(SawmillRecipe recipe) {
        double chance = recipe.getSecondaryChance();
        return chance == 0 || chance == 1;
    }

    static SawProducts sawProducts(SawmillRecipe recipe, ItemStack input) {
        if (recipe instanceof BasicSawmillRecipe basic) {
            return new SawProducts(basic.getMainOutputRaw().orElse(ItemStack.EMPTY),
                  basic.getSecondaryChance() > 0 ? basic.getSecondaryOutputRaw().orElse(ItemStack.EMPTY) : ItemStack.EMPTY);
        }
        var output = recipe.getOutput(input);
        return new SawProducts(output.getMainOutput(), output.getMaxSecondaryOutput());
    }

    static boolean spent(ChemicalStack stack) { return !stack.isEmpty() && stack.is(MekanismChemicals.SPENT_NUCLEAR_WASTE); }

    static boolean usesSpentWaste(Recipe<?> recipe) {
        var prototype = new ChemicalStack(MekanismChemicals.SPENT_NUCLEAR_WASTE, 1);
        return switch (recipe) {
            case ElectrolysisRecipe separating -> separating.getOutputDefinition().stream().anyMatch(output -> spent(output.left()) || spent(output.right()));
            case RotaryRecipe rotary -> rotary.hasChemicalToFluid() && rotary.getChemicalInput().testType(prototype)
                  || rotary.hasFluidToChemical() && rotary.getChemicalOutputDefinition().stream().anyMatch(GraphRecipeRules::spent);
            case ChemicalToChemicalRecipe activating -> activating.getInput().testType(prototype)
                  || activating.getOutputDefinition().stream().anyMatch(GraphRecipeRules::spent);
            case ItemStackToChemicalRecipe oxidizing -> oxidizing.getOutputDefinition().stream().anyMatch(GraphRecipeRules::spent);
            case ChemicalDissolutionRecipe dissolving -> dissolving.getChemicalInput().testType(prototype)
                  || dissolving.getOutputDefinition().stream().anyMatch(GraphRecipeRules::spent);
            case ItemStackChemicalToItemStackRecipe processing -> processing.getChemicalInput().testType(prototype);
            case FluidChemicalToChemicalRecipe washing -> washing.getChemicalInput().testType(prototype)
                  || washing.getOutputDefinition().stream().anyMatch(GraphRecipeRules::spent);
            case ChemicalCrystallizerRecipe crystallizing -> crystallizing.getInput().testType(prototype);
            case PressurizedReactionRecipe reaction -> reaction.getInputChemical().testType(prototype)
                  || reaction.getOutputDefinition().stream().anyMatch(output -> spent(output.chemical()));
            case ChemicalChemicalToChemicalRecipe infusing -> infusing.getLeftInput().testType(prototype)
                  || infusing.getRightInput().testType(prototype) || infusing.getOutputDefinition().stream().anyMatch(GraphRecipeRules::spent);
            default -> false;
        };
    }
}
