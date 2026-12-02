package cn.mcpl.client;

import cn.mcpl.McplMod;
import cn.mcpl.game.FusionPort;
import cn.mcpl.game.LineFlow.Node;
import cn.mcpl.game.LineMenu;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import mekanism.client.SpecialColors;
import mekanism.client.gui.GuiMekanism;
import mekanism.client.gui.element.GuiInsetElement;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.slot.SlotType;
import mekanism.client.gui.element.tab.GuiEnergyTab;
import mekanism.client.render.MekanismRenderer;
import mekanism.common.lib.transmitter.TransmissionType;
import mekanism.common.util.MekanismUtils;
import mekanism.common.util.MekanismUtils.ResourceType;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;
import net.neoforged.neoforge.network.PacketDistributor;

@EventBusSubscriber(modid = McplMod.MOD_ID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
public final class LineScreen extends GuiMekanism<LineMenu> {
    private final List<Button> panel = new ArrayList<>();
    private final LineDashboard dashboard;
    private int tab = DASHBOARD_TAB;
    private TransmissionType sideMedium = TransmissionType.FLUID;
    private Node node = Node.PUMP;
    private int groupIndex;
    private int stagingSlot;
    private int amount = 1;
    private int settings;
    private boolean installedTarget;
    private int towerStage;
    private int towerIndex;
    private int towerHeight = 3;
    private int towerAmount = 1;
    private int drainIndex;
    private boolean drainTower;
    private static final String[] DRAINS = {"water", "pump_water", "tower_water", "pump_output", "heavy", "brine",
          "liquid", "lithium", "activation", "deuterium", "fuel_d", "tritium", "fuel_t", "fuel", "oxygen", "port_fuel", "port_oxygen"};
    private static final int[] POWERS = {0, 100, 250, 500, 1_000, 2_500, 5_000, 10_000, 25_000, 100_000, 250_000};
    private static final int SIDE_TAB = 4;
    private static final int DASHBOARD_TAB = 5;
    private static final int[] MAIN_TABS = {DASHBOARD_TAB, 0, 3, SIDE_TAB};
    private static final int INK = 0xff263a3e;
    private static final int ENERGY_COLOR = 0xff65d4a4;

    public LineScreen(LineMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        dashboard = new LineDashboard(menu);
        imageWidth = LineDashboard.WIDTH;
        imageHeight = LineDashboard.HEIGHT;
        inventoryLabelY = 138;
    }

    @SubscribeEvent
    public static void register(RegisterMenuScreensEvent event) {
        event.register(McplMod.LINE_MENU.get(), LineScreen::new);
    }

    @Override protected void init() {
        imageWidth = tab == DASHBOARD_TAB ? LineDashboard.WIDTH : 318;
        imageHeight = tab == DASHBOARD_TAB ? LineDashboard.HEIGHT : 237;
        menu.setSlotsVisible(tab != 0 && tab != DASHBOARD_TAB, tab != 0);
        super.init();
    }

    @Override protected void addGuiElements() {
        super.addGuiElements();
        panel.clear();
        if (tab == DASHBOARD_TAB) {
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
            addDashboardControl("mcpl.dashboard.flow", "mcpl.tab.overview", 62, 81, 36, () -> switchTab(0));
            addDashboardControl("mcpl.tab.recovery", "mcpl.tab.recovery", 8, 121, 51, () -> switchTab(3));
            addDashboardControl("mcpl.dashboard.pause", "mcpl.control.pause", 104, 121, 64, () -> send(LineMenu.PAUSE, 0, 0, 0));
        } else {
            String[] labels = {"dashboard", "overview", "recovery", "sides"};
            for (int i = 0; i < labels.length; i++) {
                int target = MAIN_TABS[i];
                LineButton button = new LineButton(leftPos + 8 + i * 71, topPos + 25, 68,
                      Component.translatable("mcpl.tab." + labels[i]), ignored -> {
                          if (target == SIDE_TAB) openSides(sideMedium);
                          else switchTab(target);
                      });
                button.setSelected(target == tab || target == 0 && tab < 3);
                addRenderableWidget(button);
            }
            buildPanel();
        }
    }

    private void addDashboardControl(String name, String tooltip, int x, int y, int width, Runnable action) {
        var button = new MekanismButton(this, x, y, width, 16, Component.translatable(name),
              (element, mouseX, mouseY) -> { action.run(); return true; }, null);
        button.setTooltip(Tooltip.create(Component.translatable(tooltip)));
        addRenderableWidget(button);
    }

    private void openSides(TransmissionType medium) {
        if (getWindows().isEmpty()) {
            addWindow(new LineSideWindow(this, menu::view, medium, selected -> sideMedium = selected));
        }
    }

    private void switchTab(int target) {
        tab = target;
        clearWidgets();
        setFocused(null);
        init();
    }

    private void button(String label, int x, int y, int width, Runnable action, boolean inPanel) {
        Button button = addRenderableWidget(new LineButton(leftPos + x, topPos + y, width,
              Component.translatable(label), ignored -> action.run()));
        if (inPanel) panel.add(button);
    }

    private void buildPanel() {
        for (Button button : panel) removeWidget(button);
        panel.clear();
        if (tab == 0) {
            button("mcpl.control.pause", 8, 205, 96, () -> send(LineMenu.PAUSE, 0, 0, 0), true);
        } else if (tab == 1) {
            button("<", 178, 65, 28, () -> selectGroup(-1), true);
            button(">", 280, 65, 28, () -> selectGroup(1), true);
            button("−", 178, 85, 30, () -> amount = Math.max(1, amount - (hasShiftDown() ? 16 : 1)), true);
            button("+", 278, 85, 30, () -> amount = Math.min(256, amount + (hasShiftDown() ? 16 : 1)), true);
            button("mcpl.control.speed", 178, 104, 63, () -> cycleUpgrade(0), true);
            button("mcpl.control.efficiency", 244, 104, 64, () -> cycleUpgrade(1), true);
            button("mcpl.control.filter", 178, 123, 63, () -> settings ^= 256, true);
            button("mcpl.control.quiet", 244, 123, 64, () -> settings ^= 512, true);
            button("mcpl.control.destination", 178, 142, 130, () -> installedTarget = !installedTarget, true);
            button("mcpl.control.install", 178, 161, 130, this::installAtNode, true);
            button("mcpl.control.maintain", 178, 180, 130, () -> send(LineMenu.MAINTAIN, selected().getInt("id"), amount, settings), true);
            button("mcpl.control.remove", 178, 199, 130, () -> send(LineMenu.REMOVE, selected().getInt("id"), amount, 0), true);
        } else if (tab == 2) {
            button("H−", 178, 75, 29, () -> towerHeight = Math.max(3, towerHeight - 1), true);
            button("H+", 210, 75, 29, () -> towerHeight = Math.min(18, towerHeight + 1), true);
            button("N−", 246, 75, 29, () -> towerAmount = Math.max(1, towerAmount - 1), true);
            button("N+", 279, 75, 29, () -> towerAmount = Math.min(16, towerAmount + 1), true);
            button("mcpl.control.assemble", 178, 104, 130, () -> send(LineMenu.ASSEMBLE, towerStage, towerAmount, towerHeight), true);
            button("<", 178, 126, 23, () -> towerIndex--, true);
            button(">", 285, 126, 23, () -> towerIndex++, true);
            button("mcpl.control.heater", 178, 181, 64, () -> send(LineMenu.HEATER, selectedTower().getInt("id"), 1, stagingSlot), true);
            button("mcpl.control.detach", 244, 181, 64, () -> send(LineMenu.DETACH, selectedTower().getInt("id"), 0, 0), true);
            button("mcpl.control.power", 178, 200, 64, this::cyclePower, true);
            button("mcpl.control.dismantle", 244, 200, 64, () -> send(LineMenu.DISMANTLE, selectedTower().getInt("id"), 0, 0), true);
        } else if (tab == 3) {
            button("mcpl.control.drain_source", 178, 78, 130, () -> { drainTower = !drainTower; drainIndex = 0; }, true);
            button("<", 178, 99, 25, () -> drainIndex--, true);
            button(">", 283, 99, 25, () -> drainIndex++, true);
            button("mcpl.control.drain", 178, 121, 130, () -> send(LineMenu.DRAIN,
                  drainTower ? selectedTower().getInt("id") : 0, drainSelection(), stagingSlot), true);
            button("mcpl.control.cancel_batch", 178, 153, 130, () -> send(LineMenu.CANCEL_BATCH,
                  drainTower ? selectedTower().getInt("id") : selected().getInt("id"), 0, drainTower ? 1 : 0), true);
            button("mcpl.control.cancel_maintenance", 178, 174, 130, () -> send(LineMenu.CANCEL_MAINTENANCE, 0, 0, 0), true);
            button("<", 178, 194, 25, () -> selectRecoveryTarget(-1), true);
            button(">", 283, 194, 25, () -> selectRecoveryTarget(1), true);
            button("mcpl.control.pack", 178, 211, 130, () -> send(LineMenu.PACK, 0, 0, 0), true);
        }
    }

    private void send(int action, int target, int count, int options) {
        if (menu.view().getLong("session") == 0 || drainTower && tab == 3 && target == 0 && (action == LineMenu.DRAIN || action == LineMenu.CANCEL_BATCH)) return;
        PacketDistributor.sendToServer(menu.request(action, target, count, options));
    }

    private int drainSelection() { return Math.floorMod(drainIndex, drainTower ? 2 : DRAINS.length); }

    private CompoundTag selected() {
        var matches = new ArrayList<CompoundTag>();
        for (Tag entry : menu.view().getList("groups", Tag.TAG_COMPOUND)) {
            var group = (CompoundTag) entry;
            if (tab == 3 || node.device().key().equals(group.getString("type"))) matches.add(group);
        }
        return matches.isEmpty() ? new CompoundTag() : matches.get(Math.floorMod(groupIndex, matches.size()));
    }

    private void installAtNode() {
        int group = installedTarget ? selected().getInt("id") : 0;
        if (menu.view().getLong("session") != 0 && (!installedTarget || group != 0)) {
            PacketDistributor.sendToServer(menu.requestInstall(node, stagingSlot, amount, group));
        }
    }

    private void selectRecoveryTarget(int direction) {
        if (drainTower) towerIndex += direction;
        else groupIndex += direction;
    }

    private CompoundTag selectedTower() {
        var selected = new ArrayList<CompoundTag>();
        var list = menu.view().getList("towers", Tag.TAG_COMPOUND);
        for (Tag entry : list) {
            CompoundTag tower = (CompoundTag) entry;
            if (tab == 3 || tower.getInt("stage") == towerStage) selected.add(tower);
        }
        return selected.isEmpty() ? new CompoundTag() : selected.get(Math.floorMod(towerIndex, selected.size()));
    }

    private void cyclePower() {
        CompoundTag tower = selectedTower();
        int next = 0;
        for (int power : POWERS) {
            if (power > tower.getLong("power")) { next = power; break; }
        }
        send(LineMenu.POWER, tower.getInt("id"), 0, next);
    }

    private void selectGroup(int direction) {
        groupIndex += direction;
        CompoundTag selection = selected();
        settings = selection.getInt("speed") | selection.getInt("energy") << 4
              | (selection.getBoolean("filter") ? 256 : 0) | (selection.getBoolean("quiet") ? 512 : 0);
    }

    private void cycleUpgrade(int option) {
        int shift = option * 4;
        int next = ((settings >> shift & 15) + 1) % 9;
        settings = settings & ~(15 << shift) | next << shift;
    }

    @Override public boolean mouseClicked(double x, double y, int button) {
        if (!getWindows().isEmpty()) return super.mouseClicked(x, y, button);
        if (tab == 0 && button == 0) {
            Node clicked = LineGraph.nodeAt(x - leftPos, y - topPos);
            if (clicked != null) {
                if (clicked.isPort()) {
                    openSides(clicked.port().medium());
                } else if (clicked.towerStage() >= 0) {
                    towerStage = clicked.towerStage();
                    towerIndex = 0;
                    switchTab(2);
                } else {
                    node = clicked;
                    groupIndex = 0;
                    amount = 1;
                    installedTarget = false;
                    switchTab(1);
                    selectGroup(0);
                }
                return true;
            }
        }
        var slot = getSlotUnderMouse();
        if (tab != 0 && tab != DASHBOARD_TAB && slot != null && slot.index >= 0 && slot.index < 18) stagingSlot = slot.index;
        return super.mouseClicked(x, y, button);
    }

    @Override public void render(GuiGraphics graphics, int x, int y, float delta) {
        if (tab == DASHBOARD_TAB) dashboard.sync();
        super.render(graphics, x, y, delta);
        if (!getWindows().isEmpty()) return;
        if (tab == 0) LineGraph.tooltip(graphics, font, menu.view(), x, y, x - leftPos, y - topPos);
        if (tab == 0 && x >= leftPos + 159 && x < leftPos + 232 && y >= topPos + 5 && y < topPos + 22) {
            var view = menu.view();
            graphics.renderTooltip(font, Component.translatable("mcpl.field.charge", FusionPort.ENERGY.amount(view), FusionPort.ENERGY.capacity(view)), x, y);
        }
        if (x >= leftPos + 178 && x < leftPos + 308 && tab == 1 && y >= topPos + 180 && y < topPos + 197) {
            CompoundTag group = selected();
            if (!group.isEmpty()) {
                int speed = (settings & 15) - group.getInt("speed");
                int energy = ((settings >> 4) & 15) - group.getInt("energy");
                int filter = ((settings >> 8) & 1) - (group.getBoolean("filter") ? 1 : 0);
                int quiet = ((settings >> 9) & 1) - (group.getBoolean("quiet") ? 1 : 0);
                graphics.renderTooltip(font, List.of(
                      Component.translatable("mcpl.tip.upgrade_sign"),
                      Component.translatable("mcpl.tip.upgrade_amounts", signed(speed * amount), signed(energy * amount),
                            signed(filter * amount), signed(quiet * amount))), Optional.empty(), x, y);
            }
        }
        if (x >= leftPos + 244 && x < leftPos + 308 && tab == 2 && y >= topPos + 200 && y < topPos + 217) {
            graphics.renderTooltip(font, Component.translatable("mcpl.tip.discard_heat"), x, y);
        }
    }

    @Override protected void slotClicked(Slot slot, int slotId, int mouseButton, ClickType type) {
        if (tab == DASHBOARD_TAB && type == ClickType.QUICK_MOVE) {
            send(LineMenu.MOVE_PLAYER_ITEM, slotId, 0, 0);
            return;
        }
        super.slotClicked(slot, slotId, mouseButton, type);
    }

    @Override protected void renderBg(GuiGraphics graphics, float delta, int x, int y) {
        if (tab == DASHBOARD_TAB) {
            super.renderBg(graphics, delta, x, y);
            for (var slot : menu.slots) {
                if (slot.isActive()) graphics.blit(SlotType.NORMAL.getTexture(), leftPos + slot.x - 1, topPos + slot.y - 1,
                      0, 0, 18, 18, 18, 18);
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

        if (tab == 0) return;
        well(graphics, 6, 61, 165, 39, 0xff9fbbb7);
        well(graphics, 6, 111, 165, 21, 0xffb0c6c4);
        well(graphics, 6, 146, 165, 80, 0xffbac9c7);
        well(graphics, 174, 43, 138, 180, 0xffdce7e3);
        for (var slot : menu.slots) {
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
        if (tab == DASHBOARD_TAB) {
            LineDashboard.draw(graphics, font, title, view);
            draw(graphics, playerInventoryTitle, 9, inventoryLabelY, 160);
            return;
        }
        draw(graphics, title, 9, 9, 146, 0xffe5f5ec);
        if (tab != 0) {
            draw(graphics, Component.translatable("mcpl.slots.input", stagingSlot + 1), 9, 52, 162);
            draw(graphics, Component.translatable("mcpl.slots.return"), 9, 101, 162);
            draw(graphics, playerInventoryTitle, 9, 138, 160);
        }
        String result = view.getBoolean("frozen") ? "mcpl.error.frozen" : view.getString("result");
        if (view.getBoolean("maintenance_pending") && !view.getString("maintenance").isEmpty()) result = view.getString("maintenance");
        else if (result.equals("mcpl.ok.queued")) result = view.getString("maintenance");
        if (!result.isEmpty()) draw(graphics, Component.translatable(result), 9, 227, 300,
              result.startsWith("mcpl.error.") ? 0xff782c2b : 0xff23594a);
        if (tab == 0) {
            boolean enabled = view.getBoolean("enabled");
            draw(graphics, Component.literal(LineGraph.compact(FusionPort.ENERGY.amount(view)) + " J"), 162, 9, 68, ENERGY_COLOR);
            graphics.fill(232, 11, 236, 15, enabled ? ENERGY_COLOR : 0xffecc488);
            draw(graphics, Component.translatable(enabled ? "mcpl.status.enabled" : "mcpl.status.paused")
                  .append(view.getBoolean("redstone") ? " · R" : ""), 241, 9, 68, 0xffe5f5ec);
            LineGraph.draw(graphics, font, view, x - leftPos, y - topPos);
        } else if (tab == 1) {
            CompoundTag group = selected();
            draw(graphics, Component.translatable("block.mekanism." + node.device().key()).append(" × " + group.getInt("count")), 178, 47, 132);
            if (!group.isEmpty()) {
                if (group.getInt("participants") > 0) draw(graphics, Component.translatable("mcpl.field.progress",
                      group.getInt("remaining"), group.getInt("progress_min"), group.getInt("progress_max"),
                      group.getInt("idle")), 178, 56, 132);
                draw(graphics, Component.literal(group.getInt("speed") + " / " + group.getInt("energy")
                      + (group.getBoolean("filter") ? " F" : "") + (group.getBoolean("quiet") ? " M" : "")), 217, 70, 58);
            }
            draw(graphics, Component.literal(amount + " · " + (settings & 15) + "/" + (settings >> 4 & 15)
                  + ((settings & 256) != 0 ? " F" : "") + ((settings & 512) != 0 ? " M" : "")), 212, 90, 63);
            draw(graphics, Component.translatable(installedTarget ? "mcpl.target.group" : "mcpl.target.keep"), 178, 218, 130);
        } else if (tab == 2) {
            draw(graphics, Component.translatable(towerStage == 0 ? "mcpl.tower.brine" : "mcpl.tower.lithium"), 178, 49, 132);
            draw(graphics, Component.literal("H" + towerHeight + " × " + towerAmount), 178, 65, 132);
            draw(graphics, Component.translatable("mcpl.tower.parts", (12 * towerHeight - 3) * towerAmount, towerAmount, 2 * towerAmount), 178, 94, 132);
            CompoundTag tower = selectedTower();
            int id = tower.getInt("id");
            if (id > 0) {
                draw(graphics, Component.literal("#" + id + " · H" + tower.getInt("height")), 207, 131, 75);
                draw(graphics, Component.translatable("mcpl.tower.heat", Math.round(tower.getDouble("temperature")), tower.getLong("supplied"), tower.getLong("power")), 178, 147, 132);
                draw(graphics, Component.translatable("mcpl.tower.tanks", tower.getLong("input"), tower.getLong("output")), 178, 157, 132);
                draw(graphics, Component.translatable("mcpl.tower.produced", tower.getLong("produced")), 178, 167, 132);
                if (!tower.getBoolean("heater")) draw(graphics, Component.translatable("mcpl.tower.no_heater"), 178, 218, 132);
            }
        } else if (tab == 3) {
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
    }

    private static String signed(int value) { return value > 0 ? "+" + value : Integer.toString(value); }

    private void draw(GuiGraphics graphics, Component label, int x, int y, int width) {
        draw(graphics, label, x, y, width, INK);
    }

    private void draw(GuiGraphics graphics, Component label, int x, int y, int width, int color) {
        graphics.drawString(font, font.plainSubstrByWidth(label.getString(), width), x, y, color, false);
    }
}
