package cn.mcpl.client.integration;

import cn.mcpl.McplMod;
import cn.mcpl.client.graph.GraphPanel;
import cn.mcpl.client.screen.LineScreen;
import cn.mcpl.graph.GraphDefinition.Machine;
import cn.mcpl.graph.GraphDefinition.Node;
import cn.mcpl.graph.GraphDefinition.Port;
import cn.mcpl.graph.GraphMaterial;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.line.menu.LineMenu;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Optional;
import mekanism.api.MekanismAPI;
import mekanism.api.chemical.ChemicalStack;
import mekanism.client.recipe_viewer.jei.MekanismJEI;
import mekanism.client.recipe_viewer.type.IRecipeViewerRecipeType;
import mekanism.client.recipe_viewer.type.RecipeViewerRecipeType;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.gui.handlers.IGhostIngredientHandler;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.RecipeType;
import mezz.jei.api.recipe.transfer.IRecipeTransferError;
import mezz.jei.api.recipe.transfer.IRecipeTransferHandler;
import mezz.jei.api.recipe.transfer.IRecipeTransferHandlerHelper;
import mezz.jei.api.registration.IGuiHandlerRegistration;
import mezz.jei.api.registration.IRecipeTransferRegistration;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.material.FlowingFluid;
import net.neoforged.neoforge.fluids.FluidStack;
import org.jetbrains.annotations.Nullable;

@JeiPlugin
public final class McplJeiPlugin implements IModPlugin {
    private final EnumMap<Machine, List<RecipeType<?>>> categories = new EnumMap<>(Machine.class);
    private final EnumMap<Medium, List<RecipeType<?>>> rotaryCategories = new EnumMap<>(Medium.class);
    private IJeiRuntime runtime;

    @Override public ResourceLocation getPluginUid() {
        return ResourceLocation.fromNamespaceAndPath(McplMod.MOD_ID, "production_graph");
    }

    @Override public void registerGuiHandlers(IGuiHandlerRegistration registration) {
        registration.addGhostIngredientHandler(LineScreen.class, new MaterialTargets());
    }

    @Override public void registerRecipeTransferHandlers(IRecipeTransferRegistration registration) {
        categories.clear();
        rotaryCategories.clear();
        register(registration, Machine.ENRICHING, RecipeViewerRecipeType.ENRICHING, null);
        register(registration, Machine.CRUSHING, RecipeViewerRecipeType.CRUSHING, null);
        register(registration, Machine.REACTING, RecipeViewerRecipeType.REACTION, null);
        register(registration, Machine.EVAPORATING, RecipeViewerRecipeType.EVAPORATING, null);
        register(registration, Machine.SEPARATING, RecipeViewerRecipeType.SEPARATING, null);
        register(registration, Machine.ROTARY, RecipeViewerRecipeType.CONDENSENTRATING, Medium.CHEMICAL);
        register(registration, Machine.ROTARY, RecipeViewerRecipeType.DECONDENSENTRATING, Medium.FLUID);
        register(registration, Machine.ACTIVATING, RecipeViewerRecipeType.ACTIVATING, null);
        register(registration, Machine.INFUSING, RecipeViewerRecipeType.CHEMICAL_INFUSING, null);
        register(registration, Machine.OXIDIZING, RecipeViewerRecipeType.OXIDIZING, null);
        register(registration, Machine.DISSOLVING, RecipeViewerRecipeType.DISSOLUTION, null);
        register(registration, Machine.CENTRIFUGING, RecipeViewerRecipeType.CENTRIFUGING, null);
        register(registration, Machine.PURIFYING, RecipeViewerRecipeType.PURIFYING, null);
        register(registration, Machine.INJECTING, RecipeViewerRecipeType.INJECTING, null);
        register(registration, Machine.COMPRESSING, RecipeViewerRecipeType.COMPRESSING, null);
        register(registration, Machine.METALLURGIC_INFUSING, RecipeViewerRecipeType.METALLURGIC_INFUSING, null);
        register(registration, Machine.COMBINING, RecipeViewerRecipeType.COMBINING, null);
        register(registration, Machine.SAWING, RecipeViewerRecipeType.SAWING, null);
        register(registration, Machine.PIGMENT_EXTRACTING, RecipeViewerRecipeType.PIGMENT_EXTRACTING, null);
        register(registration, Machine.PIGMENT_MIXING, RecipeViewerRecipeType.PIGMENT_MIXING, null);
        register(registration, Machine.PAINTING, RecipeViewerRecipeType.PAINTING, null);
        register(registration, Machine.NUCLEOSYNTHESIZING, RecipeViewerRecipeType.NUCLEOSYNTHESIZING, null);
        register(registration, Machine.WASHING, RecipeViewerRecipeType.WASHING, null);
        register(registration, Machine.CRYSTALLIZING, RecipeViewerRecipeType.CRYSTALLIZING, null);
        register(registration, Machine.SMELTING, RecipeViewerRecipeType.SMELTING, null);
    }

    private <R extends Recipe<?>> void register(IRecipeTransferRegistration registration, Machine machine,
          IRecipeViewerRecipeType<R> category, @Nullable Medium rotaryInput) {
        RecipeType<RecipeHolder<R>> type = MekanismJEI.holderRecipeType(category);
        if (rotaryInput == null) categories.computeIfAbsent(machine, key -> new java.util.ArrayList<>()).add(type);
        else rotaryCategories.put(rotaryInput, List.of(type));
        registration.addRecipeTransferHandler(new Transfer<>(type, machine, rotaryInput, registration.getTransferHelper()), type);
    }

    @Override public void onRuntimeAvailable(IJeiRuntime runtime) {
        this.runtime = runtime;
        GraphRecipeBrowser.set(this::showRecipes);
    }

    @Override public void onRuntimeUnavailable() {
        runtime = null;
        GraphRecipeBrowser.set(null);
    }

    private boolean showRecipes(LineScreen screen, Node node) {
        List<RecipeType<?>> types = node.rotaryMode() == null ? categories.get(node.machine())
              : rotaryCategories.get(node.rotaryMode().inputMedium);
        if (runtime == null || types == null || types.isEmpty() || screen.graphEditor() == null) return false;
        runtime.getRecipesGui().showTypes(types);
        return true;
    }

    private static final class MaterialTargets implements IGhostIngredientHandler<LineScreen> {
        @Override public <I> List<Target<I>> getTargetsTyped(LineScreen screen, ITypedIngredient<I> ingredient, boolean doStart) {
            var editor = screen.graphEditor();
            if (editor == null || !screen.getWindows().isEmpty()) return List.of();
            GraphMaterial material = dropMaterial(ingredient.getIngredient());
            if (material == null) return List.of();
            List<Target<I>> targets = new ArrayList<>();
            for (Node node : editor.externalNodes()) {
                if (node.externalMedium() != material.medium()) continue;
                var card = GraphPanel.visibleCard(node);
                if (card == null) continue;
                var area = new Rect2i(screen.getGuiLeft() + card.left(), screen.getGuiTop() + card.top(), card.width(), card.height());
                targets.add(new Target<>() {
                    @Override public Rect2i getArea() { return area; }

                    @Override public void accept(I ignored) {
                        if (screen.graphEditor() == editor && screen.getWindows().isEmpty()) editor.bindMaterial(node.id(), material);
                    }
                });
            }
            return targets;
        }

        @Override public void onComplete() {}

        private static @Nullable GraphMaterial dropMaterial(Object ingredient) {
            if (ingredient instanceof ItemStack item && !item.getComponentsPatch().isEmpty()) return null;
            if (ingredient instanceof FluidStack fluid) {
                if (!fluid.getComponentsPatch().isEmpty()) return null;
                if (fluid.getFluid() instanceof FlowingFluid flowing && !fluid.isEmpty()) {
                    return new GraphMaterial(Medium.FLUID, BuiltInRegistries.FLUID.getKey(flowing.getSource()));
                }
            }
            return material(ingredient);
        }
    }

    private final class Transfer<R extends Recipe<?>> implements IRecipeTransferHandler<LineMenu, RecipeHolder<R>> {
        private final RecipeType<RecipeHolder<R>> type;
        private final Machine machine;
        private final @Nullable Medium rotaryInput;
        private final IRecipeTransferHandlerHelper errors;

        Transfer(RecipeType<RecipeHolder<R>> type, Machine machine, @Nullable Medium rotaryInput, IRecipeTransferHandlerHelper errors) {
            this.type = type;
            this.machine = machine;
            this.rotaryInput = rotaryInput;
            this.errors = errors;
        }

        @Override public Class<LineMenu> getContainerClass() { return LineMenu.class; }
        @Override public Optional<MenuType<LineMenu>> getMenuType() { return Optional.of(McplMod.LINE_MENU.get()); }
        @Override public RecipeType<RecipeHolder<R>> getRecipeType() { return type; }

        @Override public @Nullable IRecipeTransferError transferRecipe(LineMenu menu, RecipeHolder<R> holder, IRecipeSlotsView slots,
              Player player, boolean maxTransfer, boolean doTransfer) {
            if (runtime == null) return errors.createInternalError();
            var parent = runtime.getRecipesGui().getParentScreen().orElse(null);
            if (!(parent instanceof LineScreen screen) || screen.getMenu() != menu) return errors.createInternalError();
            var editor = screen.graphEditor();
            var node = editor == null ? null : editor.selectedNode();
            if (node == null || node.external() || node.machine() != machine) {
                return errors.createUserErrorWithTooltip(Component.translatable("mcpl.graph.jei_select_machine"));
            }
            if (rotaryInput != null && rotaryInput != node.rotaryMode().inputMedium) {
                return errors.createUserErrorWithTooltip(Component.translatable("mcpl.error.rotary_connections"));
            }
            var inputs = displayed(slots, RecipeIngredientRole.INPUT);
            var outputs = displayed(slots, RecipeIngredientRole.OUTPUT);
            var chosen = GraphRecipes.choices(machine, holder).stream()
                  .filter(choice -> rotaryInput == null || choice.ports().getFirst().material().medium() == rotaryInput)
                  .max(Comparator.comparingInt(choice ->
                        10 * matches(choice.ports(), true, inputs) + matches(choice.ports(), false, outputs))).orElse(null);
            if (chosen == null) return errors.createUserErrorWithTooltip(Component.translatable("mcpl.graph.jei_unsupported"));
            if (doTransfer) editor.bindRecipe(node.id(), chosen);
            return null;
        }
    }

    private static List<Optional<GraphMaterial>> displayed(IRecipeSlotsView slots, RecipeIngredientRole role) {
        return slots.getSlotViews(role).stream().map(slot -> slot.getDisplayedIngredient()
              .map(ITypedIngredient::getIngredient).flatMap(ingredient -> Optional.ofNullable(material(ingredient)))).toList();
    }

    private static int matches(List<Port> ports, boolean input, List<Optional<GraphMaterial>> shown) {
        var side = ports.stream().filter(port -> port.input() == input).toList();
        int count = 0;
        for (int i = 0; i < Math.min(side.size(), shown.size()); i++) {
            if (side.get(i).material().equals(shown.get(i).orElse(null))) count++;
        }
        return count;
    }

    private static @Nullable GraphMaterial material(Object ingredient) {
        return switch (ingredient) {
            case ItemStack item when !item.isEmpty() -> new GraphMaterial(Medium.ITEM, BuiltInRegistries.ITEM.getKey(item.getItem()));
            case FluidStack fluid when !fluid.isEmpty() -> new GraphMaterial(Medium.FLUID, BuiltInRegistries.FLUID.getKey(fluid.getFluid()));
            case ChemicalStack chemical when !chemical.isEmpty() -> new GraphMaterial(Medium.CHEMICAL,
                  MekanismAPI.CHEMICAL_REGISTRY.getKey(chemical.getChemical()));
            default -> null;
        };
    }
}
