package cn.mcpl.client;

import cn.mcpl.McplMod;
import cn.mcpl.game.GraphDefinition;
import cn.mcpl.game.LineFlow.Node;
import cn.mcpl.game.LineMenu;
import cn.mcpl.game.LinePort;
import java.util.function.Consumer;
import java.util.List;
import mekanism.client.SpecialColors;
import mekanism.client.gui.GuiMekanism;
import mekanism.client.gui.element.GuiInsetElement;
import mekanism.client.gui.element.GuiElement;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.slot.SlotType;
import mekanism.client.gui.element.slot.GuiSlot;
import mekanism.client.gui.element.tab.GuiEnergyTab;
import mekanism.client.render.MekanismRenderer;
import mekanism.common.lib.transmitter.TransmissionType;
import mekanism.common.item.ItemTierInstaller;
import mekanism.common.util.MekanismUtils;
import mekanism.common.util.MekanismUtils.ResourceType;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.nbt.CompoundTag;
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
import org.lwjgl.glfw.GLFW;

@EventBusSubscriber(modid = McplMod.MOD_ID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
public final class LineScreen extends GuiMekanism<LineMenu> {
    static int adjustmentStep() {
        return (Screen.hasShiftDown() ? 8 : 1) * (Screen.hasControlDown() ? 5 : 1);
    }

    static Tooltip adjustmentTooltip() {
        return Tooltip.create(Component.translatable("mcpl.control.adjustment_step"));
    }

    private enum Page { CONTROLLER, FLOW, EDIT, MACHINE, TOWER }

    private final LineDashboard dashboard;
    private final LineMachinePanel machine;
    private final LineTowerPanel towers;
    private GraphEditor editor;
    private Page page = Page.CONTROLLER;
    private TransmissionType sideMedium = TransmissionType.ITEM;
    private GraphDefinition displayedGraph = GraphDefinition.EMPTY;
    private Node selectedTowerNode;
    private GraphDefinition.Node selectedGraphTower;
    private static final int INK = 0xff263a3e;

    public LineScreen(LineMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        dashboard = new LineDashboard(menu);
        machine = new LineMachinePanel(menu);
        towers = new LineTowerPanel(menu);
        Node entry = menu.definition().entryNode();
        if (entry != null) {
            page = Page.MACHINE;
            machine.select(entry);
        }
        imageWidth = LineDashboard.WIDTH;
        imageHeight = LineDashboard.HEIGHT;
        inventoryLabelY = 138;
    }

    @SubscribeEvent
    public static void register(RegisterMenuScreensEvent event) {
        event.register(McplMod.LINE_MENU.get(), LineScreen::new);
    }

    @Override protected void init() {
        imageWidth = switch (page) {
            case CONTROLLER -> LineDashboard.WIDTH;
            case MACHINE -> LineMachinePanel.WIDTH;
            case FLOW, EDIT -> LineFlowPanel.WIDTH;
            case TOWER -> LineTowerPanel.WIDTH;
        };
        imageHeight = switch (page) {
            case CONTROLLER, TOWER -> LineDashboard.HEIGHT;
            case MACHINE -> LineMachinePanel.HEIGHT;
            case FLOW -> LineFlowPanel.HEIGHT;
            case EDIT -> GraphEditor.HEIGHT;
        };
        menu.setSlotsVisible(false, page != Page.FLOW && page != Page.EDIT);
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
            addRenderableWidget(new GuiEnergyTab(this, () -> List.of(LineDashboard.energyLabel(menu.view()))));
            addNativeControl("mcpl.dashboard.flow", "mcpl.tab.overview", 66, 121, 44, () -> openPage(Page.FLOW));
            addNativeControl("mcpl.dashboard.pack", "mcpl.control.pack", 8, 121, 56, () -> send(LineMenu.PACK, 0, 0, 0));
            if (menu.definition().ports().stream().anyMatch(port -> port.medium() == TransmissionType.CHEMICAL)) {
                addNativeControl("mcpl.buffer.title", "mcpl.buffer.title", 8, 22, 52,
                      () -> openTanks(0, List.of("water", "port_fuel", "port_oxygen")));
            }
            addNativeControl("mcpl.dashboard.pause", "mcpl.control.pause", 112, 121, 56, () -> send(LineMenu.PAUSE, 0, 0, 0));
        } else if (page == Page.FLOW) {
            addNativeControl("mcpl.navigation.controller", "mcpl.navigation.controller", 8, 10, 91, () -> openPage(Page.CONTROLLER));
            if (menu.definition() == cn.mcpl.game.LineDefinition.EMPTY) {
                addNativeControl("mcpl.graph.edit", "mcpl.graph.edit", 105, 10, 100, () -> {
                    if (getWindows().isEmpty()) {
                        editor = new GraphEditor(this);
                        openPage(Page.EDIT);
                    }
                });
            }
            addNativeControl("mcpl.control.pause", "mcpl.control.pause", 212, 10, 98, () -> send(LineMenu.PAUSE, 0, 0, 0));
        } else if (page == Page.EDIT) {
            editor.addWidgets(this::addRenderableWidget, () -> openPage(Page.FLOW));
        } else if (page == Page.MACHINE) {
            if (menu.enrichment() && machine.showingMaterials()) addWorkshopControls();
            if (!menu.enrichment()) addNativeControl("mcpl.navigation.flow", "mcpl.navigation.flow", 8, 22, 91, () -> openPage(Page.FLOW));
            machine.addWidgets(this, this::addRenderableWidget);
            if (!menu.enrichment() && machine.showingMaterials() && machine.targetNode() < LineMenu.GRAPH_TARGET) {
                addNativeControl("mcpl.buffer.title", "mcpl.buffer.title", 84, 72, 72,
                      () -> openTanks(0, switch (Node.values()[machine.targetNode()]) {
                          case PUMP -> List.of("pump_water", "pump_output");
                          case SEPARATE -> List.of("heavy", "deuterium", "oxygen");
                          case ROTARY -> List.of("liquid", "lithium");
                          case ACTIVATE -> List.of("activation", "tritium");
                          case INFUSE -> List.of("fuel_d", "fuel_t", "fuel");
                          default -> List.of();
                      }));
            }
        } else if (page == Page.TOWER) {
            addNativeControl("mcpl.navigation.flow", "mcpl.navigation.flow", 8, 21, 89, () -> openPage(Page.FLOW));
            String tankLabel = selectedGraphTower == null ? "mcpl.buffer.title" : "mcpl.tower.node_tanks";
            addNativeControl(tankLabel, tankLabel, 103, 21, 61, () -> {
                if (selectedGraphTower != null) openGraphTanks(selectedGraphTower, 0);
                else openTanks(0, selectedTowerNode == Node.BRINE ? List.of("tower_water", "brine") : List.of("brine", "liquid"));
            });
            towers.addWidgets(this, this::addRenderableWidget, id -> {
                if (selectedGraphTower != null) openGraphTanks(selectedGraphTower, id);
                else openTanks(id, List.of("input", "output"));
            });
        }
    }

    void addGraphSlot(Consumer<GuiElement> addWidget, GraphDefinition.Node node, boolean input, int x, int y) {
        final var item = input ? node.inputItem() : node.outputItem();
        if (item.isEmpty()) return;
        boolean automatic = node.external() && menu.graphDefinition().automaticItemPort(node.id());
        addWidget.accept(new GuiSlot(SlotType.NORMAL, this, x, y) {
            @Override protected void drawContents(GuiGraphics graphics) {
                long count = graphCount(node, input);
                if (automatic && count == 0) return;
                gui().renderItemWithOverlay(graphics, item, relativeX + 1, relativeY + 1, 1, Long.toString(count));
            }
        }.hover(slot -> {
            var amount = Component.translatable("mcpl.gauge.item_amount", graphCount(node, input), 4096);
            if (automatic) {
                var title = Component.translatable(node.kind() == GraphDefinition.Kind.INPUT ? "mcpl.graph.auto_item_inlet" : "mcpl.graph.auto_item_outlet");
                var face = LineDashboard.faceLabel(node.face());
                return menu.view().getBoolean("auto_items_idle") ? List.of(title, amount, face)
                      : List.of(title, item.getHoverName(), amount, face);
            }
            return node.external() ? List.of(item.getHoverName(), amount, LineDashboard.faceLabel(node.face()))
                  : List.of(item.getHoverName(), amount, GraphPanel.bufferFlow(menu, node, node.port(input ? GraphDefinition.IN : GraphDefinition.OUT)));
        })
          .setRenderHover(true).click((element, mx, my) -> {
              send(LineMenu.GRAPH_ITEM, node.id(), 0, input ? 0 : 1);
              return true;
          }));
    }

    private long graphCount(GraphDefinition.Node node, boolean input) {
        return menu.view().getCompound("graph_nodes").getCompound(Integer.toString(node.id())).getLong(input ? "input" : "output");
    }

    private void openTanks(int tower, List<String> stores) {
        if (getWindows().isEmpty() && !stores.isEmpty()) addWindow(new LineTankWindow(this, tower, stores));
    }

    void openGraphTanks(GraphDefinition.Node node, int tower) {
        openGraphTanks(node, tower, null);
    }

    void openGraphTanks(GraphDefinition.Node node, int tower, String portId) {
        if (getWindows().isEmpty() && node.ports().stream().anyMatch(port -> port.material().medium() != cn.mcpl.game.GraphMaterial.Medium.ITEM)) {
            addWindow(new LineTankWindow(this, node, tower, portId));
        }
    }

    private void addNativeControl(String name, String tooltip, int x, int y, int width, Runnable action) {
        var button = new MekanismButton(this, x, y, width, 16, Component.translatable(name),
              (element, mouseX, mouseY) -> { action.run(); return true; }, null);
        button.setTooltip(Tooltip.create(Component.translatable(tooltip)));
        addRenderableWidget(button);
    }

    private void addWorkshopControls() {
        addRenderableWidget(new GuiEnergyTab(this, () -> List.of(LineDashboard.energyLabel(menu.view()))));
        addRenderableWidget(new GuiSlot(SlotType.NORMAL, this, 52, 74).setRenderHover(true)
              .stored(() -> workshopIcon(true))
              .hover(slot -> List.of(Component.translatable("mcpl.pilot.ore", menu.view().getLong("ore"))))
              .click((element, x, y) -> {
                  if (!menu.getCarried().isEmpty()) send(LineMenu.WORKSHOP_INPUT, 0, 0, -1);
                  return true;
              }));
        addRenderableWidget(new GuiSlot(SlotType.NORMAL, this, 169, 74).setRenderHover(true)
              .stored(() -> workshopIcon(false))
              .hover(slot -> List.of(Component.translatable("mcpl.pilot.dust", menu.view().getLong("dust"))))
              .click((element, x, y) -> {
                  send(LineMenu.WORKSHOP_OUTPUT, 0, 0, hasShiftDown() ? 1 : 0);
                  return true;
              }));
        addNativeControl("mcpl.control.pause", "mcpl.control.pause", 11, 113, 93, () -> send(LineMenu.PAUSE, 0, 0, 0));
        addNativeControl("mcpl.control.pack", "mcpl.control.pack", 136, 113, 93, () -> send(LineMenu.PACK, 0, 0, 0));
    }

    private ItemStack workshopIcon(boolean input) {
        LinePort port = workshopPort(input);
        ItemStack item = port.item();
        int count = (int) Math.min(item.getMaxStackSize(), port.amount(menu.view()));
        return item.copyWithCount(Math.max(1, count));
    }

    private LinePort workshopPort(boolean input) {
        return menu.definition().ports().stream().filter(port -> port.medium() == TransmissionType.ITEM
              && port.input() == input).findFirst().orElseThrow();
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

    void refreshMachinePanel() { openPage(Page.MACHINE); }

    void send(int action, int target, int count, int options) {
        if (menu.view().getLong("session") != 0) PacketDistributor.sendToServer(menu.request(action, target, count, options));
    }
    @Override public boolean mouseClicked(double x, double y, int button) {
        if (!getWindows().isEmpty()) return super.mouseClicked(x, y, button);
        if (page == Page.EDIT && editor.click(x - leftPos, y - topPos, button)) {
            setFocused(null);
            return true;
        }
        if (page == Page.FLOW && button == 0 && !menu.graphDefinition().nodes().isEmpty()) {
            var node = GraphPanel.hit(menu.graphDefinition(), x - leftPos, y - topPos);
            if (node != null && node.kind() == GraphDefinition.Kind.MACHINE) {
                if (node.machine() == GraphDefinition.Machine.EVAPORATING) {
                    selectedTowerNode = null;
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
                if (node.externalPort().material().medium() == cn.mcpl.game.GraphMaterial.Medium.ITEM) openPage(Page.CONTROLLER);
                else openGraphTanks(node, 0);
                return true;
            }
            return super.mouseClicked(x, y, button);
        }
        if (page == Page.FLOW && button == 0) {
            Node clicked = LineFlowPanel.nodeAt(menu, x - leftPos, y - topPos);
            if (clicked != null) {
                if (clicked.isPort()) {
                    openSides(clicked.port().medium());
                } else if (clicked.towerStage() >= 0) {
                    selectedGraphTower = null;
                    selectedTowerNode = clicked;
                    towers.select(clicked);
                    openPage(Page.TOWER);
                } else {
                    machine.select(clicked);
                    openPage(Page.MACHINE);
                }
                return true;
            }
        }
        return super.mouseClicked(x, y, button);
    }

    @Override public boolean mouseDragged(double x, double y, int button, double dragX, double dragY) {
        if (page == Page.EDIT && getWindows().isEmpty() && editor.drag(x - leftPos, y - topPos, button)) return true;
        return super.mouseDragged(x, y, button, dragX, dragY);
    }

    @Override public boolean mouseReleased(double x, double y, int button) {
        if (page == Page.EDIT && getWindows().isEmpty() && editor.release(x - leftPos, y - topPos, button)) return true;
        return super.mouseReleased(x, y, button);
    }

    GraphEditor graphEditor() { return page == Page.EDIT ? editor : null; }

    @Override public void render(GuiGraphics graphics, int x, int y, float delta) {
        if (displayedGraph != menu.graphDefinition()) {
            displayedGraph = menu.graphDefinition();
            if (page == Page.CONTROLLER) openPage(Page.CONTROLLER);
            else if (page == Page.TOWER && selectedGraphTower != null || page == Page.MACHINE && machine.targetNode() >= LineMenu.GRAPH_TARGET) {
                openPage(Page.FLOW);
            }
        }
        if (page == Page.CONTROLLER) dashboard.sync();
        if (page == Page.MACHINE) machine.syncTanks();
        if (page == Page.TOWER) towers.sync();
        super.render(graphics, x, y, delta);
        if (!getWindows().isEmpty()) return;
        if (page == Page.EDIT) editor.tooltip(graphics, x, y);
        if (page == Page.FLOW && menu.graphDefinition().nodes().isEmpty()) LineFlowPanel.tooltip(graphics, font, menu, menu.view(), x, y, x - leftPos, y - topPos);
    }

    @Override public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE && !menu.enrichment() && getWindows().isEmpty() && page != Page.CONTROLLER) {
            if (page == Page.EDIT && editor.cancelWire()) return true;
            openPage(page == Page.MACHINE || page == Page.TOWER || page == Page.EDIT ? Page.FLOW : Page.CONTROLLER);
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override protected void slotClicked(Slot slot, int slotId, int mouseButton, ClickType type) {
        if (page == Page.CONTROLLER && type == ClickType.QUICK_MOVE) {
            send(LineMenu.MOVE_PLAYER_ITEM, slotId, 0, 0);
            return;
        }
        if (page == Page.MACHINE && type == ClickType.QUICK_MOVE && LineMenu.isPlayerSlot(slotId)) {
            if (machine.depositFromInventory(slotId)) return;
            if (machine.type().supportsFactories() && slot.getItem().getItem() instanceof ItemTierInstaller) {
                send(LineMenu.FACTORY_DEPOSIT, machine.targetNode(), 0, slotId);
                return;
            }
            if (menu.enrichment() && getWindows().isEmpty() && slot.getItem().is(workshopPort(true).item().getItem())) {
                send(LineMenu.WORKSHOP_INPUT, 0, 0, slotId);
                return;
            }
            if (!getWindows().isEmpty() || !machine.installFromInventory(slotId)) send(LineMenu.MOVE_PLAYER_ITEM, slotId, 0, 0);
            return;
        }
        if (page == Page.TOWER && type == ClickType.QUICK_MOVE && LineMenu.isPlayerSlot(slotId)) {
            if (!getWindows().isEmpty() || !towers.installFromInventory(slotId)) send(LineMenu.MOVE_PLAYER_ITEM, slotId, 0, 0);
            return;
        }
        super.slotClicked(slot, slotId, mouseButton, type);
    }

    @Override protected void renderBg(GuiGraphics graphics, float delta, int x, int y) {
        super.renderBg(graphics, delta, x, y);
        if (page == Page.FLOW || page == Page.EDIT) return;
        for (var slot : menu.slots) {
            if (slot.isActive()) graphics.blit(SlotType.NORMAL.getTexture(), leftPos + slot.x - 1, topPos + slot.y - 1, 0, 0, 18, 18, 18, 18);
        }
    }
    @Override protected void drawForegroundText(GuiGraphics graphics, int x, int y) {
        CompoundTag view = menu.view();
        if (page == Page.CONTROLLER) {
            dashboard.draw(graphics, font, view);
            draw(graphics, playerInventoryTitle, 9, inventoryLabelY, 160);
            return;
        }
        if (page == Page.EDIT) {
            editor.draw(graphics, x, y);
            return;
        }
        if (page == Page.FLOW) {
            if (menu.graphDefinition().nodes().isEmpty()) LineFlowPanel.draw(graphics, font, menu, view, x - leftPos, y - topPos);
            else GraphPanel.draw(graphics, font, menu, leftPos, topPos, x, y);
            return;
        }
        if (page == Page.MACHINE) {
            machine.draw(graphics, font);
            draw(graphics, playerInventoryTitle, 9, inventoryLabelY, 160);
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
