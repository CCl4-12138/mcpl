package cn.mcpl.client;

import cn.mcpl.McplMod;
import cn.mcpl.game.LineFlow.Node;
import cn.mcpl.game.LineMenu;
import java.util.ArrayList;
import java.util.List;
import mekanism.client.SpecialColors;
import mekanism.client.gui.GuiMekanism;
import mekanism.client.gui.element.GuiInsetElement;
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
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ItemStack;
import net.minecraft.core.registries.BuiltInRegistries;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

@EventBusSubscriber(modid = McplMod.MOD_ID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
public final class LineScreen extends GuiMekanism<LineMenu> {
    private enum Page { CONTROLLER, FLOW, MACHINE, TOWER, RECOVERY }

    private final LineDashboard dashboard;
    private final LineMachinePanel machine;
    private final LineTowerPanel towers;
    private Page page = Page.CONTROLLER;
    private Page recoveryParent = Page.CONTROLLER;
    private TransmissionType sideMedium = TransmissionType.FLUID;
    private int groupIndex;
    private int stagingSlot;
    private int towerIndex;
    private int drainIndex;
    private boolean drainTower;
    private static final String[] DRAINS = {"water", "pump_water", "tower_water", "pump_output", "heavy", "brine",
          "liquid", "lithium", "activation", "deuterium", "fuel_d", "tritium", "fuel_t", "fuel", "oxygen", "port_fuel", "port_oxygen"};
    private static final int INK = 0xff263a3e;

    public LineScreen(LineMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        dashboard = new LineDashboard(menu);
        machine = new LineMachinePanel(menu);
        towers = new LineTowerPanel(menu);
        if (menu.enrichment()) {
            page = Page.MACHINE;
            machine.select(Node.ENRICH);
        }
        imageWidth = LineDashboard.WIDTH;
        imageHeight = LineDashboard.HEIGHT;
        inventoryLabelY = 138;
    }

    @SubscribeEvent
    public static void register(RegisterMenuScreensEvent event) {
        event.register(McplMod.LINE_MENU.get(), LineScreen::new);
        event.register(McplMod.ENRICHMENT_MENU.get(), LineScreen::new);
    }

    @Override protected void init() {
        imageWidth = switch (page) {
            case CONTROLLER -> LineDashboard.WIDTH;
            case MACHINE -> menu.enrichment() ? 264 : LineDashboard.WIDTH;
            case FLOW -> LineFlowPanel.WIDTH;
            case TOWER -> LineTowerPanel.WIDTH;
            default -> 318;
        };
        imageHeight = switch (page) {
            case CONTROLLER, MACHINE, TOWER -> LineDashboard.HEIGHT;
            case FLOW -> LineFlowPanel.HEIGHT;
            default -> 237;
        };
        menu.setSlotsVisible(page == Page.RECOVERY, page != Page.FLOW);
        menu.showNodeReturns(page == Page.MACHINE ? machine.type() : null);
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
            addNativeControl("mcpl.dashboard.flow", "mcpl.tab.overview", 62, 81, 36, () -> openPage(Page.FLOW));
            addNativeControl("mcpl.tab.recovery", "mcpl.tab.recovery", 8, 121, 51, () -> openRecovery(0));
            addNativeControl("mcpl.dashboard.pause", "mcpl.control.pause", 104, 121, 64, () -> send(LineMenu.PAUSE, 0, 0, 0));
        } else if (page == Page.FLOW) {
            addNativeControl("mcpl.navigation.controller", "mcpl.navigation.controller", 8, 10, 91, () -> openPage(Page.CONTROLLER));
            addNativeControl("mcpl.control.pause", "mcpl.control.pause", 212, 10, 98, () -> send(LineMenu.PAUSE, 0, 0, 0));
        } else if (page == Page.MACHINE) {
            if (menu.enrichment()) addWorkshopControls();
            else addNativeControl("mcpl.navigation.flow", "mcpl.navigation.flow", 8, 22, 91, () -> openPage(Page.FLOW));
            machine.addWidgets(this, this::addRenderableWidget);
        } else if (page == Page.TOWER) {
            addNativeControl("mcpl.navigation.flow", "mcpl.navigation.flow", 8, 21, 89, () -> openPage(Page.FLOW));
            towers.addWidgets(this, this::addRenderableWidget, this::openRecovery);
        } else {
            button(recoveryParent == Page.TOWER ? "mcpl.navigation.tower" : "mcpl.navigation.controller", 8, 25, 102,
                  () -> openPage(recoveryParent));
            button("mcpl.control.pause", 114, 25, 100, () -> send(LineMenu.PAUSE, 0, 0, 0));
            buildRecoveryPanel();
        }
    }

    private void addNativeControl(String name, String tooltip, int x, int y, int width, Runnable action) {
        var button = new MekanismButton(this, x, y, width, 16, Component.translatable(name),
              (element, mouseX, mouseY) -> { action.run(); return true; }, null);
        button.setTooltip(Tooltip.create(Component.translatable(tooltip)));
        addRenderableWidget(button);
    }

    private void addWorkshopControls() {
        machine.addFactoryTiers(this, this::addRenderableWidget);
        addRenderableWidget(new GuiEnergyTab(this, () -> List.of(LineDashboard.energyLabel(menu.view()))));
        addRenderableWidget(new GuiSlot(SlotType.NORMAL, this, 184, 124).setRenderHover(true)
              .stored(() -> workshopIcon(true))
              .hover(slot -> List.of(Component.translatable("mcpl.pilot.ore", menu.view().getLong("ore"))))
              .click((element, x, y) -> {
                  if (!menu.getCarried().isEmpty()) send(LineMenu.WORKSHOP_INPUT, 0, 0, -1);
                  return true;
              }));
        addRenderableWidget(new GuiSlot(SlotType.NORMAL, this, 230, 124).setRenderHover(true)
              .stored(() -> workshopIcon(false))
              .hover(slot -> List.of(Component.translatable("mcpl.pilot.dust", menu.view().getLong("dust"))))
              .click((element, x, y) -> {
                  send(LineMenu.WORKSHOP_OUTPUT, 0, 0, hasShiftDown() ? 1 : 0);
                  return true;
              }));
        addNativeControl("mcpl.pilot.installer", "mcpl.pilot.installer", 176, 154, 80, () -> {
            if (getWindows().isEmpty()) addWindow(new LineFactoryInstallWindow(this));
        });
        addNativeControl("mcpl.control.pause", "mcpl.control.pause", 176, 186, 80, () -> send(LineMenu.PAUSE, 0, 0, 0));
        addNativeControl("mcpl.control.pack", "mcpl.control.pack", 176, 206, 80, () -> send(LineMenu.PACK, 0, 0, 0));
    }

    private ItemStack workshopIcon(boolean input) {
        ItemStack item = new ItemStack(input ? Items.RAW_IRON : BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("mekanism", "dust_iron")));
        int count = (int) Math.min(item.getMaxStackSize(), menu.view().getLong(input ? "ore" : "dust"));
        return item.copyWithCount(Math.max(1, count));
    }

    private void openSides(TransmissionType medium) {
        if (getWindows().isEmpty()) {
            addWindow(new LineSideWindow(this, menu::view, medium, selected -> sideMedium = selected));
        }
    }

    private void openPage(Page target) {
        page = target;
        clearWidgets();
        setFocused(null);
        init();
    }

    private void openRecovery(int towerId) {
        recoveryParent = page;
        drainTower = towerId != 0;
        drainIndex = 0;
        var entries = menu.view().getList("towers", Tag.TAG_COMPOUND);
        for (int i = 0; drainTower && i < entries.size(); i++) {
            if (entries.getCompound(i).getInt("id") == towerId) {
                towerIndex = i;
                break;
            }
        }
        openPage(Page.RECOVERY);
    }

    private void button(String label, int x, int y, int width, Runnable action) {
        addRenderableWidget(new LineButton(leftPos + x, topPos + y, width,
              Component.translatable(label), ignored -> action.run()));
    }

    private void buildRecoveryPanel() {
        button("mcpl.control.drain_source", 178, 78, 130, () -> { drainTower = !drainTower; drainIndex = 0; });
        button("<", 178, 99, 25, () -> drainIndex--);
        button(">", 283, 99, 25, () -> drainIndex++);
        button("mcpl.control.drain", 178, 121, 130, () -> send(LineMenu.DRAIN,
              drainTower ? selectedTower().getInt("id") : 0, drainSelection(), stagingSlot));
        button("mcpl.control.cancel_batch", 178, 153, 130, () -> send(LineMenu.CANCEL_BATCH,
              drainTower ? selectedTower().getInt("id") : selected().getInt("id"), 0, drainTower ? 1 : 0));
        button("mcpl.control.cancel_maintenance", 178, 174, 130, () -> send(LineMenu.CANCEL_MAINTENANCE, 0, 0, 0));
        button("<", 178, 194, 25, () -> selectRecoveryTarget(-1));
        button(">", 283, 194, 25, () -> selectRecoveryTarget(1));
        button("mcpl.control.pack", 178, 211, 130, () -> send(LineMenu.PACK, 0, 0, 0));
    }

    private void send(int action, int target, int count, int options) {
        if (menu.view().getLong("session") == 0 || drainTower && page == Page.RECOVERY && target == 0 && (action == LineMenu.DRAIN || action == LineMenu.CANCEL_BATCH)) return;
        PacketDistributor.sendToServer(menu.request(action, target, count, options));
    }

    private int drainSelection() { return Math.floorMod(drainIndex, drainTower ? 2 : DRAINS.length); }

    private CompoundTag selected() {
        var matches = new ArrayList<CompoundTag>();
        for (Tag entry : menu.view().getList("groups", Tag.TAG_COMPOUND)) {
            var group = (CompoundTag) entry;
            matches.add(group);
        }
        return matches.isEmpty() ? new CompoundTag() : matches.get(Math.floorMod(groupIndex, matches.size()));
    }

    private void selectRecoveryTarget(int direction) {
        if (drainTower) towerIndex += direction;
        else groupIndex += direction;
    }

    private CompoundTag selectedTower() {
        var list = menu.view().getList("towers", Tag.TAG_COMPOUND);
        return list.isEmpty() ? new CompoundTag() : list.getCompound(Math.floorMod(towerIndex, list.size()));
    }

    @Override public boolean mouseClicked(double x, double y, int button) {
        if (!getWindows().isEmpty()) return super.mouseClicked(x, y, button);
        if (page == Page.FLOW && button == 0) {
            Node clicked = LineFlowPanel.nodeAt(x - leftPos, y - topPos);
            if (clicked != null) {
                if (clicked.isPort()) {
                    openSides(clicked.port().medium());
                } else if (clicked.towerStage() >= 0) {
                    towers.select(clicked);
                    openPage(Page.TOWER);
                } else {
                    machine.select(clicked);
                    openPage(Page.MACHINE);
                }
                return true;
            }
        }
        var slot = getSlotUnderMouse();
        if (page == Page.RECOVERY && slot != null && slot.index >= 0 && slot.index < 18) stagingSlot = slot.index;
        return super.mouseClicked(x, y, button);
    }

    @Override public void render(GuiGraphics graphics, int x, int y, float delta) {
        if (page == Page.CONTROLLER) dashboard.sync();
        if (page == Page.TOWER) towers.sync();
        super.render(graphics, x, y, delta);
        if (!getWindows().isEmpty()) return;
        if (page == Page.FLOW) LineFlowPanel.tooltip(graphics, font, menu.view(), x, y, x - leftPos, y - topPos);
    }

    @Override public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE && !menu.enrichment() && getWindows().isEmpty() && page != Page.CONTROLLER) {
            openPage(page == Page.MACHINE || page == Page.TOWER ? Page.FLOW : page == Page.RECOVERY ? recoveryParent : Page.CONTROLLER);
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
            if (menu.enrichment() && slot.getItem().getItem() instanceof ItemTierInstaller) {
                send(LineMenu.FACTORY_DEPOSIT, 0, 0, slotId);
                return;
            }
            if (menu.enrichment() && getWindows().isEmpty() && slot.getItem().is(Items.RAW_IRON)) {
                send(LineMenu.WORKSHOP_INPUT, 0, 0, slotId);
                return;
            }
            if (!getWindows().isEmpty()) send(LineMenu.MOVE_PLAYER_ITEM, slotId, 0, 0);
            else machine.installFromInventory(slotId);
            return;
        }
        if (page == Page.TOWER && type == ClickType.QUICK_MOVE && LineMenu.isPlayerSlot(slotId)) {
            if (!getWindows().isEmpty() || !towers.installFromInventory(slotId)) send(LineMenu.MOVE_PLAYER_ITEM, slotId, 0, 0);
            return;
        }
        super.slotClicked(slot, slotId, mouseButton, type);
    }

    @Override protected void renderBg(GuiGraphics graphics, float delta, int x, int y) {
        if (page != Page.RECOVERY) {
            super.renderBg(graphics, delta, x, y);
            if (page != Page.FLOW) {
                for (var slot : menu.slots) {
                    if (slot.isActive()) graphics.blit(SlotType.NORMAL.getTexture(), leftPos + slot.x - 1, topPos + slot.y - 1,
                          0, 0, 18, 18, 18, 18);
                }
            }
            return;
        }
        int right = leftPos + imageWidth;
        int bottom = topPos + imageHeight;
        graphics.fill(leftPos, topPos, right, bottom, 0xffbac8c6);
        graphics.fillGradient(leftPos + 3, topPos + 3, right - 3, bottom - 3, 0xffe7eeea, 0xffcad6d3);
        graphics.renderOutline(leftPos, topPos, imageWidth, imageHeight, 0xff344e53);
        graphics.renderOutline(leftPos + 2, topPos + 2, imageWidth - 4, imageHeight - 4, 0xffedf4ef);
        graphics.fillGradient(leftPos + 4, topPos + 4, right - 4, topPos + 22, 0xff304c51, 0xff233b42);
        graphics.fill(leftPos + 4, topPos + 22, right - 4, topPos + 23, 0xff74a89d);

        well(graphics, 6, 61, 165, 39, 0xff9fbbb7);
        well(graphics, 6, 111, 165, 21, 0xffb0c6c4);
        well(graphics, 6, 146, 165, 80, 0xffbac9c7);
        well(graphics, 174, 43, 138, 180, 0xffdce7e3);
        for (var slot : menu.slots) {
            if (!slot.isActive()) continue;
            int sx = leftPos + slot.x;
            int sy = topPos + slot.y;
            graphics.fill(sx - 1, sy - 1, sx + 17, sy + 17, 0xff6c8383);
            graphics.fill(sx, sy, sx + 17, sy + 17, 0xfff0f6f0);
            graphics.fill(sx, sy, sx + 16, sy + 16, slot.index < 18 ? 0xffacbfbb : 0xffbccac7);
            if (slot.index == stagingSlot) {
                graphics.renderOutline(sx - 1, sy - 1, 18, 18, 0xff337f6c);
            }
        }
    }

    private void well(GuiGraphics graphics, int x, int y, int width, int height, int color) {
        x += leftPos;
        y += topPos;
        graphics.fill(x, y, x + width, y + height, color);
        graphics.renderOutline(x, y, width, height, 0xff8da5a4);
    }

    @Override protected void drawForegroundText(GuiGraphics graphics, int x, int y) {
        CompoundTag view = menu.view();
        if (page == Page.CONTROLLER) {
            LineDashboard.draw(graphics, font, title, view);
            draw(graphics, playerInventoryTitle, 9, inventoryLabelY, 160);
            return;
        }
        if (page == Page.FLOW) {
            LineFlowPanel.draw(graphics, font, view, x - leftPos, y - topPos);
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
        draw(graphics, Component.translatable("mcpl.tab.recovery"), 9, 9, 260, 0xffe5f5ec);
        draw(graphics, Component.translatable("mcpl.slots.input", stagingSlot + 1), 9, 52, 162);
        draw(graphics, Component.translatable("mcpl.slots.return"), 9, 101, 162);
        draw(graphics, playerInventoryTitle, 9, 138, 160);
        String result = view.getBoolean("frozen") ? "mcpl.error.frozen" : view.getString("result");
        if (view.getBoolean("maintenance_pending") && !view.getString("maintenance").isEmpty()) result = view.getString("maintenance");
        else if (result.equals("mcpl.ok.queued")) result = view.getString("maintenance");
        if (!result.isEmpty()) draw(graphics, Component.translatable(result), 9, 227, 300,
              result.startsWith("mcpl.error.") ? 0xff782c2b : 0xff23594a);
        int selection = drainSelection();
        CompoundTag tower = selectedTower();
        draw(graphics, Component.translatable(drainTower ? "mcpl.recover.tower" : "mcpl.recover.line",
              tower.getInt("id")), 178, 49, 132);
        long value = drainTower ? tower.getLong(selection == 0 ? "input" : "output")
              : view.getCompound("tanks").getLong(DRAINS[selection]);
        draw(graphics, Component.translatable(drainTower ? "mcpl.recover.tank_" + selection : "mcpl.tank." + DRAINS[selection]), 206, 103, 73);
        draw(graphics, Component.literal(value + " mB"), 178, 64, 132);
        draw(graphics, Component.translatable("mcpl.recover.needs_pause"), 178, 141, 132);
        var group = selected();
        draw(graphics, drainTower ? Component.translatable(tower.getInt("stage") == 0 ? "mcpl.graph.node.brine" : "mcpl.graph.node.distill")
                    .append(" #" + tower.getInt("id"))
              : group.isEmpty() ? Component.literal("–") : Component.translatable("block.mekanism." + group.getString("type"))
                    .append(" #" + group.getInt("id")), 206, 199, 74);
    }

    private void draw(GuiGraphics graphics, Component label, int x, int y, int width) {
        draw(graphics, label, x, y, width, INK);
    }

    private void draw(GuiGraphics graphics, Component label, int x, int y, int width, int color) {
        graphics.drawString(font, font.plainSubstrByWidth(label.getString(), width), x, y, color, false);
    }
}
