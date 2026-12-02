package cn.mcpl.client;

import cn.mcpl.game.GraphDefinition;
import cn.mcpl.game.LineFlow.Node;
import net.minecraft.world.level.material.Fluid;
import cn.mcpl.game.LineMenu;
import cn.mcpl.game.TowerAssembly;
import cn.mcpl.integration.MekDevices.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import mekanism.client.gui.GuiUtils;
import mekanism.client.gui.element.GuiElement;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.gauge.GaugeType;
import mekanism.client.gui.element.gauge.GuiFluidGauge;
import mekanism.client.gui.element.slot.GuiSlot;
import mekanism.client.gui.element.slot.SlotType;
import mekanism.client.gui.element.text.GuiTextField;
import mekanism.client.gui.element.window.GuiConfirmationDialog;
import mekanism.client.gui.element.window.GuiConfirmationDialog.DialogType;
import mekanism.client.gui.element.window.GuiWindow;
import mekanism.common.capabilities.fluid.VariableCapacityFluidTank;
import mekanism.common.inventory.container.SelectedWindowData.WindowType;
import mekanism.common.tile.component.config.DataType;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.network.PacketDistributor;

final class LineTowerPanel {
    static final int WIDTH = 244;
    private static final int VISIBLE_TOWERS = 5;
    private static final int TEXT = 0xff333333;

    private final LineMenu menu;
    private final VariableCapacityFluidTank input;
    private final VariableCapacityFluidTank output;
    private final List<MekanismButton> rows = new ArrayList<>();
    private Node node;
    private GraphDefinition.Node graphNode;
    private CompoundTag current = new CompoundTag();
    private CompoundTag nodeBuffers = new CompoundTag();
    private CompoundTag lastView;
    private List<CompoundTag> entries = List.of();
    private int selectedId;
    private int firstRow;
    private int assemblyHeight = TowerAssembly.MIN_HEIGHT;
    private int count = 1;
    private int lastPower;
    private GuiTextField powerField;
    private MekanismButton powerButton, dismantleButton, forceDismantleButton, recoveryButton, previous, next;

    LineTowerPanel(LineMenu menu) {
        this.menu = menu;
        input = VariableCapacityFluidTank.input(() -> visualCapacity(true), stack -> true, null);
        output = VariableCapacityFluidTank.output(() -> visualCapacity(false), stack -> true, null);
    }

    void select(Node selection) {
        node = selection;
        graphNode = null;
        resetSelection();
    }

    void select(GraphDefinition.Node selection) {
        graphNode = selection;
        node = null;
        resetSelection();
    }

    private void resetSelection() {
        selectedId = 0;
        firstRow = 0;
        assemblyHeight = TowerAssembly.MIN_HEIGHT;
        count = 1;
    }

    void addWidgets(LineScreen screen, Consumer<GuiElement> addWidget, IntConsumer openRecovery) {
        rows.clear();
        addWidget.accept(gauge(screen, true, 14));
        addWidget.accept(gauge(screen, false, 133));
        addWidget.accept(new GuiSlot(SlotType.NORMAL, screen, 78, 62)
              .stored(() -> current.getBoolean("heater") ? new ItemStack(Type.HEATER.item()) : ItemStack.EMPTY)
              .hover(slot -> List.of(Component.translatable("block.mekanism.resistive_heater"), Component.translatable("mcpl.tower.heater_help")))
              .setRenderHover(true).click((element, x, y) -> useHeaterSlot()));
        powerField = new GuiTextField(screen, 47, 103, 56, 15);
        powerField.setMaxLength(6);
        powerField.setInputValidator(c -> c >= '0' && c <= '9');
        powerField.setEnterHandler(this::setPower);
        addWidget.accept(powerField);
        powerButton = button(screen, 108, 103, 47, Component.translatable("mcpl.tower.set_power"), this::setPower);
        powerButton.setTooltip(Tooltip.create(Component.translatable("mcpl.tower.power_limit", TowerAssembly.MAX_POWER)));
        addWidget.accept(powerButton);
        addWidget.accept(button(screen, 175, 26, 61, Component.translatable("mcpl.tower.build"), () -> {
            if (screen.getWindows().isEmpty()) screen.addWindow(new AssemblyWindow(screen));
        }));
        for (int i = 0; i < VISIBLE_TOWERS; i++) {
            int row = i;
            var widget = button(screen, 175, 48 + i * 19, 61, Component.empty(), () -> selectRow(row));
            rows.add(widget);
            addWidget.accept(widget);
        }
        previous = button(screen, 175, 145, 27, Component.literal("<"), () -> scroll(-1));
        next = button(screen, 209, 145, 27, Component.literal(">"), () -> scroll(1));
        addWidget.accept(previous);
        addWidget.accept(next);
        recoveryButton = button(screen, 175, 180, 61, Component.translatable(graphNode == null ? "mcpl.buffer.title"
              : "mcpl.tower.single_tanks"), () -> openRecovery.accept(selectedId));
        addWidget.accept(recoveryButton);
        dismantleButton = button(screen, 175, 197, 61, Component.translatable("mcpl.control.dismantle"), () -> send(LineMenu.DISMANTLE, selectedId, 0, 0));
        addWidget.accept(dismantleButton);
        forceDismantleButton = button(screen, 173, 214, 66, Component.translatable("mcpl.tower.force_dismantle"), () -> {
            if (selectedId == 0 || !screen.getWindows().isEmpty()) return;
            int id = selectedId;
            GuiConfirmationDialog.show(screen, Component.translatable("mcpl.tower.force_confirm", id),
                  () -> send(LineMenu.FORCE_DISMANTLE, id, 0, 0), DialogType.DANGER);
        });
        addWidget.accept(forceDismantleButton);
        current = new CompoundTag();
        lastView = null;
        sync();
    }

    private GuiFluidGauge gauge(LineScreen screen, boolean isInput, int x) {
        var tank = isInput ? input : output;
        var style = GaugeType.STANDARD.with(isInput ? DataType.INPUT : DataType.OUTPUT);
        String key = isInput ? GraphDefinition.IN : GraphDefinition.OUT;
        return new GuiFluidGauge(() -> tank, () -> List.of(tank), style, screen, x, 48, 18, 50) {
            @Override public List<Component> getTooltipText() {
                var name = new FluidStack(fluid(isInput), 1).getHoverName();
                var amount = Component.translatable("mcpl.gauge.amount", tankView().getLong(key), capacity(isInput));
                if (graphNode == null) return List.of(name, amount);
                return List.of(Component.translatable(isInput ? "mcpl.graph.buffer_input" : "mcpl.tower.total_output", name),
                      amount, GraphPanel.bufferFlow(menu, graphNode, graphNode.port(key)));
            }
            @Override public void onClick(double x, double y, int button) {
                if (graphNode != null) screen.openGraphTanks(graphNode, 0, key);
                else super.onClick(x, y, button);
            }
        };
    }

    void sync() {
        var view = menu.view();
        if (view == lastView) return;
        lastView = view;
        var matches = new ArrayList<CompoundTag>();
        var source = graphNode == null ? view : view.getCompound("graph_nodes").getCompound(Integer.toString(graphNode.id()));
        nodeBuffers = source;
        for (Tag tag : source.getList("towers", Tag.TAG_COMPOUND)) {
            var entry = (CompoundTag) tag;
            if (graphNode != null || entry.getInt("stage") == node.towerStage()) matches.add(entry);
        }
        entries = matches;
        var tower = new CompoundTag();
        for (var entry : entries) {
            if (entry.getInt("id") != selectedId) continue;
            tower = entry;
            break;
        }
        if (tower.isEmpty() && !entries.isEmpty()) tower = entries.getFirst();
        int oldId = selectedId;
        showTower(tower);
        int selectedIndex = entries.indexOf(tower);
        if (oldId != selectedId && selectedIndex >= 0 && (selectedIndex < firstRow || selectedIndex >= firstRow + VISIBLE_TOWERS)) {
            firstRow = selectedIndex;
        }
        firstRow = Math.min(firstRow, maxFirstRow());
        refreshRows();
    }

    private void showTower(CompoundTag tower) {
        boolean changed = current.getInt("id") != tower.getInt("id") || current.getBoolean("heater") != tower.getBoolean("heater");
        current = tower;
        selectedId = tower.getInt("id");
        updateTank(input, true);
        updateTank(output, false);
        int power = (int) tower.getLong("power");
        if (changed || power != lastPower || powerField.getText().isEmpty() && !powerField.isFocused()) {
            powerField.setText(tower.getBoolean("heater") ? Integer.toString(power) : "");
        }
        lastPower = power;
        powerField.active = powerButton.active = tower.getBoolean("heater");
        recoveryButton.active = selectedId != 0;
        dismantleButton.active = forceDismantleButton.active = selectedId != 0;
        boolean blocked = tower.getBoolean("busy") || tower.getLong("input") != 0 || tower.getLong("output") != 0;
        dismantleButton.setTooltip(Tooltip.create(Component.translatable(blocked ? "mcpl.error.tower_full" : "mcpl.tip.discard_heat")));
    }

    private void updateTank(VariableCapacityFluidTank tank, boolean isInput) {
        long amount = tankView().getLong(isInput ? GraphDefinition.IN : GraphDefinition.OUT), capacity = capacity(isInput);
        if (amount <= 0 || capacity <= 0) {
            tank.setStack(FluidStack.EMPTY);
            return;
        }
        amount = Math.min(amount, capacity);
        int displayAmount = capacity <= Integer.MAX_VALUE ? (int) amount
              : Math.max(1, (int) Math.round(amount / (double) capacity * Integer.MAX_VALUE));
        tank.setStack(new FluidStack(fluid(isInput), displayAmount));
    }

    private CompoundTag tankView() { return graphNode == null ? current : nodeBuffers; }
    private long capacity(boolean isInput) { return tankView().getLong(isInput ? "input_capacity" : "output_capacity"); }
    private int visualCapacity(boolean isInput) { return (int) Math.min(Integer.MAX_VALUE, capacity(isInput)); }

    private void selectRow(int row) {
        if (firstRow + row >= entries.size()) return;
        showTower(entries.get(firstRow + row));
        refreshRows();
    }

    private int maxFirstRow() { return Math.max(0, entries.size() - VISIBLE_TOWERS); }

    private void scroll(int delta) {
        firstRow = Math.clamp(firstRow + delta, 0, maxFirstRow());
        refreshRows();
    }

    private void refreshRows() {
        for (int i = 0; i < rows.size(); i++) {
            var button = rows.get(i);
            boolean present = firstRow + i < entries.size();
            button.visible = present;
            if (present) {
                var tower = entries.get(firstRow + i);
                button.active = tower.getInt("id") != selectedId;
                button.setMessage(Component.translatable("mcpl.tower.list_entry", tower.getInt("id"), tower.getInt("height")));
            }
        }
        previous.visible = next.visible = entries.size() > VISIBLE_TOWERS;
        previous.active = firstRow > 0;
        next.active = firstRow < maxFirstRow();
    }

    boolean installFromInventory(int slot) {
        if (selectedId == 0 || !menu.slots.get(slot).getItem().is(Type.HEATER.item())) return false;
        send(LineMenu.HEATER, selectedId, 0, slot);
        return true;
    }

    private boolean useHeaterSlot() {
        if (selectedId == 0) return false;
        if (menu.getCarried().isEmpty()) {
            if (!current.getBoolean("heater")) return false;
            send(LineMenu.DETACH, selectedId, 0, 0);
        } else {
            send(LineMenu.HEATER, selectedId, 0, -1);
        }
        return true;
    }

    private void setPower() {
        if (!current.getBoolean("heater") || powerField.getText().isEmpty()) return;
        try {
            int power = Integer.parseInt(powerField.getText());
            if (power >= 0 && power <= TowerAssembly.MAX_POWER) {
                send(LineMenu.POWER, selectedId, 0, power);
                return;
            }
        } catch (NumberFormatException ignored) {
            // A pasted value may not have passed the single-character filter.
        }
        powerField.setText(Long.toString(current.getLong("power")));
    }

    private Fluid fluid(boolean input) {
        return graphNode == null ? TowerAssembly.fluid(node.towerStage(), input)
              : graphNode.port(input ? GraphDefinition.IN : GraphDefinition.OUT).material().fluid();
    }

    private void send(int action, int target, int amount, int options) {
        if (menu.view().getLong("session") == 0) return;
        if (graphNode == null) PacketDistributor.sendToServer(menu.request(action, target, amount, options));
        else PacketDistributor.sendToServer(menu.request(action, LineMenu.GRAPH_TARGET + graphNode.id(),
              action == LineMenu.ASSEMBLE ? amount : target, options));
    }

    void draw(GuiGraphics graphics, Font font) {
        centered(graphics, font, graphNode == null ? Component.translatable("mcpl.graph.node." + node.key())
              : Component.translatable("block.mekanism.thermal_evaporation_controller"), WIDTH / 2, 9, WIDTH - 18);
        centered(graphics, font, new FluidStack(fluid(true), 1).getHoverName().copy().append(" → ")
              .append(new FluidStack(fluid(false), 1).getHoverName()), 83, 39, 156);
        graphics.fill(171, 46, 172, 222, 0xff969696);
        if (selectedId == 0) {
            centered(graphics, font, Component.translatable("mcpl.tower.empty"), 87, 87, 98);
        } else {
            centered(graphics, font, Component.literal(Math.round(current.getDouble("temperature")) + " K"), 87, 51, 90);
            centered(graphics, font, Component.translatable(current.getBoolean("heater") ? "mcpl.tower.supplied" : "mcpl.tower.no_heater",
                  current.getLong("supplied"), current.getLong("power")), 87, 84, 96);
            centered(graphics, font, Component.translatable("mcpl.tower.produced", current.getLong("produced")), 87, 122, 156);
        }
        centered(graphics, font, Component.translatable("mcpl.tower.count", entries.size(), TowerAssembly.MAX_PER_STAGE), 205, 167, 72);
        String result = result();
        if (!result.isEmpty()) centered(graphics, font, Component.translatable(result), 86, 133, 156);
    }

    private String result() {
        var view = menu.view();
        if (view.getBoolean("frozen")) return "mcpl.error.frozen";
        String resultKey = graphNode == null ? node.key() : Integer.toString(graphNode.id());
        return resultKey.equals(view.getString("result_node")) ? view.getString("result") : "";
    }

    private static MekanismButton button(LineScreen screen, int x, int y, int width, Component title, Runnable action) {
        return new MekanismButton(screen, x, y, width, 16, title, (element, mouseX, mouseY) -> { action.run(); return true; }, null);
    }

    private static void centered(GuiGraphics graphics, Font font, Component text, int x, int y, int width) {
        String label = font.plainSubstrByWidth(text.getString(), width);
        graphics.drawString(font, label, x - font.width(label) / 2, y, TEXT, false);
    }

    private final class AssemblyWindow extends GuiWindow {
        private static final int WIDTH = 218;
        private static final int HEIGHT = 137;

        AssemblyWindow(LineScreen screen) {
            super(screen, (LineTowerPanel.WIDTH - WIDTH) / 2, 8, WIDTH, HEIGHT, WindowType.UNSPECIFIED);
            adjustment(screen, 9, 23, "−", () -> assemblyHeight = Math.max(TowerAssembly.MIN_HEIGHT, assemblyHeight - LineScreen.adjustmentStep()));
            adjustment(screen, WIDTH - 29, 23, "+", () -> assemblyHeight = Math.min(TowerAssembly.MAX_HEIGHT, assemblyHeight + LineScreen.adjustmentStep()));
            adjustment(screen, 9, 42, "−", () -> count = Math.max(1, count - LineScreen.adjustmentStep()));
            adjustment(screen, WIDTH - 29, 42, "+", () -> count = Math.min(TowerAssembly.MAX_PER_STAGE, count + LineScreen.adjustmentStep()));
            addChild(button(screen, relativeX + (WIDTH - 90) / 2, relativeY + 106, 90, Component.translatable("mcpl.control.assemble"),
                  () -> send(LineMenu.ASSEMBLE, graphNode == null ? node.towerStage() : 0, count, assemblyHeight)));
        }

        private void adjustment(LineScreen screen, int x, int y, String label, Runnable action) {
            var control = button(screen, relativeX + x, relativeY + y, 20, Component.literal(label), action);
            control.setTooltip(LineScreen.adjustmentTooltip());
            addChild(control);
        }

        @Override public void renderForeground(GuiGraphics graphics, int mouseX, int mouseY) {
            super.renderForeground(graphics, mouseX, mouseY);
            var font = gui().font();
            centered(graphics, font, Component.translatable("mcpl.control.assemble"), relativeX + WIDTH / 2, relativeY + 8, 128);
            centered(graphics, font, Component.translatable("mcpl.tower.height", assemblyHeight), relativeX + WIDTH / 2, relativeY + 27, 107);
            centered(graphics, font, Component.translatable("mcpl.tower.quantity", count), relativeX + WIDTH / 2, relativeY + 46, 107);
            int y = relativeY + 63;
            for (var part : TowerAssembly.parts(assemblyHeight, count)) {
                var item = new ItemStack(part.item());
                int available = 0;
                for (var slot : menu.slots) {
                    if (LineMenu.isPlayerSlot(slot.index) && ItemStack.isSameItemSameComponents(item, slot.getItem())) {
                        available += slot.getItem().getCount();
                    }
                }
                GuiUtils.renderItem(graphics, item, relativeX + 17, y - 2, 0.8F, font, null, false);
                String quantity = available + " / " + part.count();
                int quantityX = WIDTH - 10 - font.width(quantity);
                graphics.drawString(font, font.plainSubstrByWidth(item.getHoverName().getString(), quantityX - 42), relativeX + 37, y, TEXT, false);
                graphics.drawString(font, quantity, relativeX + quantityX, y, available >= part.count() ? TEXT : 0xff962f2f, false);
                y += 14;
            }
            String result = result();
            if (!result.isEmpty()) centered(graphics, font, Component.translatable(result), relativeX + WIDTH / 2, relativeY + 125, WIDTH - 12);
        }
    }
}
