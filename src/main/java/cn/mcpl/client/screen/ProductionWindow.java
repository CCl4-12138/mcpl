package cn.mcpl.client.screen;

import cn.mcpl.client.graph.GraphPanel;
import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.core.DeviceIdentity;
import cn.mcpl.graph.GraphDefinition.Node;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.line.processing.ProductionSettings;
import cn.mcpl.line.processing.ProductionSettings.Unit;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import mekanism.api.Upgrade;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.text.GuiTextField;
import mekanism.client.gui.element.window.GuiWindow;
import mekanism.common.inventory.container.SelectedWindowData.WindowType;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

/** 流程图的目标设置窗口。编辑副本，只有明确保存才替换本次菜单的规划参数。 */
final class ProductionWindow extends GuiWindow {
    private static final int WIDTH = 284, HEIGHT = 211;
    private final LineScreen screen;
    private final List<Node> outputs, machines;
    private final EnumMap<Upgrade, Integer> levels = new EnumMap<>(Upgrade.class);
    private final List<Upgrade> options = new ArrayList<>();
    private final Map<Integer, Spec> overrides = new HashMap<>();
    private final MekanismButton stages;
    private final List<MekanismButton> controls = new ArrayList<>();
    private final GuiTextField amount;
    private final MekanismButton product, unitButton, save;
    private final MekanismButton normal, maximum, clear, largeButton;
    private final int maxTier;
    private int index, tier;
    private boolean large;
    private Unit unit;

    ProductionWindow(LineScreen screen, int traced, ProductionSettings previous, Consumer<ProductionSettings> accept) {
        super(screen, (screen.getXSize() - WIDTH) / 2, (screen.getYSize() - HEIGHT) / 2, WIDTH, HEIGHT, WindowType.UNSPECIFIED);
        this.screen = screen;
        var graph = screen.getMenu().graphDefinition();
        outputs = ProductionSettings.outlets(graph);
        machines = graph.nodes().stream().filter(n -> !n.external() && n.machine().device() != null).toList();
        maxTier = machines.stream().mapToInt(n -> n.machine().device().tierCount() - 1).max().orElse(0);
        boolean hasLarge = machines.stream().anyMatch(n -> n.machine().device().available(DeviceIdentity.LARGE));
        if (previous != null) {
            tier = Math.min(previous.tier(), maxTier);
            large = hasLarge && previous.large();
            levels.putAll(previous.levels());
            unit = previous.unit();
            for (var node : machines) {
                var custom = previous.overrides().get(node.id());
                if (custom != null && custom.equals(previous.candidate(node))) overrides.put(node.id(), custom);
            }
        }
        int selected = traced >= 0 ? traced : previous == null ? -1 : previous.outlet();
        for (int i = 0; i < outputs.size(); i++) if (outputs.get(i).id() == selected) index = i;
        product = button(76, 23, 198, "", () -> {
            index = (index + 1) % outputs.size();
            refreshTarget();
        });
        product.active = outputs.size() > 1;
        amount = new GuiTextField(screen, relativeX + 76, relativeY + 43, 115, 16);
        amount.setMaxLength(18);
        amount.setInputValidator(c -> c >= '0' && c <= '9' || c == '.');
        amount.setText(previous == null ? "1" : previous.amount());
        addChild(amount);
        unitButton = button(195, 43, 79, "", () -> {
            var choices = units();
            unit = choices.get((choices.indexOf(unit) + 1) % choices.size());
            refreshTarget();
        });
        refreshTarget();
        if (maxTier > 0) {
            button(10, 82, 16, "−", () -> { tier = Math.max(0, tier - 1); refreshOptions(); });
            button(126, 82, 16, "+", () -> { tier = Math.min(maxTier, tier + 1); refreshOptions(); });
        }
        if (hasLarge) {
            largeButton = button(147, 82, 127, largeKey(), () -> { large = !large; refreshOptions(); });
            largeButton.setTooltip(Tooltip.create(Component.translatable("mcpl.debug.large_hint")));
        } else largeButton = null;
        for (int i = 0; i < 6; i++) {
            int slot = i, x = 10 + (i % 2) * 137, y = 103 + i / 2 * 19;
            for (int sign : new int[]{-1, 1}) {
                var control = button(x + (sign < 0 ? 0 : 111), y, 16, sign < 0 ? "−" : "+", () -> {
                    var upgrade = options.get(slot);
                    ProductionSettings.adjust(levels, upgrade, levels.getOrDefault(upgrade, 0) + sign * LineScreen.adjustmentStep());
                });
                controls.add(control);
            }
        }
        clear = button(10, 163, 85, "mcpl.production.none", () -> levels.clear());
        normal = button(99, 163, 86, "mcpl.production.normal", () -> preset(false));
        maximum = button(189, 163, 85, "mcpl.production.max", () -> preset(true));
        refreshOptions();
        button(10, 185, 85, "gui.cancel", this::close);
        stages = button(99, 185, 86, "mcpl.production.stages", () -> {
            var defaults = new ProductionSettings(-1, amount.getText(), unit, tier, large, levels, Map.of());
            screen.addWindow(new ProductionStageWindow(screen, machines, defaults, overrides, result -> {
                overrides.clear();
                overrides.putAll(result);
                updateStageLabel();
            }));
        });
        stages.active = !machines.isEmpty();
        updateStageLabel();
        save = button(189, 185, 85, "mcpl.production.calculate", () -> {
            if (!outputs.isEmpty() && unit.perTick(amount.getText()) != null) {
                var settings = new ProductionSettings(outputs.get(index).id(), amount.getText(), unit, tier, large, levels, overrides);
                accept.accept(settings);
                screen.addWindow(new ProductionResultWindow(screen, settings, this::close));
            }
        });
        save.setTooltip(Tooltip.create(Component.translatable("mcpl.production.help")));
    }

    private void updateStageLabel() {
        stages.setMessage(Component.translatable("mcpl.production.stages").append(overrides.isEmpty() ? "" : " (" + overrides.size() + ")"));
    }

    private String largeKey() { return large ? "mcpl.debug.large_on" : "mcpl.debug.large_off"; }

    private List<Unit> units() {
        return Unit.choices(outputs.get(index).externalPort().material().medium());
    }

    private void refreshTarget() {
        if (outputs.isEmpty()) {
            product.setMessage(Component.translatable("mcpl.production.empty"));
            unitButton.active = false;
            return;
        }
        var node = outputs.get(index);
        var title = Component.literal("#" + node.id() + "  ").append(GraphPanel.materialLabel(screen.getMenu(), node, node.externalPort()));
        product.setMessage(title);
        product.setTooltip(Tooltip.create(title));
        if (unit == null || !units().contains(unit)) unit = units().getFirst();
        unitButton.setMessage(Component.translatable(unit.key()));
    }

    /** 设备型号切换后只展示可用升级，隐藏项不参与本次装机配置。 */
    private void refreshOptions() {
        if (largeButton != null) largeButton.setMessage(Component.translatable(largeKey()));
        options.clear();
        ProductionSettings.upgrades().forEach(this::offer);
        levels.keySet().retainAll(options);
        clear.active = maximum.active = !options.isEmpty();
        normal.active = normal.visible = options.stream().anyMatch(u ->
              MekDevices.isStackingUpgrade(u) || MekDevices.empoweredPrerequisite(u) != null);
        for (int i = 0; i < controls.size(); i++) {
            var control = controls.get(i);
            control.active = control.visible = i / 2 < options.size();
            if (control.visible) control.setTooltip(MekDevices.empoweredPrerequisite(options.get(i / 2)) == null
                  ? LineScreen.adjustmentTooltip() : Tooltip.create(Component.translatable("mcpl.debug.empowered_hint")));
        }
    }

    private void offer(Upgrade upgrade) {
        if (upgrade != null && machines.stream().anyMatch(n ->
              n.machine().device().supports(ProductionSettings.identity(n, tier, large), upgrade))) options.add(upgrade);
    }

    private void preset(boolean all) {
        levels.clear();
        for (var upgrade : options) {
            if (all || upgrade == Upgrade.SPEED || upgrade == Upgrade.ENERGY || upgrade == Upgrade.CHEMICAL) {
                ProductionSettings.adjust(levels, upgrade, MekDevices.upgradeLimit(upgrade));
            }
        }
    }

    private MekanismButton button(int x, int y, int width, String key, Runnable action) {
        var label = key.startsWith("mcpl.") || key.startsWith("gui.") ? Component.translatable(key) : Component.literal(key);
        var button = new MekanismButton(screen, relativeX + x, relativeY + y, width, 16, label,
              (element, mouseX, mouseY) -> { action.run(); return true; }, null);
        addChild(button);
        return button;
    }

    @Override public void renderForeground(GuiGraphics graphics, int mouseX, int mouseY) {
        var rate = unit == null || outputs.isEmpty() ? null : unit.perTick(amount.getText());
        save.active = rate != null && screen.getMenu().view().getLong("session") != 0;
        super.renderForeground(graphics, mouseX, mouseY);
        center(graphics, Component.translatable("mcpl.production.title"), 142, 9);
        center(graphics, Component.translatable("mcpl.production.product"), 41, 27);
        center(graphics, Component.translatable("mcpl.production.rate"), 41, 47);
        if (!outputs.isEmpty()) {
            var text = rate == null ? Component.translatable("mcpl.production.invalid")
                  : Component.literal("≈ " + rate.round(MathContext.DECIMAL32).stripTrailingZeros().toPlainString() + " ")
                        .append(Component.translatable(units().getFirst().key()));
            graphics.drawString(gui().font(), text, relativeX + 76, relativeY + 64, rate == null ? 0xff992222 : 0xff155844, false);
        }
        if (options.size() <= 4) center(graphics, Component.translatable("mcpl.production.hint"), 142, 146);
        if (maxTier > 0) center(graphics, Component.translatable("mcpl.debug.factory_tier",
              LineMachinePanel.tierLabel(DeviceIdentity.standard(tier))), 76, 86);
        for (int i = 0; i < options.size(); i++) {
            var upgrade = options.get(i);
            center(graphics, LineMachineUpgrades.upgradeName(upgrade).copy().append(" " + levels.getOrDefault(upgrade, 0)
                  + "/" + MekDevices.upgradeLimit(upgrade)), 73 + (i % 2) * 137, 107 + i / 2 * 19);
        }
    }

    private void center(GuiGraphics graphics, Component label, int x, int y) {
        graphics.drawString(gui().font(), label, relativeX + x - gui().font().width(label) / 2, relativeY + y, 0xff333333, false);
    }
}
