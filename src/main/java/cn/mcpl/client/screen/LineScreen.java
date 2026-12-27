package cn.mcpl.client.screen;

import cn.mcpl.McplMod;
import cn.mcpl.client.graph.GraphEditor;
import cn.mcpl.client.graph.GraphPanel;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.line.menu.LineMenu;
import cn.mcpl.line.processing.ProductionSettings;
import java.util.function.Consumer;
import java.util.List;
import java.util.function.Supplier;
import mekanism.client.SpecialColors;
import mekanism.client.gui.GuiMekanism;
import mekanism.client.gui.IGuiWrapper;
import mekanism.client.gui.element.GuiInsetElement;
import mekanism.client.gui.element.GuiElement;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.slot.SlotType;
import mekanism.client.gui.element.slot.GuiSlot;
import mekanism.client.gui.element.tab.GuiEnergyTab;
import mekanism.client.render.MekanismRenderer;
import mekanism.common.lib.transmitter.TransmissionType;
import mekanism.common.util.MekanismUtils;
import mekanism.common.util.MekanismUtils.ResourceType;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/** 管理控制器各页的布局、菜单交互和原生 Mek 控件。 */
@EventBusSubscriber(modid = McplMod.MOD_ID, value = Dist.CLIENT)
public final class LineScreen extends GuiMekanism<LineMenu> {
    static int adjustmentStep() {
        return (Screen.hasShiftDown() ? 8 : 1) * (Screen.hasControlDown() ? 5 : 1);
    }

    static int slotTakeOptions() {
        return Screen.hasShiftDown() ? LineMenu.TO_BACKPACK : 0;
    }

    static Tooltip adjustmentTooltip() {
        return Tooltip.create(Component.translatable("mcpl.control.adjustment_step"));
    }

    static void renderSlotItem(IGuiWrapper gui, GuiGraphics graphics, ItemStack stack, int x, int y, @Nullable String count) {
        var font = gui.font();
        int width = count == null ? 0 : font.width(count);
        if (width + 1 <= 16) {
            gui.renderItemWithOverlay(graphics, stack, x, y, 1, count);
            return;
        }
        gui.renderItemWithOverlay(graphics, stack, x, y, 1, null);
        float scale = 16F / (width + 1);
        var pose = graphics.pose();
        pose.pushPose();
        try {
            // Match Mek's slot decoration layer, above the icon and below popup windows.
            pose.translate(x + 16, y + 16, 175);
            pose.scale(scale, scale, 1);
            graphics.drawString(font, count, -width - 1, -font.lineHeight, 0xffffff, true);
        } finally {
            pose.popPose();
        }
    }

    /** 当前显示的控制器页面。 */
    private enum Page { CONTROLLER, FLOW, EDIT, MACHINE, TOWER }

    private final LineDashboard dashboard;
    private final LineMachinePanel machine;
    private final LineTowerPanel towers;
    private GraphEditor editor;
    private int tracedOutlet = -1;
    private ProductionSettings productionSettings;
    private GraphPanel.Mode flowMode = GraphPanel.Mode.FLOW;
    private MekanismButton flowEditButton;
    private MekanismButton pauseButton;
    private boolean checklistVisible;
    private Page page = Page.CONTROLLER;
    private TransmissionType sideMedium = TransmissionType.ITEM;
    private boolean debugVisible;
    private GraphDefinition displayedGraph = GraphDefinition.EMPTY;
    private GraphDefinition.Node selectedGraphTower;
    private static final int INK = 0xff263a3e;

    public LineScreen(LineMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        dashboard = new LineDashboard(menu);
        machine = new LineMachinePanel(menu);
        towers = new LineTowerPanel(menu);
        imageWidth = LineDashboard.width(menu.graphDefinition());
        imageHeight = LineDashboard.HEIGHT;
        inventoryLabelY = 138;
    }

    @SubscribeEvent
    public static void register(RegisterMenuScreensEvent event) {
        event.register(McplMod.LINE_MENU.get(), LineScreen::new);
    }

    @Override protected void init() {
        debugVisible = showDebug();
        imageWidth = switch (page) {
            case CONTROLLER -> LineDashboard.width(menu.graphDefinition());
            case MACHINE -> LineMachinePanel.WIDTH;
            case FLOW, EDIT -> GraphPanel.WIDTH;
            case TOWER -> LineTowerPanel.WIDTH;
        };
        imageHeight = switch (page) {
            case CONTROLLER -> LineDashboard.HEIGHT + (debugVisible ? 18 : 0);
            case TOWER -> LineDashboard.HEIGHT;
            case MACHINE -> LineMachinePanel.HEIGHT;
            case FLOW -> GraphPanel.HEIGHT;
            case EDIT -> GraphEditor.HEIGHT;
        };
        menu.setPlayerSlotsVisible(page != Page.FLOW && page != Page.EDIT);
        menu.positionPlayerSlots(page == Page.CONTROLLER || page == Page.MACHINE ? LineDashboard.inventoryX(imageWidth) : 9);
        super.init();
    }

    @Override protected void addGuiElements() {
        super.addGuiElements();
        if (page == Page.CONTROLLER) {
            dashboard.addGauges(this, this::addRenderableWidget);
            var sides = new GuiInsetElement<>(MekanismUtils.getResource(ResourceType.GUI, "configuration.png"), this, menu, -26, 17, 26, 18, true) {
                @Override protected void colorTab(GuiGraphics graphics) { MekanismRenderer.color(graphics, SpecialColors.TAB_CONFIGURATION); }
                @Override public void onClick(double x, double y, int button) { openSides(sideMedium); }
            };
            sides.setTooltip(Tooltip.create(Component.translatable("mcpl.tab.sides")));
            addRenderableWidget(sides);
            var redstone = new GuiInsetElement<>(MekanismUtils.getResource(ResourceType.GUI, "redstone_control_disabled.png"), this, menu,
                  getXSize(), 137, 26, 18, false) {
                @Override protected void colorTab(GuiGraphics graphics) { MekanismRenderer.color(graphics, SpecialColors.TAB_REDSTONE_CONTROL); }
                @Override protected ResourceLocation getOverlay() {
                    return menu.view().getBoolean("redstone") ? MekanismUtils.getResource(ResourceType.GUI, "redstone_control_high.png") : super.getOverlay();
                }
                @Override public void onClick(double x, double y, int button) { send(LineMenu.REDSTONE, 0, 0, 0); }
                @Override public void updateTooltip(int x, int y) {
                    setTooltip(Tooltip.create(Component.translatable(menu.view().getBoolean("redstone")
                          ? "mcpl.dashboard.redstone_on" : "mcpl.dashboard.redstone_off")));
                }
            };
            addRenderableWidget(redstone);
            addRenderableWidget(new GuiEnergyTab(this, () -> LineDashboard.energyTooltip(menu.view())));
            var pack = new GuiInsetElement<>(MekanismUtils.getResource(ResourceType.GUI, "configuration.png"), this, menu, -26, 47, 26, 18, true) {
                @Override protected void colorTab(GuiGraphics graphics) { MekanismRenderer.color(graphics, SpecialColors.TAB_CONFIGURATION); }
                @Override protected void drawBackgroundOverlay(GuiGraphics graphics) {
                    graphics.renderItem(mekanism.common.registries.MekanismBlocks.CARDBOARD_BOX.asItem().getDefaultInstance(),
                          getButtonX() + 1, getButtonY() + 1);
                }
                @Override public void onClick(double x, double y, int button) {
                    if (button == 0 && getWindows().isEmpty()) send(LineMenu.PACK, 0, 0, 0);
                }
            };
            pack.setTooltip(Tooltip.create(Component.translatable("mcpl.dashboard.pack_hint")));
            addRenderableWidget(pack);
            checklistVisible = menu.view().contains("equipment_target");
            int controlWidth = checklistVisible ? 51 : 79;
            int start = (imageWidth - 162) / 2;
            addNativeControl("mcpl.dashboard.flow", "mcpl.tab.overview", start, 119, controlWidth, () -> openPage(Page.FLOW));
            if (checklistVisible) {
                addNativeControl("mcpl.plan.list", "mcpl.plan.list_hint", start + 55, 119, 52, () -> {
                    if (getWindows().isEmpty()) addWindow(new EquipmentWindow(this, menu.view().getString("equipment_target"), null));
                });
            }
            pauseButton = addNativeControl("mcpl.dashboard.stop", "mcpl.control.pause", start + 162 - controlWidth, 119,
                  controlWidth, () -> send(LineMenu.PAUSE, 0, 0, 0));
            if (debugVisible) {
                addNativeControl("mcpl.debug.title", "mcpl.debug.hint", (imageWidth - 94) / 2, LineDashboard.HEIGHT - 3, 94, () -> {
                    if (getWindows().isEmpty() && showDebug()) addWindow(new LineDebugWindow(this));
                });
            }
        } else if (page == Page.FLOW) {
            addNativeControl("mcpl.navigation.controller", "mcpl.navigation.controller", 8, 10, 66, () -> openPage(Page.CONTROLLER));
            flowEditButton = addNativeControl("mcpl.graph.edit", "mcpl.graph.edit", 77, 10, 54, () -> {
                if (canEditGraph() && getWindows().isEmpty()) {
                    editor = new GraphEditor(this);
                    openPage(Page.EDIT);
                }
            });
            flowEditButton.active = canEditGraph();
            addNativeControl(flowMode.key(), "mcpl.views.help", 134, 10, 65, () -> {
                tracedOutlet = -1;
                flowMode = flowMode.next();
                openPage(Page.FLOW);
            });
            addNativeControl("mcpl.production.title", "mcpl.production.help", 202, 10, 58, () -> {
                if (getWindows().isEmpty()) addWindow(new ProductionWindow(this, tracedOutlet, productionSettings,
                      settings -> productionSettings = settings));
            });
            pauseButton = addNativeControl("mcpl.dashboard.stop", "mcpl.control.pause", 263, 10, 47, () -> send(LineMenu.PAUSE, 0, 0, 0));
        } else if (page == Page.EDIT) {
            editor.addWidgets(this::addRenderableWidget, () -> openPage(Page.FLOW));
        } else if (page == Page.MACHINE) {
            addNativeControl("mcpl.navigation.flow", "mcpl.navigation.flow", 8, 22, 62, () -> openPage(Page.FLOW));
            machine.addWidgets(this, this::addRenderableWidget);
        } else if (page == Page.TOWER) {
            addNativeControl("mcpl.navigation.flow", "mcpl.navigation.flow", 8, 21, 89, () -> openPage(Page.FLOW));
            addNativeControl("mcpl.tower.node_tanks", "mcpl.tower.node_tanks", 103, 21, 61, () -> openGraphTanks(selectedGraphTower, 0));
            towers.addWidgets(this, this::addRenderableWidget, id -> openGraphTanks(selectedGraphTower, id));
        }
    }

    void addGraphSlot(Consumer<GuiElement> addWidget, GraphDefinition.Node node, GraphDefinition.Port port, int x, int y) {
        final var item = port.material().item();
        boolean automatic = node.external() && menu.graphDefinition().automaticPort(node.id());
        addWidget.accept(new GuiSlot(SlotType.NORMAL, this, x, y) {
            @Override protected void drawContents(GuiGraphics graphics) {
                long count = graphCount(node, port.id());
                if (item.isEmpty() || count == 0 && (automatic || GraphPanel.materialPending(menu, node, port))) return;
                renderSlotItem(gui(), graphics, item, relativeX + 1, relativeY + 1, LineDashboard.compactCount(count));
            }
        }.hover(slot -> {
            var amount = Component.translatable("mcpl.gauge.item_amount", graphCount(node, port.id()), graphCount(node, port.id() + "_capacity"));
            if (node.external()) {
                var title = automatic ? Component.translatable(node.kind() == GraphDefinition.Kind.INPUT
                      ? "mcpl.graph.auto_item_inlet" : "mcpl.graph.auto_item_outlet") : GraphPanel.materialLabel(menu, node, port);
                var face = LineDashboard.faceLabel(node.face());
                var labels = automatic && !GraphPanel.materialPending(menu, node, port)
                      ? List.of(title, item.getHoverName(), amount, face) : List.of(title, amount, face);
                return LineDashboard.withStorageSource(menu, Integer.toString(node.id()), labels);
            }
            return List.of(GraphPanel.materialLabel(menu, node, port), amount, GraphPanel.bufferFlow(menu, node, port));
        })
          .setRenderHover(true).click((element, mx, my) -> {
              send(LineMenu.GRAPH_ITEM, node.portSelection(port), 0, slotTakeOptions());
              return true;
          }));
    }

    long graphCount(GraphDefinition.Node node, String key) {
        return menu.view().getCompound("graph_nodes").getCompound(Integer.toString(node.id())).getLong(key);
    }

    CompoundTag tankView(GraphDefinition.Node node, int tower) {
        var view = menu.view().getCompound("graph_nodes").getCompound(Integer.toString(node.id()));
        if (tower == 0) return view;
        var towers = view.getList("towers", Tag.TAG_COMPOUND);
        for (int i = 0; i < towers.size(); i++) {
            var entry = towers.getCompound(i);
            if (entry.getInt("id") == tower) return entry;
        }
        return new CompoundTag();
    }

    GuiSlot tankContainerSlot(GraphDefinition.Node node, Supplier<GraphDefinition.Port> selectedPort, int tower, int x, int y) {
        var slot = new GuiSlot(SlotType.NORMAL, this, x, y) {
            private CompoundTag sourceTag;
            private ItemStack source = ItemStack.EMPTY;

            private ItemStack source() {
                var port = selectedPort.get();
                if (port == null) return ItemStack.EMPTY;
                var data = tankView(node, tower).getCompound("source_" + port.id());
                if (!data.equals(sourceTag) && LineScreen.this.minecraft != null && LineScreen.this.minecraft.level != null) {
                    sourceTag = data;
                    source = data.isEmpty() ? ItemStack.EMPTY : ItemStack.parseOptional(LineScreen.this.minecraft.level.registryAccess(), data);
                }
                return source;
            }
        };
        return slot.stored(slot::source).hover(ignored -> {
            var port = selectedPort.get();
            if (port == null) return List.of();
            boolean input = node.external() ? node.kind() == GraphDefinition.Kind.INPUT : port.input();
            var stack = slot.source();
            if (!stack.isEmpty()) {
                // 保留物品自身的储量、介质和按键详情。只有无限水槽需要额外说明控制器赋予的行为。
                var tooltip = new java.util.ArrayList<>(Screen.getTooltipFromItem(minecraft, stack));
                if (input && tankView(node, tower).getBoolean("infinite_" + port.id())) {
                    tooltip.add(Component.translatable("mcpl.buffer.infinite_water"));
                }
                return tooltip;
            }
            return input ? List.of(Component.translatable("mcpl.buffer.feed"), Component.translatable("mcpl.buffer.feed_help"))
                  : List.of(Component.translatable("mcpl.buffer.output_container"), Component.translatable("mcpl.buffer.output_container_help"));
        }).setRenderHover(true).click((element, mx, my) -> {
            var port = selectedPort.get();
            if (port == null) return false;
            send(LineMenu.GRAPH_CONTAINER, node.portSelection(port), tower, slotTakeOptions());
            return true;
        });
    }

    void openGraphTanks(GraphDefinition.Node node, int tower) {
        openGraphTanks(node, tower, null);
    }

    void openGraphTanks(GraphDefinition.Node node, int tower, String portId) {
        if (getWindows().isEmpty() && node.ports().stream().anyMatch(port -> port.material().medium() != cn.mcpl.graph.GraphMaterial.Medium.ITEM)) {
            addWindow(new LineTankWindow(this, node, tower, portId));
        }
    }

    private MekanismButton addNativeControl(String name, String tooltip, int x, int y, int width, Runnable action) {
        var button = new MekanismButton(this, x, y, width, 16, Component.translatable(name),
              (element, mouseX, mouseY) -> { action.run(); return true; }, null);
        button.setTooltip(Tooltip.create(Component.translatable(tooltip)));
        return addRenderableWidget(button);
    }

    private boolean canEditGraph() {
        return menu.view().getLong("session") != 0 && !menu.view().getBoolean("frozen");
    }

    private void openSides(TransmissionType medium) {
        if (getWindows().isEmpty()) {
            addWindow(new LineSideWindow(this, medium, selected -> sideMedium = selected));
        }
    }

    private void openPage(Page target) {
        page = target;
        if (target != Page.EDIT) editor = null;
        clearWidgets();
        setFocused(null);
        init();
    }

    void refreshTowerPanel() { openPage(Page.TOWER); }
    void refreshMachinePanel() { openPage(Page.MACHINE); }

    void send(int action, int target, int count, long options) {
        if (menu.view().getLong("session") != 0) PacketDistributor.sendToServer(menu.request(action, target, count, options));
    }
    // 在事件分发前统一拦截，画布、按钮和已有焦点的文本框都不能绕过等待状态。
    private boolean waitingForEdit() { return page == Page.EDIT && editor.awaitingReply(); }

    @Override public boolean charTyped(char character, int modifiers) {
        return waitingForEdit() || super.charTyped(character, modifiers);
    }

    @Override public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        return waitingForEdit() || super.mouseScrolled(x, y, horizontal, vertical);
    }

    @Override public boolean mouseClicked(double x, double y, int button) {
        if (waitingForEdit()) return true;
        if (!getWindows().isEmpty()) return super.mouseClicked(x, y, button);
        if (page == Page.EDIT && editor.click(x - leftPos, y - topPos, button)) {
            setFocused(null);
            return true;
        }
        if (page == Page.FLOW && button == 0 && !menu.graphDefinition().nodes().isEmpty()) {
            var node = GraphPanel.hit(menu.graphDefinition(), x - leftPos, y - topPos);
            if (flowMode == GraphPanel.Mode.DIAGNOSTIC && !hasShiftDown()) {
                if (node != null && node.kind() == GraphDefinition.Kind.OUTPUT) {
                    tracedOutlet = tracedOutlet == node.id() ? -1 : node.id();
                    return true;
                }
                if (node == null) tracedOutlet = -1;
            }
            if (node != null && node.kind() == GraphDefinition.Kind.MACHINE) {
                if (node.machine() == GraphDefinition.Machine.EVAPORATING) {
                    selectedGraphTower = node;
                    towers.select(node);
                    openPage(Page.TOWER);
                } else {
                    machine.select(node);
                    openPage(Page.MACHINE);
                }
                return true;
            }
            if (node != null && node.external()) {
                if (node.externalPort().material().medium() == cn.mcpl.graph.GraphMaterial.Medium.ITEM) openPage(Page.CONTROLLER);
                else openGraphTanks(node, 0);
                return true;
            }
            return super.mouseClicked(x, y, button);
        }
        return super.mouseClicked(x, y, button);
    }

    @Override public boolean mouseDragged(double x, double y, int button, double dragX, double dragY) {
        if (waitingForEdit()) return true;
        if (page == Page.EDIT && getWindows().isEmpty() && editor.drag(x - leftPos, y - topPos, button)) return true;
        return super.mouseDragged(x, y, button, dragX, dragY);
    }

    @Override public boolean mouseReleased(double x, double y, int button) {
        if (waitingForEdit()) return true;
        if (page == Page.EDIT && getWindows().isEmpty() && editor.release(x - leftPos, y - topPos, button)) return true;
        return super.mouseReleased(x, y, button);
    }

    /** 等待回执时也暂停 JEI 拖入和配方转移，避免从外部绕过编辑锁。 */
    public GraphEditor graphEditor() { return page == Page.EDIT && !waitingForEdit() ? editor : null; }

    private boolean showDebug() {
        return page == Page.CONTROLLER && menu.view().getBoolean("debug_enabled");
    }

    @Override public void render(GuiGraphics graphics, int x, int y, float delta) {
        if (!getWindows().isEmpty() && getWindows().iterator().next() instanceof ProductionResultWindow result
              && result.finishApplication()) {
            openPage(Page.CONTROLLER);
            addWindow(new EquipmentWindow(this, menu.view().getString("equipment_target"), null));
        }
        if (displayedGraph != menu.graphDefinition()) {
            displayedGraph = menu.graphDefinition();
            if (page == Page.CONTROLLER) openPage(Page.CONTROLLER);
            else if (page == Page.MACHINE && getWindows().isEmpty() && machine.refreshNode(displayedGraph)) refreshMachinePanel();
            else if (page == Page.TOWER || page == Page.MACHINE) openPage(Page.FLOW);
        }
        if (debugVisible != showDebug() || page == Page.CONTROLLER && checklistVisible != menu.view().contains("equipment_target")) {
            openPage(Page.CONTROLLER);
        }
        if (page == Page.CONTROLLER) {
            dashboard.sync();
        }
        if (page == Page.CONTROLLER || page == Page.FLOW) {
            pauseButton.setMessage(Component.translatable(menu.view().getBoolean("paused") ? "mcpl.dashboard.resume" : "mcpl.dashboard.stop"));
        }
        if (page == Page.FLOW) flowEditButton.active = canEditGraph();
        if (page == Page.MACHINE) machine.sync();
        if (page == Page.TOWER) towers.sync();
        super.render(graphics, x, y, delta);
    }

    @Override protected void renderTooltip(GuiGraphics graphics, int x, int y) {
        super.renderTooltip(graphics, x, y);
        if (!getWindows().isEmpty()) return;
        if (page == Page.EDIT) editor.tooltip(graphics, x, y);
        if (page == Page.FLOW) GraphPanel.diagnosticsTooltip(graphics, font, menu, leftPos, topPos, x, y, flowMode);
        if (page == Page.MACHINE) machine.statusTooltip(graphics, font, leftPos, topPos, x, y);
    }

    @Override public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (waitingForEdit()) return true;
        if (keyCode == GLFW.GLFW_KEY_ESCAPE && getWindows().isEmpty() && page != Page.CONTROLLER) {
            if (page == Page.EDIT && editor.cancelWire()) return true;
            openPage(page == Page.MACHINE || page == Page.TOWER || page == Page.EDIT ? Page.FLOW : Page.CONTROLLER);
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override protected void slotClicked(Slot slot, int slotId, int mouseButton, ClickType type) {
        if (type == ClickType.QUICK_MOVE && mouseButton == GLFW.GLFW_MOUSE_BUTTON_LEFT && LineMenu.isPlayerSlot(slotId)) {
            quickMoveFromInventory(slotId);
            return;
        }
        super.slotClicked(slot, slotId, mouseButton, type);
    }

    private void quickMoveFromInventory(int slot) {
        if (getWindows().isEmpty()) {
            switch (page) {
                case CONTROLLER -> send(LineMenu.DASHBOARD_MOVE, slot, 0, 0);
                case MACHINE -> send(LineMenu.NODE_MOVE, machine.targetNode(), 0, slot);
                case TOWER -> send(LineMenu.NODE_MOVE, LineMenu.GRAPH_TARGET + selectedGraphTower.id(), towers.selectedTower(), slot);
                default -> send(LineMenu.MOVE_PLAYER_ITEM, slot, 0, 0);
            }
            return;
        }
        if (getWindows().size() == 1 && getWindows().iterator().next() instanceof LineTankWindow tank && tank.quickMoveFromInventory(slot)) return;
        send(LineMenu.MOVE_PLAYER_ITEM, slot, 0, 0);
    }

    @Override protected void renderBg(GuiGraphics graphics, float delta, int x, int y) {
        super.renderBg(graphics, delta, x, y);
        if (page == Page.MACHINE) machine.drawBackground(graphics, leftPos, topPos);
        if (page == Page.FLOW || page == Page.EDIT) return;
        for (var slot : menu.slots) {
            if (slot.isActive()) graphics.blit(SlotType.NORMAL.getTexture(), leftPos + slot.x - 1, topPos + slot.y - 1, 0, 0, 18, 18, 18, 18);
        }
    }
    @Override protected void drawForegroundText(GuiGraphics graphics, int x, int y) {
        CompoundTag view = menu.view();
        if (page == Page.CONTROLLER) {
            dashboard.draw(graphics, font, view);
            draw(graphics, playerInventoryTitle, LineDashboard.inventoryX(imageWidth), inventoryLabelY, 160);
            return;
        }
        if (page == Page.EDIT) {
            editor.draw(graphics, x, y);
            return;
        }
        if (page == Page.FLOW) {
            GraphPanel.draw(graphics, font, menu, leftPos, topPos, x, y, flowMode, tracedOutlet);
            return;
        }
        if (page == Page.MACHINE) {
            machine.draw(graphics, font);
            return;
        }
        if (page == Page.TOWER) {
            towers.draw(graphics, font);
            draw(graphics, playerInventoryTitle, 9, inventoryLabelY, 160);
            return;
        }
    }

    private void draw(GuiGraphics graphics, Component label, int x, int y, int width) {
        draw(graphics, label, x, y, width, INK);
    }

    private void draw(GuiGraphics graphics, Component label, int x, int y, int width, int color) {
        graphics.drawString(font, font.plainSubstrByWidth(label.getString(), width), x, y, color, false);
    }
}
