package cn.mcpl.client;

import cn.mcpl.McplMod;
import cn.mcpl.game.LineMenu;
import cn.mcpl.game.LineSide;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;
import net.neoforged.neoforge.network.PacketDistributor;

@EventBusSubscriber(modid = McplMod.MOD_ID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
public final class LineScreen extends AbstractContainerScreen<LineMenu> {
    private final List<Button> panel = new ArrayList<>();
    private final List<LineButton> tabs = new ArrayList<>();
    private int tab;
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
    private static final String[] STAGES = {"pump", "brine", "distill", "separate", "rotary", "activate", "infuse"};
    private static final String[] DRAINS = {"water", "pump_water", "tower_water", "pump_output", "heavy", "brine",
          "liquid", "lithium", "activation", "deuterium", "fuel_d", "tritium", "fuel_t", "fuel", "oxygen", "port_fuel", "port_oxygen"};
    private static final int[] POWERS = {0, 100, 250, 500, 1_000, 2_500, 5_000, 10_000, 25_000, 100_000, 250_000};
    private static final int SIDE_TAB = 4;
    private static final int PANEL_X = 178;
    private static final int INK = 0xff263a3e;
    private static final int SCREEN_INK = 0xffd0e9e5;
    private static final int ENERGY_COLOR = 0xff65d4a4;

    private record Meter(String key, String capacityKey, int x, int color) {}

    private static final List<Meter> METERS = List.of(
          new Meter("water", "water_capacity", 178, 0xff62b9eb),
          new Meter("fuel", "fuel_capacity", 222, 0xffcf9be9),
          new Meter("oxygen", "oxygen_capacity", 266, 0xffa8dce1));

    private record FaceTile(LineSide side, int x, int y) {
        boolean contains(int mouseX, int mouseY) {
            return mouseX >= x && mouseX < x + 39 && mouseY >= y && mouseY < y + 26;
        }
    }

    private static final List<FaceTile> FACE_TILES = List.of(
          new FaceTile(LineSide.TOP, 223, 78),
          new FaceTile(LineSide.LEFT, 180, 108),
          new FaceTile(LineSide.FRONT, 223, 108),
          new FaceTile(LineSide.RIGHT, 266, 108),
          new FaceTile(LineSide.BOTTOM, 223, 138),
          new FaceTile(LineSide.BACK, 223, 168));

    public LineScreen(LineMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageWidth = 318;
        imageHeight = 237;
        inventoryLabelY = 138;
    }

    @SubscribeEvent
    public static void register(RegisterMenuScreensEvent event) {
        event.register(McplMod.LINE_MENU.get(), LineScreen::new);
    }

    @Override protected void init() {
        super.init();
        panel.clear();
        tabs.clear();
        String[] labels = {"overview", "devices", "towers", "recovery", "sides"};
        for (int i = 0; i < labels.length; i++) {
            int target = i;
            LineButton button = new LineButton(leftPos + 8 + i * 61, topPos + 25, 58,
                  Component.translatable("mcpl.tab." + labels[i]), ignored -> switchTab(target));
            button.setSelected(i == tab);
            tabs.add(addRenderableWidget(button));
        }
        buildPanel();
    }

    private void switchTab(int target) {
        tab = target;
        for (int i = 0; i < tabs.size(); i++) tabs.get(i).setSelected(i == tab);
        buildPanel();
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
            button("mcpl.control.pause", 178, 166, 130, () -> send(LineMenu.PAUSE, 0, 0, 0), true);
            button("mcpl.control.redstone", 178, 185, 130, () -> send(LineMenu.REDSTONE, 0, 0, 0), true);
            button("mcpl.control.pack", 178, 204, 130, () -> send(LineMenu.PACK, 0, 0, 0), true);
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
            button("mcpl.control.install", 178, 161, 130, () -> send(LineMenu.INSTALL, stagingSlot, amount,
                  installedTarget ? selected().getInt("id") : 0), true);
            button("mcpl.control.maintain", 178, 180, 130, () -> send(LineMenu.MAINTAIN, selected().getInt("id"), amount, settings), true);
            button("mcpl.control.remove", 178, 199, 130, () -> send(LineMenu.REMOVE, selected().getInt("id"), amount, 0), true);
        } else if (tab == 2) {
            button("mcpl.control.stage", 178, 45, 130, () -> { towerStage = 1 - towerStage; towerIndex = 0; }, true);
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
        }
    }

    private void send(int action, int target, int count, int options) {
        if (menu.view().getLong("session") == 0 || drainTower && tab == 3 && target == 0 && (action == LineMenu.DRAIN || action == LineMenu.CANCEL_BATCH)) return;
        PacketDistributor.sendToServer(menu.request(action, target, count, options));
    }

    private int drainSelection() { return Math.floorMod(drainIndex, drainTower ? 2 : DRAINS.length); }

    private CompoundTag selected() {
        var list = menu.view().getList("groups", Tag.TAG_COMPOUND);
        return list.isEmpty() ? new CompoundTag() : list.getCompound(Math.floorMod(groupIndex, list.size()));
    }

    private CompoundTag selectedTower() {
        var selected = new ArrayList<CompoundTag>();
        var list = menu.view().getList("towers", Tag.TAG_COMPOUND);
        for (Tag entry : list) {
            CompoundTag tower = (CompoundTag) entry;
            if (tower.getInt("stage") == towerStage) selected.add(tower);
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
        var slot = getSlotUnderMouse();
        if (slot != null && slot.index >= 0 && slot.index < 18) stagingSlot = slot.index;
        return super.mouseClicked(x, y, button);
    }

    @Override public void render(GuiGraphics graphics, int x, int y, float delta) {
        super.render(graphics, x, y, delta);
        renderTooltip(graphics, x, y);
        if (tab == 0) renderMeterTooltip(graphics, x, y);
        if (tab == SIDE_TAB) renderFaceTooltip(graphics, x, y);
        if (tab == 0 && x >= leftPos + 178 && x < leftPos + 295 && y >= topPos + 81 && y < topPos + 158) {
            int stage = (y - topPos - 81) / 11;
            CompoundTag status = menu.view().getList("stages", Tag.TAG_COMPOUND).getCompound(stage);
            if (!status.isEmpty()) graphics.renderTooltip(font, List.of(
                  Component.translatable("mcpl.stage." + STAGES[stage]),
                  Component.translatable("mcpl.flow." + STAGES[stage]),
                  Component.translatable("mcpl.tip.rates", rate(status.getDouble("actual")), rate(status.getDouble("possible")), rate(status.getDouble("configured"))),
                  Component.translatable("mcpl.reason." + status.getString("reason"))), Optional.empty(), x, y);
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

    @Override protected void renderBg(GuiGraphics graphics, float delta, int x, int y) {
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
            int sx = leftPos + slot.x;
            int sy = topPos + slot.y;
            graphics.fill(sx - 1, sy - 1, sx + 17, sy + 17, 0xff6c8383);
            graphics.fill(sx, sy, sx + 17, sy + 17, 0xfff0f6f0);
            graphics.fill(sx, sy, sx + 16, sy + 16, slot.index < 18 ? 0xffacbfbb : 0xffbccac7);
            if (tab != 0 && tab != SIDE_TAB && slot.index == stagingSlot) {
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

    @Override protected void renderLabels(GuiGraphics graphics, int x, int y) {
        draw(graphics, title, 9, 9, 202, 0xffe5f5ec);
        draw(graphics, Component.translatable("mcpl.slots.input", stagingSlot + 1), 9, 52, 162);
        draw(graphics, Component.translatable("mcpl.slots.return"), 9, 101, 162);
        draw(graphics, playerInventoryTitle, 9, 138, 160);
        CompoundTag view = menu.view();
        String result = view.getBoolean("frozen") ? "mcpl.error.frozen" : view.getString("result");
        if (view.getBoolean("maintenance_pending") && !view.getString("maintenance").isEmpty()) result = view.getString("maintenance");
        else if (result.equals("mcpl.ok.queued")) result = view.getString("maintenance");
        if (!result.isEmpty()) draw(graphics, Component.translatable(result), 9, 227, 300,
              result.startsWith("mcpl.error.") ? 0xff782c2b : 0xff23594a);
        if (tab == 0) {
            drawOverview(graphics, view);
        } else if (tab == 1) {
            CompoundTag group = selected();
            String type = group.getString("type");
            if (!type.isEmpty()) {
                draw(graphics, Component.translatable("block.mekanism." + type).append(" × " + group.getInt("count")), 178, 47, 132);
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
            draw(graphics, Component.translatable(towerStage == 0 ? "mcpl.tower.brine" : "mcpl.tower.lithium")
                  .append(" · H" + towerHeight + " × " + towerAmount), 178, 65, 132);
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
        } else {
            drawSides(graphics, view);
        }
    }

    private void drawOverview(GuiGraphics graphics, CompoundTag view) {
        boolean enabled = view.getBoolean("enabled");
        graphics.fill(223, 11, 227, 15, enabled ? ENERGY_COLOR : 0xffecc488);
        draw(graphics, Component.translatable(enabled ? "mcpl.status.enabled" : "mcpl.status.paused")
              .append(view.getBoolean("redstone") ? " · R" : ""), 231, 9, 78, 0xffe5f5ec);

        for (Meter meter : METERS) {
            int x = meter.x();
            long value = view.getLong(meter.key());
            graphics.fill(x, 46, x + 41, 77, 0xff243d46);
            graphics.renderOutline(x, 46, 41, 31, 0xff607e80);
            draw(graphics, Component.translatable("mcpl.gauge." + meter.key()), x + 3, 49, 35, SCREEN_INK);
            graphics.fill(x + 3, 60, x + 38, 64, 0xff152b32);
            int width = fillPixels(value, view.getLong(meter.capacityKey()), 35);
            if (width > 0) graphics.fill(x + 3, 60, x + 3 + width, 64, meter.color());
            draw(graphics, Component.literal(compact(value)), x + 3, 66, 35, SCREEN_INK);
        }
        graphics.fill(178, 79, 294, 159, 0xff253f47);
        graphics.renderOutline(178, 79, 116, 80, 0xff607e80);
        var stages = view.getList("stages", Tag.TAG_COMPOUND);
        for (int i = 0; i < STAGES.length; i++) {
            CompoundTag info = stages.getCompound(i);
            int y = 81 + i * 11;
            if (i % 2 == 0) graphics.fill(179, y - 1, 293, y + 9, 0xff2f4b53);
            double actual = info.getDouble("actual");
            String reason = info.getString("reason");
            int indicator = actual > 0 ? ENERGY_COLOR : reason.isEmpty() || "ready".equals(reason)
                  || "paused".equals(reason) ? 0xff7d9a9e : 0xfff1bd79;
            graphics.fill(182, y + 2, 185, y + 5, indicator);
            draw(graphics, Component.translatable("mcpl.stage." + STAGES[i]), 188, y, 65, SCREEN_INK);
            String value = rate(actual);
            draw(graphics, Component.literal(value), 290 - font.width(value), y, 38, indicator);
        }
        graphics.fill(297, 79, 307, 159, 0xff203943);
        graphics.renderOutline(297, 79, 10, 80, 0xff607e80);
        int height = fillPixels(view.getLong("energy"), view.getLong("capacity"), 76);
        if (height > 0) graphics.fillGradient(299, 157 - height, 305, 157, 0xff88e5b7, 0xff389f89);
    }

    private static int fillPixels(long value, long capacity, int length) {
        if (value <= 0 || capacity <= 0) return 0;
        return Math.max(1, (int) Math.ceil(length * Math.min(1, (double) value / capacity)));
    }

    private void renderMeterTooltip(GuiGraphics graphics, int x, int y) {
        CompoundTag view = menu.view();
        int localX = x - leftPos;
        int localY = y - topPos;
        if (localY >= 46 && localY < 77) {
            for (Meter meter : METERS) {
                if (localX >= meter.x() && localX < meter.x() + 41) {
                    graphics.renderTooltip(font, List.of(Component.translatable("mcpl.gauge." + meter.key()),
                          Component.translatable("mcpl.gauge.amount", view.getLong(meter.key()), view.getLong(meter.capacityKey()))),
                          Optional.empty(), x, y);
                    return;
                }
            }
        }
        if (localX >= 297 && localX < 307 && localY >= 79 && localY < 159) {
            graphics.renderTooltip(font, Component.translatable("mcpl.field.charge", view.getLong("energy"), view.getLong("capacity")), x, y);
        }
    }

    private void drawSides(GuiGraphics graphics, CompoundTag view) {
        draw(graphics, Component.translatable("mcpl.side.title"), PANEL_X + 2, 49, 124);
        Direction facing = Direction.byName(view.getString("facing"));
        if (facing != null) {
            draw(graphics, Component.translatable("mcpl.side.facing", directionLabel(facing)), PANEL_X + 2, 62, 124);
        }
        graphics.fill(241, 89, 243, 181, 0xff90a9a8);
        graphics.fill(199, 119, 285, 121, 0xff90a9a8);
        for (FaceTile tile : FACE_TILES) {
            LineSide face = tile.side();
            int x = tile.x();
            int y = tile.y();
            graphics.fill(x, y, x + 39, y + 26, face == LineSide.FRONT ? 0xff335b61 : 0xff2a424a);
            graphics.renderOutline(x, y, 39, 26, face == LineSide.FRONT ? 0xff548d84 : 0xff779594);
            graphics.fill(x + 3, y + 2, x + 36, y + 4, portColor(face));
            draw(graphics, Component.translatable("mcpl.side.face." + face.key()), x + 3, y + 6, 33, SCREEN_INK);
            draw(graphics, Component.translatable("mcpl.side.badge." + face.role()), x + 3, y + 15, 33, portColor(face));
        }
        draw(graphics, Component.translatable("mcpl.side.fixed"), PANEL_X + 2, 204, 125);
    }

    private void renderFaceTooltip(GuiGraphics graphics, int x, int y) {
        Direction facing = Direction.byName(menu.view().getString("facing"));
        if (facing == null) return;
        for (FaceTile tile : FACE_TILES) {
            if (!tile.contains(x - leftPos, y - topPos)) continue;
            LineSide face = tile.side();
            graphics.renderTooltip(font, List.of(
                  Component.translatable("mcpl.side.face." + face.key()).append(" · ").append(directionLabel(face.direction(facing))),
                  Component.translatable("mcpl.side.role." + face.role())), Optional.empty(), x, y);
            return;
        }
    }

    private static Component directionLabel(Direction direction) {
        return Component.translatable("mcpl.direction." + direction.getSerializedName());
    }

    private static int portColor(LineSide side) {
        return switch (side) {
            case LEFT -> 0xff62b9eb;
            case FRONT -> 0xffcf9be9;
            case BOTTOM -> 0xffa8dce1;
            case BACK -> ENERGY_COLOR;
            case TOP -> 0xfff3d386;
            case RIGHT -> 0xff92a7aa;
        };
    }

    private static String rate(double value) { return value >= 1_000 ? compact(Math.round(value)) : String.format(Locale.ROOT, "%.2f", value); }
    private static String signed(int value) { return value > 0 ? "+" + value : Integer.toString(value); }

    private static String compact(long value) {
        if (value >= 1_000_000) return String.format(Locale.ROOT, "%.1fM", value / 1_000_000.0);
        if (value >= 1_000) return String.format(Locale.ROOT, "%.1fk", value / 1_000.0);
        return Long.toString(value);
    }

    private void draw(GuiGraphics graphics, Component label, int x, int y, int width) {
        draw(graphics, label, x, y, width, INK);
    }

    private void draw(GuiGraphics graphics, Component label, int x, int y, int width, int color) {
        graphics.drawString(font, font.plainSubstrByWidth(label.getString(), width), x, y, color, false);
    }
}
