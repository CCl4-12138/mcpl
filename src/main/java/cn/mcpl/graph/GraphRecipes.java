package cn.mcpl.graph;

import cn.mcpl.core.DeviceIdentity;
import static cn.mcpl.graph.GraphRecipeCatalog.MAX_CHOICES;
import static cn.mcpl.graph.GraphRecipeRules.fixedSawOutputs;
import static cn.mcpl.graph.GraphRecipeRules.sawProducts;
import static cn.mcpl.graph.GraphRecipeRules.spent;
import static cn.mcpl.graph.GraphRecipeRules.usesSpentWaste;

import cn.mcpl.core.DeviceGroup;
import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.graph.GraphDefinition.Machine;
import cn.mcpl.graph.GraphDefinition.Node;
import cn.mcpl.graph.GraphDefinition.Port;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.integration.mekanism.MekDevices;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
import mekanism.api.recipes.NucleosynthesizingRecipe;
import mekanism.api.recipes.PressurizedReactionRecipe;
import mekanism.api.recipes.RotaryRecipe;
import mekanism.api.recipes.SawmillRecipe;
import mekanism.api.recipes.ingredients.ChemicalStackIngredient;
import mekanism.api.recipes.ingredients.FluidStackIngredient;
import mekanism.api.recipes.ingredients.ItemStackIngredient;
import mekanism.common.recipe.MekanismRecipeType;
import mekanism.common.registries.MekanismFluids;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;

/** 将节点选择的配方解析为实际加工参数，并提供选方与配方查询入口。 */
public final class GraphRecipes {
    public static final ResourceLocation FILTERED_PUMP = ResourceLocation.fromNamespaceAndPath("mcpl", "pump/heavy_water");
    public static final ResourceLocation MEMBRANE_PUMP = ResourceLocation.fromNamespaceAndPath("mcpl", "pump/ionic_membrane");
    public static final ResourceLocation URANIUM_MEMBRANE_PUMP = ResourceLocation.fromNamespaceAndPath("mcpl", "pump/ionic_membrane_uranium");
    private static final List<MembraneConversion> MEMBRANE_CONVERSIONS = List.of(
          new MembraneConversion(MEMBRANE_PUMP, "mekanism_extras:naquadah_hexafluoride", "mekanism_extras:rich_naquadah_fuel"),
          new MembraneConversion(URANIUM_MEMBRANE_PUMP, "mekanism:uranium_hexafluoride", "mekanism_extras:rich_uranium_fuel"));
    public static final String SECONDARY = "secondary";
    public static final String SECOND_IN = "second_input";
    public static final String FLUID_IN = "fluid_input";

    /** 表示某个配方的一组具体输入、输出端口，供编辑和自动推断选择。 */
    public record Choice(Machine machine, String id, List<Port> ports) {}

    /** 描述先进电动泵安装离子膜后可用的一种燃料转换。 */
    private record MembraneConversion(String id, GraphMaterial input, GraphMaterial output) {
        MembraneConversion(ResourceLocation id, String input, String output) {
            this(id.toString(), new GraphMaterial(Medium.FLUID, ResourceLocation.parse(input)),
                  new GraphMaterial(Medium.FLUID, ResourceLocation.parse(output)));
        }

        boolean available() {
            return MekDevices.Type.PUMP.available(DeviceIdentity.ADVANCED_PUMP)
                  && BuiltInRegistries.FLUID.containsKey(input.id()) && BuiltInRegistries.FLUID.containsKey(output.id());
        }

        Choice choice() {
            return new Choice(Machine.PUMP, id, List.of(new Port(GraphDefinition.IN, true, input), new Port(GraphDefinition.OUT, false, output)));
        }
    }

    /** 描述一次加工的各端口用量、能耗参数和加工周期。 */
    public record Operation(Map<String, Long> inputs, Map<String, Long> outputs, long energyMultiplier,
                     boolean perTickChemical, int duration, long extraEnergy) {
        Operation(Map<String, Long> inputs, Map<String, Long> outputs, long energyMultiplier) {
            this(inputs, outputs, energyMultiplier, false, 0, 0);
        }
    }

    private GraphRecipes() {}

    public static Node executionNode(Level level, Node node) {
        if (node.kind() != GraphDefinition.Kind.MACHINE || node.waitingForMaterial()) return node;
        if (!node.recipe().isEmpty() && operationIdentity(level, node) != null) return node;
        if (node.recipe().isEmpty()) {
            Node selected = null;
            Object operation = null;
            for (var choice : matching(level, node)) {
                var candidate = node.withRecipe(choice.id());
                var next = operationIdentity(level, candidate);
                if (next == null) continue;
                if (operation != null && !operation.equals(next)) throw new GraphDraft.Problem("mcpl.graph.draft_ambiguous_recipe", node.id());
                if (selected == null) {
                    selected = candidate;
                    operation = next;
                }
            }
            if (selected != null) return selected;
        }
        throw new IllegalArgumentException("Unavailable recipe or port layout for node " + node.id());
    }

    private static List<Choice> matching(Level level, Node node) {
        Machine machine = node.machine();
        var holders = node.recipe().isEmpty() ? GraphRecipeCatalog.recipes(level, machine) : java.util.Optional.ofNullable(holder(level, machine,
              ResourceLocation.parse(node.recipe()))).stream().toList();
        var candidates = machine == Machine.PUMP ? choices(level, machine).stream()
              : holders.stream().flatMap(holder -> choices(machine, holder).stream());
        long activePorts = node.ports().stream().filter(port -> node.portEnabled(port.id())).count();
        return candidates.filter(choice -> choice.ports().size() == activePorts && choice.ports().stream().allMatch(port -> {
            var original = node.port(port.id());
            return node.portEnabled(port.id()) && original != null && port.input() == original.input() && port.material().equals(original.material());
        })).sorted(java.util.Comparator.comparing(Choice::id)).distinct().limit(MAX_CHOICES).toList();
    }

    public static RecipeHolder<?> holder(Level level, Machine machine, ResourceLocation id) {
        return GraphRecipeCatalog.holder(level, machine, id);
    }

    /** 记录单输入物品配方一次加工的消耗和产出数量。 */
    private record ItemOperation(long consumed, int produced) {}

    public static Operation storageOperation(Level level, Node node) {
        if (!node.machine().itemProcessor()) return resolve(level, node);
        return operationIdentity(level, node) instanceof ItemOperation item ? pair(item.consumed(), item.produced()) : null;
    }

    public static Object operationIdentity(Level level, Node node) {
        if (!node.machine().itemProcessor()) return resolve(level, node);
        var holder = holder(level, node.machine(), ResourceLocation.parse(node.recipe()));
        if (holder == null || !(holder.value() instanceof ItemStackToItemStackRecipe recipe)
              || recipe.getType() != recipeType(node.machine())) return null;
        var input = node.inputItem();
        long count = recipe.getInput().getNeededAmount(input);
        if (count <= 0 || count > input.getMaxStackSize()) return null;
        var output = recipe.getOutput(input.copyWithCount((int) count));
        return output.isEmpty() || !ItemStack.isSameItemSameComponents(output, node.outputItem()) ? null
              : new ItemOperation(count, output.getCount());
    }

    public static Operation resolve(Level level, Node node) {
        if (node.recipe().isEmpty()) return null;
        if (node.machine() == Machine.PUMP) return resolvePump(node);
        if (node.machine() == Machine.REACTING) {
            var found = level.getRecipeManager().byKey(ResourceLocation.parse(node.recipe())).map(RecipeHolder::value).orElse(null);
            return found instanceof PressurizedReactionRecipe recipe && !usesSpentWaste(recipe) ? react(node, recipe) : null;
        }
        if (node.machine() == Machine.SAWING) {
            var found = level.getRecipeManager().byKey(ResourceLocation.parse(node.recipe())).map(RecipeHolder::value).orElse(null);
            return found instanceof SawmillRecipe recipe ? saw(node, recipe) : null;
        }
        Port input = node.port(node.processingInput()), output = node.port(node.processingOutput());
        if (input == null || output == null || !input.input() || output.input()
              || output.discard() && node.machine() != Machine.SEPARATING) return null;
        ResourceLocation id = ResourceLocation.parse(node.recipe());
        var found = level.getRecipeManager().byKey(id).map(RecipeHolder::value).orElse(null);
        if (found == null || usesSpentWaste(found)) return null;
        return switch (node.machine()) {
            case EVAPORATING -> node.ports().size() == 2 && found instanceof FluidToFluidRecipe recipe
                  && recipe.getType() == MekanismRecipeType.EVAPORATING.get() ? evaporate(input, output, recipe) : null;
            case SEPARATING -> found instanceof ElectrolysisRecipe recipe && recipe.getType() == MekanismRecipeType.SEPARATING.get()
                  ? separate(node, input, output, recipe) : null;
            case ROTARY -> found instanceof RotaryRecipe recipe
                  && recipe.getType() == MekanismRecipeType.ROTARY.get() ? rotate(input, output, recipe) : null;
            case ACTIVATING -> node.ports().size() == 2 && found instanceof ChemicalToChemicalRecipe recipe
                  && recipe.getType() == MekanismRecipeType.ACTIVATING.get() ? chemicalToChemical(input, output, recipe) : null;
            case CENTRIFUGING -> node.ports().size() == 2 && found instanceof ChemicalToChemicalRecipe recipe
                  && recipe.getType() == MekanismRecipeType.CENTRIFUGING.get() ? chemicalToChemical(input, output, recipe) : null;
            case OXIDIZING, PIGMENT_EXTRACTING -> node.ports().size() == 2 && found instanceof ItemStackToChemicalRecipe recipe
                  && recipe.getType() == recipeType(node.machine()) ? itemToChemical(input, output, recipe) : null;
            case DISSOLVING -> found instanceof ChemicalDissolutionRecipe recipe ? dissolve(node, input, output, recipe) : null;
            case INFUSING, PIGMENT_MIXING -> found instanceof ChemicalChemicalToChemicalRecipe recipe && recipe.getType() == recipeType(node.machine())
                  ? mix(node, input, output, recipe) : null;
            case PURIFYING, INJECTING, COMPRESSING, METALLURGIC_INFUSING, PAINTING, NUCLEOSYNTHESIZING
                  -> found instanceof ItemStackChemicalToItemStackRecipe recipe &&
                  recipe.getType() == recipeType(node.machine())
                  ? itemChemical(node, input, output, recipe) : null;
            case COMBINING -> found instanceof CombinerRecipe recipe ? combine(node, input, output, recipe) : null;
            case WASHING -> found instanceof FluidChemicalToChemicalRecipe recipe && recipe.getType() == MekanismRecipeType.WASHING.get()
                  ? wash(node, input, output, recipe) : null;
            case CRYSTALLIZING -> found instanceof ChemicalCrystallizerRecipe recipe ? crystallize(input, output, recipe) : null;
            default -> null;
        };
    }

    private static Operation evaporate(Port input, Port output, FluidToFluidRecipe recipe) {
        FluidStack source = fluid(input.material(), recipe.getInput());
        if (source.isEmpty()) return null;
        FluidStack result = recipe.getOutput(source);
        return matches(output, result) ? pair(input, output, source.getAmount(), result.getAmount()) : null;
    }

    private static Operation separate(Node node, Port input, Port output, ElectrolysisRecipe recipe) {
        var second = node.port(SECONDARY);
        if (node.ports().size() != 3 || second == null || second.input() || output.discard() && second.discard()) return null;
        FluidStack source = fluid(input.material(), recipe.getInput());
        if (source.isEmpty()) return null;
        var result = recipe.getOutput(source);
        return matches(output, result.left()) && matches(second, result.right()) && recipe.getEnergyMultiplier() > 0
              ? new Operation(Map.of(GraphDefinition.IN, (long) source.getAmount()),
                    Map.of(GraphDefinition.OUT, result.left().getAmount(), SECONDARY, result.right().getAmount()), recipe.getEnergyMultiplier()) : null;
    }

    private static Operation rotate(Port input, Port output, RotaryRecipe recipe) {
        if (input.material().medium() == Medium.CHEMICAL && recipe.hasChemicalToFluid()) {
            ChemicalStack source = chemical(input.material(), recipe.getChemicalInput());
            if (source.isEmpty()) return null;
            FluidStack result = recipe.getFluidOutput(source);
            return matches(output, result) ? pair(input, output, source.getAmount(), result.getAmount()) : null;
        }
        if (input.material().medium() == Medium.FLUID && recipe.hasFluidToChemical()) {
            FluidStack source = fluid(input.material(), recipe.getFluidInput());
            if (source.isEmpty()) return null;
            ChemicalStack result = recipe.getChemicalOutput(source);
            return matches(output, result) ? pair(input, output, source.getAmount(), result.getAmount()) : null;
        }
        return null;
    }

    private static Operation chemicalToChemical(Port input, Port output, ChemicalToChemicalRecipe recipe) {
        ChemicalStack source = chemical(input.material(), recipe.getInput());
        if (source.isEmpty()) return null;
        ChemicalStack result = recipe.getOutput(source);
        return matches(output, result) ? pair(input, output, source.getAmount(), result.getAmount()) : null;
    }

    private static Operation itemToChemical(Port input, Port output, ItemStackToChemicalRecipe recipe) {
        ItemStack source = item(input.material(), recipe.getInput());
        if (source.isEmpty()) return null;
        ChemicalStack result = recipe.getOutput(source);
        return matches(output, result) ? pair(source.getCount(), result.getAmount()) : null;
    }

    private static Operation dissolve(Node node, Port input, Port output, ChemicalDissolutionRecipe recipe) {
        Port second = node.port(SECOND_IN);
        if (node.ports().size() != 3 || second == null || !second.input()) return null;
        ItemStack solid = item(input.material(), recipe.getItemInput());
        ChemicalStack reagent = chemical(second.material(), recipe.getChemicalInput());
        if (solid.isEmpty() || reagent.isEmpty()) return null;
        ChemicalStack result = recipe.getOutput(solid, reagent);
        return matches(output, result) ? new Operation(Map.of(GraphDefinition.IN, (long) solid.getCount(), SECOND_IN, reagent.getAmount()),
              Map.of(GraphDefinition.OUT, result.getAmount()), 1, recipe.perTickUsage(), 0, 0) : null;
    }

    private static Operation itemChemical(Node node, Port input, Port output, ItemStackChemicalToItemStackRecipe recipe) {
        var second = node.port(SECOND_IN);
        if (second == null) return null;
        var solid = item(input.material(), recipe.getItemInput());
        var reagent = chemical(second.material(), recipe.getChemicalInput());
        if (solid.isEmpty() || reagent.isEmpty()) return null;
        var result = recipe.getOutput(solid, reagent);
        if (!matches(output, result)) return null;
        int duration = 0;
        if (recipe instanceof NucleosynthesizingRecipe synthesis) {
            duration = synthesis.getDuration();
            if (duration <= 0) return null;
        }
        return new Operation(Map.of(input.id(), (long) solid.getCount(), second.id(), reagent.getAmount()),
              Map.of(output.id(), (long) result.getCount()), 1, recipe.perTickUsage(), duration, 0);
    }

    private static Operation saw(Node node, SawmillRecipe recipe) {
        var source = item(node.port(GraphDefinition.IN).material(), recipe.getInput());
        if (source.isEmpty() || !recipe.test(source) || !fixedSawOutputs(recipe)) return null;
        var products = sawProducts(recipe, source);
        var main = node.port(GraphDefinition.OUT);
        var secondary = node.port(SECONDARY);
        if (!matchesSawOutput(main, products.main()) || !matchesSawOutput(secondary, products.secondary())
              || main == null && secondary == null || secondary != null && recipe.getSecondaryChance() == 0) return null;
        var outputs = new java.util.HashMap<String, Long>();
        if (main != null) outputs.put(main.id(), (long) products.main().getCount());
        if (secondary != null) outputs.put(secondary.id(), (long) products.secondary().getCount());
        return new Operation(Map.of(GraphDefinition.IN, (long) source.getCount()), Map.copyOf(outputs), 1);
    }

    private static boolean matchesSawOutput(Port port, ItemStack stack) {
        return stack.isEmpty() ? port == null : port != null && matches(port, stack);
    }

    private static Operation combine(Node node, Port input, Port output, CombinerRecipe recipe) {
        var extra = node.port(SECOND_IN);
        if (extra == null) return null;
        var mainStack = item(input.material(), recipe.getMainInput());
        var extraStack = item(extra.material(), recipe.getExtraInput());
        if (mainStack.isEmpty() || extraStack.isEmpty() || !recipe.test(mainStack, extraStack)) return null;
        var result = recipe.getOutput(mainStack, extraStack);
        return matches(output, result) ? new Operation(Map.of(input.id(), (long) mainStack.getCount(), extra.id(), (long) extraStack.getCount()),
              Map.of(output.id(), (long) result.getCount()), 1) : null;
    }

    private static Operation wash(Node node, Port input, Port output, FluidChemicalToChemicalRecipe recipe) {
        var second = node.port(SECOND_IN);
        if (second == null) return null;
        var slurry = chemical(input.material(), recipe.getChemicalInput());
        var water = fluid(second.material(), recipe.getFluidInput());
        if (slurry.isEmpty() || water.isEmpty()) return null;
        var result = recipe.getOutput(water, slurry);
        return matches(output, result) ? new Operation(Map.of(GraphDefinition.IN, slurry.getAmount(), SECOND_IN, (long) water.getAmount()),
              Map.of(GraphDefinition.OUT, result.getAmount()), 1) : null;
    }

    private static Operation crystallize(Port input, Port output, ChemicalCrystallizerRecipe recipe) {
        var slurry = chemical(input.material(), recipe.getInput());
        if (slurry.isEmpty()) return null;
        var result = recipe.getOutput(slurry);
        return matches(output, result) ? pair(slurry.getAmount(), result.getCount()) : null;
    }

    private static boolean matches(Port port, ItemStack result) {
        return !result.isEmpty() && ItemStack.isSameItemSameComponents(result, port.material().item());
    }

    private static Operation react(Node node, PressurizedReactionRecipe recipe) {
        Port solidPort = node.port(GraphDefinition.IN), fluidPort = node.port(FLUID_IN), chemicalPort = node.port(SECOND_IN);
        if (solidPort == null || fluidPort == null || chemicalPort == null || recipe.getDuration() <= 0 || recipe.getEnergyRequired() < 0) return null;
        var solid = item(solidPort.material(), recipe.getInputSolid());
        var liquid = fluid(fluidPort.material(), recipe.getInputFluid());
        var gas = chemical(chemicalPort.material(), recipe.getInputChemical());
        if (solid.isEmpty() || liquid.isEmpty() || gas.isEmpty() || !recipe.test(solid, liquid, gas)) return null;
        var result = recipe.getOutput(solid, liquid, gas);
        Port itemOut = node.port(GraphDefinition.OUT), gasOut = node.port(SECONDARY);
        if (result.item().isEmpty() ? itemOut != null : itemOut == null || !ItemStack.isSameItemSameComponents(result.item(), itemOut.material().item())) return null;
        if (result.chemical().isEmpty() ? gasOut != null : gasOut == null || !matches(gasOut, result.chemical())) return null;
        var outputs = new java.util.HashMap<String, Long>();
        if (itemOut != null) outputs.put(GraphDefinition.OUT, (long) result.item().getCount());
        if (gasOut != null) outputs.put(SECONDARY, result.chemical().getAmount());
        return new Operation(Map.of(GraphDefinition.IN, (long) solid.getCount(), FLUID_IN, (long) liquid.getAmount(),
              SECOND_IN, gas.getAmount()), outputs, 1, false, recipe.getDuration(), recipe.getEnergyRequired());
    }

    private static Operation mix(Node node, Port input, Port output, ChemicalChemicalToChemicalRecipe recipe) {
        Port second = node.port(SECOND_IN);
        if (node.ports().size() != 3 || second == null || !second.input()) return null;
        var operation = mix(input, second, output, recipe);
        return operation == null ? mix(second, input, output, recipe) : operation;
    }

    private static Operation mix(Port leftPort, Port rightPort, Port output, ChemicalChemicalToChemicalRecipe recipe) {
        ChemicalStack left = chemical(leftPort.material(), recipe.getLeftInput());
        ChemicalStack right = chemical(rightPort.material(), recipe.getRightInput());
        if (left.isEmpty() || right.isEmpty()) return null;
        ChemicalStack result = recipe.getOutput(left, right);
        return matches(output, result) ? new Operation(Map.of(leftPort.id(), left.getAmount(), rightPort.id(), right.getAmount()),
              Map.of(output.id(), result.getAmount()), 1) : null;
    }

    private static Operation pair(Port input, Port output, long consumed, long produced) {
        return new Operation(Map.of(input.id(), consumed), Map.of(output.id(), produced), 1);
    }

    private static Operation pair(long input, long output) {
        return new Operation(Map.of(GraphDefinition.IN, input), Map.of(GraphDefinition.OUT, output), 1);
    }

    private static boolean matches(Port port, FluidStack stack) {
        return !stack.isEmpty() && stack.getFluid() == port.material().fluid() && stack.getComponentsPatch().isEmpty();
    }

    private static boolean matches(Port port, ChemicalStack stack) {
        return !stack.isEmpty() && port.material().medium() == Medium.CHEMICAL && stack.is(port.material().chemical()) && !spent(stack);
    }

    private static FluidStack fluid(GraphMaterial material, FluidStackIngredient ingredient) {
        if (material.medium() != Medium.FLUID) return FluidStack.EMPTY;
        var prototype = new FluidStack(material.fluid(), 1);
        long amount = ingredient.getNeededAmount(prototype);
        return amount > 0 && amount <= Integer.MAX_VALUE ? prototype.copyWithAmount((int) amount) : FluidStack.EMPTY;
    }

    private static ItemStack item(GraphMaterial material, ItemStackIngredient ingredient) {
        ItemStack prototype = material.item();
        if (prototype.isEmpty()) return prototype;
        long amount = ingredient.getNeededAmount(prototype);
        return amount > 0 && amount <= prototype.getMaxStackSize() ? prototype.copyWithCount((int) amount) : ItemStack.EMPTY;
    }

    private static ChemicalStack chemical(GraphMaterial material, ChemicalStackIngredient ingredient) {
        if (material.medium() != Medium.CHEMICAL) return ChemicalStack.EMPTY;
        var prototype = new ChemicalStack(material.chemical(), 1);
        long amount = ingredient.getNeededAmount(prototype);
        return amount > 0 && !spent(prototype) ? prototype.copyWithAmount(amount) : ChemicalStack.EMPTY;
    }

    public static List<Choice> choices(Level level, Machine machine) {
        if (level == null) return List.of();
        if (machine == Machine.PUMP) return pumpChoices();
        return GraphRecipeCatalog.recipes(level, machine).stream().flatMap(holder -> choices(machine, holder).stream()).distinct().toList();
    }

    private static List<Choice> pumpChoices() {
        var water = GraphRecipeCatalog.port(GraphDefinition.IN, true, new FluidStack(Fluids.WATER, 1));
        var heavy = GraphRecipeCatalog.port(GraphDefinition.OUT, false, new FluidStack(MekanismFluids.HEAVY_WATER.get(), 1));
        var choices = new ArrayList<>(List.of(new Choice(Machine.PUMP, FILTERED_PUMP.toString(), List.of(water, heavy))));
        for (var conversion : MEMBRANE_CONVERSIONS) if (conversion.available()) choices.add(conversion.choice());
        return choices;
    }

    public static boolean isHeavyWaterPump(Node node) { return node.machine() == Machine.PUMP && FILTERED_PUMP.toString().equals(node.recipe()); }

    public static boolean isMembranePumpRecipe(String recipe) {
        return MEMBRANE_CONVERSIONS.stream().anyMatch(conversion -> conversion.id().equals(recipe));
    }

    public static boolean usesMembrane(Node node) { return node.machine() == Machine.PUMP && isMembranePumpRecipe(node.recipe()); }

    public static boolean eligiblePump(Node node, Spec spec) {
        return usesMembrane(node) ? spec.advancedPump() && spec.membrane() : spec.filter();
    }

    public static Operation pumpYield(Node node, Operation operation, Spec spec) {
        if (usesMembrane(node)) return operation;
        int amount = MekDevices.pumpHeavyWaterAmount(spec);
        return amount > 0 ? new Operation(operation.inputs(), Map.of(GraphDefinition.OUT, (long) amount), 1) : null;
    }

    private static Operation resolvePump(Node node) {
        Port input = node.port(GraphDefinition.IN), output = node.port(GraphDefinition.OUT);
        if (output == null || output.input() || output.discard() || output.overflow()) return null;
        if (node.ports().size() != 2 || input == null || !input.input()) return null;
        for (var conversion : MEMBRANE_CONVERSIONS) {
            if (!conversion.id().equals(node.recipe())) continue;
            return conversion.available() && input.material().equals(conversion.input()) && output.material().equals(conversion.output())
                  ? pair(1_000, 1_000) : null;
        }
        return isHeavyWaterPump(node) && input.material().fluid() == Fluids.WATER
              && output.material().fluid() == MekanismFluids.HEAVY_WATER.get() ? new Operation(Map.of(), Map.of(GraphDefinition.OUT, 1L), 1) : null;
    }

    public static List<Choice> choices(Machine machine, RecipeHolder<?> holder) {
        return GraphRecipeCatalog.choices(machine, holder);
    }

    public static RecipeType<?> recipeType(Machine machine) {
        return GraphRecipeCatalog.recipeType(machine);
    }
}
