package cn.mcpl.client;

import cn.mcpl.game.GraphDefinition;
import cn.mcpl.game.GraphDefinition.Kind;
import cn.mcpl.game.GraphDefinition.Link;
import cn.mcpl.game.GraphDefinition.Node;
import cn.mcpl.game.GraphDefinition.Machine;
import cn.mcpl.game.GraphDefinition.Port;
import cn.mcpl.game.GraphMaterial;
import cn.mcpl.game.GraphRecipes;
import cn.mcpl.game.GraphRecipes.Choice;
import cn.mcpl.game.LineMenu;
import cn.mcpl.game.LineBlueprint;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashSet;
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
    private final EnumMap<Machine, List<Choice>> choices = new EnumMap<>(Machine.class);
    private final List<GraphMaterial> materials;
    private Machine machine = Machine.ENRICHING;
    private final GuiTextField name;
    private final GuiTextField filter;
    private final MekanismButton[] rows = new MekanismButton[ROWS];
    private int offset;
    private int selected;
    private int source;
    private int recipeIndex;
    private int portIndex;
    private String sourcePort = "";
    private String energyFace;
    private String message = "";
    private boolean submitted;
    private boolean importing;

    GraphEditorWindow(LineScreen screen) {
        super(screen, (screen.getXSize() - WIDTH) / 2, 29, WIDTH, HEIGHT, WindowType.UNSPECIFIED);
        menu = screen.getMenu();
        revision = menu.view().getLong("graph_revision");
        var graph = menu.graphDefinition();
        nodes = new ArrayList<>(graph.nodes());
        links = new ArrayList<>(graph.links());
        Level level = Minecraft.getInstance().level;
        choices.put(Machine.ENRICHING, enrichmentRecipes(level));
        for (Machine type : Machine.values()) if (type != Machine.ENRICHING) choices.put(type, GraphRecipes.choices(level, type));
        var allMaterials = new LinkedHashSet<GraphMaterial>();
        for (var options : choices.values()) for (var option : options) option.ports().forEach(port -> allMaterials.add(port.material()));
        for (var node : nodes) node.ports().forEach(port -> allMaterials.add(port.material()));
        materials = List.copyOf(allMaterials);
        energyFace = graph.energyFace();
        name = field(screen, 61, 6, 155, 64);
        name.setText(graph.name());
        button(screen, 220, 7, 65, Component.translatable("mcpl.graph.energy_face"), this::cycleEnergy);
        filter = field(screen, 132, 48, 154, 100);
        for (int i = 0; i < ROWS; i++) {
            int row = i;
            rows[i] = button(screen, 8, 46 + i * 15, 113, Component.empty(), () -> {
                if (offset + row < nodes.size()) select(nodes.get(offset + row));
            });
        }
        button(screen, 8, 139, 19, Component.literal("<"), () -> offset = Math.max(0, offset - ROWS));
        button(screen, 102, 139, 19, Component.literal(">"), () -> {
            if (offset + ROWS < nodes.size()) offset += ROWS;
        });
        button(screen, 29, 139, 16, Component.literal("←"), () -> moveNode(-8, 0));
        button(screen, 47, 139, 16, Component.literal("↑"), () -> moveNode(0, -8));
        button(screen, 65, 139, 16, Component.literal("↓"), () -> moveNode(0, 8));
        button(screen, 83, 139, 16, Component.literal("→"), () -> moveNode(8, 0));
        button(screen, 8, 25, 54, Component.translatable("mcpl.graph.kind.INPUT"), () -> add(Kind.INPUT));
        button(screen, 67, 25, 54, Component.translatable("mcpl.graph.kind.MACHINE"), () -> add(Kind.MACHINE));
        button(screen, 126, 25, 54, Component.translatable("mcpl.graph.kind.OUTPUT"), () -> add(Kind.OUTPUT));
        button(screen, 184, 25, 51, Component.translatable("mcpl.graph.remove"), this::remove);
        button(screen, 240, 25, 46, Component.translatable("mcpl.graph.apply"), this::apply);
        button(screen, 132, 67, 18, Component.literal("<"), () -> recipeIndex--);
        button(screen, 268, 67, 18, Component.literal(">"), () -> recipeIndex++);
        button(screen, 132, 87, 50, Component.translatable("mcpl.graph.bind"), this::bind);
        button(screen, 185, 87, 50, Component.translatable("mcpl.graph.face"), this::cycleFace);
        button(screen, 238, 87, 48, Component.translatable("mcpl.graph.machine_type"), this::cycleMachine);
        button(screen, 132, 110, 49, Component.translatable("mcpl.graph.mark"), this::markSource);
        button(screen, 184, 110, 50, Component.translatable("mcpl.graph.connect"), () -> connect(false));
        button(screen, 237, 110, 49, Component.translatable("mcpl.graph.disconnect"), () -> connect(true));
        button(screen, 132, 127, 30, Component.translatable("mcpl.graph.port"), () -> portIndex++);
        button(screen, 165, 127, 37, Component.translatable("mcpl.graph.discard"), this::toggleDiscard);
        button(screen, 132, 156, 75, Component.translatable("mcpl.blueprint.copy"), this::copyBlueprint);
        button(screen, 211, 156, 75, Component.translatable("mcpl.blueprint.paste"), this::pasteBlueprint);
        button(screen, 8, 156, 54, Component.translatable("mcpl.blueprint.iron"), () -> builtin("enrichment"));
        button(screen, 65, 156, 56, Component.translatable("mcpl.blueprint.fusion"), () -> builtin("fusion_fuel"));
    }

    private static List<Choice> enrichmentRecipes(Level level) {
        if (level == null) return List.of();
        List<Choice> result = new ArrayList<>();
        for (var holder : MekanismRecipeType.ENRICHING.getRecipes(level)) {
            var recipe = holder.value();
            for (var input : recipe.getInput().getRepresentations()) {
                var output = recipe.getOutput(input);
                if (output.isEmpty() || !input.getComponentsPatch().isEmpty() || !output.getComponentsPatch().isEmpty()) continue;
                var in = new GraphMaterial(GraphMaterial.Medium.ITEM, BuiltInRegistries.ITEM.getKey(input.getItem()));
                var out = new GraphMaterial(GraphMaterial.Medium.ITEM, BuiltInRegistries.ITEM.getKey(output.getItem()));
                if (result.size() == 2048) break;
                result.add(new Choice(Machine.ENRICHING, holder.id().toString(),
                      List.of(new Port(GraphDefinition.IN, true, in), new Port(GraphDefinition.OUT, false, out))));
            }
            if (result.size() == 2048) break;
        }
        return result.stream().distinct().sorted(Comparator
              .comparing((Choice choice) -> !choice.ports().getFirst().material().id().toString().equals("minecraft:raw_iron"))
              .thenComparing(choice -> choice.ports().getFirst().material().id()).thenComparing(Choice::id)).toList();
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

    private String query() { return filter.getText().trim().toLowerCase(Locale.ROOT); }

    private static boolean matches(GraphMaterial material, String query) {
        return material.id().toString().contains(query) || material.name().getString().toLowerCase(Locale.ROOT).contains(query);
    }

    private Choice recipe() {
        String query = query();
        var options = choices.get(machine);
        if (!query.isEmpty()) options = options.stream().filter(choice -> choice.id().contains(query)
              || choice.ports().stream().anyMatch(port -> matches(port.material(), query))).toList();
        return options.isEmpty() ? null : options.get(Math.floorMod(recipeIndex, options.size()));
    }

    private GraphMaterial material() {
        String query = query();
        var options = query.isEmpty() ? materials : materials.stream().filter(material -> matches(material, query)).toList();
        return options.isEmpty() ? null : options.get(Math.floorMod(recipeIndex, options.size()));
    }

    private static String label(Choice recipe) {
        String in = recipe.ports().stream().filter(Port::input).map(port -> port.material().name().getString())
              .collect(java.util.stream.Collectors.joining(" + "));
        String out = recipe.ports().stream().filter(port -> !port.input()).map(port -> port.material().name().getString())
              .collect(java.util.stream.Collectors.joining(" + "));
        return in + " → " + out;
    }

    private void cycleMachine() {
        machine = Machine.values()[(machine.ordinal() + 1) % Machine.values().length];
        recipeIndex = 0;
    }

    private void select(Node node) {
        selected = node.id();
        portIndex = recipeIndex = 0;
        if (node.kind() == Kind.MACHINE) machine = node.machine();
    }

    private void add(Kind kind) {
        if (nodes.size() >= GraphDefinition.MAX_NODES) { message = "mcpl.error.limit"; return; }
        int id = 1;
        while (find(id) != null) id++;
        var pos = freePosition(id);
        Node next;
        if (kind == Kind.MACHINE) {
            var recipe = recipe();
            if (recipe == null) { message = "mcpl.graph.no_recipe"; return; }
            next = new Node(id, kind, recipe.ports(), recipe.id(), "", pos[0], pos[1], recipe.machine());
        } else {
            GraphMaterial material = material();
            if (material == null) { message = "mcpl.graph.no_material"; return; }
            String face = nextFace("", 0, material);
            if (nodes.stream().filter(Node::external).count() >= GraphDefinition.MAX_PORTS || face.isEmpty()) {
                message = "mcpl.graph.port_limit";
                return;
            }
            next = external(id, kind, material, face, pos[0], pos[1]);
        }
        nodes.add(next);
        select(next);
        offset = (nodes.size() - 1) / ROWS * ROWS;
        message = "";
    }

    private int[] freePosition(int id) {
        for (int slot = 0; slot < GraphDefinition.MAX_NODES; slot++) {
            int x = 8 + slot % 4 * 75, y = 36 + slot / 4 * 29;
            if (nodes.stream().noneMatch(node -> Math.abs(node.x() - x) < GraphPanel.CARD_WIDTH && Math.abs(node.y() - y) < GraphPanel.CARD_HEIGHT)) {
                return new int[]{x, y};
            }
        }
        return new int[]{8 + (id - 1) % 4 * 75, 36 + (id - 1) / 4 * 29};
    }

    private static Node external(int id, Kind kind, GraphMaterial material, String face, int x, int y) {
        boolean output = kind == Kind.OUTPUT;
        return new Node(id, kind, List.of(new Port(output ? GraphDefinition.IN : GraphDefinition.OUT, output, material)), "", face, x, y);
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
        if (selected == null) return;
        Node next;
        if (selected.external()) {
            GraphMaterial material = material();
            if (material == null) return;
            String face = faceFree(selected.face(), selected.id(), material)
                  ? selected.face() : nextFace(selected.face(), selected.id(), material);
            if (face.isEmpty()) { message = "mcpl.graph.port_limit"; return; }
            next = external(selected.id(), selected.kind(), material, face, selected.x(), selected.y());
        } else {
            var recipe = recipe();
            if (recipe == null) return;
            next = new Node(selected.id(), Kind.MACHINE, recipe.ports(), recipe.id(), "", selected.x(), selected.y(), recipe.machine());
        }
        setNode(next);
        portIndex = 0;
        links.removeIf(link -> !compatible(link));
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
        String next = nextFace(node.face(), node.id(), node.externalPort().material());
        if (!next.isEmpty()) setNode(new Node(node.id(), node.kind(), node.ports(), node.recipe(), next, node.x(), node.y(), node.machine()));
    }

    private String nextFace(String current, int node, GraphMaterial material) {
        var faces = RelativeSide.values();
        int start = -1;
        for (int i = 0; i < faces.length; i++) if (faces[i].getSerializedName().equals(current)) start = i;
        for (int step = 1; step <= faces.length; step++) {
            String face = faces[(start + step) % faces.length].getSerializedName();
            if (faceFree(face, node, material)) return face;
        }
        return "";
    }

    private void cycleEnergy() {
        var faces = RelativeSide.values();
        for (int i = 0; i < faces.length; i++) if (faces[i].getSerializedName().equals(energyFace)) {
            energyFace = faces[(i + 1) % faces.length].getSerializedName();
            break;
        }
    }

    private boolean faceFree(String face, int node, GraphMaterial material) {
        return nodes.stream().noneMatch(other -> other.id() != node && other.external() && other.face().equals(face)
              && other.externalPort().material().medium() == material.medium());
    }

    private void moveNode(int dx, int dy) {
        var node = find(selected);
        if (node == null) return;
        setNode(new Node(node.id(), node.kind(), node.ports(), node.recipe(), node.face(),
              Math.clamp(node.x() + dx, 7, 246), Math.clamp(node.y() + dy, 36, 190), node.machine()));
    }

    private Port selectedPort(Node node) { return node.ports().get(Math.floorMod(portIndex, node.ports().size())); }

    private Port portForDirection(Node node, boolean input) {
        var port = selectedPort(node);
        if (port.input() == input) return port;
        var candidates = node.ports().stream().filter(candidate -> candidate.input() == input).toList();
        return candidates.size() == 1 ? candidates.getFirst() : null;
    }

    private void markSource() {
        var node = find(selected);
        if (node == null) return;
        var port = portForDirection(node, false);
        if (port == null) { message = "mcpl.graph.choose_port"; return; }
        source = selected;
        sourcePort = port.id();
        message = "";
    }

    private void connect(boolean remove) {
        var target = find(selected);
        if (find(source) == null || target == null || source == selected) return;
        var port = portForDirection(target, true);
        if (port == null) { message = "mcpl.graph.choose_port"; return; }
        var link = new Link(source, sourcePort, selected, port.id());
        if (remove) links.remove(link);
        else if (!compatible(link)) { message = "mcpl.graph.incompatible"; return; }
        else if (!links.contains(link) && links.size() < GraphDefinition.MAX_LINKS) links.add(link);
        message = "";
    }

    private boolean compatible(Link link) {
        var from = find(link.from());
        var to = find(link.to());
        var out = from == null ? null : from.port(link.fromPort());
        var in = to == null ? null : to.port(link.toPort());
        return out != null && in != null && !out.input() && in.input() && out.material().equals(in.material());
    }

    private void toggleDiscard() {
        var node = find(selected);
        if (node == null) return;
        var port = selectedPort(node);
        if (node.machine() != Machine.SEPARATING || !port.id().equals(GraphRecipes.SECONDARY)) {
            message = "mcpl.graph.choose_byproduct";
            return;
        }
        try {
            var ports = node.ports().stream().map(p -> p == port ? new Port(p.id(), p.input(), p.material(), !p.discard()) : p).toList();
            setNode(new Node(node.id(), node.kind(), ports, node.recipe(), node.face(), node.x(), node.y(), node.machine()));
        } catch (IllegalArgumentException error) {
            message = "mcpl.error.protected_material";
        }
    }

    private void apply() {
        try {
            menu.requestGraph(new GraphDefinition(name.getText().trim(), nodes, links, energyFace), revision);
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
                      .append(node.external() ? node.externalPort().material().name() : machineTitle(node.machine())));
            }
        }
        text(graphics, Component.translatable("mcpl.graph.name"), 25, 9, 35);
        Node node = find(selected);
        boolean external = node != null && node.external();
        text(graphics, external ? Component.translatable("mcpl.graph.material") : machineTitle(machine), 132, 41, 150);
        var recipe = recipe();
        var material = material();
        var option = external ? material == null ? Component.translatable("mcpl.graph.no_material") : material.name()
              : recipe == null ? Component.translatable("mcpl.graph.no_recipe") : Component.literal(label(recipe));
        text(graphics, option, 154, 70, 110);
        if (node != null) {
            var port = selectedPort(node);
            text(graphics, Component.literal(port.input() ? "→ " : "← ").append(port.material().name())
                  .append(port.discard() ? " ×" : ""), 204, 130, 82);
            var from = find(source);
            if (source != 0 && from != null && from.port(sourcePort) != null) {
                text(graphics, Component.literal(source + " ").append(from.port(sourcePort).material().name())
                      .append(" → ").append(Integer.toString(node.id())), 132, 143, 154);
            } else if (external) text(graphics, Component.translatable("mcpl.side.face." + node.face()), 132, 143, 154);
        } else text(graphics, Component.translatable("mcpl.graph.energy_at", Component.translatable("mcpl.side.face." + energyFace)), 132, 143, 154);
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
                energyFace = graph.energyFace();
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

    static Component machineTitle(Machine type) {
        return type.device() == null ? Component.translatable("block.mekanism.thermal_evaporation_controller")
              : type.device().item().getDescription();
    }

    private void text(GuiGraphics graphics, Component text, int x, int y, int width) {
        graphics.drawString(gui().font(), gui().font().plainSubstrByWidth(text.getString(), width), relativeX + x, relativeY + y, 0xff333333, false);
    }
}
