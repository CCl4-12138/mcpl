package cn.mcpl.client.screen;

import cn.mcpl.client.graph.GraphPanel;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.integration.mekanism.MekDevices.Type;
import cn.mcpl.line.menu.LineMenu;
import cn.mcpl.machine.TowerAssembly;
import net.minecraft.world.level.material.Fluid;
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
import mekanism.client.gui.element.tab.GuiEnergyTab;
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

/** 蒸馏节点的汇总管理与单塔维护共用同一份服务端快照。 */
final class LineTowerPanel {
    static final int WIDTH = 244;
    private static final int VISIBLE_TOWERS = 5;
    private static final int TEXT = 0xff333333;

    private final LineMenu menu;
    private final VariableCapacityFluidTank input;
    private final VariableCapacityFluidTank output;
    private final List<MekanismButton> rows = new ArrayList<>();
    private GraphDefinition.Node graphNode;
    private CompoundTag current = new CompoundTag();
    private CompoundTag nodeBuffers = new CompoundTag();
    private CompoundTag lastView;
    private List<CompoundTag> entries = List.of();
    private boolean overview, inherit, initialized, mixed;
    private int installed;
    private long totalPower, produced, temperature, paid, requested;
    private boolean metered;
    private int selectedId;
    private int firstRow;
    private int assemblyHeight = TowerAssembly.MIN_HEIGHT;
    private int count = 1;
    private int lastPower;
    private GuiTextField powerField;
    private MekanismButton takeAll;
    private MekanismButton powerButton, dismantleButton, forceDismantleButton, recoveryButton, previous, next;

    LineTowerPanel(LineMenu menu) {
        this.menu = menu;
        input = VariableCapacityFluidTank.input(() -> visualCapacity(true), stack -> true, null);
        output = VariableCapacityFluidTank.output(() -> visualCapacity(false), stack -> true, null);
    }

    void select(GraphDefinition.Node selection) {
        graphNode = selection;
        overview = true;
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
        addWidget.accept(new GuiEnergyTab(screen, () -> List.of(LineDashboard.energyUsage(tankView().getLong("energy_used")))));
        addWidget.accept(gauge(screen, true, 14));
        addWidget.accept(gauge(screen, false, 133));
        addWidget.accept(new LineTankDumpButton(screen, graphNode, graphNode.port(GraphDefinition.IN), 13, 91));
        addWidget.accept(new LineTankDumpButton(screen, graphNode, graphNode.port(GraphDefinition.OUT), 132, 91));
        addWidget.accept(button(screen, 175, 26, 61, Component.translatable("mcpl.tower.build"), () -> {
            if (screen.getWindows().isEmpty()) screen.addWindow(new AssemblyWindow(screen));
        }));
        addWidget.accept(button(screen, 175, 5, 61, label(overview ? "single" : "overview"), () -> {
            overview = !overview;
            screen.refreshTowerPanel();
        }));
        if (overview) {
            initialized = false;
            addOverview(screen, addWidget);
            lastView = null;
            sync();
            return;
        }
        addWidget.accept(new GuiSlot(SlotType.NORMAL, screen, 78, 62)
              .stored(() -> current.getBoolean("heater") ? new ItemStack(Type.HEATER.item()) : ItemStack.EMPTY)
              .hover(slot -> List.of(Component.translatable("block.mekanism.resistive_heater"), heatHint(Component.translatable("mcpl.tower.heater_help"), current.getDouble("heater_excess")),
                    Component.translatable("mcpl.buffer.item_shortcut")))
              .setRenderHover(true).click((element, x, y) -> useHeaterSlot()));
        powerField = new GuiTextField(screen, 47, 103, 56, 15);
        powerField.setMaxLength(6);
        powerField.setInputValidator(c -> c >= '0' && c <= '9');
        powerField.setEnterHandler(this::setPower);
        addWidget.accept(powerField);
        powerButton = button(screen, 108, 103, 47, Component.translatable("mcpl.tower.set_power"), this::setPower);
        powerButton.setTooltip(Tooltip.create(Component.translatable("mcpl.tower.power_limit", TowerAssembly.MAX_POWER)));
        addWidget.accept(powerButton);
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
        recoveryButton = button(screen, 175, 180, 61, Component.translatable("mcpl.tower.single_tanks"), () -> openRecovery.accept(selectedId));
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
        return new GuiFluidGauge(() -> tank, () -> List.of(tank), style, screen, x, 48, 18, 42) {
            @Override public List<Component> getTooltipText() {
                var name = GraphPanel.materialLabel(menu, graphNode, graphNode.port(key));
                var amount = Component.translatable("mcpl.gauge.amount", tankView().getLong(key), capacity(isInput));
                return List.of(Component.translatable(isInput ? "mcpl.graph.buffer_input" : "mcpl.tower.total_output", name),
                      amount, GraphPanel.bufferFlow(menu, graphNode, graphNode.port(key)));
            }
            @Override public void onClick(double x, double y, int button) {
                screen.openGraphTanks(graphNode, 0, key);
            }
        };
    }

    void sync() {
        var view = menu.view();
        if (view == lastView) return;
        lastView = view;
        var matches = new ArrayList<CompoundTag>();
        var source = view.getCompound("graph_nodes").getCompound(Integer.toString(graphNode.id()));
        nodeBuffers = source;
        for (Tag tag : source.getList("towers", Tag.TAG_COMPOUND)) {
            var entry = (CompoundTag) tag;
            matches.add(entry);
        }
        entries = matches;
        if (overview) {
            updateTank(input, true);
            updateTank(output, false);
            mixed = false;
            installed = 0;
            totalPower = produced = temperature = paid = requested = 0;
            takeAll.setTooltip(Tooltip.create(heatHint(label("take_all"), heaterLoss())));
            metered = !entries.isEmpty();
            for (var entry : entries) {
                temperature += Math.round(entry.getDouble("temperature"));
                produced += Math.min(Long.MAX_VALUE - produced, entry.getLong("produced"));
                metered &= entry.contains("paid_tick") && entry.contains("requested_tick");
                paid += Math.min(Long.MAX_VALUE - paid, entry.getLong("paid_tick"));
                requested += Math.min(Long.MAX_VALUE - requested, entry.getLong("requested_tick"));
                if (!entry.getBoolean("heater")) continue;
                if (installed > 0 && totalPower != entry.getLong("power") * installed) mixed = true;
                installed++;
                totalPower += entry.getLong("power");
            }
            // 运行中快照持续刷新，只在进入总览时初始化草稿，避免覆盖玩家输入。
            if (!initialized) {
                int preset = source.getInt("heater_default");
                inherit = preset >= 0;
                long[] powers = entries.stream().filter(e -> e.getBoolean("heater")).mapToLong(e -> e.getLong("power")).distinct().toArray();
                powerField.setText(inherit ? Integer.toString(preset) : powers.length > 1 ? "" : Long.toString(powers.length == 1 ? powers[0] : 100));
                initialized = true;
            }
            powerButton.setMessage(label(inherit ? "inherit" : "once"));
            return;
        }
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
        double lost = tower.getDouble("tower_excess") + tower.getDouble("heater_excess");
        dismantleButton.setTooltip(Tooltip.create(heatHint(Component.translatable(blocked ? "mcpl.error.tower_full" : "mcpl.tip.discard_heat"), blocked ? 0 : lost)));
        forceDismantleButton.setTooltip(Tooltip.create(heatHint(Component.translatable("mcpl.tip.discard_heat"), lost)));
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

    private CompoundTag tankView() { return nodeBuffers; }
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

    int selectedTower() { return overview ? 0 : selectedId; }

    private boolean useHeaterSlot() {
        if (selectedId == 0) return false;
        int take = LineScreen.slotTakeOptions();
        if (take != 0 || menu.getCarried().isEmpty()) {
            if (!current.getBoolean("heater")) return false;
            send(LineMenu.DETACH, selectedId, 0, take);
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
        return graphNode.port(input ? GraphDefinition.IN : GraphDefinition.OUT).material().fluid();
    }

    private void send(int action, int target, int amount, int options) {
        if (menu.view().getLong("session") == 0) return;
        PacketDistributor.sendToServer(menu.request(action, LineMenu.GRAPH_TARGET + graphNode.id(),
              action == LineMenu.ASSEMBLE ? amount : target, options));
    }

    void draw(GuiGraphics graphics, Font font) {
        centered(graphics, font, Component.translatable("block.mekanism.thermal_evaporation_controller"), 85, 9, 160);
        centered(graphics, font, recipeLabel(), 83, 39, 156);
        graphics.fill(171, 46, 172, 222, 0xff969696);
        if (overview) {
            centered(graphics, font, label("installed", installed, entries.size()), 82, 54, 98);
            if (!entries.isEmpty()) centered(graphics, font, label("average", temperature / entries.size()), 82, 69, 98);
            if (metered) drawPayment(graphics, font, 82, paid, requested);
            else centered(graphics, font, label("total", LineDashboard.compactCount(totalPower)), 82, 84, 98);
            centered(graphics, font, Component.translatable("mcpl.tower.produced", LineDashboard.compactCount(produced)), 82, 105, 96);
            centered(graphics, font, label(mixed ? "mixed" : "each"), 205, 74, 65);
            int draft = powerValue(powerField);
            centered(graphics, font, draft < 0 ? label("invalid") : label("estimate", LineDashboard.compactCount(installed * draft)), 205, 148, 68);
        } else if (selectedId == 0) {
            centered(graphics, font, Component.translatable("mcpl.tower.empty"), 87, 87, 98);
        } else {
            centered(graphics, font, Component.literal(Math.round(current.getDouble("temperature")) + " K"), 87, 51, 90);
            if (current.contains("paid_tick") && current.contains("requested_tick")) {
                drawPayment(graphics, font, 87, current.getLong("paid_tick"), current.getLong("requested_tick"));
            } else {
                centered(graphics, font, label("supplied", current.getLong("supplied"), current.getLong("power")), 87, 84, 96);
            }
            centered(graphics, font, Component.translatable("mcpl.tower.produced", LineDashboard.compactCount(current.getLong("produced"))), 48, 122, 80);
        }
        centered(graphics, font, LineDashboard.energyUsage(tankView().getLong("energy_used")), 126, 122, 76);
        centered(graphics, font, Component.translatable("mcpl.tower.count", entries.size(), TowerAssembly.MAX_PER_NODE), 205, 167, 72);
        String result = result();
        if (!result.isEmpty()) centered(graphics, font, Component.translatable(result), 86, 133, 156);
    }

    private static void drawPayment(GuiGraphics graphics, Font font, int x, long paid, long requested) {
        centered(graphics, font, label("payment", LineDashboard.compactCount(paid)), x, 81, 96);
        centered(graphics, font, label("requested", LineDashboard.compactCount(requested)), x, 92, 96);
    }

    private Component recipeLabel() {
        return GraphPanel.materialLabel(menu, graphNode, graphNode.port(GraphDefinition.IN)).copy().append(" → ")
              .append(GraphPanel.materialLabel(menu, graphNode, graphNode.port(GraphDefinition.OUT)));
    }

    private String result() {
        var view = menu.view();
        if (view.getBoolean("frozen")) return "mcpl.error.frozen";
        String resultKey = Integer.toString(graphNode.id());
        return resultKey.equals(view.getString("result_node")) ? view.getString("result") : "";
    }

    private static MekanismButton button(LineScreen screen, int x, int y, int width, Component title, Runnable action) {
        return new MekanismButton(screen, x, y, width, 16, title, (element, mouseX, mouseY) -> { action.run(); return true; }, null);
    }

    private static void centered(GuiGraphics graphics, Font font, Component text, int x, int y, int width) {
        // 长数值优先缩放，保留右端的单位。
        LineMachinePanel.centered(graphics, font, text, x, y, width);
    }

    private double heaterLoss() {
        return entries.stream().mapToDouble(entry -> entry.getDouble("heater_excess")).sum();
    }

    /** 单拆加热器时塔体保留，拆整座塔时两部分余热都要计入。 */
    private static Component heatHint(Component title, double heat) {
        return heat <= 0 ? title : title.copy().append("\n").append(Component.translatable("mcpl.loss.heat",
              String.format(java.util.Locale.ROOT, "%.3g", heat)).withStyle(net.minecraft.ChatFormatting.YELLOW));
    }

    private static Component label(String key, Object... args) {
        return Component.translatable("mcpl.tower." + key, args);
    }

    private static int powerValue(GuiTextField field) {
        try {
            int power = Integer.parseInt(field.getText());
            if (power >= 0 && power <= TowerAssembly.MAX_POWER) return power;
        } catch (NumberFormatException ignored) {
            // 混合功率或输入尚未完成时禁止提交。
        }
        return -1;
    }

    private void addOverview(LineScreen screen, Consumer<GuiElement> add) {
        add.accept(new GuiSlot(SlotType.NORMAL, screen, 176, 49)
              .stored(() -> installed > 0 ? new ItemStack(Type.HEATER.item(), installed) : ItemStack.EMPTY)
              .hover(slot -> List.of(heatHint(label("batch_help"), heaterLoss()))).setRenderHover(true).click((element, x, y) -> {
                  send(menu.getCarried().isEmpty() ? LineMenu.HEAT_RETURN : LineMenu.HEAT_FILL, TowerAssembly.MAX_PER_NODE, 0, 0);
                  return true;
              }));
        takeAll = button(screen, 195, 50, 41, label("take_all"), () -> send(LineMenu.HEAT_RETURN, 0, 0, 0));
        add.accept(takeAll);
        powerField = new GuiTextField(screen, 175, 85, 61, 15);
        powerField.setMaxLength(6);
        powerField.setInputValidator(ch -> ch >= '0' && ch <= '9');
        powerField.setEnterHandler(this::applyAll);
        add.accept(powerField);
        powerButton = button(screen, 175, 105, 61, Component.empty(), () -> {
            inherit = !inherit;
            powerButton.setMessage(label(inherit ? "inherit" : "once"));
        });
        powerButton.setTooltip(Tooltip.create(label("inherit_help")));
        add.accept(powerButton);
        var apply = button(screen, 175, 125, 61, label("apply_all"), this::applyAll);
        apply.setTooltip(Tooltip.create(label("power_limit", TowerAssembly.MAX_POWER)));
        add.accept(apply);
    }

    private void applyAll() {
        int power = powerValue(powerField);
        if (power >= 0) send(LineMenu.HEAT_ALL, inherit ? 1 : 0, 0, power);
    }

    /** 加热器随塔材一并提交，功率按单座塔填写。 */
    private final class AssemblyWindow extends GuiWindow {
        private static final int WIDTH = 218;
        private static final int HEIGHT = 181;
        private boolean heated;
        private final GuiTextField watts;

        AssemblyWindow(LineScreen screen) {
            super(screen, (LineTowerPanel.WIDTH - WIDTH) / 2, 8, WIDTH, HEIGHT, WindowType.UNSPECIFIED);
            adjustment(screen, 9, 23, "−", () -> assemblyHeight = Math.max(TowerAssembly.MIN_HEIGHT, assemblyHeight - LineScreen.adjustmentStep()));
            adjustment(screen, WIDTH - 29, 23, "+", () -> assemblyHeight = Math.min(TowerAssembly.MAX_HEIGHT, assemblyHeight + LineScreen.adjustmentStep()));
            adjustment(screen, 9, 42, "−", () -> count = Math.max(1, count - LineScreen.adjustmentStep()));
            adjustment(screen, WIDTH - 29, 42, "+", () -> count = Math.min(TowerAssembly.MAX_PER_NODE, count + LineScreen.adjustmentStep()));
            watts = new GuiTextField(screen, relativeX + 144, relativeY + 106, 62, 15);
            watts.setMaxLength(6);
            watts.setInputValidator(ch -> ch >= '0' && ch <= '9');
            int preset = nodeBuffers.getInt("heater_default");
            watts.setText(Integer.toString(preset >= 0 ? preset : 100));
            watts.active = false;
            addChild(watts);
            addChild(new MekanismButton(screen, relativeX + 10, relativeY + 106, 129, 16, label("cold"), (btn, x, y) -> {
                heated = !heated;
                watts.active = heated;
                btn.setMessage(label(heated ? "heated" : "cold"));
                return true;
            }, null));
            addChild(button(screen, relativeX + (WIDTH - 90) / 2, relativeY + 144, 90, Component.translatable("mcpl.control.assemble"),
                  () -> {
                      if (!heated) send(LineMenu.ASSEMBLE, 0, count, assemblyHeight);
                      else if (powerValue(watts) >= 0) send(LineMenu.ASSEMBLE_HEATED, count, 0, powerValue(watts) << 5 | assemblyHeight);
                  }));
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
            if (heated) {
                var heater = new ItemStack(Type.HEATER.item());
                int have = menu.slots.stream().filter(slot -> LineMenu.isPlayerSlot(slot.index) && ItemStack.isSameItemSameComponents(slot.getItem(), heater))
                      .mapToInt(slot -> slot.getItem().getCount()).sum();
                centered(graphics, font, powerValue(watts) < 0 ? label("invalid") : label("parts_heat", have, count, count * powerValue(watts)),
                      relativeX + WIDTH / 2, relativeY + 127, WIDTH - 12);
            }
            String result = result();
            if (!result.isEmpty()) centered(graphics, font, Component.translatable(result), relativeX + WIDTH / 2, relativeY + 165, WIDTH - 12);
        }
    }
}
