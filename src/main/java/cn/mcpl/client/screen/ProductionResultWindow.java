package cn.mcpl.client.screen;

import cn.mcpl.client.LabelText;
import cn.mcpl.client.RateDisplay;
import cn.mcpl.client.graph.GraphEditor;
import cn.mcpl.core.DeviceSlot;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDefinition.Node;
import cn.mcpl.line.processing.ProductionSettings;
import cn.mcpl.line.menu.LineMenu;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Tooltip;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.Map;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.window.GuiWindow;
import mekanism.common.inventory.container.SelectedWindowData.WindowType;
import mekanism.common.util.text.EnergyDisplay;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;

/** 一次反推的只读结果。保留下面的配置窗口，返回后可调整参数重新计算。 */
final class ProductionResultWindow extends GuiWindow {
    private static final int WIDTH = 304, HEIGHT = 223;
    private static final int TEXT = 0xff333333, RATE = 0xff13586a, GOOD = 0xff185a32, WARN = 0xff963819, POWER = 0xff593578;
    private final LineScreen screen;
    private final Map<Integer, Node> nodes = new HashMap<>();
    private final MekanismButton[] tabs = new MekanismButton[3];
    private final MekanismButton previous, next;
    private final MekanismButton copy, review;
    private final long revision;
    private final Runnable closeSettings;
    private int applying;
    private long deadline;
    private String failure;
    private final int sequence;
    private final long started = Util.getMillis();
    private int tab, page;

    ProductionResultWindow(LineScreen screen, ProductionSettings settings, Runnable closeSettings) {
        super(screen, (screen.getXSize() - WIDTH) / 2, (screen.getYSize() - HEIGHT) / 2, WIDTH, HEIGHT, WindowType.UNSPECIFIED);
        this.screen = screen;
        for (var node : screen.getMenu().graphDefinition().nodes()) nodes.put(node.id(), node);
        sequence = screen.getMenu().requestProduction(settings);
        revision = screen.getMenu().view().getLong("graph_revision");
        String[] keys = {"overview", "stages", "materials"};
        for (int i = 0; i < tabs.length; i++) {
            int index = i;
            tabs[i] = button(9 + 96 * i, 22, 94, tr(keys[i]), () -> { tab = index; page = 0; });
            tabs[i].active = false;
        }
        previous = button(9, 198, 25, Component.literal("‹"), () -> page--);
        next = button(98, 198, 25, Component.literal("›"), () -> page++);
        previous.active = next.active = false;
        button(221, 198, 74, tr("back"), this::close);
        copy = button(9, 198, 88, tr("copy"), () -> {
            var result = screen.getMenu().productionResult(sequence);
            if (result == null || !result.contains("blueprint")) return;
            Minecraft.getInstance().keyboardHandler.setClipboard(result.getString("blueprint"));
            copied();
        });
        review = button(101, 198, 116, tr("review"), () -> {
            var menu = screen.getMenu();
            var result = menu.productionResult(sequence);
            if (result == null || !result.contains("blueprint")) return;
            screen.addWindow(new EquipmentWindow(screen, result.getString("blueprint"), () -> {
                applying = menu.requestBlueprint(Integer.toString(sequence), revision, LineMenu.APPLY_PRODUCTION);
                deadline = Util.getMillis() + 10_000;
                tab = 0;
            }, true));
        });
        copy.active = review.active = false;
        this.closeSettings = closeSettings;
    }

    private void copied() { copy.setMessage(tr("copied")); }

    /** 在屏幕绘制窗口列表前处理回执，避免绘制中改变窗口栈。 */
    boolean finishApplication() {
        if (applying == 0) return false;
        var menu = screen.getMenu();
        if (menu.hasEditReply(applying)) {
            applying = 0;
            String key = menu.view().getString("edit_result");
            if ("mcpl.production.applied".equals(key) && menu.view().contains("equipment_target")) {
                close();
                closeSettings.run();
                return true;
            }
            failure = key;
        } else if (Util.getMillis() >= deadline) {
            applying = 0;
            failure = "mcpl.graph.apply_timeout";
        }
        return false;
    }

    private MekanismButton button(int x, int y, int width, Component label, Runnable action) {
        var button = new MekanismButton(screen, relativeX + x, relativeY + y, width, 16, label,
              (element, mx, my) -> { action.run(); return true; }, null);
        addChild(button);
        return button;
    }

    private static Component tr(String key, Object... args) {
        return Component.translatable("mcpl.production." + key, args);
    }

    @Override public void renderForeground(GuiGraphics graphics, int mouseX, int mouseY) {
        var data = screen.getMenu().productionResult(sequence);
        if (applying != 0 || failure != null) {
            for (var button : tabs) button.active = false;
            copy.active = review.active = false;
            super.renderForeground(graphics, mouseX, mouseY);
            draw(graphics, applying != 0 ? tr("waiting") : Component.translatable(failure), 12, 100, 280, WARN, true);
            return;
        }
        boolean ready = data != null && !data.contains("error");
        copy.visible = review.visible = tab == 0;
        copy.active = review.active = ready && data.contains("blueprint");
        if (ready && !copy.active) {
            var reason = Tooltip.create(data.contains("plan_error") ? Component.translatable(data.getString("plan_error")) : tr("unreachable"));
            copy.setTooltip(reason);
            review.setTooltip(reason);
        }
        for (int i = 0; i < tabs.length; i++) tabs[i].active = ready && tab != i;
        var rows = ready && tab != 0 ? data.getList(tab == 1 ? "stages" : "materials", Tag.TAG_COMPOUND) : null;
        int count = tab == 1 ? 4 : 7;
        int pages = rows == null ? 1 : Math.max(1, Math.ceilDiv(rows.size(), count));
        previous.visible = next.visible = pages > 1;
        previous.active = page > 0 && pages > 1;
        next.active = page + 1 < pages;
        super.renderForeground(graphics, mouseX, mouseY);
        draw(graphics, tr("result"), 20, 9, 264, TEXT, true);
        if (data == null) {
            boolean timeout = Util.getMillis() - started > 10_000;
            draw(graphics, tr(timeout ? "timeout" : "waiting"), 12, 98, 280, timeout ? WARN : TEXT, true);
            return;
        }
        if (!ready) {
            var node = nodes.get(data.getInt("node"));
            if (node != null) {
                var port = node.port(data.getString("port"));
                var title = Component.literal("#" + node.id() + "  ").append(name(node));
                if (port != null && port.material().known()) title.append(" · ").append(port.material().name());
                draw(graphics, title, 12, 71, 280, TEXT, true);
            }
            graphics.drawWordWrap(gui().font(), tr("error." + data.getString("error")), relativeX + 20, relativeY + 95, 264, WARN);
            return;
        }
        if (tab == 0) {
            overview(graphics, data);
            return;
        }
        if (pages > 1) draw(graphics, Component.literal((page + 1) + " / " + pages), 35, 202, 62, TEXT, true);
        draw(graphics, tr(tab == 1 ? "counts" : "demand"), 10, 44, 284, TEXT, true);
        for (int i = 0; i < count && page * count + i < rows.size(); i++) {
            var row = rows.getCompound(page * count + i);
            var node = nodes.get(row.getInt("node"));
            int height = tab == 1 ? 34 : 19;
            int y = 59 + i * height;
            if (i % 2 == 0) graphics.fill(relativeX + 9, relativeY + y - 5, relativeX + WIDTH - 9, relativeY + y + height - 7, 0x16000000);
            if (tab == 1) {
                draw(graphics, Component.literal("#" + node.id() + " ").append(name(node)), 12, y, 145, TEXT, false);
                draw(graphics, LineMachinePanel.tierLabel(DeviceSlot.decode(row.getInt("slot"))), 159, y, 66, RATE, true);
                int add = row.getInt("additional");
                String required = row.getString("required");
                boolean limited = !required.equals(Integer.toString(add));
                draw(graphics, Component.literal(row.getInt("existing") + " +" + add + (limited ? "/" + required : "")),
                      228, y, 64, limited ? WARN : GOOD, true);
                var port = node.port(row.getString("port"));
                var rates = port.material().name().copy().append("  ").append(number(row, "target"))
                      .append(" / ").append(number(row, "capacity")).append(" ")
                      .append(Component.translatable(ProductionSettings.Unit.choices(port.material().medium()).getFirst().key()));
                draw(graphics, rates, 18, y + 14, 185, RATE, false);
                draw(graphics, power(BigDecimal.valueOf(row.getLong("power"))), 206, y + 14, 86, POWER, true);
            } else {
                boolean input = node.kind() == GraphDefinition.Kind.INPUT;
                boolean target = node.id() == data.getInt("outlet");
                draw(graphics, tr(input ? "input" : target ? "product" : "extra"), 12, y, 52, target ? GOOD : TEXT, false);
                draw(graphics, Component.literal("#" + node.id() + " ").append(name(node)), 66, y, 124, TEXT, false);
                draw(graphics, rate(row, "rate", node), 192, y, 100, RATE, true);
            }
        }
    }

    private void overview(GuiGraphics graphics, CompoundTag data) {
        var outlet = nodes.get(data.getInt("outlet"));
        boolean limited = new BigDecimal(data.getString("shortfall")).signum() > 0;
        draw(graphics, tr(limited ? "limited" : "met", name(outlet)), 10, 45, 284, limited ? WARN : GOOD, true);
        int y = 61;
        for (String key : new String[]{"target", "current", "projected", "shortfall"}) {
            pair(graphics, key, rate(data, key, outlet), y, limited && key.equals("shortfall") ? WARN : RATE);
            y += 15;
        }
        pair(graphics, "average", data.contains("average") ? power(new BigDecimal(data.getString("average")))
              : tr(limited ? "unreachable" : "mixed"), 122, POWER);
        pair(graphics, "current_peak", power(BigDecimal.valueOf(data.getLong("current_power"))), 137, POWER);
        pair(graphics, "peak", power(BigDecimal.valueOf(data.getLong("power"))), 152, POWER);
        pair(graphics, "slots", Component.literal(data.getInt("used") + " / " + data.getInt("available")), 167, TEXT);
        draw(graphics, tr("assumptions"), 10, 184, 284, TEXT, true);
    }

    private static Component name(Node node) {
        return node.external() ? node.externalPort().material().name() : GraphEditor.machineTitle(node.machine());
    }

    private static Component rate(CompoundTag data, String key, Node node) {
        var unit = ProductionSettings.Unit.choices(node.externalPort().material().medium()).getFirst();
        return Component.literal(number(data, key) + " ")
              .append(Component.translatable(unit.key()));
    }

    private static String number(CompoundTag data, String key) {
        return RateDisplay.planned(new BigDecimal(data.getString(key)), Screen.hasShiftDown());
    }

    /** 常规显示跟随 Mek 能量单位，按 Shift 查看未取整的焦耳数，避免微小平均值显示为零。 */
    private static Component power(BigDecimal amount) {
        if (Screen.hasShiftDown() || amount.signum() > 0 && amount.compareTo(BigDecimal.ONE) < 0) {
            return Component.literal(RateDisplay.planned(amount, Screen.hasShiftDown()) + " J/t");
        }
        return EnergyDisplay.of(amount.setScale(0, RoundingMode.HALF_UP).longValueExact()).getTextComponent().copy().append("/t");
    }

    private void pair(GuiGraphics graphics, String key, Component value, int y, int color) {
        draw(graphics, tr(key), 19, y, 131, TEXT, false);
        draw(graphics, value, 151, y, 137, color, true);
    }

    private void draw(GuiGraphics graphics, Component label, int x, int y, int width, int color, boolean center) {
        LabelText.draw(graphics, gui().font(), label.getString(), relativeX + x, relativeY + y, width, color, center, false);
    }
}
