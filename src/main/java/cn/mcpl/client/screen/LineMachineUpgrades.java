package cn.mcpl.client.screen;

import static cn.mcpl.client.screen.LineMachinePanel.addButton;
import static cn.mcpl.client.screen.LineMachinePanel.centered;
import static cn.mcpl.client.screen.LineMachinePanel.label;
import static cn.mcpl.client.screen.MachineNodeView.ALL_TIERS;

import cn.mcpl.client.screen.MachineNodeView.StackInfo;
import cn.mcpl.integration.mekanism.MekDevices;
import cn.mcpl.core.DeviceGroup;
import cn.mcpl.graph.LinePort;
import cn.mcpl.line.device.DeviceBay;
import cn.mcpl.persistence.DeviceSpecSaves;
import cn.mcpl.line.menu.LineMenu;
import cn.mcpl.machine.UpgradeTarget;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.function.Consumer;
import mekanism.api.Upgrade;
import mekanism.client.gui.element.GuiElement;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.slot.GuiSlot;
import mekanism.client.gui.element.slot.SlotType;
import mekanism.common.util.text.EnergyDisplay;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/** 展示升级库存与生效数量，管理每种升级的本地草稿并统一提交。 */
final class LineMachineUpgrades {
    private static final int UPGRADES_PER_PAGE = 5;
    private final MachineNodeView node;
    private int upgradePage;
    private Upgrade selectedUpgrade;
    private boolean coverageExpanded;
    private final EnumMap<Upgrade, UpgradePlan> drafts = new EnumMap<>(Upgrade.class);
    private final EnumMap<Upgrade, MekanismButton> upgradeToggles = new EnumMap<>(Upgrade.class);
    private MekanismButton applyUpgrade, returnUpgrades;
    private Component applyHelp, returnHelp;
    private CompoundTag previewView;

    private final MachineReport report;

    LineMachineUpgrades(MachineNodeView node, MachineReport report) {
        this.report = report;
        this.node = node;
        var upgrades = supportedUpgrades();
        chooseUpgrade(upgrades.stream().filter(upgrade -> !target(upgrade).isEmpty()).findFirst()
              .orElseGet(() -> upgrades.stream().findFirst().orElse(null)));
    }

    boolean available() { return !supportedUpgrades().isEmpty(); }

    void sync() {
        if (selectedUpgrade != null && previewView != node.menu().view()) syncUpgradeButtons();
    }

    private StackInfo stackInfo() { return node.stackInfo(ALL_TIERS, selectedUpgrade); }

    void addWidgets(LineScreen screen, Consumer<GuiElement> addWidget) {
        var upgrades = supportedUpgrades();
        if (upgrades.isEmpty()) return;
        if (upgrades.size() > UPGRADES_PER_PAGE) {
            addButton(screen, addWidget, 214, 43, 16, Component.literal("‹"),
                  () -> openUpgradePage(screen, upgrades, -1)).active = upgradePage > 0;
            addButton(screen, addWidget, 214, 60, 16, Component.literal("›"),
                  () -> openUpgradePage(screen, upgrades, 1)).active = (upgradePage + 1) * UPGRADES_PER_PAGE < upgrades.size();
        }
        upgradeToggles.clear();
        int first = upgradePage * UPGRADES_PER_PAGE;
        for (int i = first; i < Math.min(first + UPGRADES_PER_PAGE, upgrades.size()); i++) {
            Upgrade upgrade = upgrades.get(i);
            int x = upgradeX(i - first);
            addUpgradeSlots(screen, addWidget, upgrade, x);
            if (MekDevices.upgradeLimit(upgrade) == 1) {
                upgradeToggles.put(upgrade, addButton(screen, addWidget, x, 77, 30, Component.empty(),
                      () -> adjustUpgrade(screen, upgrade, this::toggleLevel)));
            } else {
                addButton(screen, addWidget, x, 77, 9, Component.literal("−"),
                      () -> adjustUpgrade(screen, upgrade, () -> changeLevel(-1))).setTooltip(LineScreen.adjustmentTooltip());
                addButton(screen, addWidget, x + 21, 77, 9, Component.literal("+"),
                      () -> adjustUpgrade(screen, upgrade, () -> changeLevel(1))).setTooltip(LineScreen.adjustmentTooltip());
            }
        }
        applyUpgrade = addButton(screen, addWidget, 148, 122, 40, Component.translatable("mcpl.pool.apply"), this::apply);
        applyHelp = null;
        returnUpgrades = addButton(screen, addWidget, 191, 122, 41, Component.empty(), () -> returnUpgrades(screen));
        returnHelp = null;
        addButton(screen, addWidget, 119, 122, 25, Component.translatable("mcpl.pool.coverage_toggle"), () -> {
            coverageExpanded = !coverageExpanded;
            screen.refreshMachinePanel();
        }).setTooltip(Tooltip.create(Component.translatable("mcpl.pool.coverage_help")));
        if (coverageExpanded) {
            addButton(screen, addWidget, 13, 122, 13, Component.literal("−"), () -> changeCount(-1)).setTooltip(LineScreen.adjustmentTooltip());
            addButton(screen, addWidget, 77, 122, 13, Component.literal("+"), () -> changeCount(1)).setTooltip(LineScreen.adjustmentTooltip());
            addButton(screen, addWidget, 93, 122, 23, Component.translatable("mcpl.pool.coverage_all"),
                  () -> changeCoverage(eligible(selectedUpgrade)));
        }
        syncUpgradeButtons();
    }

    private void addUpgradeSlots(LineScreen screen, Consumer<GuiElement> addWidget, Upgrade upgrade, int x) {
        var prototype = new ItemStack(MekDevices.upgradeItems().get(upgrade));
        addWidget.accept(new GuiSlot(SlotType.NORMAL, screen, x + 6, 43) {
            @Override protected void drawContents(GuiGraphics graphics) {
                int count = balance(upgrade).getInt("active");
                LineScreen.renderSlotItem(gui(), graphics, prototype, relativeX + 1, relativeY + 1, Integer.toString(count));
            }
        }.hover(slot -> activeTooltip(upgrade)));
        addWidget.accept(new GuiSlot(SlotType.NORMAL, screen, x + 6, 97) {
            @Override protected void drawContents(GuiGraphics graphics) {
                int count = balance(upgrade).getInt("free");
                LineScreen.renderSlotItem(gui(), graphics, prototype, relativeX + 1, relativeY + 1, Integer.toString(count));
            }
        }.hover(slot -> stockTooltip(upgrade)).setRenderHover(true).click((element, mx, my) -> movePoolItem(screen, upgrade)));
    }

    private void openUpgradePage(LineScreen screen, List<Upgrade> upgrades, int offset) {
        chooseUpgrade(upgrades.get((upgradePage + offset) * UPGRADES_PER_PAGE));
        screen.refreshMachinePanel();
    }

    private void adjustUpgrade(LineScreen screen, Upgrade upgrade, Runnable edit) {
        boolean changedSelection = selectedUpgrade != upgrade;
        if (changedSelection) chooseUpgrade(upgrade);
        if (eligible(upgrade) > 0) edit.run();
        if (changedSelection) screen.refreshMachinePanel();
    }

    private void chooseUpgrade(Upgrade upgrade) {
        selectedUpgrade = upgrade;
        upgradePage = upgrade == null ? 0 : supportedUpgrades().indexOf(upgrade) / UPGRADES_PER_PAGE;
        coverageExpanded = false;
    }

    private boolean movePoolItem(LineScreen screen, Upgrade upgrade) {
        if (selectedUpgrade != upgrade) {
            chooseUpgrade(upgrade);
            screen.refreshMachinePanel();
        }
        int take = LineScreen.slotTakeOptions();
        if (take != 0 || node.menu().getCarried().isEmpty()) {
            if (balance(upgrade).getInt("free") > 0) {
                screen.send(LineMenu.POOL_WITHDRAW, node.target(), upgrade.ordinal(), take);
            }
        } else {
            screen.send(LineMenu.POOL_DEPOSIT, node.target(), upgrade.ordinal(), -1);
        }
        return true;
    }

    private List<Upgrade> supportedUpgrades() {
        return MekDevices.upgradeItems().keySet().stream().filter(node.type()::supports).sorted().toList();
    }

    private static int upgradeX(int index) { return 52 + 32 * index; }

    private CompoundTag pool() { return node.state().getCompound("upgrade_pools").getCompound(node.type().key()); }
    private CompoundTag balance(Upgrade upgrade) { return pool().getCompound(upgrade.getSerializedName()); }
    private CompoundTag target(Upgrade upgrade) { return balance(upgrade).getCompound("target"); }
    private int eligible(Upgrade upgrade) {
        Upgrade prerequisite = MekDevices.empoweredPrerequisite(upgrade);
        if (prerequisite == null) return balance(upgrade).getInt("eligible");
        var plan = pendingPlan(prerequisite);
        if (plan == null) return balance(upgrade).getInt("qualified");
        return plan.level() == MekDevices.upgradeLimit(prerequisite) ? Math.min(plan.count(), balance(upgrade).getInt("eligible")) : 0;
    }

    /** 表示某一升级的目标设备台数和每台升级件数。 */
    private record UpgradePlan(int count, int level) {
        long required() { return (long) count * level; }
    }

    private UpgradePlan proposedPlan(StackInfo stack) {
        var plan = pendingPlan(selectedUpgrade);
        int eligible = eligible(selectedUpgrade);
        return plan == null ? new UpgradePlan(eligible, stack.minLevel())
              : new UpgradePlan(Math.min(plan.count(), eligible), plan.level());
    }

    private UpgradePlan pendingPlan(Upgrade upgrade) {
        var draft = drafts.get(upgrade);
        if (draft != null) return new UpgradePlan(Math.min(draft.count(), eligible(upgrade)), draft.level());
        var target = target(upgrade);
        return target.isEmpty() ? null : new UpgradePlan(target.getInt("count"), target.getInt("level"));
    }

    private int proposedLevel(Upgrade upgrade) {
        var plan = pendingPlan(upgrade);
        return plan != null ? plan.level() : node.stackInfo(ALL_TIERS, upgrade).minLevel();
    }

    private void changeCount(int direction) {
        var stack = stackInfo();
        changeCoverage(Math.clamp(proposedPlan(stack).count() + direction * LineScreen.adjustmentStep(), 0, eligible(selectedUpgrade)));
    }

    private void changeCoverage(int count) {
        if (eligible(selectedUpgrade) == 0) return;
        drafts.put(selectedUpgrade, new UpgradePlan(count, proposedLevel(selectedUpgrade)));
        syncUpgradeButtons();
    }

    private void changeLevel(int direction) {
        var plan = proposedPlan(stackInfo());
        int level = (int) Math.clamp((long) plan.level() + direction * LineScreen.adjustmentStep(), 0, MekDevices.upgradeLimit(selectedUpgrade));
        drafts.put(selectedUpgrade, new UpgradePlan(plan.count(), level));
        syncUpgradeButtons();
    }

    private void toggleLevel() {
        var plan = proposedPlan(stackInfo());
        drafts.put(selectedUpgrade, new UpgradePlan(plan.count(), 1 - plan.level()));
        syncUpgradeButtons();
    }

    private List<UpgradeTarget> editedTargets() {
        var targets = new ArrayList<UpgradeTarget>(drafts.size());
        drafts.forEach((upgrade, plan) -> {
            int count = eligible(upgrade);
            if (count > 0) targets.add(new UpgradeTarget(upgrade, Math.min(count, plan.count()), plan.level()));
        });
        return targets;
    }

    private void apply() {
        node.menu().requestUpgrades(node.target(), editedTargets());
        drafts.clear();
        syncUpgradeButtons();
    }

    private void returnUpgrades(LineScreen screen) {
        boolean returning = pool().getBoolean("returning");
        drafts.clear();
        screen.send(LineMenu.POOL_RETURN, node.target(), 0, returning ? 1 : 0);
        syncUpgradeButtons();
    }

    /** 预览使用整机余额。等待期间仍可进电，最终数值由服务端在生效时计算。 */
    private void appendLoss(net.minecraft.network.chat.MutableComponent help, List<DeviceGroup> groups,
          java.util.Collection<UpgradeTarget> targets, boolean returnAll) {
        long current = LinePort.ENERGY.capacity(previewView);
        long projected = DeviceBay.previewCapacity(node.type(), groups, current, targets, returnAll);
        if (projected >= current) return;
        long excess = LinePort.ENERGY.amount(previewView) - projected;
        if (excess >= 0 && previewView.getBoolean("upgrade_energy_fraction") && excess < Long.MAX_VALUE) excess++;
        if (excess <= 0) help.append("\n").append(Component.translatable("mcpl.pool.shrink").withStyle(ChatFormatting.YELLOW));
        else help.append("\n").append(Component.translatable("mcpl.pool.energy_loss",
              EnergyDisplay.of(excess).getTextComponent()).withStyle(ChatFormatting.RED));
    }

    private void syncUpgradeButtons() {
        var pool = pool();
        boolean returning = pool.getBoolean("returning");
        applyUpgrade.active = !returning && drafts.keySet().stream().anyMatch(upgrade -> eligible(upgrade) > 0);
        returnUpgrades.active = returning || pool.contains("plan_status") || !drafts.isEmpty()
              || supportedUpgrades().stream().anyMatch(upgrade -> balance(upgrade).getInt("active") > 0);
        returnUpgrades.setMessage(Component.translatable(returning ? "mcpl.pool.undo_return" : "mcpl.pool.return"));
        upgradeToggles.forEach((upgrade, button) -> button.setMessage(Component.translatable(
              proposedLevel(upgrade) == 0 ? "mcpl.pool.disabled" : "mcpl.pool.enabled")));
        var help = Component.translatable("mcpl.pool.apply_all_help");
        for (Upgrade upgrade : supportedUpgrades()) {
            long missing = missing(upgrade, pendingPlan(upgrade));
            if (missing > 0) help.append("\n").append(Component.translatable("mcpl.pool.missing_kind", upgradeName(upgrade), missing));
        }
        if (!drafts.isEmpty()) {
            var changes = new EnumMap<Upgrade, Integer>(Upgrade.class);
            for (var upgrade : drafts.keySet()) {
                var plan = pendingPlan(upgrade);
                if (plan.count() != eligible(upgrade) && plan.level() != 0) {
                    changes.clear();
                    break;
                }
                changes.put(upgrade, plan.level());
            }
            help.append("\n").append(changes.isEmpty() ? Component.translatable("mcpl.run.partial") : report.preview(changes));
        }
        var refund = Component.translatable(returning ? "mcpl.pool.undo_return" : "mcpl.pool.return_help");
        previewView = node.menu().view();
        if (previewView.contains("upgrade_energy_fraction") && !returning) {
            var groups = new ArrayList<DeviceGroup>();
            for (var entry : node.state().getList("groups", net.minecraft.nbt.Tag.TAG_COMPOUND)) {
                var group = (CompoundTag) entry;
                groups.add(new DeviceGroup(group.getInt("id"), DeviceSpecSaves.menuSpec(group), group.getInt("count")));
            }
            appendLoss(refund, groups, List.of(), true);
            if (applyUpgrade.active) {
                // 服务端保留未改动的排队目标，再用本次提交的草稿逐项覆盖。
                var targets = new EnumMap<Upgrade, UpgradeTarget>(Upgrade.class);
                for (var upgrade : supportedUpgrades()) {
                    var pending = target(upgrade);
                    if (!pending.isEmpty()) targets.put(upgrade, new UpgradeTarget(upgrade, pending.getInt("count"), pending.getInt("level")));
                }
                for (var change : editedTargets()) targets.put(change.upgrade(), change);
                appendLoss(help, groups, targets.values(), false);
            }
        }
        if (!refund.equals(returnHelp)) {
            returnHelp = refund;
            returnUpgrades.setTooltip(Tooltip.create(refund));
        }
        if (!help.equals(applyHelp)) {
            applyHelp = help;
            applyUpgrade.setTooltip(Tooltip.create(help));
        }
    }

    private static Component upgradeName(Upgrade upgrade) {
        return Component.translatableWithFallback("mcpl.pool.kind." + upgrade.getSerializedName(),
              Component.translatable(upgrade.getTranslationKey()).getString());
    }

    private List<Component> activeTooltip(Upgrade upgrade) {
        var counts = balance(upgrade);
        var stack = node.stackInfo(ALL_TIERS, upgrade);
        String level = stack.minLevel() == stack.maxLevel() ? Integer.toString(stack.minLevel()) : stack.minLevel() + "–" + stack.maxLevel();
        return List.of(upgradeName(upgrade),
              Component.translatable("mcpl.pool.active_summary", stack.upgraded(), eligible(upgrade),
                    Component.translatable("mcpl.pool.level", level), counts.getInt("active")));
    }

    private List<Component> stockTooltip(Upgrade upgrade) {
        var plan = pendingPlan(upgrade);
        var tooltip = new ArrayList<Component>();
        tooltip.add(upgradeName(upgrade));
        Upgrade prerequisite = MekDevices.empoweredPrerequisite(upgrade);
        if (prerequisite != null) tooltip.add(Component.translatable("mcpl.pool.empowered_requirement",
              upgradeName(prerequisite), MekDevices.upgradeLimit(prerequisite), eligible(upgrade)));
        tooltip.add(Component.translatable("mcpl.pool.slot_help"));
        if (plan == null) tooltip.add(Component.translatable("mcpl.pool.no_plan"));
        else {
            tooltip.add(Component.translatable("mcpl.pool.plan_summary", plan.count(), plan.level(), plan.required()));
            long missing = missing(upgrade, plan);
            if (missing > 0) tooltip.add(Component.translatable("mcpl.pool.missing_short", missing).withStyle(ChatFormatting.RED));
        }
        return tooltip;
    }

    private long missing(Upgrade upgrade, UpgradePlan plan) {
        return plan == null ? 0 : Math.max(0, plan.required() - balance(upgrade).getInt("held"));
    }

    private long missingKinds() {
        return supportedUpgrades().stream().filter(upgrade -> missing(upgrade, pendingPlan(upgrade)) > 0).count();
    }

    void drawBackground(GuiGraphics graphics, int x, int y) {
        if (selectedUpgrade != null) {
            graphics.fill(x + 8, y + 40, x + 234, y + 73, 0xffbabeba);
            graphics.fill(x + 8, y + 94, x + 234, y + 123, 0xffaeaeae);
            int selectedX = x + upgradeX(supportedUpgrades().indexOf(selectedUpgrade) % UPGRADES_PER_PAGE);
            graphics.fill(selectedX, y + 40, selectedX + 30, y + 73, 0xffa6b5ad);
            graphics.fill(selectedX, y + 94, selectedX + 30, y + 123, 0xffa6b5ad);
        }
    }

    void draw(GuiGraphics graphics, Font font) {
        if (selectedUpgrade == null) return;
        var upgrades = supportedUpgrades();
        int first = upgradePage * UPGRADES_PER_PAGE;
        for (int i = first; i < Math.min(first + UPGRADES_PER_PAGE, upgrades.size()); i++) {
            Upgrade upgrade = upgrades.get(i);
            int x = upgradeX(i - first);
            centered(graphics, font, upgradeName(upgrade), x + 15, 63, 30);
            if (!upgradeToggles.containsKey(upgrade)) {
                centered(graphics, font, Component.literal(Integer.toString(proposedLevel(upgrade))), x + 15, 79, 12);
            }
            var pending = pendingPlan(upgrade);
            long missing = missing(upgrade, pending);
            long refund = pending == null ? 0 : balance(upgrade).getInt("active") - pending.required();
            if (refund > 0) {
                String count = "+" + LineDashboard.compactCount(refund);
                graphics.drawString(font, count, x + 15 - font.width(count) / 2, 115, 0xff205e32, false);
            } else if (missing > 0) {
                String count = "−" + LineDashboard.compactCount(missing);
                graphics.drawString(font, count, x + 15 - font.width(count) / 2, 115, 0xff8f2525, false);
            }
        }
        label(graphics, font, Component.translatable("mcpl.pool.active_title"), 13, 51, 38);
        label(graphics, font, Component.translatable("mcpl.pool.per_machine"), 13, 79, 38);
        label(graphics, font, Component.translatable("mcpl.pool.pending_title"), 13, 103, 38);

        var stack = stackInfo();
        var plan = proposedPlan(stack);
        int eligible = eligible(selectedUpgrade);
        Component coverage = eligible == 0 && MekDevices.isStackingUpgrade(selectedUpgrade)
              ? Component.translatable("mcpl.pool.no_eligible_factory")
              : plan.count() == eligible && !coverageExpanded ? Component.translatable("mcpl.pool.target_all", eligible)
                    : Component.translatable("mcpl.pool.target_partial", plan.count(), eligible);
        if (coverageExpanded) centered(graphics, font, coverage, 52, 124, 49);
        else label(graphics, font, coverage, 13, 124, 102);
    }

    Component planSummary() {
        return planStatus(proposedPlan(stackInfo()), balance(selectedUpgrade));
    }

    private Component planStatus(UpgradePlan plan, CompoundTag balance) {
        var pool = pool();
        if (pool.getBoolean("returning")) return Component.translatable("mcpl.pool.wait_return");
        long missing = missingKinds();
        if (missing > 0) return Component.translatable("mcpl.pool.missing_kinds", missing);
        if (drafts.isEmpty() && pool.contains("plan_status")) return queuedStatus(pool.getString("plan_status"));
        long delta = plan.required() - balance.getInt("active");
        if (delta < 0) return Component.translatable("mcpl.pool.refund_preview", -delta);
        if (delta > 0) return Component.translatable("mcpl.pool.assign_preview", delta);
        return Component.translatable("mcpl.pool.total_preview", plan.required());
    }

    @Nullable Component status(boolean onUpgradeTab) {
        var pool = pool();
        long energy = pool.getLong("return_energy_shortfall");
        if (energy > 0) return Component.translatable("mcpl.error.upgrade_energy_excess", EnergyDisplay.of(energy).getTextComponent());
        if (!onUpgradeTab && pool.contains("plan_status")) {
            long missing = missingKinds();
            return missing > 0 ? Component.translatable("mcpl.pool.missing_kinds", missing) : queuedStatus(pool.getString("plan_status"));
        }
        return null;
    }

    private static Component queuedStatus(String status) {
        if (status.equals("mcpl.ok.queued")) return Component.translatable("mcpl.pool.wait_batch");
        return Component.translatable(status.isEmpty() || status.equals("mcpl.error.pool_shortage") ? "mcpl.pool.wait_apply" : status);
    }

}
