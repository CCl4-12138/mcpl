package cn.mcpl.client;

import cn.mcpl.game.GraphDefinition;
import cn.mcpl.game.GraphDefinition.Kind;
import cn.mcpl.game.GraphDefinition.Link;
import cn.mcpl.game.GraphDefinition.Node;
import cn.mcpl.game.LineMenu;
import cn.mcpl.game.LineBlueprint;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import mekanism.api.RelativeSide;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.text.GuiTextField;
import mekanism.client.gui.element.window.GuiWindow;
import mekanism.common.inventory.container.SelectedWindowData.WindowType;
import mekanism.common.recipe.MekanismRecipeType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.Level;

final class GraphEditorWindow extends GuiWindow {
    private static final int WIDTH = 296;
    private static final int HEIGHT = 200;
    private static final int ROWS = 6;
    private final LineMenu menu;
    private long revision;
    private final List<Node> nodes;
    private final List<Link> links;
    private final List<RecipeChoice> choices;
    private final GuiTextField name;
    private final GuiTextField filter;
    private final MekanismButton[] rows = new MekanismButton[ROWS];
    private int offset;
    private int selected;
    private int source;
    private int recipeIndex;
    private String message = "";
    private boolean submitted;
    private boolean importing;

    private record RecipeChoice(String id, String input, String output, String label) {}

    GraphEditorWindow(LineScreen screen) {
        super(screen, (screen.getXSize() - WIDTH) / 2, 29, WIDTH, HEIGHT, WindowType.UNSPECIFIED);
        menu = screen.getMenu();
        revision = menu.view().getLong("graph_revision");
        var graph = menu.graphDefinition();
        nodes = new ArrayList<>(graph.nodes());
        links = new ArrayList<>(graph.links());
        choices = recipes(Minecraft.getInstance().level);
        name = field(screen, 61, 6, 225, 64);
        name.setText(graph.name());
        filter = field(screen, 132, 48, 154, 100);
        for (int i = 0; i < ROWS; i++) {
            int row = i;
            rows[i] = button(screen, 8, 46 + i * 15, 113, Component.empty(), () -> {
                if (offset + row < nodes.size()) selected = nodes.get(offset + row).id();
            });
        }
        button(screen, 8, 139, 19, Component.literal("<"), () -> offset = Math.max(0, offset - ROWS));
        button(screen, 102, 139, 19, Component.literal(">"), () -> {
            if (offset + ROWS < nodes.size()) offset += ROWS;
        });
        button(screen, 8, 25, 54, Component.translatable("mcpl.graph.kind.INPUT"), () -> add(Kind.INPUT));
        button(screen, 67, 25, 54, Component.translatable("mcpl.graph.kind.MACHINE"), () -> add(Kind.MACHINE));
        button(screen, 126, 25, 54, Component.translatable("mcpl.graph.kind.OUTPUT"), () -> add(Kind.OUTPUT));
        button(screen, 184, 25, 51, Component.translatable("mcpl.graph.remove"), this::remove);
        button(screen, 240, 25, 46, Component.translatable("mcpl.graph.apply"), this::apply);
        button(screen, 132, 67, 18, Component.literal("<"), () -> recipeIndex--);
        button(screen, 268, 67, 18, Component.literal(">"), () -> recipeIndex++);
        button(screen, 132, 87, 75, Component.translatable("mcpl.graph.bind"), this::bind);
        button(screen, 211, 87, 75, Component.translatable("mcpl.graph.face"), this::cycleFace);
        button(screen, 132, 110, 49, Component.translatable("mcpl.graph.mark"), () -> source = selected);
        button(screen, 184, 110, 50, Component.translatable("mcpl.graph.connect"), () -> connect(false));
        button(screen, 237, 110, 49, Component.translatable("mcpl.graph.disconnect"), () -> connect(true));
        button(screen, 132, 156, 75, Component.translatable("mcpl.blueprint.copy"), this::copyBlueprint);
        button(screen, 211, 156, 75, Component.translatable("mcpl.blueprint.paste"), this::pasteBlueprint);
        button(screen, 8, 156, 54, Component.translatable("mcpl.blueprint.iron"), () -> builtin("enrichment"));
        button(screen, 65, 156, 56, Component.translatable("mcpl.blueprint.fusion"), () -> builtin("fusion_fuel"));
    }

    private static List<RecipeChoice> recipes(Level level) {
        if (level == null) return List.of();
        List<RecipeChoice> result = new ArrayList<>();
        for (var holder : MekanismRecipeType.ENRICHING.getRecipes(level)) {
            var recipe = holder.value();
            for (var input : recipe.getInput().getRepresentations()) {
                var output = recipe.getOutput(input);
                if (output.isEmpty() || !input.getComponentsPatch().isEmpty() || !output.getComponentsPatch().isEmpty()) continue;
                String in = BuiltInRegistries.ITEM.getKey(input.getItem()).toString();
                String out = BuiltInRegistries.ITEM.getKey(output.getItem()).toString();
                if (result.size() == 2048) break;
                result.add(new RecipeChoice(holder.id().toString(), in, out,
                      input.getHoverName().getString() + " → " + output.getHoverName().getString()));
            }
            if (result.size() == 2048) break;
        }
        return result.stream().distinct().sorted(Comparator
              .comparing((RecipeChoice choice) -> !choice.input().equals("minecraft:raw_iron"))
              .thenComparing(RecipeChoice::input).thenComparing(RecipeChoice::output).thenComparing(RecipeChoice::id)).toList();
    }

    private GuiTextField field(LineScreen screen, int x, int y, int width, int max) {
        var field = new GuiTextField(screen, relativeX + x, relativeY + y, width, 15);
        field.setMaxLength(max);
        addChild(field);
        return field;
    }

    private MekanismButton button(LineScreen screen, int x, int y, int width, Component label, Runnable action) {
        var button = new MekanismButton(screen, relativeX + x, relativeY + y, width, 13, label,
              (element, mx, my) -> { action.run(); return true; });
        addChild(button);
        return button;
    }

    private RecipeChoice recipe() {
        String query = filter.getText().trim().toLowerCase(Locale.ROOT);
        var options = query.isEmpty() ? choices : choices.stream().filter(choice -> choice.id().contains(query) || choice.input().contains(query)
              || choice.output().contains(query) || choice.label().toLowerCase(Locale.ROOT).contains(query)).toList();
        return options.isEmpty() ? null : options.get(Math.floorMod(recipeIndex, options.size()));
    }

    private void add(Kind kind) {
        var recipe = recipe();
        if (recipe == null) { message = "mcpl.graph.no_recipe"; return; }
        if (nodes.size() >= GraphDefinition.MAX_NODES) { message = "mcpl.error.limit"; return; }
        String face = "";
        if (kind != Kind.MACHINE) {
            face = nextFace("", 0);
            if (face.isEmpty()) { message = "mcpl.graph.port_limit"; return; }
        }
        int id = 1;
        while (find(id) != null) id++;
        int slot = id - 1;
        nodes.add(node(id, kind, recipe, face, 8 + slot % 4 * 75, 36 + slot / 4 * 29));
        selected = id;
        offset = (nodes.size() - 1) / ROWS * ROWS;
        message = "";
    }

    private static Node node(int id, Kind kind, RecipeChoice recipe, String face, int x, int y) {
        return switch (kind) {
            case INPUT -> new Node(id, kind, "", recipe.input(), "", face, x, y);
            case OUTPUT -> new Node(id, kind, recipe.output(), "", "", face, x, y);
            case MACHINE -> new Node(id, kind, recipe.input(), recipe.output(), recipe.id(), "", x, y);
        };
    }

    private Node find(int id) {
        return nodes.stream().filter(node -> node.id() == id).findFirst().orElse(null);
    }

    private void setNode(Node node) {
        int index = nodes.indexOf(find(node.id()));
        if (index >= 0) nodes.set(index, node);
        message = "";
    }

    private void bind() {
        var selected = find(this.selected);
        var recipe = recipe();
        if (selected == null || recipe == null) return;
        setNode(node(selected.id(), selected.kind(), recipe, selected.face(), selected.x(), selected.y()));
    }

    private void remove() {
        nodes.removeIf(node -> node.id() == selected);
        links.removeIf(link -> link.from() == selected || link.to() == selected);
        if (source == selected) source = 0;
        selected = 0;
        offset = Math.min(offset, Math.max(0, (nodes.size() - 1) / ROWS * ROWS));
        message = "";
    }

    private void cycleFace() {
        var node = find(selected);
        if (node == null || node.kind() == Kind.MACHINE) return;
        String next = nextFace(node.face(), node.id());
        if (!next.isEmpty()) setNode(new Node(node.id(), node.kind(), node.input(), node.output(), node.recipe(), next, node.x(), node.y()));
    }

    private String nextFace(String current, int node) {
        var faces = RelativeSide.values();
        int start = -1;
        for (int i = 0; i < faces.length; i++) if (faces[i].getSerializedName().equals(current)) start = i;
        for (int step = 1; step <= faces.length; step++) {
            String face = faces[(start + step) % faces.length].getSerializedName();
            if (nodes.stream().noneMatch(other -> other.id() != node && other.face().equals(face))) return face;
        }
        return "";
    }

    private void connect(boolean remove) {
        if (find(source) == null || find(selected) == null || source == selected) return;
        var link = new Link(source, selected);
        if (remove) links.remove(link);
        else if (!links.contains(link) && links.size() < GraphDefinition.MAX_LINKS) links.add(link);
        message = "";
    }

    private void apply() {
        try {
            menu.requestGraph(new GraphDefinition(name.getText().trim(), nodes, links), revision);
            message = "mcpl.graph.sending";
            submitted = true;
        } catch (IllegalArgumentException error) {
            message = "mcpl.graph.rejected";
        }
    }

    private void copyBlueprint() {
        Minecraft.getInstance().keyboardHandler.setClipboard(new LineBlueprint(menu.graphDefinition()).encode());
        message = "mcpl.blueprint.copied";
    }

    private void pasteBlueprint() {
        String clipboard = Minecraft.getInstance().keyboardHandler.getClipboard().trim();
        try {
            LineBlueprint.decode(clipboard);
            menu.requestBlueprint(clipboard, revision);
            message = "mcpl.graph.sending";
            submitted = true;
            importing = true;
        } catch (IllegalArgumentException | com.google.gson.JsonParseException error) {
            message = "mcpl.blueprint.invalid";
        }
    }

    private void builtin(String id) {
        menu.requestBlueprint(LineBlueprint.builtin(id).encode(), revision);
        message = "mcpl.graph.sending";
        submitted = true;
        importing = true;
    }

    @Override public void renderForeground(GuiGraphics graphics, int mouseX, int mouseY) {
        super.renderForeground(graphics, mouseX, mouseY);
        for (int i = 0; i < ROWS; i++) {
            int index = offset + i;
            var row = rows[i];
            row.visible = row.active = index < nodes.size();
            if (row.visible) {
                Node node = nodes.get(index);
                row.setMessage(Component.literal((node.id() == selected ? "● " : "") + node.id() + " ")
                      .append(Component.translatable("mcpl.graph.kind." + node.kind().name())));
            }
        }
        text(graphics, Component.translatable("mcpl.graph.name"), 25, 9, 35);
        text(graphics, Component.translatable("mcpl.graph.filter"), 132, 42, 150);
        var recipe = recipe();
        text(graphics, recipe == null ? Component.translatable("mcpl.graph.no_recipe") : Component.literal(recipe.label()), 154, 70, 110);
        Node node = find(selected);
        if (node != null) {
            String what = node.kind() == Kind.MACHINE ? node.recipe() : node.face() + " · " + (node.input().isEmpty() ? node.output() : node.input());
            text(graphics, Component.literal(node.id() + " " + what), 132, 129, 154);
            String outgoing = links.stream().filter(link -> link.from() == source).map(link -> Integer.toString(link.to()))
                  .collect(java.util.stream.Collectors.joining(", "));
            if (source != 0) text(graphics, Component.literal(source + " → " + outgoing), 132, 141, 154);
        }
        String result = menu.view().getString("result");
        if (submitted && result.equals("mcpl.graph.applied") && menu.view().getLong("graph_revision") > revision) {
            revision = menu.view().getLong("graph_revision");
            submitted = false;
            if (importing) {
                var graph = menu.graphDefinition();
                nodes.clear();
                nodes.addAll(graph.nodes());
                links.clear();
                links.addAll(graph.links());
                name.setText(graph.name());
                offset = selected = source = 0;
                importing = false;
            }
            message = "";
        }
        String status = !message.isEmpty() && !submitted ? message : result.startsWith("mcpl.graph.") ? result : message;
        String detail = menu.view().getString("graph_error");
        if (!status.isEmpty()) text(graphics, Component.translatable(status), 10, 174, 276);
        if (!detail.isEmpty()) text(graphics, Component.literal(detail), 10, 186, 276);
    }

    private void text(GuiGraphics graphics, Component text, int x, int y, int width) {
        graphics.drawString(gui().font(), gui().font().plainSubstrByWidth(text.getString(), width), relativeX + x, relativeY + y, 0xff333333, false);
    }
}
