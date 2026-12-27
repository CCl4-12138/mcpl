package cn.mcpl.client.screen;

import cn.mcpl.client.graph.GraphPanel;
import cn.mcpl.core.DeviceIdentity;
import cn.mcpl.core.DeviceSlot;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDraft;
import cn.mcpl.graph.GraphMaterial.Medium;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.line.menu.LineMenu;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import mekanism.api.chemical.ChemicalStack;
import mekanism.client.gui.element.GuiElement;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.gauge.GaugeType;
import mekanism.client.gui.element.gauge.GuiChemicalGauge;
import mekanism.client.gui.element.gauge.GuiFluidGauge;
import mekanism.client.gui.element.progress.GuiProgress;
import mekanism.client.gui.element.progress.ProgressType;
import mekanism.client.gui.element.slot.GuiSlot;
import mekanism.client.gui.element.slot.SlotType;
import mekanism.client.gui.element.tab.GuiEnergyTab;
import mekanism.common.capabilities.chemical.VariableCapacityChemicalTank;
import mekanism.common.capabilities.fluid.VariableCapacityFluidTank;
import mekanism.common.tile.component.config.DataType;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Tooltip;
import cn.mcpl.line.device.DeviceRemovalPlan;
import cn.mcpl.persistence.DeviceSpecSaves;
import cn.mcpl.storage.ItemPlan;
import mekanism.common.util.text.EnergyDisplay;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

/** 组织机器节点的物料、设备和升级页面，并把升级草稿交给升级页管理。 */
final class LineMachinePanel {
    static final int WIDTH = 240;
    static final int HEIGHT = 238;
    private static final int TIERS_PER_PAGE = 5;
    private static final int LABEL = 0xff333333;
    /** 表示当前显示的节点标签页。 */
    private enum Tab { MATERIALS, EQUIPMENT, UPGRADES, RUN }

    private final LineMenu menu;
    private final List<Consumer<CompoundTag>> tankUpdates = new ArrayList<>();
    private CompoundTag displayedTanks;
    private GraphDefinition.Node graphNode;
    private MachineNodeView nodeView;
    private LineMachineUpgrades upgrades;
    private Tab tab = Tab.MATERIALS;
    private int tierPage;
    private MachineReport report;
    LineMachinePanel(LineMenu menu) { this.menu = menu; }

    void select(GraphDefinition.Node node) {
        graphNode = node;
        nodeView = new MachineNodeView(menu, node.id(), node.machine().device());
        report = new MachineReport(nodeView);
        upgrades = new LineMachineUpgrades(nodeView, report);
        tab = Tab.MATERIALS;
        tierPage = 0;
    }

    boolean refreshNode(GraphDefinition graph) {
        for (var node : graph.nodes()) {
            if (node.id() == graphNode.id() && node.machine() == graphNode.machine()) {
                graphNode = node;
                return true;
            }
        }
        return false;
    }

    int targetNode() { return nodeView.target(); }

    private CompoundTag state() { return nodeView.state(); }

    private MekDevices.Type type() { return nodeView.type(); }

    void addWidgets(LineScreen screen, Consumer<GuiElement> addWidget) {
        tankUpdates.clear();
        displayedTanks = null;
        addWidget.accept(new GuiEnergyTab(screen, () -> List.of(LineDashboard.energyUsage(state().getLong("energy_used")))));
        for (var page : Tab.values()) {
            var button = addButton(screen, addWidget, tabX(page), 24, tabWidth(page), Component.translatable("mcpl.machine.tab." + page.name()), () -> {
                tab = page;
                screen.refreshMachinePanel();
            });
            button.active = tab != page;
            if (page == Tab.UPGRADES && !upgrades.available()) button.visible = false;
        }
        switch (tab) {
            case MATERIALS -> {
                addMaterialPorts(screen, addWidget, true);
                addMaterialPorts(screen, addWidget, false);
                if (graphNode.rotaryMode() != null) {
                    var mode = graphNode.rotaryMode();
                    addButton(screen, addWidget, 94, 48, 52, GraphPanel.modeLabel(mode),
                          () -> send(LineMenu.ROTARY_MODE, targetNode(), 0, mode.opposite().ordinal()))
                          .setTooltip(net.minecraft.client.gui.components.Tooltip.create(
                                Component.translatable("mcpl.rotary.switch", GraphPanel.modeLabel(mode.opposite()))));
                }
                syncTanks();
            }
            case EQUIPMENT -> addEquipment(screen, addWidget);
            case RUN -> report.addWidgets(screen, addWidget);
            case UPGRADES -> upgrades.addWidgets(screen, addWidget);
        }
    }

    private void addEquipment(LineScreen screen, Consumer<GuiElement> addWidget) {
        var variants = equipmentVariants();
        addPageControls(screen, addWidget, tierPage, variants.size(), TIERS_PER_PAGE, page -> tierPage = page);
        int first = tierPage * TIERS_PER_PAGE;
        int visible = Math.min(TIERS_PER_PAGE, variants.size() - first);
        for (int rank = first; rank < first + visible; rank++) {
            var selected = variants.get(rank);
            int x = machineX(rank - first, visible);
            addWidget.accept(new GuiSlot(SlotType.NORMAL, screen, x - 9, 60) {
                @Override public boolean mouseClicked(double mouseX, double mouseY, int button) {
                    if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT && menu.getCarried().isEmpty()
                          && mouseX >= getX() + borderSize() && mouseY >= getY() + borderSize()
                          && mouseX < getRight() - borderSize() && mouseY < getBottom() - borderSize()) {
                        useMachineSlot(selected, LineMenu.REMOVE_HALF);
                        return true;
                    }
                    return super.mouseClicked(mouseX, mouseY, button);
                }

                @Override protected void drawContents(GuiGraphics graphics) {
                    int count = nodeView.stackInfo(DeviceSlot.encode(selected), null).count();
                    if (count > 0) LineScreen.renderSlotItem(gui(), graphics, new ItemStack(type().item(selected)),
                          relativeX + 1, relativeY + 1, count == 1 ? null : Integer.toString(count));
                }
            }
                  .hover(slot -> machineTooltip(selected)).setRenderHover(true)
                  .click((element, mx, my) -> useMachineSlot(selected, LineScreen.slotTakeOptions() == 0 ? 0 : LineMenu.REMOVE_TO_BACKPACK)));
        }
        if (type().supportsFactories()) addInstaller(screen, addWidget);
    }

    private static void addPageControls(LineScreen screen, Consumer<GuiElement> addWidget, int page, int count, int pageSize,
          IntConsumer selectPage) {
        if (count <= pageSize) return;
        addButton(screen, addWidget, 174, 44, 13, Component.literal("‹"), () -> {
            selectPage.accept(page - 1);
            screen.refreshMachinePanel();
        }).active = page > 0;
        addButton(screen, addWidget, 215, 44, 13, Component.literal("›"), () -> {
            selectPage.accept(page + 1);
            screen.refreshMachinePanel();
        }).active = (page + 1) * pageSize < count;
    }

    void sync() {
        if (tab == Tab.UPGRADES) upgrades.sync();
        syncTanks();
    }

    private void syncTanks() {
        var view = menu.view();
        if (tankUpdates.isEmpty() || displayedTanks == view) return;
        displayedTanks = view;
        var state = state();
        tankUpdates.forEach(update -> update.accept(state));
    }

    private List<GraphDraft.Pin> materialPorts(boolean input) {
        return GraphDraft.pins(graphNode).stream().filter(port -> port.input() == input)
              .sorted(Comparator.comparing(port -> port.media().iterator().next())).toList();
    }

    private static int materialX(boolean input, int index, int count) {
        return (input ? 8 : 133) + 99 * (2 * index + 1) / (2 * count);
    }

    private void addMaterialPorts(LineScreen screen, Consumer<GuiElement> addWidget, boolean input) {
        var ports = materialPorts(input);
        for (int i = 0; i < ports.size(); i++) {
            var port = graphNode.port(ports.get(i).id());
            if (port == null || !graphNode.portEnabled(port.id())) continue;
            int x = materialX(input, i, ports.size()) - 9;
            if (port.material().medium() == Medium.ITEM) {
                screen.addGraphSlot(addWidget, graphNode, port, x, 74);
            } else {
                var type = input ? (i == 0 ? DataType.INPUT : DataType.INPUT_2) : i == 0 ? DataType.OUTPUT_1 : DataType.OUTPUT_2;
                addTankGauge(screen, addWidget, port, x, GaugeType.STANDARD.with(type));
            }
        }
    }

    private void addTankGauge(LineScreen screen, Consumer<GuiElement> addWidget, GraphDefinition.Port port, int x, GaugeType style) {
        var target = graphNode;
        int y = 63;
        int height = 30;
        String key = port.id();
        String capacity = key + "_capacity";
        if (port.material().medium() == Medium.FLUID) {
            var tank = VariableCapacityFluidTank.input(() -> (int) state().getLong(capacity), stack -> true, null);
            tankUpdates.add(current -> tank.setStack(new FluidStack(port.material().fluid(),
                  (int) Math.min(current.getLong(key), current.getLong(capacity)))));
            var gauge = new GuiFluidGauge(() -> tank, () -> List.of(tank), style, screen, x, y, 18, height) {
                @Override public List<Component> getTooltipText() { return tankTooltip(target, port); }
                @Override public void onClick(double x, double y, int button) { screen.openGraphTanks(target, 0, key); }
            };
            addWidget.accept(gauge);
        } else {
            var tank = VariableCapacityChemicalTank.createAllValid(() -> state().getLong(capacity), null);
            tankUpdates.add(current -> tank.setStack(new ChemicalStack(port.material().chemical(),
                  Math.min(current.getLong(key), current.getLong(capacity)))));
            var gauge = new GuiChemicalGauge(() -> tank, () -> List.of(tank), style, screen, x, y, 18, height) {
                @Override public List<Component> getTooltipText() { return tankTooltip(target, port); }
                @Override public void onClick(double x, double y, int button) { screen.openGraphTanks(target, 0, key); }
            };
            addWidget.accept(gauge);
        }
        addWidget.accept(new LineTankDumpButton(screen, target, port, x - 1, y + height + 1));
    }

    private List<Component> tankTooltip(GraphDefinition.Node target, GraphDefinition.Port port) {
        var view = state();
        return List.of(GraphPanel.materialLabel(menu, target, port),
              Component.translatable("mcpl.gauge.amount", view.getLong(port.id()), view.getLong(port.id() + "_capacity")),
              GraphPanel.bufferFlow(menu, target, port));
    }

    private void addInstaller(LineScreen screen, Consumer<GuiElement> addWidget) {
        addWidget.accept(new GuiSlot(SlotType.NORMAL, screen, 12, 103) {
            @Override protected void drawContents(GuiGraphics graphics) {
                CompoundTag preview = installer();
                int stock = preview.getInt("stock");
                if (stock > 0) LineScreen.renderSlotItem(gui(), graphics, new ItemStack(MekDevices.factoryInstaller(preview.getInt("from"))),
                      relativeX + 1, relativeY + 1, stock == 1 ? null : Integer.toString(stock));
            }
        }
              .hover(slot -> List.of(Component.translatable("mcpl.factory.installer_help"),
                    Component.translatable("mcpl.factory.installer_stock", installer().getInt("stock"), installer().getInt("reserved"))))
              .setRenderHover(true)
              .click((element, mx, my) -> {
                  int take = LineScreen.slotTakeOptions();
                  boolean withdraw = take != 0 || menu.getCarried().isEmpty();
                  send(withdraw ? LineMenu.FACTORY_WITHDRAW : LineMenu.FACTORY_DEPOSIT, targetNode(), 0, withdraw ? take : -1);
                  return true;
              }));
        addWidget.accept(new GuiProgress(() -> {
            var view = installer();
            return (double) view.getInt("progress") / Math.max(1, view.getInt("duration"));
        }, ProgressType.INSTALLING, screen, 39, 105));
    }

    private boolean useMachineSlot(DeviceIdentity rank, int options) {
        if (options == 0 && !menu.getCarried().isEmpty()) {
            if (!menu.getCarried().is(type().item(rank))) return false;
            send(LineMenu.NODE_INSTALL, targetNode(), 0, -1);
            return true;
        }
        int count = nodeView.stackInfo(DeviceSlot.encode(rank), null).count();
        if (count > 0) send(LineMenu.STACK_REMOVE, targetNode(), count, DeviceSlot.encode(rank) | options);
        return true;
    }

    private List<DeviceIdentity> equipmentVariants() {
        return type().identities();
    }

    private static int tabX(Tab page) { return 73 + 41 * page.ordinal(); }
    private static int tabWidth(Tab page) { return 39; }
    private static int machineX(int rank, int visible) { return WIDTH / 2 + 44 * rank - 22 * (visible - 1); }
    static Component tierLabel(DeviceIdentity identity) {
        int tier = identity.factoryTier();
        if (identity.large()) return Component.translatable("mcpl.machine.large_variant");
        if (identity.advancedPump()) return Component.translatable("mcpl.machine.advanced_pump_variant");
        return Component.translatableWithFallback("mcpl.factory.tier." + tier,
              Component.translatable("mcpl.machine.extra_tier", tier).getString());
    }

    private CompoundTag installer() { return state().getCompound("installers"); }
    private List<Component> machineTooltip(DeviceIdentity rank) {
        var stack = nodeView.stackInfo(DeviceSlot.encode(rank), null);
        var tooltip = new ArrayList<>(List.of(new ItemStack(type().item(rank)).getHoverName(),
              Component.translatable("mcpl.machine.stack_summary", tierLabel(rank), stack.count(), stack.idle(), stack.count() * rank.channels()),
              Component.translatable("mcpl.machine.slot_help"), Component.translatable("mcpl.machine.slot_recover"),
              Component.translatable("mcpl.machine.slot_recover_limit"),
              Component.translatable("mcpl.machine.slot_energy_loss")));
        if (stack.count() > 0) {
            tooltip.add(2, report.summary(rank));
            var item = cn.mcpl.integration.mekanism.MekMachineItems.standard(type(), rank, 1);
            int max = item.getMaxStackSize();
            int shift = ItemPlan.backpack(net.minecraft.client.Minecraft.getInstance().player.getInventory()).giveUpTo(item, stack.count());
            var groups = new ArrayList<CompoundTag>();
            for (var tag : state().getList("groups", net.minecraft.nbt.Tag.TAG_COMPOUND)) {
                var group = (CompoundTag) tag;
                if (DeviceSpecSaves.menuSpec(group).identity().equals(rank)) groups.add(group);
            }
            addRemovalLoss(tooltip, groups, "left", Math.min(max, stack.count()));
            addRemovalLoss(tooltip, groups, "right", Math.min(max, Math.ceilDiv(stack.count(), 2)));
            addRemovalLoss(tooltip, groups, "shift", shift);
        }
        if (rank.large()) {
            tooltip.add(2, Component.translatable("mcpl.machine.large_weight", rank.weight()));
        }
        return tooltip;
    }

    /** 与服务端按相同顺序选取设备组，Shift 只计算背包能接收的台数。 */
    private void addRemovalLoss(List<Component> tooltip, List<CompoundTag> groups, String gesture, int count) {
        if (count <= 0) return;
        var selected = DeviceRemovalPlan.select(groups, count, group -> group.getInt("idle"), group -> group.getInt("count"));
        long capacity = menu.view().getLong("capacity");
        for (var entry : selected.entrySet()) capacity -= type().capacity(DeviceSpecSaves.menuSpec(entry.getKey())) * entry.getValue();
        long loss = cn.mcpl.graph.LinePort.ENERGY.amount(menu.view()) - capacity;
        if (loss >= 0 && menu.view().getBoolean("upgrade_energy_fraction") && loss < Long.MAX_VALUE) loss++;
        if (loss > 0) tooltip.add(Component.translatable("mcpl.loss." + gesture, count,
              EnergyDisplay.of(loss).getTextComponent()).withStyle(net.minecraft.ChatFormatting.RED));
    }

    private void send(int action, int target, int count, int options) {
        if (menu.view().getLong("session") != 0) PacketDistributor.sendToServer(menu.request(action, target, count, options));
    }

    static MekanismButton addButton(LineScreen screen, Consumer<GuiElement> addWidget, int x, int y, int width,
          Component label, Runnable action) {
        var button = new MekanismButton(screen, x, y, width, 12, label, (element, mx, my) -> {
            action.run();
            return true;
        }, null);
        addWidget.accept(button);
        return button;
    }

    void drawBackground(GuiGraphics graphics, int x, int y) {
        if (tab == Tab.UPGRADES) upgrades.drawBackground(graphics, x, y);
    }

    void draw(GuiGraphics graphics, Font font) {
        centered(graphics, font, Component.translatable("block.mekanism." + type().key()), WIDTH / 2, 8, WIDTH - 12);
        int tabLeft = tabX(tab);
        graphics.fill(tabLeft, 36, tabLeft + tabWidth(tab), 38, 0xff478271);
        switch (tab) {
            case MATERIALS -> drawMaterials(graphics, font);
            case EQUIPMENT -> drawEquipment(graphics, font);
            case UPGRADES -> upgrades.draw(graphics, font);
            case RUN -> report.draw(graphics, font, graphNode);
        }
        String power = LineDashboard.energyUsage(state().getLong("energy_used")).getString();
        int powerX = WIDTH - 8 - font.width(power);
        graphics.drawString(font, power, powerX, 138, 0xff333333, false);
        graphics.fill(8, 140, 12, 144, stateColor());
        int available = statusWidth(font, power);
        Component status = status(available, font);
        if (status != null) {
            String message = status.getString();
            if (font.width(message) > available) {
                message = font.plainSubstrByWidth(message, Math.max(0, available - font.width("…"))) + "…";
            }
            graphics.drawString(font, message, 16, 138, 0xff333333, false);
        }
    }

    private void drawMaterials(GuiGraphics graphics, Font font) {
        // 混装设备周期可能不同，箭头仅表示状态，不伪造统一进度。
        int color = stateColor();
        graphics.fill(111, 77, 123, 81, color);
        for (int i = 0; i < 6; i++) graphics.fill(122 + i, 73 + i, 123 + i, 85 - i, color);
        for (boolean input : new boolean[]{true, false}) {
            centered(graphics, font, Component.translatable(input ? "mcpl.machine.material_input" : "mcpl.machine.material_output"),
                  input ? 57 : 182, 46, 106);
            var ports = materialPorts(input);
            for (int i = 0; i < ports.size(); i++) {
                var pin = ports.get(i);
                var port = graphNode.port(pin.id());
                int x = materialX(input, i, ports.size());
                boolean enabled = graphNode.portEnabled(pin.id());
                if (!enabled) {
                    graphics.fill(x - 9, 63, x + 9, 93, 0xff909090);
                    graphics.renderOutline(x - 9, 63, 18, 30, 0xff717171);
                }
                Component label = port != null && enabled ? GraphPanel.materialLabel(menu, graphNode, port)
                      : pin.media().iterator().next().nameLabel();
                centered(graphics, font, label, x, 105, 107 / ports.size() - 4);
            }
        }
    }

    private int stateColor() {
        return switch (state().getString("reason")) {
            case "running" -> 0xff428438;
            case "power", "power_limited" -> 0xff386699;
            case "input" -> 0xffae8527;
            case "output" -> 0xffb45e21;
            case "recipe" -> 0xffae3535;
            default -> 0xff656565;
        };
    }

    private void drawEquipment(GuiGraphics graphics, Font font) {
        var variants = equipmentVariants();
        int first = tierPage * TIERS_PER_PAGE;
        int visible = Math.min(TIERS_PER_PAGE, variants.size() - first);
        for (int i = 0; i < visible; i++) {
            centered(graphics, font, tierLabel(variants.get(first + i)), machineX(i, visible), 82, 42);
        }
        int channels = variants.stream().mapToInt(v -> nodeView.stackInfo(DeviceSlot.encode(v), null).count() * v.channels()).sum();
        centered(graphics, font, Component.translatable("mcpl.machine.channels", channels), variants.size() > TIERS_PER_PAGE ? 86 : WIDTH / 2, 46, 150);
        drawPage(graphics, font, tierPage, variants.size(), TIERS_PER_PAGE);
        if (type().supportsFactories()) {
            graphics.fill(12, 95, 228, 96, 0xff9d9d9d);
            var view = installer();
            int from = view.getInt("from");
            int reserved = view.getInt("reserved");
            Component label = view.getInt("stock") == 0 ? Component.translatable("mcpl.factory.insert_installer")
                  : Component.translatable("mcpl.factory.from_to", tierLabel(DeviceIdentity.standard(from)), tierLabel(DeviceIdentity.standard(from + 1)));
            if (reserved > 0) label = label.copy().append(" · ").append(Component.translatable("mcpl.pool.device_count", reserved));
            String status = view.getString("status");
            label(graphics, font, label, 58, status.isEmpty() ? 109 : 103, 168);
            if (!status.isEmpty()) label(graphics, font, Component.translatable(status), 58, 115, 168);
        }
        var view = menu.view();
        var limits = Component.translatable("mcpl.machine.node_device_count", nodeView.stackInfo(MachineNodeView.ALL_TIERS, null).count(), view.getInt("node_device_limit"))
              .append(" · ").append(Component.translatable("mcpl.machine.controller_device_count", view.getInt("device_slots_used"), view.getInt("device_limit")));
        centered(graphics, font, limits, WIDTH / 2, 126, WIDTH - 16);
    }

    private static void drawPage(GuiGraphics graphics, Font font, int page, int count, int pageSize) {
        if (count > pageSize) {
            centered(graphics, font, Component.literal((page + 1) + "/" + Math.ceilDiv(count, pageSize)), 201, 46, 26);
        }
    }

    /** 状态从 16 开始，耗电右侧留 8 像素，中间间隔 5 像素。绘制与悬停共用。 */
    private static int statusWidth(Font font, String power) {
        return Math.max(0, WIDTH - 16 - 8 - 5 - font.width(power));
    }

    private Component status(int available, Font font) {
        var view = menu.view();
        if (view.getBoolean("frozen")) return Component.translatable("mcpl.error.frozen");
        String result = view.getString("result");
        String key = Integer.toString(graphNode.id());
        if (!key.equals(view.getString("result_node"))) result = "";
        else if (view.contains("result_detail")) {
            var detail = ComponentSerialization.CODEC.parse(NbtOps.INSTANCE, view.get("result_detail")).result();
            if (detail.isPresent()) return detail.get();
        }
        if (result.startsWith("mcpl.error.") && !result.equals("mcpl.error.pool_shortage")) return Component.translatable(result);
        Component upgradeStatus = upgrades.status(tab == Tab.UPGRADES);
        if (upgradeStatus != null) return upgradeStatus;
        if (tab == Tab.UPGRADES && upgrades.available()) return upgrades.planSummary();
        String reason = state().getString("reason");
        if (reason.isEmpty()) return result.isEmpty() ? null : Component.translatable(result);
        var message = Component.translatable("mcpl.reason." + reason);
        String next = state().getString("next");
        if (!next.isEmpty()) message.append(" · ").append(Component.translatable("mcpl.next." + next));
        // 只缩短运行诊断，保留优先级更高的操作回执和升级错误。
        if (font.width(message) > available) {
            String prefix = reason.equals("filter") || reason.equals("membrane") ? "mcpl.run.reason." : "mcpl.card.reason.";
            var compact = Component.translatable(prefix + reason);
            if (font.width(compact) < font.width(message)) return compact;
        }
        return message;
    }

    void statusTooltip(GuiGraphics graphics, Font font, int left, int top, int mouseX, int mouseY) {
        if (tab == Tab.RUN && mouseX >= left + 8 && mouseX < left + WIDTH - 8 && mouseY >= top + 58 && mouseY < top + 137) {
            report.tooltip(graphics, font, graphNode, mouseX, mouseY);
            return;
        }
        if (mouseX < left + 8 || mouseY < top + 137 || mouseY >= top + 148) return;
        int available = statusWidth(font, LineDashboard.energyUsage(state().getLong("energy_used")).getString());
        if (mouseX >= left + 16 + available) return;
        Component message = status(Integer.MAX_VALUE, font);
        var diagnostic = menu.view().getCompound("graph_diagnostics").getCompound(Integer.toString(graphNode.id()));
        var lines = new ArrayList<Component>();
        if (message != null) lines.add(message);
        if (diagnostic.getBoolean("also_power")) lines.add(Component.translatable("mcpl.reason.power").withStyle(net.minecraft.ChatFormatting.YELLOW));
        var ports = diagnostic.getCompound("ports");
        for (var port : graphNode.ports()) {
            if (!graphNode.portEnabled(port.id()) || !ports.getCompound(port.id()).getBoolean("blocked")) continue;
            lines.add(GraphPanel.materialLabel(menu, graphNode, port).copy().append(" · ")
                  .append(Component.translatable(port.input() ? "mcpl.tip.short" : "mcpl.tip.full").withStyle(net.minecraft.ChatFormatting.RED)));
        }
        if (!lines.isEmpty() && (lines.size() > 1 || message == null || font.width(message) > available)) {
            graphics.renderComponentTooltip(font, lines, mouseX, mouseY);
        }
    }

    static void centered(GuiGraphics graphics, Font font, Component text, int x, int y, int width) {
        // 等级和升级名必须与各自的槽居中对齐。先缩小长译名，超长资源包文本再截断。
        float scale = Math.max(0.75F, Math.min(1F, (float) width / Math.max(1, font.width(text))));
        String label = font.plainSubstrByWidth(text.getString(), (int) (width / scale));
        graphics.pose().pushPose();
        graphics.pose().translate(x, y + (1F - scale) * font.lineHeight / 2, 0);
        graphics.pose().scale(scale, scale, 1F);
        graphics.drawString(font, label, -font.width(label) / 2, 0, LABEL, false);
        graphics.pose().popPose();
    }

    static void label(GuiGraphics graphics, Font font, Component text, int x, int y, int width) {
        graphics.drawString(font, font.plainSubstrByWidth(text.getString(), width), x, y, LABEL, false);
    }
}
