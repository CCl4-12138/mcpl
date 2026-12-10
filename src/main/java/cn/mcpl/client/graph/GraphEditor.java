package cn.mcpl.client.graph;

import cn.mcpl.client.integration.GraphRecipeBrowser;
import cn.mcpl.client.screen.LineScreen;
import cn.mcpl.client.screen.LineSideWindow;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDefinition.Kind;
import cn.mcpl.graph.GraphDefinition.Link;
import cn.mcpl.graph.GraphDefinition.Machine;
import cn.mcpl.graph.GraphDefinition.Node;
import cn.mcpl.graph.GraphDefinition.Port;
import cn.mcpl.graph.GraphDefinition.RotaryMode;
import cn.mcpl.graph.GraphDraft;
import cn.mcpl.graph.GraphMaterial;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.graph.GraphRecipes;
import cn.mcpl.graph.GraphRecipes.Choice;
import cn.mcpl.graph.LineBlueprint;
import cn.mcpl.line.LineMenu;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import mekanism.api.MekanismAPI;
import mekanism.api.RelativeSide;
import mekanism.client.gui.element.GuiElement;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.text.GuiTextField;
import mekanism.client.gui.element.window.GuiConfirmationDialog;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.Fluids;

public final class GraphEditor {
    public static final int HEIGHT = 250;

    private final LineScreen screen;
    private final LineMenu menu;
    private final List<Node> nodes = new ArrayList<>();
    private final List<Link> links = new ArrayList<>();
    private long revision;
    private String name;
    private final EnumSet<RelativeSide> energyFaces = EnumSet.noneOf(RelativeSide.class);
    private GuiTextField nameField;
    private GuiTextField priorityField;
    private MekanismButton resetPriorityButton;
    private MekanismButton configureButton;
    private MekanismButton portButton;
    private MekanismButton removeButton;
    private int selected;
    private String portKey;
    private Link selectedWire;
    private GraphPanel.PortPin source;
    private boolean startingWire;
    private int dragX;
    private int dragY;
    private boolean dragging;
    private Component status = Component.empty();
    private boolean submitted;
    private long submitDeadline;
    private final Set<Integer> inferredPorts = new HashSet<>();
    private final Set<Integer> forcedRemovals = new HashSet<>();
    private final Set<Integer> reconsider = new HashSet<>();
    private Set<Integer> previewAutoInputs = Set.of();
    private Map<Integer, Map<String, GraphMaterial>> knownMaterials = Map.of();
    private Map<Integer, List<GraphDraft.Problem>> problems = Map.of();

    public GraphEditor(LineScreen screen) {
        this.screen = screen;
        this.menu = screen.getMenu();
        load();
    }

    private void load() {
        var graph = menu.graphDefinition();
        nodes.clear();
        nodes.addAll(graph.nodes());
        links.clear();
        links.addAll(graph.links());
        name = graph.name();
        inferredPorts.clear();
        forcedRemovals.clear();
        inferredPorts.addAll(graph.inferredPorts());
        clearDisconnectedAutomaticInlets();
        reconsider.clear();
        previewAutoInputs = graph.automaticInputs();
        knownMaterials = GraphDraft.knownMaterials(nodes, links, inferredPorts);
        problems = Map.of();
        energyFaces.clear();
        energyFaces.addAll(graph.energyFaces());
        revision = menu.view().getLong("graph_revision");
        if (nameField != null) nameField.setText(name);
        if (find(selected) == null) selected = 0;
        portKey = null;
        selectedWire = null;
        source = null;
        submitted = false;
        refreshNodeButtons();
    }

    public void addWidgets(Consumer<GuiElement> add, Runnable back) {
        nameField = new GuiTextField(screen, 7, 8, 91, 15);
        nameField.setMaxLength(64);
        nameField.setResponder(value -> name = value);
        nameField.setText(name);
        nameField.setTooltip(Tooltip.create(Component.translatable("mcpl.graph.name")));
        add.accept(nameField);
        add.accept(button(103, 8, 41, "mcpl.graph.kind.INPUT", () -> chooseExternal(Kind.INPUT)));
        add.accept(button(147, 8, 44, "mcpl.graph.kind.MACHINE", this::chooseMachine));
        add.accept(button(194, 8, 41, "mcpl.graph.kind.OUTPUT", () -> chooseExternal(Kind.OUTPUT)));
        add.accept(button(238, 8, 33, "mcpl.graph.apply", this::apply));
        add.accept(button(274, 8, 37, "mcpl.graph.back", back));
        configureButton = button(7, 218, 54, "mcpl.graph.action_material", this::configure);
        removeButton = button(64, 218, 66, "mcpl.graph.remove", () -> remove(Screen.hasShiftDown()));
        removeButton.setTooltip(Tooltip.create(Component.translatable("mcpl.graph.force_remove_hint")));
        portButton = button(133, 218, 62, "mcpl.graph.face", this::editSelectedPort);
        add.accept(configureButton);
        add.accept(removeButton);
        add.accept(portButton);
        String priorityText = selectedWire == null ? "" : priorityField.getText();
        priorityField = new GuiTextField(screen, 65, 218, 44, 15);
        priorityField.setMaxLength(5);
        priorityField.setInputValidator(c -> c == '-' || c >= '0' && c <= '9');
        priorityField.setText(priorityText);
        priorityField.setEnterHandler(() -> {
            if (commitPriority() && selectedWire != null) priorityField.setText(Integer.toString(selectedWire.priority()));
        });
        priorityField.setTooltip(Tooltip.create(Component.translatable("mcpl.graph.priority_range", Link.MIN_PRIORITY, Link.MAX_PRIORITY)));
        resetPriorityButton = button(115, 218, 72, "mcpl.graph.priority_reset", () -> {
            priorityField.setText("0");
            commitPriority();
        });
        add.accept(priorityField);
        add.accept(resetPriorityButton);
        add.accept(button(198, 218, 54, "mcpl.graph.energy_face", this::openEnergyFaces));
        add.accept(button(255, 218, 56, "mcpl.blueprint.menu", this::openBlueprints));
        refreshNodeButtons();
    }

    private MekanismButton button(int x, int y, int width, String title, Runnable action) {
        return new MekanismButton(screen, x, y, width, 14, Component.translatable(title),
              (element, mx, my) -> { action.run(); return true; }, null);
    }

    private void chooseExternal(Kind kind) {
        var options = java.util.Arrays.stream(Medium.values()).map(medium ->
              new GraphPickerWindow.Option<>(medium, GraphPanel.externalTitle(kind, medium), medium.name())).toList();
        showPicker(kind == Kind.INPUT ? "mcpl.graph.add_inlet" : "mcpl.graph.add_outlet",
              "mcpl.graph.search_medium", options, medium -> addNode(kind, null, medium));
    }

    private void chooseMachine() {
        var choices = java.util.Arrays.stream(Machine.values()).map(type ->
              new GraphPickerWindow.Option<>(type, machineTitle(type), type.name())).toList();
        showPicker("mcpl.graph.machine_type", "mcpl.graph.search_machine", choices, type -> addNode(Kind.MACHINE, type, null));
    }

    private void addNode(Kind kind, Machine type, Medium medium) {
        if (nodes.size() >= GraphDefinition.MAX_NODES) { message("mcpl.error.limit"); return; }
        if (kind != Kind.MACHINE && nodes.stream().filter(Node::external).count() >= GraphDefinition.MAX_PORTS) {
            message("mcpl.graph.port_limit");
            return;
        }
        int id = 1;
        while (find(id) != null || forcedRemovals.contains(id)) id++;
        int[] position = freePosition();
        var node = kind == Kind.MACHINE ? new Node(id, kind, List.of(), "", "", position[0], position[1], type)
              : Node.external(id, kind, medium, "", position[0], position[1]);
        nodes.add(node);
        if (node.external()) inferredPorts.add(id);
        select(node, null);
        refreshPreview();
        message(node.external() ? "mcpl.graph.draft_external_hint" : "mcpl.graph.draft_machine_hint");
    }

    private int[] freePosition() {
        for (int slot = 0; slot < GraphDefinition.MAX_NODES; slot++) {
            int x = 10 + slot % 4 * 75, y = 38 + slot / 4 * 29;
            if (nodes.stream().noneMatch(node -> Math.abs(node.x() - x) < GraphPanel.CARD_WIDTH + 6
                  && Math.abs(node.y() - y) < GraphPanel.CARD_HEIGHT + 3)) return new int[]{x, y};
        }
        return new int[]{10, 38};
    }

    private void select(Node node, String port) {
        selected = node == null ? 0 : node.id();
        portKey = port;
        selectedWire = null;
        status = Component.empty();
        refreshNodeButtons();
    }

    private void selectWire(Link wire) {
        selected = 0;
        portKey = null;
        selectedWire = wire;
        status = Component.empty();
        priorityField.setText(Integer.toString(wire.priority()));
        refreshNodeButtons();
    }

    private boolean commitPriority() {
        if (selectedWire == null) return true;
        Link updated;
        try {
            updated = selectedWire.withPriority(Integer.parseInt(priorityField.getText()));
        } catch (IllegalArgumentException invalid) {
            status = Component.translatable("mcpl.graph.priority_range", Link.MIN_PRIORITY, Link.MAX_PRIORITY);
            return false;
        }
        if (!updated.equals(selectedWire)) {
            links.set(links.indexOf(selectedWire), updated);
            selectedWire = updated;
        }
        status = Component.empty();
        return true;
    }

    private void refreshNodeButtons() {
        if (configureButton == null) return;
        boolean editingPriority = selectedWire != null;
        priorityField.visible = priorityField.active = resetPriorityButton.visible = resetPriorityButton.active = editingPriority;
        // Mekanism's wrapped edit box handles clicks separately from its GUI element.
        priorityField.setVisible(editingPriority);
        if (!editingPriority) priorityField.setFocused(false);
        var node = selectedNode();
        configureButton.visible = configureButton.active = node != null;
        removeButton.visible = removeButton.active = node != null;
        boolean hasFace = node != null && node.external();
        var byproduct = selectedByproduct(node);
        boolean recipeMode = node != null && !node.external() && !node.ports().isEmpty();
        boolean rotary = node != null && node.rotaryMode() != null;
        portButton.visible = hasFace || byproduct != null || recipeMode || rotary;
        portButton.active = hasFace || byproduct != null || rotary || recipeMode && !node.recipe().isEmpty();
        if (node != null) {
            configureButton.setMessage(Component.translatable(node.external() ? "mcpl.graph.action_material" : "mcpl.graph.action_recipe"));
        }
        if (hasFace) portButton.setMessage(Component.translatable("mcpl.graph.face"));
        else if (byproduct != null) portButton.setMessage(Component.translatable(byproduct.discard() ? "mcpl.graph.discard"
              : byproduct.overflow() ? "mcpl.graph.overflow" : "mcpl.graph.keep"));
        else if (rotary) portButton.setMessage(Component.translatable("mcpl.rotary.configure"));
        else if (recipeMode) portButton.setMessage(Component.translatable("mcpl.graph.auto_recipe"));
    }

    public Node selectedNode() { return find(selected); }

    public List<Node> externalNodes() { return nodes.reversed().stream().filter(Node::external).toList(); }

    private Node find(int id) { return nodes.stream().filter(node -> node.id() == id).findFirst().orElse(null); }

    private void replace(Node node) {
        int index = nodes.indexOf(find(node.id()));
        if (index >= 0) nodes.set(index, node);
    }

    public boolean click(double x, double y, int button) {
        if (!GraphPanel.inside(x, y)) return false;
        if (button == 1) {
            var wire = GraphPanel.linkAt(nodes, links, x, y);
            if (wire != null) {
                if (wire.equals(selectedWire)) select(null, null);
                else if (!commitPriority()) return true;
                links.remove(wire);
                reconsiderDownstream(wire.to());
                refreshPreview();
            }
            source = null;
            startingWire = false;
            return true;
        }
        if (button != 0) return false;
        if (!commitPriority()) return true;
        var pin = GraphPanel.portAt(nodes, x, y);
        var wire = GraphPanel.linkAt(nodes, links, x, y);
        if (GraphPanel.preferPin(pin, wire, x, source != null)) {
            select(pin.node(), pin.port().id());
            if (!pin.port().input()) {
                source = pin;
                startingWire = true;
            } else if (source != null) connect(pin);
            return true;
        }
        if (source != null) source = null;
        var node = GraphPanel.hit(nodes, x, y);
        if (wire != null) {
            selectWire(wire);
            return true;
        }
        select(node, null);
        if (node != null) {
            dragX = (int) x - node.x();
            dragY = (int) y - node.y();
            dragging = true;
        }
        return true;
    }

    public boolean drag(double x, double y, int button) {
        if (button != 0) return false;
        if (startingWire) return true;
        if (!dragging) return false;
        var node = find(selected);
        if (node != null) replace(node.withPosition(GraphPanel.clampX((int) x - dragX), GraphPanel.clampY((int) y - dragY)));
        return true;
    }

    public boolean release(double x, double y, int button) {
        if (button != 0) return false;
        if (dragging) {
            dragging = false;
            return true;
        }
        if (!startingWire) return false;
        startingWire = false;
        var target = GraphPanel.portAt(nodes, x, y);
        if (source != null && target != null && target.port().input()) {
            select(target.node(), target.port().id());
            connect(target);
        }
        return true;
    }

    public boolean cancelWire() {
        if (source == null) return false;
        source = null;
        startingWire = false;
        return true;
    }

    private void connect(GraphPanel.PortPin target) {
        var from = source.node();
        var to = target.node();
        if (from.external() && to.external()) {
            message("mcpl.graph.draft_port_to_port");
            return;
        }
        if (from.id() == to.id() || source.port().media().stream().noneMatch(target.port().media()::contains)) {
            message("mcpl.graph.incompatible");
            return;
        }
        var link = new Link(source.node().id(), source.port().id(), target.node().id(), target.port().id());
        if (links.stream().noneMatch(link::sameEndpoints)) {
            if (links.size() >= GraphDefinition.MAX_LINKS) { message("mcpl.error.limit"); return; }
            if (canReach(link.to(), link.from(), new java.util.HashSet<>())) { message("mcpl.graph.cycle"); return; }
            links.add(link);
            reconsiderDownstream(link.to());
        }
        source = null;
        startingWire = false;
        refreshPreview();
    }

    private boolean canReach(int current, int target, java.util.Set<Integer> seen) {
        return current == target || seen.add(current) && links.stream().anyMatch(link -> link.from() == current && canReach(link.to(), target, seen));
    }

    private void remove(boolean force) {
        if (submitted) {
            status = Component.translatable("mcpl.graph.remove_waiting_apply");
            return;
        }
        if (selectedNode() == null) return;
        boolean forceRemoval = force && menu.graphDefinition().nodes().stream().anyMatch(node -> node.id() == selected);
        if (forceRemoval) forcedRemovals.add(selected);
        reconsiderDownstream(selected);
        inferredPorts.remove(selected);
        reconsider.remove(selected);
        nodes.removeIf(node -> node.id() == selected);
        links.removeIf(link -> link.from() == selected || link.to() == selected);
        if (source != null && source.node().id() == selected) cancelWire();
        select(null, null);
        refreshPreview();
        if (status.getString().isEmpty()) message(forceRemoval ? "mcpl.graph.force_remove_pending" : "mcpl.graph.remove_pending");
    }

    private void configure() {
        var node = find(selected);
        if (node == null) return;
        if (node.external()) {
            var choices = materialChoices(node.externalMedium());
            String clear = node.kind() == Kind.INPUT ? "mcpl.graph.clear_inlet" : "mcpl.graph.clear_outlet";
            choices.addFirst(new GraphPickerWindow.Option<>(null, Component.translatable(clear), "auto"));
            showPicker("mcpl.graph.material", "mcpl.graph.search_material", choices, material -> {
                if (material == null) clearMaterial(node);
                else bindMaterial(node.id(), material);
            });
            return;
        }
        var level = Minecraft.getInstance().level;
        if (node.machine() != Machine.PUMP && GraphRecipeBrowser.open(screen, node)) return;
        var choices = GraphRecipes.choices(level, node.machine()).stream()
              .filter(recipe -> node.rotaryMode() == null || recipe.ports().getFirst().id().equals(node.rotaryMode().input))
              .map(recipe ->
              new GraphPickerWindow.Option<>(recipe, recipeLabel(recipe), recipe.id())).toList();
        showPicker("mcpl.graph.configure", "mcpl.graph.search_recipe", choices, recipe -> bindRecipe(node.id(), recipe));
    }

    private <T> void showPicker(String title, String searchHint, List<GraphPickerWindow.Option<T>> choices, Consumer<T> accept) {
        if (screen.getWindows().isEmpty()) screen.addWindow(new GraphPickerWindow<>(screen, title, searchHint, choices, accept));
    }

    private static List<GraphPickerWindow.Option<GraphMaterial>> materialChoices(Medium medium) {
        var options = new ArrayList<GraphPickerWindow.Option<GraphMaterial>>();
        if (medium == Medium.ITEM) BuiltInRegistries.ITEM.entrySet().forEach(entry -> {
            var material = new GraphMaterial(GraphMaterial.Medium.ITEM, entry.getKey().location());
            if (!material.item().isEmpty()) options.add(materialOption(material));
        });
        if (medium == Medium.FLUID) BuiltInRegistries.FLUID.entrySet().forEach(entry -> {
            var fluid = entry.getValue();
            if (fluid != Fluids.EMPTY && (!(fluid instanceof FlowingFluid flowing) || fluid == flowing.getSource())) {
                options.add(materialOption(new GraphMaterial(GraphMaterial.Medium.FLUID, entry.getKey().location())));
            }
        });
        if (medium == Medium.CHEMICAL) MekanismAPI.CHEMICAL_REGISTRY.entrySet().forEach(entry -> {
            var material = new GraphMaterial(GraphMaterial.Medium.CHEMICAL, entry.getKey().location());
            if (!entry.getKey().equals(MekanismAPI.EMPTY_CHEMICAL_KEY)) options.add(materialOption(material));
        });
        options.sort(Comparator.comparing(option -> option.title().getString()));
        return options;
    }

    private static GraphPickerWindow.Option<GraphMaterial> materialOption(GraphMaterial material) {
        return new GraphPickerWindow.Option<>(material, material.name().copy().append(" · ").append(material.id().toString()), material.id().toString());
    }

    public void bindMaterial(int id, GraphMaterial material) {
        var node = find(id);
        if (node == null || !node.external() || material.medium() != node.externalMedium()) return;
        boolean output = node.kind() == Kind.OUTPUT;
        var port = new Port(output ? GraphDefinition.IN : GraphDefinition.OUT, output, material);
        var binding = node.withPorts(List.of(port), node.face());
        String face = !node.face().isEmpty() && freeFace(node.face(), binding) ? node.face() : nextFace(binding);
        if (face.isEmpty()) { message("mcpl.graph.port_limit"); return; }
        inferredPorts.remove(id);
        bind(binding.withPorts(binding.ports(), face));
        if (status.getString().isEmpty()) message("mcpl.graph.material_bound");
    }

    private void clearMaterial(Node node) {
        inferredPorts.add(node.id());
        replace(node.withPorts(List.of(), node.face()));
        reconsiderDownstream(node.id());
        select(node, null);
        refreshPreview();
        if (node.kind() == Kind.OUTPUT && links.stream().noneMatch(link -> link.to() == node.id())) {
            message("mcpl.graph.outlet_cleared");
        } else if (status.getString().isEmpty()) {
            message(node.kind() == Kind.OUTPUT ? "mcpl.graph.outlet_inferred" : "mcpl.graph.binding_removed");
        }
    }

    private void reconsiderDownstream(int start) {
        reconsider.addAll(GraphDefinition.downstream(links, Set.of(start)));
    }

    private boolean automaticPort(int id, Set<Integer> affected) {
        var node = find(id);
        return node != null && inferredPorts.contains(id) && (affected.contains(id) || pendingMaterial(node));
    }

    boolean pendingMaterial(Node node) {
        var port = GraphPanel.displayPort(node);
        return port != null && !knownMaterials.getOrDefault(node.id(), Map.of()).containsKey(port.id());
    }

    public void bindRecipe(int id, Choice recipe) {
        var node = find(id);
        if (node == null || node.external() || node.machine() != recipe.machine()) return;
        if (node.rotaryMode() != null && !recipe.ports().getFirst().id().equals(node.rotaryMode().input)) return;
        var active = node.ports().stream().filter(port -> node.portEnabled(port.id()))
              .map(port -> new Port(port.id(), port.input(), port.material())).toList();
        if (!node.recipe().equals(recipe.id()) || !active.equals(recipe.ports())) {
            var ports = new ArrayList<>(recipe.ports());
            node.ports().stream().filter(port -> !node.portEnabled(port.id())).forEach(ports::add);
            bind(node.withPorts(ports, "").withRecipe(recipe.id()));
        }
        if (status.getString().isEmpty()) message("mcpl.graph.recipe_bound");
    }

    private void bind(Node node) {
        replace(node);
        reconsider.remove(node.id());
        reconsiderDownstream(node.id());
        source = null;
        startingWire = false;
        select(node, null);
        refreshPreview();
    }

    static Component recipeLabel(Choice recipe) {
        if (recipe.id().equals(GraphRecipes.FILTERED_PUMP.toString())) return Component.translatable("mcpl.pump.pipe");
        if (GraphRecipes.isMembranePumpRecipe(recipe.id())) {
            return Component.translatable("mcpl.pump.membrane", recipe.ports().getLast().material().name());
        }
        String in = recipe.ports().stream().filter(Port::input).map(port -> port.material().name().getString())
              .collect(java.util.stream.Collectors.joining(" + "));
        String out = recipe.ports().stream().filter(port -> !port.input()).map(port -> port.material().name().getString())
              .collect(java.util.stream.Collectors.joining(" + "));
        return Component.literal(in + " → " + out);
    }

    private void editSelectedPort() {
        var node = selectedNode();
        if (node == null) return;
        if (node.external()) {
            chooseFace(node);
        } else if (node.rotaryMode() != null) {
            chooseRotaryMode(node);
        } else {
            var byproduct = selectedByproduct(node);
            if (byproduct != null) toggleDiscard(node, byproduct);
            else if (!node.ports().isEmpty() && !node.recipe().isEmpty()) {
                replace(node.withRecipe(""));
                reconsiderDownstream(node.id());
                refreshPreview();
                if (status.getString().isEmpty()) message("mcpl.graph.auto_recipe_enabled");
            }
        }
    }

    private void chooseRotaryMode(Node node) {
        var options = new ArrayList<GraphPickerWindow.Option<RotaryMode>>();
        for (var mode : RotaryMode.values()) options.add(new GraphPickerWindow.Option<>(mode, GraphPanel.modeLabel(mode), mode.name()));
        if (!node.recipe().isEmpty()) options.add(new GraphPickerWindow.Option<>(null, Component.translatable("mcpl.graph.auto_recipe"), "auto"));
        showPicker("mcpl.rotary.configure", "mcpl.graph.search_recipe", options, mode ->
              bind(mode == null ? node.withRecipe("") : node.withRotaryMode(mode)));
    }

    private void chooseFace(Node node) {
        var automaticNodes = GraphDefinition.downstream(links, previewAutoInputs);
        screen.addWindow(new LineSideWindow(screen, node, energyFaces,
              id -> automaticPort(id, automaticNodes),
              inferredPorts::contains,
              side -> nodesOnFace(side.getSerializedName(), node.id()),
              side -> {
                  String face = side.getSerializedName();
                  replace(node.withPorts(node.ports(), face));
                  status = Component.translatable("mcpl.side.face_selected", Component.translatable("mcpl.side.face." + face));
              }));
    }

    private String nextFace(Node node) {
        var faces = RelativeSide.values();
        int start = -1;
        for (int i = 0; i < faces.length; i++) if (faces[i].getSerializedName().equals(node.face())) start = i;
        String sharedFace = "";
        for (int i = 1; i <= faces.length; i++) {
            String face = faces[(start + i) % faces.length].getSerializedName();
            if (!freeFace(face, node)) continue;
            if (nodesOnFace(face, node.id()).stream().noneMatch(other -> other.externalMedium() == node.externalMedium())) return face;
            if (sharedFace.isEmpty()) sharedFace = face;
        }
        return sharedFace;
    }

    private boolean freeFace(String face, Node node) {
        return nodesOnFace(face, node.id()).stream()
              .allMatch(binding -> GraphDefinition.canShareFace(node, false, binding, inferredPorts.contains(binding.id())));
    }

    private List<Node> nodesOnFace(String face, int id) {
        return nodes.stream().filter(node -> node.id() != id && node.external() && node.face().equals(face)).toList();
    }

    private void openEnergyFaces() {
        if (screen.getWindows().isEmpty()) {
            status = Component.empty();
            screen.addWindow(new LineSideWindow(screen, energyFaces));
        }
    }

    private Port selectedByproduct(Node node) {
        return node != null && isByproduct(node, portKey) ? node.port(portKey) : null;
    }

    private static boolean isByproduct(Node node, String port) {
        var output = node.port(port);
        return !node.external() && output != null && !output.input()
              && (node.machine() == Machine.SEPARATING || node.machine() == Machine.REACTING || node.machine() == Machine.SAWING)
              && node.ports().stream().filter(candidate -> !candidate.input()).count() == 2;
    }

    private void toggleDiscard(Node node, Port byproduct) {
        boolean discard = byproduct.overflow();
        boolean overflow = !byproduct.discard() && !byproduct.overflow();
        if (discard && node.ports().stream().noneMatch(port -> !port.input() && port != byproduct && !port.discard())) {
            message("mcpl.graph.keep_one_output");
            return;
        }
        try {
            var ports = node.ports().stream().map(port -> port == byproduct ? new Port(port.id(), false, port.material(), discard, overflow) : port).toList();
            replace(node.withPorts(ports, node.face()));
            refreshNodeButtons();
            message(discard ? "mcpl.graph.discard_byproduct" : overflow ? "mcpl.graph.overflow_byproduct" : "mcpl.graph.retain_byproduct");
        } catch (IllegalArgumentException error) {
            message("mcpl.error.protected_material");
        }
    }

    private GraphDefinition draft() {
        return GraphDraft.compile(Minecraft.getInstance().level, name.trim(), nodes, links, energyFaces, inferredPorts, reconsider);
    }

    private void clearDisconnectedAutomaticInlets() {
        nodes.replaceAll(node -> node.kind() == Kind.INPUT && inferredPorts.contains(node.id()) && !node.ports().isEmpty()
              && links.stream().noneMatch(link -> link.from() == node.id()) ? node.withPorts(List.of(), node.face()) : node);
    }

    private void refreshPreview() {
        clearDisconnectedAutomaticInlets();
        status = Component.empty();
        problems = Map.of();
        previewAutoInputs = Set.of();
        try {
            var planned = draft();
            nodes.clear();
            nodes.addAll(planned.nodes());
            previewAutoInputs = planned.automaticInputs();
            reconsider.clear();
        } catch (GraphDraft.Problem problem) {
            var preview = GraphDraft.preview(Minecraft.getInstance().level, nodes, links, inferredPorts, reconsider);
            nodes.clear();
            nodes.addAll(preview.nodes());
            previewAutoInputs = preview.automaticInputs();
            problems = preview.problems().stream().collect(java.util.stream.Collectors.groupingBy(GraphDraft.Problem::node));
        } catch (IllegalArgumentException error) {
            status = Component.translatable("mcpl.graph.invalid_draft").append(" · ").append(error.getMessage());
        }
        knownMaterials = GraphDraft.knownMaterials(nodes, links, inferredPorts);
        refreshNodeButtons();
    }

    private void apply() {
        if (!canSubmit() || !commitPriority()) return;
        try {
            menu.requestGraph(draft(), revision, forcedRemovals);
            submit();
        } catch (GraphDraft.Problem problem) {
            showProblem(problem);
        } catch (IllegalArgumentException error) {
            status = Component.translatable("mcpl.graph.invalid_draft").append(" · ").append(error.getMessage());
        }
    }

    private void copy() {
        if (!commitPriority()) return;
        try {
            Minecraft.getInstance().keyboardHandler.setClipboard(new LineBlueprint(draft()).encode());
            message("mcpl.blueprint.copied");
        } catch (GraphDraft.Problem problem) {
            showProblem(problem);
        } catch (IllegalArgumentException error) {
            message("mcpl.graph.invalid_draft");
        }
    }

    private void showProblem(GraphDraft.Problem problem) {
        select(find(problem.node()), problem.port());
        status = problemLabel(problem);
    }

    GraphDraft.Problem nodeProblem(int node) { return primary(problems.getOrDefault(node, List.of())); }

    GraphDraft.Problem portProblem(int node, String port) {
        if (port == null) return null;
        return primary(problems.getOrDefault(node, List.of()).stream().filter(problem -> port.equals(problem.port())).toList());
    }

    private GraphDraft.Problem primary(List<GraphDraft.Problem> issues) {
        for (var issue : issues) if (!issue.waitingOnUpstream()) return issue;
        return issues.isEmpty() ? null : issues.getFirst();
    }

    GraphDraft.Problem wireProblem(Link wire) {
        return problems.getOrDefault(wire.to(), List.of()).stream()
              .filter(problem -> problem.wire() != null && wire.sameEndpoints(problem.wire())).findFirst().orElse(null);
    }

    boolean waitingForFeed(Node node) {
        return node.kind() == Kind.INPUT && previewAutoInputs.contains(node.id()) && nodeProblem(node.id()) == null;
    }

    private GraphMaterial reportedMaterial(GraphDraft.Problem problem) {
        var wire = problem.wire();
        if (wire == null || problem.material() == null) return null;
        var known = knownMaterials.getOrDefault(wire.from(), Map.of()).get(wire.fromPort());
        return problem.material().equals(known) ? known : null;
    }

    String problemDetail(GraphDraft.Problem problem) {
        if (problem == null) return null;
        return switch (problem.key()) {
            case "mcpl.graph.draft_missing_input", "mcpl.graph.draft_unconnected_port" -> "mcpl.graph.status_missing_link";
            case "mcpl.graph.draft_waiting_upstream" -> "mcpl.graph.status_waiting_upstream";
            case "mcpl.graph.draft_conflict" -> "mcpl.graph.status_no_match";
            case "mcpl.graph.draft_recipe_combination" -> "mcpl.graph.status_no_match";
            case "mcpl.graph.draft_ambiguous_recipe" -> "mcpl.graph.status_choose_recipe";
            default -> "mcpl.graph.waiting_match";
        };
    }

    private Component problemLabel(GraphDraft.Problem problem) {
        if (problem.waitingOnUpstream()) return Component.translatable(problem.key(), nodeTitle(problem.upstream()));
        var material = reportedMaterial(problem);
        if (material != null) return Component.translatable("mcpl.graph.draft_rejects_material", nodeTitle(problem.node()), material.name());
        return Component.translatable(problem.key(), nodeTitle(problem.node()));
    }

    private Component nodeTitle(int id) {
        var node = find(id);
        if (node == null) return Component.literal("#" + id);
        return node.external() ? GraphPanel.externalTitle(node.kind(), node.externalMedium()) : machineTitle(node.machine());
    }

    private void openBlueprints() {
        if (screen.getWindows().isEmpty()) {
            boolean canClear = !nodes.isEmpty() || !menu.graphDefinition().nodes().isEmpty();
            screen.addWindow(new GraphBlueprintWindow(screen, this::copy, this::paste, this::builtin, canClear, this::confirmClear));
        }
    }

    private void confirmClear() {
        if (!canSubmit()) return;
        GuiConfirmationDialog.show(screen, Component.translatable("mcpl.blueprint.clear_confirm"), () -> {
            if (!canSubmit()) return;
            menu.requestGraph(GraphDefinition.EMPTY, revision, Set.of());
            submit();
        }, GuiConfirmationDialog.DialogType.DANGER);
    }

    private void paste() {
        if (!canSubmit()) return;
        String text = Minecraft.getInstance().keyboardHandler.getClipboard().trim();
        try {
            LineBlueprint.decode(text);
            menu.requestBlueprint(text, revision);
            submit();
        } catch (IllegalArgumentException | com.google.gson.JsonParseException error) {
            message("mcpl.blueprint.invalid");
        }
    }

    private void builtin(String id) {
        if (!canSubmit()) return;
        menu.requestBlueprint(LineBlueprint.builtin(id).encode(), revision);
        submit();
    }

    private boolean canSubmit() {
        if (submitted) return false;
        if (menu.view().getBoolean("frozen")) message("mcpl.graph.frozen");
        else if (menu.view().getLong("session") == 0) message("mcpl.graph.syncing");
        else return true;
        return false;
    }

    private void submit() {
        submitted = true;
        submitDeadline = Util.getMillis() + 10_000;
        status = Component.translatable("mcpl.graph.sending");
    }

    private void message(String key) {
        submitted = false;
        status = Component.translatable(key);
    }

    public void draw(GuiGraphics graphics, int mx, int my) {
        if (submitted) {
            var view = menu.view();
            String result = view.getString("result");
            if (view.getBoolean("frozen") || "mcpl.graph.frozen".equals(result)) {
                message("mcpl.graph.frozen");
            } else if ("mcpl.graph.applied".equals(result) && view.getLong("graph_revision") > revision) {
                load();
                status = Component.translatable(result);
            } else if ("mcpl.graph.retune_busy".equals(result) || "mcpl.graph.clear_busy".equals(result) || result.startsWith("mcpl.graph.draft_")) {
                submitted = false;
                showProblem(new GraphDraft.Problem(result, Integer.parseInt(view.getString("result_node"))));
            } else if ("mcpl.graph.rejected".equals(result) || "mcpl.graph.stale".equals(result)) {
                submitted = false;
                status = Component.translatable(result);
                if (view.contains("graph_error")) status = status.copy().append(" ").append(view.getString("graph_error"));
            } else if (Util.getMillis() >= submitDeadline) {
                message("mcpl.graph.apply_timeout");
            }
        }
        int left = screen.getGuiLeft(), top = screen.getGuiTop();
        GraphPanel.PortPin active = GraphPanel.pin(find(selected), portKey);
        var automaticNodes = GraphDefinition.downstream(links, previewAutoInputs);
        GraphPanel.drawEditor(graphics, screen.font(), nodes, links, left, top, mx - left, my - top, selected, source, active, selectedWire,
              automaticNodes, inferredPorts, this);
        var font = screen.font();
        graphics.drawString(font, Component.translatable("mcpl.graph.canvas_help"), 8, 26, 0xff444444, false);
        if (selectedWire != null) {
            graphics.drawString(font, Component.translatable("mcpl.graph.priority_title"), 8, 222, 0xff333333, false);
        }
        var selectedNode = find(selected);
        Component note = status;
        var issue = selectedNode == null ? selectedWire == null ? null : wireProblem(selectedWire)
              : portKey == null ? nodeProblem(selected) : portProblem(selected, portKey);
        if (note.getString().isEmpty() && issue != null) note = problemLabel(issue);
        if (note.getString().isEmpty() && selectedNode != null) {
            note = automaticPort(selected, automaticNodes) ? Component.translatable("mcpl.graph.auto_item_selected")
                  : selectedNode.external() && !selectedNode.ports().isEmpty()
                  ? Component.translatable(inferredPorts.contains(selected) ? "mcpl.graph.auto_material" : "mcpl.graph.fixed_material")
                        .append(" · ").append(selectedNode.externalPort().material().name())
                        .append(" · ").append(Component.translatable("mcpl.side.face." + selectedNode.face()))
                  : selectedNode.external() ? Component.translatable("mcpl.graph.auto_material") : machineTitle(selectedNode.machine()).copy()
                        .append(" · ").append(Component.translatable(selectedNode.recipe().isEmpty()
                              ? "mcpl.graph.auto_recipe" : "mcpl.graph.locked_recipe"));
        }
        if (note.getString().isEmpty()) {
            note = selectedWire == null ? Component.translatable("mcpl.graph.energy_selected", energyFaces.size(), RelativeSide.values().length)
                  : Component.translatable("mcpl.graph.link_help");
        }
        graphics.drawString(font, font.plainSubstrByWidth(note.getString(), screen.getXSize() - 16), 8, 238, 0xff333333, false);
    }

    public void tooltip(GuiGraphics graphics, int x, int y) {
        int localX = x - screen.getGuiLeft();
        int localY = y - screen.getGuiTop();
        var pin = GraphPanel.portAt(nodes, localX, localY);
        var wire = GraphPanel.linkAt(nodes, links, localX, localY);
        if (GraphPanel.preferPin(pin, wire, localX, source != null)) {
            graphics.renderComponentTooltip(screen.font(), pinTooltip(pin), x, y);
        } else if (wire != null) {
            var issue = wireProblem(wire);
            var detail = issue == null ? Component.translatable("mcpl.graph.link_help") : problemLabel(issue);
            graphics.renderComponentTooltip(screen.font(), List.of(GraphPanel.priorityLabel(wire), detail), x, y);
        } else {
            var node = GraphPanel.hit(nodes, localX, localY);
            var issue = node == null ? null : nodeProblem(node.id());
            if (issue != null) graphics.renderTooltip(screen.font(), problemLabel(issue), x, y);
        }
    }

    List<Component> pinTooltip(GraphPanel.PortPin pin) {
        var node = pin.node();
        var port = node.port(pin.port().id());
        var material = knownMaterials.getOrDefault(node.id(), Map.of()).get(pin.port().id());
        var issue = portProblem(node.id(), pin.port().id());
        String key = pin.port().input() ? "mcpl.graph.kind.INPUT" : "mcpl.graph.kind.OUTPUT";
        String role = switch (pin.port().id()) {
            case GraphRecipes.SECOND_IN -> "mcpl.graph.extra_input";
            case GraphRecipes.SECONDARY -> "mcpl.graph.secondary_output";
            default -> key;
        };
        var label = Component.translatable(role).append(" · ").append(issue != null ? Component.translatable(problemDetail(issue))
              : port == null ? Component.translatable("mcpl.graph.auto_material")
              : material == null ? Component.translatable(node.external() ? "mcpl.graph.auto_items" : "mcpl.graph.waiting_match")
              : material.name());
        if (port != null) label.append(port.discard() ? " ×" : port.overflow() ? " ↘" : "");
        var tooltip = new ArrayList<Component>();
        tooltip.add(label);
        if (material == null) {
            var media = Component.literal("");
            for (var medium : pin.port().media().stream().sorted().toList()) {
                if (!media.getSiblings().isEmpty()) media.append(" / ");
                media.append(medium.nameLabel());
            }
            tooltip.add(media);
        }
        if (!node.portEnabled(pin.port().id())) {
            tooltip.add(Component.translatable("mcpl.rotary.inactive"));
        } else if (issue != null) {
            tooltip.add(problemLabel(issue));
            if ("mcpl.graph.draft_missing_input".equals(issue.key())) tooltip.add(Component.translatable("mcpl.graph.missing_input_help"));
        } else if (isByproduct(node, pin.port().id())) {
            tooltip.add(Component.translatable("mcpl.graph.byproduct_hint"));
        }
        return tooltip;
    }

    public static Component machineTitle(Machine type) {
        return type.device() == null ? Component.translatable("block.mekanism.thermal_evaporation_controller")
              : type.device().item().getDescription();
    }
}
