package cn.mcpl.graph;

import static cn.mcpl.graph.GraphRecipeRules.fixedSawOutputs;
import static cn.mcpl.graph.GraphRecipeRules.sawProducts;
import static cn.mcpl.graph.GraphRecipeRules.spent;
import static cn.mcpl.graph.GraphRecipeRules.usesSpentWaste;
import static cn.mcpl.graph.GraphRecipes.FLUID_IN;
import static cn.mcpl.graph.GraphRecipes.SECONDARY;
import static cn.mcpl.graph.GraphRecipes.SECOND_IN;

import cn.mcpl.graph.GraphDefinition.Machine;
import cn.mcpl.graph.GraphDefinition.Port;
import cn.mcpl.graph.GraphDefinition.RotaryMode;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.graph.GraphRecipes.Choice;
import java.util.ArrayList;
import java.util.List;
import mekanism.api.MekanismAPI;
import mekanism.api.chemical.ChemicalStack;
import mekanism.api.recipes.ChemicalChemicalToChemicalRecipe;
import mekanism.api.recipes.ChemicalCrystallizerRecipe;
import mekanism.api.recipes.ChemicalDissolutionRecipe;
import mekanism.api.recipes.ChemicalToChemicalRecipe;
import mekanism.api.recipes.CombinerRecipe;
import mekanism.api.recipes.ElectrolysisRecipe;
import mekanism.api.recipes.FluidChemicalToChemicalRecipe;
import mekanism.api.recipes.FluidToFluidRecipe;
import mekanism.api.recipes.ItemStackChemicalToItemStackRecipe;
import mekanism.api.recipes.ItemStackToChemicalRecipe;
import mekanism.api.recipes.ItemStackToItemStackRecipe;
import mekanism.api.recipes.PressurizedReactionRecipe;
import mekanism.api.recipes.RotaryRecipe;
import mekanism.api.recipes.SawmillRecipe;
import mekanism.common.recipe.IMekanismRecipeTypeProvider;
import mekanism.common.recipe.MekanismRecipeType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.fluids.FluidStack;

/** Adapts the current Mekanism recipe registry to selectable graph ports. */
final class GraphRecipeCatalog {
    static final int MAX_CHOICES = 2_048;

    private GraphRecipeCatalog() {}

    static RecipeHolder<?> holder(Level level, Machine machine, ResourceLocation id) {
        var direct = level.getRecipeManager().byKey(id).orElse(null);
        if (direct != null || machine != Machine.SMELTING) return direct;
        return recipes(level, machine).stream().filter(holder -> holder.id().equals(id)).findFirst().orElse(null);
    }

    static List<? extends RecipeHolder<?>> recipes(Level level, Machine machine) {
        var provider = recipeProvider(machine);
        return provider == null ? List.of() : provider.getRecipes(level);
    }

    static RecipeType<?> recipeType(Machine machine) {
        var provider = recipeProvider(machine);
        return provider == null ? null : provider.getRecipeType();
    }

    static List<Choice> choices(Machine machine, RecipeHolder<?> holder) {
        var choices = new ArrayList<Choice>();
        collectChoices(choices, machine, holder);
        return choices.stream().distinct().toList();
    }

    private static IMekanismRecipeTypeProvider<?, ?, ?> recipeProvider(Machine machine) {
        return switch (machine) {
            case ENRICHING -> MekanismRecipeType.ENRICHING;
            case CRUSHING -> MekanismRecipeType.CRUSHING;
            case REACTING -> MekanismRecipeType.REACTION;
            case EVAPORATING -> MekanismRecipeType.EVAPORATING;
            case SEPARATING -> MekanismRecipeType.SEPARATING;
            case ROTARY -> MekanismRecipeType.ROTARY;
            case ACTIVATING -> MekanismRecipeType.ACTIVATING;
            case OXIDIZING -> MekanismRecipeType.OXIDIZING;
            case DISSOLVING -> MekanismRecipeType.DISSOLUTION;
            case CENTRIFUGING -> MekanismRecipeType.CENTRIFUGING;
            case INFUSING -> MekanismRecipeType.CHEMICAL_INFUSING;
            case PURIFYING -> MekanismRecipeType.PURIFYING;
            case INJECTING -> MekanismRecipeType.INJECTING;
            case COMPRESSING -> MekanismRecipeType.COMPRESSING;
            case METALLURGIC_INFUSING -> MekanismRecipeType.METALLURGIC_INFUSING;
            case COMBINING -> MekanismRecipeType.COMBINING;
            case PIGMENT_EXTRACTING -> MekanismRecipeType.PIGMENT_EXTRACTING;
            case PIGMENT_MIXING -> MekanismRecipeType.PIGMENT_MIXING;
            case PAINTING -> MekanismRecipeType.PAINTING;
            case NUCLEOSYNTHESIZING -> MekanismRecipeType.NUCLEOSYNTHESIZING;
            case SAWING -> MekanismRecipeType.SAWING;
            case WASHING -> MekanismRecipeType.WASHING;
            case CRYSTALLIZING -> MekanismRecipeType.CRYSTALLIZING;
            case SMELTING -> MekanismRecipeType.SMELTING;
            case PUMP -> null;
        };
    }

    private static void collectChoices(List<Choice> choices, Machine machine, RecipeHolder<?> holder) {
        if (holder.value().getType() != recipeType(machine) || usesSpentWaste(holder.value())) return;
        var id = holder.id().toString();
        switch (holder.value()) {
            case PressurizedReactionRecipe recipe -> reactionChoices(choices, machine, id, recipe);
            case SawmillRecipe recipe -> {
                if (!fixedSawOutputs(recipe)) return;
                for (var in : recipe.getInput().getRepresentations()) {
                    if (choices.size() >= MAX_CHOICES) return;
                    if (!recipe.test(in)) continue;
                    var products = sawProducts(recipe, in);
                    var input = port(GraphDefinition.IN, true, in);
                    var main = port(GraphDefinition.OUT, false, products.main());
                    var secondary = port(SECONDARY, false, products.secondary());
                    if (products.main().isEmpty() && !products.secondary().isEmpty()) add(choices, machine, id, input, secondary);
                    else if (products.secondary().isEmpty()) add(choices, machine, id, input, main);
                    else add(choices, machine, id, input, main, secondary);
                }
            }
            case CombinerRecipe recipe -> {
                for (var main : recipe.getMainInput().getRepresentations()) {
                    for (var extra : recipe.getExtraInput().getRepresentations()) {
                        if (choices.size() >= MAX_CHOICES) return;
                        if (recipe.test(main, extra)) add(choices, machine, id,
                              port(GraphDefinition.IN, true, main), port(SECOND_IN, true, extra),
                              port(GraphDefinition.OUT, false, recipe.getOutput(main, extra)));
                    }
                }
            }
            case ItemStackToItemStackRecipe recipe -> {
                for (var in : recipe.getInput().getRepresentations())
                    add(choices, machine, id, port(GraphDefinition.IN, true, in), port(GraphDefinition.OUT, false, recipe.getOutput(in)));
            }
            case ItemStackToChemicalRecipe recipe -> {
                for (var in : recipe.getInput().getRepresentations())
                    add(choices, machine, id, port(GraphDefinition.IN, true, in), port(GraphDefinition.OUT, false, recipe.getOutput(in)));
            }
            case ChemicalDissolutionRecipe recipe -> {
                for (var in : recipe.getItemInput().getRepresentations()) {
                    for (var reagent : recipe.getChemicalInput().getRepresentations()) {
                        if (choices.size() >= MAX_CHOICES) return;
                        add(choices, machine, id, port(GraphDefinition.IN, true, in), port(SECOND_IN, true, reagent),
                              port(GraphDefinition.OUT, false, recipe.getOutput(in, reagent)));
                    }
                }
            }
            case ItemStackChemicalToItemStackRecipe recipe -> {
                for (var in : recipe.getItemInput().getRepresentations()) {
                    for (var reagent : recipe.getChemicalInput().getRepresentations()) {
                        if (choices.size() >= MAX_CHOICES) return;
                        add(choices, machine, id, port(GraphDefinition.IN, true, in), port(SECOND_IN, true, reagent),
                              port(GraphDefinition.OUT, false, recipe.getOutput(in, reagent)));
                    }
                }
            }
            case FluidChemicalToChemicalRecipe recipe -> {
                for (var slurry : recipe.getChemicalInput().getRepresentations()) {
                    for (var water : recipe.getFluidInput().getRepresentations()) {
                        if (choices.size() >= MAX_CHOICES) return;
                        add(choices, machine, id, port(GraphDefinition.IN, true, slurry), port(SECOND_IN, true, water),
                              port(GraphDefinition.OUT, false, recipe.getOutput(water, slurry)));
                    }
                }
            }
            case ChemicalCrystallizerRecipe recipe -> {
                for (var slurry : recipe.getInput().getRepresentations())
                    add(choices, machine, id, port(GraphDefinition.IN, true, slurry), port(GraphDefinition.OUT, false, recipe.getOutput(slurry)));
            }
            case FluidToFluidRecipe recipe -> {
                for (var in : recipe.getInput().getRepresentations())
                    add(choices, machine, id, port(GraphDefinition.IN, true, in), port(GraphDefinition.OUT, false, recipe.getOutput(in)));
            }
            case ElectrolysisRecipe recipe -> {
                for (var in : recipe.getInput().getRepresentations()) {
                    var out = recipe.getOutput(in);
                    add(choices, machine, id, port(GraphDefinition.IN, true, in), port(GraphDefinition.OUT, false, out.left()),
                          port(SECONDARY, false, out.right()));
                }
            }
            case RotaryRecipe recipe -> {
                if (recipe.hasFluidToChemical()) for (var in : recipe.getFluidInput().getRepresentations())
                    add(choices, machine, id, port(RotaryMode.EVAPORATING.input, true, in),
                          port(RotaryMode.EVAPORATING.output, false, recipe.getChemicalOutput(in)));
                if (recipe.hasChemicalToFluid()) for (var in : recipe.getChemicalInput().getRepresentations())
                    add(choices, machine, id, port(RotaryMode.CONDENSING.input, true, in),
                          port(RotaryMode.CONDENSING.output, false, recipe.getFluidOutput(in)));
            }
            case ChemicalToChemicalRecipe recipe -> {
                for (var in : recipe.getInput().getRepresentations())
                    add(choices, machine, id, port(GraphDefinition.IN, true, in), port(GraphDefinition.OUT, false, recipe.getOutput(in)));
            }
            case ChemicalChemicalToChemicalRecipe recipe -> {
                for (var left : recipe.getLeftInput().getRepresentations()) {
                    for (var right : recipe.getRightInput().getRepresentations()) {
                        if (choices.size() >= MAX_CHOICES) break;
                        var output = port(GraphDefinition.OUT, false, recipe.getOutput(left, right));
                        add(choices, machine, id, port(GraphDefinition.IN, true, left), port(SECOND_IN, true, right), output);
                        add(choices, machine, id, port(GraphDefinition.IN, true, right), port(SECOND_IN, true, left), output);
                    }
                    if (choices.size() >= MAX_CHOICES) break;
                }
            }
            default -> {}
        }
    }

    private static void reactionChoices(List<Choice> choices, Machine machine, String id, PressurizedReactionRecipe recipe) {
        for (var solid : recipe.getInputSolid().getRepresentations()) {
            for (var liquid : recipe.getInputFluid().getRepresentations()) {
                for (var gas : recipe.getInputChemical().getRepresentations()) {
                    if (choices.size() >= MAX_CHOICES) return;
                    if (!recipe.test(solid, liquid, gas)) continue;
                    var result = recipe.getOutput(solid, liquid, gas);
                    var itemIn = port(GraphDefinition.IN, true, solid);
                    var fluidIn = port(FLUID_IN, true, liquid);
                    var chemicalIn = port(SECOND_IN, true, gas);
                    if (result.item().isEmpty()) add(choices, machine, id, itemIn, fluidIn, chemicalIn, port(SECONDARY, false, result.chemical()));
                    else if (result.chemical().isEmpty()) add(choices, machine, id, itemIn, fluidIn, chemicalIn, port(GraphDefinition.OUT, false, result.item()));
                    else add(choices, machine, id, itemIn, fluidIn, chemicalIn,
                          port(GraphDefinition.OUT, false, result.item()), port(SECONDARY, false, result.chemical()));
                }
            }
        }
    }

    private static Port port(String key, boolean input, ItemStack stack) {
        return stack.isEmpty() || !stack.getComponentsPatch().isEmpty() ? null : new Port(key, input,
              new GraphMaterial(Medium.ITEM, BuiltInRegistries.ITEM.getKey(stack.getItem())));
    }

    private static void add(List<Choice> choices, Machine machine, String id, Port... ports) {
        if (choices.size() < MAX_CHOICES && java.util.Arrays.stream(ports).noneMatch(java.util.Objects::isNull))
            choices.add(new Choice(machine, id, List.of(ports)));
    }

    static Port port(String key, boolean input, FluidStack stack) {
        return stack.isEmpty() || !stack.getComponentsPatch().isEmpty() ? null : new Port(key, input,
              new GraphMaterial(Medium.FLUID, BuiltInRegistries.FLUID.getKey(stack.getFluid())));
    }

    private static Port port(String key, boolean input, ChemicalStack stack) {
        return stack.isEmpty() || spent(stack) ? null : new Port(key, input,
              new GraphMaterial(Medium.CHEMICAL, MekanismAPI.CHEMICAL_REGISTRY.getKey(stack.getChemical())));
    }
}
