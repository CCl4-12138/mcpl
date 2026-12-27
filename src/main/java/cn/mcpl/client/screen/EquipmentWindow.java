package cn.mcpl.client.screen;

import cn.mcpl.client.graph.GraphEditor;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.line.blueprint.BalancedBlueprint;
import cn.mcpl.line.blueprint.EquipmentChecklist;
import cn.mcpl.line.menu.LineMenu;
import java.util.ArrayList;
import java.util.List;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.window.GuiConfirmationDialog;
import mekanism.client.gui.element.window.GuiWindow;
import mekanism.common.inventory.container.SelectedWindowData.WindowType;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.jetbrains.annotations.Nullable;

/** 导入前查看建造需求，导入后从菜单快照核对总缺件和逐节点配置。 */
public final class EquipmentWindow extends GuiWindow {
    private static final int WIDTH = 266, ROWS = 11;
    private final LineScreen screen;
    private final boolean preview;
    private final boolean production;
    private final List<FormattedCharSequence> lines = new ArrayList<>();
    private BalancedBlueprint plan;
    private CompoundTag previous;
    private int page;
    private boolean details;
    private final MekanismButton summary, nodes;

    public EquipmentWindow(LineScreen screen, String text, @Nullable Runnable apply) {
        this(screen, text, apply, false);
    }

    /** 规划预览与普通导入共用确认操作，但按当前设备、塔和备用升级计算缺件。 */
    EquipmentWindow(LineScreen screen, String text, @Nullable Runnable apply, boolean production) {
        super(screen, (screen.getXSize() - WIDTH) / 2, (screen.getYSize() - 190) / 2, WIDTH, 190, WindowType.UNSPECIFIED);
        this.screen = screen;
        this.production = production;
        preview = apply != null && !production;
        interactionStrategy = InteractionStrategy.NONE;
        try {
            plan = BalancedBlueprint.decode(text);
        } catch (IllegalArgumentException | com.google.gson.JsonParseException error) {
            // 调低配置或移除附属后，仍允许玩家清除无法读取的目标，不动已安装的设备。
            line(Component.translatable("mcpl.plan.unavailable").withStyle(ChatFormatting.DARK_RED));
        }
        summary = button(9, 21, 119, "mcpl.plan.summary", () -> select(false));
        nodes = button(137, 21, 119, "mcpl.plan.nodes", () -> select(true));
        select(false);
        button(9, 164, 20, "<", () -> page = Math.max(0, page - 1));
        button(73, 164, 20, ">", () -> page = Math.min(pages() - 1, page + 1));
        if (apply != null) {
            button(101, 164, 65, "gui.cancel", this::close);
            button(171, 164, 85, production ? "mcpl.production.set_target" : "mcpl.plan.apply",
                  () -> { close(); apply.run(); }).active = plan != null;
        } else {
            var load = button(101, 164, 65, "mcpl.plan.load", () -> {
                page = 0;
                screen.send(LineMenu.LOAD_TARGET, 0, 0, 0);
            });
            load.active = plan != null;
            load.setTooltip(Tooltip.create(Component.translatable("mcpl.plan.load_hint")));
            button(171, 164, 85, "mcpl.plan.clear", () -> {
                close();
                var menu = screen.getMenu();
                long revision = menu.view().getLong("graph_revision");
                GuiConfirmationDialog.show(screen, Component.translatable("mcpl.plan.clear_hint"),
                      () -> menu.requestBlueprint("", revision, LineMenu.CLEAR_TARGET), GuiConfirmationDialog.DialogType.DANGER);
            });
        }
    }

    private MekanismButton button(int x, int y, int width, String key, Runnable action) {
        var button = new MekanismButton(screen, relativeX + x, relativeY + y, width, 16, Component.translatable(key),
              (element, mx, my) -> { action.run(); return true; }, null);
        addChild(button);
        return button;
    }

    private void select(boolean byNode) {
        details = byNode;
        summary.active = byNode;
        nodes.active = !byNode;
        page = 0;
        previous = null;
    }

    private void line(Component text) { lines.addAll(screen.font().split(text, WIDTH - 22)); }
    private int pages() { return Math.max(1, Math.ceilDiv(lines.size(), ROWS)); }

    private void item(EquipmentChecklist.Entry entry) {
        var name = entry.item().getDescription();
        if (preview) line(Component.literal(entry.required() + " × ").append(name));
        else line(Component.translatable("mcpl.plan.item", name, entry.active(), entry.spare(), entry.required(), entry.missing())
              .withStyle(entry.missing() > 0 ? ChatFormatting.DARK_RED : ChatFormatting.DARK_GREEN));
    }

    private void refresh() {
        var view = screen.getMenu().view();
        if (plan == null || previous == view || preview && previous != null) return;
        previous = view;
        var list = EquipmentChecklist.calculate(plan, preview ? new CompoundTag() : view.getCompound("graph_nodes"));
        lines.clear();
        if (production) {
            boolean replacing = view.contains("equipment_target");
            line(Component.translatable(replacing ? "mcpl.production.replace" : "mcpl.production.confirm")
                  .withStyle(replacing ? ChatFormatting.DARK_RED : ChatFormatting.DARK_GREEN));
        } else if (!preview && "mcpl.plan.load".equals(view.getString("result")) && view.contains("result_detail")) {
            ComponentSerialization.CODEC.parse(NbtOps.INSTANCE, view.get("result_detail")).result()
                  .ifPresent(text -> line(text.copy().withStyle(ChatFormatting.DARK_PURPLE)));
        }
        if (!details) {
            int slots = plan.groups().stream().mapToInt(g -> g.count() * g.spec().identity().weight()).sum();
            line(Component.translatable("mcpl.plan.slots", plan.graph().name(), slots, view.getInt("device_limit")).withStyle(ChatFormatting.DARK_BLUE));
            line(Component.translatable(preview ? "mcpl.plan.empty" : "mcpl.plan.legend"));
            if (preview) {
                // 物资来源只列清单中的物品注册域，配方能否运行已由服务端按当前数据包校验。
                String sources = list.totals().stream().map(e -> BuiltInRegistries.ITEM.getKey(e.item()).getNamespace())
                      .distinct().sorted().collect(java.util.stream.Collectors.joining(", "));
                if (!sources.isEmpty()) line(Component.translatable("mcpl.plan.sources", sources));
            } else if (list.stages().stream().anyMatch(EquipmentChecklist.Stage::incompatible)) {
                line(Component.translatable("mcpl.plan.changed").withStyle(ChatFormatting.DARK_RED));
            } else if (list.stages().stream().anyMatch(EquipmentChecklist.Stage::excess)) {
                line(Component.translatable("mcpl.plan.excess").withStyle(ChatFormatting.DARK_RED));
            } else if (list.stages().stream().anyMatch(EquipmentChecklist.Stage::defaultMismatch)) {
                line(Component.translatable("mcpl.plan.default_mismatch").withStyle(ChatFormatting.DARK_RED));
            }
            list.totals().forEach(this::item);
        } else {
            for (var stage : list.stages()) {
                var title = GraphEditor.machineTitle(stage.machine());
                line((preview ? Component.literal("#" + stage.node() + " ").append(title)
                      : Component.translatable("mcpl.plan.stage", stage.node(), title, stage.matched(), stage.required(), stage.installed()))
                      .withStyle(ChatFormatting.DARK_BLUE));
                if (stage.incompatible()) line(Component.translatable("mcpl.plan.mismatch").withStyle(ChatFormatting.DARK_RED));
                if (stage.excess()) line(Component.translatable("mcpl.plan.excess").withStyle(ChatFormatting.DARK_RED));
                for (var group : plan.groups()) {
                    if (group.node() != stage.node()) continue;
                    var spec = group.spec();
                    var row = Component.literal(group.count() + " × ").append(MekDevices.type(spec.type()).item(spec.identity()).getDescription());
                    MekDevices.counts(spec).forEach((upgrade, level) -> row.append(" · ").append(MekDevices.upgradeItems().get(upgrade).getDescription())
                          .append(" ×" + level));
                    line(row);
                }
                for (var bank : plan.towers()) {
                    if (bank.node() != stage.node()) continue;
                    if (stage.defaultMismatch()) line(Component.translatable("mcpl.plan.default_mismatch").withStyle(ChatFormatting.DARK_RED));
                    if (bank.defaultPower() >= 0) line(Component.translatable("mcpl.plan.default_power", bank.defaultPower()));
                    else if (stage.defaultMismatch()) line(Component.translatable("mcpl.plan.no_default"));
                    for (var tower : bank.units()) {
                        var row = Component.translatable("mcpl.plan.tower", tower.height(), tower.heater()
                              .map(h -> Component.translatable("mcpl.plan.power", h.power())).orElseGet(() -> Component.translatable("mcpl.plan.unheated")));
                        tower.heater().ifPresent(h -> MekDevices.counts(h.spec()).forEach((upgrade, level) ->
                              row.append(" · ").append(MekDevices.upgradeItems().get(upgrade).getDescription()).append(" ×" + level)));
                        line(row);
                    }
                }
                if (!preview) stage.entries().forEach(this::item);
            }
        }
        page = Math.min(page, pages() - 1);
    }

    @Override public void renderForeground(GuiGraphics graphics, int mouseX, int mouseY) {
        super.renderForeground(graphics, mouseX, mouseY);
        refresh();
        var font = screen.font();
        graphics.drawCenteredString(font, Component.translatable(preview || production ? "mcpl.plan.preview" : "mcpl.plan.list"),
              relativeX + WIDTH / 2, relativeY + 8, 0xff333333);
        for (int row = 0; row < ROWS && page * ROWS + row < lines.size(); row++) {
            graphics.drawString(font, lines.get(page * ROWS + row), relativeX + 11, relativeY + 41 + row * 11, 0xff303030, false);
        }
        graphics.drawCenteredString(font, (page + 1) + "/" + pages(), relativeX + 51, relativeY + 168, 0xff333333);
    }
}
