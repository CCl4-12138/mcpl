package cn.mcpl.client;

import cn.mcpl.core.DeviceGroup;
import cn.mcpl.game.GraphDefinition;
import cn.mcpl.game.GraphDraft;
import cn.mcpl.game.GraphMaterial.Medium;
import cn.mcpl.game.LineMenu;
import cn.mcpl.game.UpgradeTarget;
import cn.mcpl.integration.MekDevices;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import mekanism.api.Upgrade;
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
import mekanism.common.util.text.EnergyDisplay;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

final class LineMachinePanel {
    static final int WIDTH = 240;
    static final int HEIGHT = 238;
    private static final int TIERS_PER_PAGE = 5;
    private static final int UPGRADES_PER_PAGE = 4;
    private static final int ALL_TIERS = -1;
    private static final int LABEL = 0xff333333;
    private enum Tab { MATERIALS, EQUIPMENT, UPGRADES }

    private final LineMenu menu;
    private final List<Consumer<CompoundTag>> tankUpdates = new ArrayList<>();
    private CompoundTag displayedTanks;
    private GraphDefinition.Node graphNode;
    private Tab tab = Tab.MATERIALS;
    private int tierPage;
    private int upgradePage;
    private Upgrade selectedUpgrade;
    private boolean coverageExpanded;
    private final EnumMap<Upgrade, UpgradePlan> drafts = new EnumMap<>(Upgrade.class);
    private final EnumMap<Upgrade, MekanismButton> upgradeToggles = new EnumMap<>(Upgrade.class);
    private MekanismButton applyUpgrade, returnUpgrades;
    private Component applyHelp;

    LineMachinePanel(LineMenu menu) { this.menu = menu; }

    void select(GraphDefinition.Node node) {
        graphNode = node;
        resetPanel();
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

    private void resetPanel() {
        tab = Tab.MATERIALS;
        tierPage = 0;
        drafts.clear();
        var upgrades = supportedUpgrades();
        chooseUpgrade(upgrades.stream().filter(upgrade -> !target(upgrade).isEmpty()).findFirst()
              .orElseGet(() -> upgrades.stream().findFirst().orElse(null)));
    }

    int targetNode() { return LineMenu.GRAPH_TARGET + graphNode.id(); }

    private CompoundTag state() {
        return menu.view().getCompound("graph_nodes").getCompound(Integer.toString(graphNode.id()));
    }

    MekDevices.Type type() { return graphNode.machine().device(); }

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
            if (page == Tab.UPGRADES && supportedUpgrades().isEmpty()) button.visible = false;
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
            case UPGRADES -> addUpgrades(screen, addWidget);
        }
    }

    private void addEquipment(LineScreen screen, Consumer<GuiElement> addWidget) {
        var variants = equipmentVariants();
        addPageControls(screen, addWidget, tierPage, variants.size(), TIERS_PER_PAGE, page -> tierPage = page);
        int first = tierPage * TIERS_PER_PAGE;
        int visible = Math.min(TIERS_PER_PAGE, variants.size() - first);
        for (int rank = first; rank < first + visible; rank++) {
            int selected = variants.get(rank);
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
                    int count = stackInfo(selected).count();
                    if (count > 0) LineScreen.renderSlotItem(gui(), graphics, new ItemStack(type().item(selected)),
                          relativeX + 1, relativeY + 1, count == 1 ? null : Integer.toString(count));
                }
            }
                  .hover(slot -> machineTooltip(selected)).setRenderHover(true)
                  .click((element, mx, my) -> useMachineSlot(selected, LineScreen.slotTakeOptions() == 0 ? 0 : LineMenu.REMOVE_TO_BACKPACK)));
        }
        if (type().supportsFactories()) addInstaller(screen, addWidget);
    }

    private void addUpgrades(LineScreen screen, Consumer<GuiElement> addWidget) {
        var upgrades = supportedUpgrades();
        if (upgrades.isEmpty()) return;
        if (upgrades.size() > UPGRADES_PER_PAGE) {
            addButton(screen, addWidget, 185, 43, 14, Component.literal("‹"),
                  () -> openUpgradePage(screen, upgrades, -1)).active = upgradePage > 0;
            addButton(screen, addWidget, 216, 43, 14, Component.literal("›"),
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
        applyUpgrade = addButton(screen, addWidget, 182, 77, 24, Component.translatable("mcpl.pool.apply"), this::apply);
        applyHelp = null;
        returnUpgrades = addButton(screen, addWidget, 209, 77, 25, Component.empty(), this::returnUpgrades);
        returnUpgrades.setTooltip(Tooltip.create(Component.translatable("mcpl.pool.return_help")));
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
        if (tab == Tab.UPGRADES && selectedUpgrade != null) syncUpgradeButtons();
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
        return (input ? 8 : 125) + 107 * (2 * index + 1) / (2 * count);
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

    boolean installFromInventory(int slot) {
        ItemStack stack = menu.slots.get(slot).getItem();
        if (type().tierOf(stack) < 0) return false;
        send(LineMenu.NODE_INSTALL, targetNode(), 0, slot);
        return true;
    }

    boolean depositFromInventory(int slot) {
        ItemStack stack = menu.slots.get(slot).getItem();
        for (Upgrade upgrade : supportedUpgrades()) {
            if (stack.is(MekDevices.upgradeItems().get(upgrade))) {
                send(LineMenu.POOL_DEPOSIT, targetNode(), upgrade.ordinal(), slot);
                return true;
            }
        }
        return false;
    }

    private void chooseUpgrade(Upgrade upgrade) {
        selectedUpgrade = upgrade;
        upgradePage = upgrade == null ? 0 : supportedUpgrades().indexOf(upgrade) / UPGRADES_PER_PAGE;
        coverageExpanded = false;
    }

    private boolean useMachineSlot(int rank, int options) {
        if (options == 0 && !menu.getCarried().isEmpty()) {
            if (!menu.getCarried().is(type().item(rank))) return false;
            send(LineMenu.NODE_INSTALL, targetNode(), 0, -1);
            return true;
        }
        int count = stackInfo(rank).count();
        if (count > 0) send(LineMenu.STACK_REMOVE, targetNode(), count, rank | options);
        return true;
    }

    private boolean movePoolItem(LineScreen screen, Upgrade upgrade) {
        if (selectedUpgrade != upgrade) {
            chooseUpgrade(upgrade);
            screen.refreshMachinePanel();
        }
        int take = LineScreen.slotTakeOptions();
        if (take != 0 || menu.getCarried().isEmpty()) {
            if (balance(upgrade).getInt("free") > 0) {
                send(LineMenu.POOL_WITHDRAW, targetNode(), upgrade.ordinal(), take);
            }
        } else {
            send(LineMenu.POOL_DEPOSIT, targetNode(), upgrade.ordinal(), -1);
        }
        return true;
    }

    private List<Upgrade> supportedUpgrades() {
        return MekDevices.upgradeItems().keySet().stream().filter(type()::supports).sorted().toList();
    }

    private List<Integer> equipmentVariants() {
        var variants = new ArrayList<Integer>();
        for (int tier = 0; tier < type().tierCount(); tier++) variants.add(tier);
        if (type().available(DeviceGroup.LARGE_VARIANT)) variants.add(DeviceGroup.LARGE_VARIANT);
        if (type().available(DeviceGroup.ADVANCED_PUMP_VARIANT)) variants.add(DeviceGroup.ADVANCED_PUMP_VARIANT);
        return variants;
    }

    private static int tabX(Tab page) { return 104 + 42 * page.ordinal(); }
    private static int tabWidth(Tab page) { return page == Tab.UPGRADES ? 44 : 40; }
    private static int machineX(int rank, int visible) { return WIDTH / 2 + 44 * rank - 22 * (visible - 1); }
    private static int upgradeX(int index) { return 52 + 32 * index; }

    static Component tierLabel(int tier) {
        if (tier == DeviceGroup.LARGE_VARIANT) return Component.translatable("mcpl.machine.large_variant");
        if (tier == DeviceGroup.ADVANCED_PUMP_VARIANT) return Component.translatable("mcpl.machine.advanced_pump_variant");
        return Component.translatableWithFallback("mcpl.factory.tier." + tier,
              Component.translatable("mcpl.machine.extra_tier", tier).getString());
    }

    private record StackInfo(int count, int idle, int upgraded, int minLevel, int maxLevel) {}

    private StackInfo stackInfo(int rank) {
        return stackInfo(rank, selectedUpgrade);
    }

    private StackInfo stackInfo(int rank, Upgrade upgrade) {
        int count = 0;
        int idle = 0;
        int upgraded = 0;
        int minLevel = Integer.MAX_VALUE;
        int maxLevel = 0;
        for (Tag tag : state().getList("groups", Tag.TAG_COMPOUND)) {
            var group = (CompoundTag) tag;
            if (!type().key().equals(group.getString("type")) || rank != ALL_TIERS && group.getInt("tier") != rank) continue;
            int devices = group.getInt("count");
            count += devices;
            idle += group.getInt("idle");
            int level = upgrade == null ? 0 : group.getCompound("effective_upgrades").getInt(upgrade.getSerializedName());
            if (level > 0) {
                upgraded += devices;
                minLevel = Math.min(minLevel, level);
                maxLevel = Math.max(maxLevel, level);
            }
        }
        return new StackInfo(count, idle, upgraded, minLevel == Integer.MAX_VALUE ? 0 : minLevel, maxLevel);
    }

    private CompoundTag pool() { return state().getCompound("upgrade_pools").getCompound(type().key()); }
    private CompoundTag installer() { return state().getCompound("installers"); }
    private CompoundTag balance(Upgrade upgrade) { return pool().getCompound(upgrade.getSerializedName()); }
    private CompoundTag target(Upgrade upgrade) { return balance(upgrade).getCompound("target"); }
    private int eligible(Upgrade upgrade) {
        Upgrade prerequisite = MekDevices.empoweredPrerequisite(upgrade);
        if (prerequisite == null) return balance(upgrade).getInt("eligible");
        var plan = pendingPlan(prerequisite);
        if (plan == null) return balance(upgrade).getInt("qualified");
        return plan.level() == MekDevices.upgradeLimit(prerequisite) ? Math.min(plan.count(), balance(upgrade).getInt("eligible")) : 0;
    }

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
        return plan != null ? plan.level() : stackInfo(ALL_TIERS, upgrade).minLevel();
    }

    private void changeCount(int direction) {
        var stack = stackInfo(ALL_TIERS);
        changeCoverage(Math.clamp(proposedPlan(stack).count() + direction * LineScreen.adjustmentStep(), 0, eligible(selectedUpgrade)));
    }

    private void changeCoverage(int count) {
        if (eligible(selectedUpgrade) == 0) return;
        drafts.put(selectedUpgrade, new UpgradePlan(count, proposedLevel(selectedUpgrade)));
        syncUpgradeButtons();
    }

    private void changeLevel(int direction) {
        var plan = proposedPlan(stackInfo(ALL_TIERS));
        int level = (int) Math.clamp((long) plan.level() + direction * LineScreen.adjustmentStep(), 0, MekDevices.upgradeLimit(selectedUpgrade));
        drafts.put(selectedUpgrade, new UpgradePlan(plan.count(), level));
        syncUpgradeButtons();
    }

    private void toggleLevel() {
        var plan = proposedPlan(stackInfo(ALL_TIERS));
        drafts.put(selectedUpgrade, new UpgradePlan(plan.count(), 1 - plan.level()));
        syncUpgradeButtons();
    }

    private void apply() {
        var targets = new ArrayList<UpgradeTarget>(drafts.size());
        drafts.forEach((upgrade, plan) -> {
            int count = eligible(upgrade);
            if (count > 0) targets.add(new UpgradeTarget(upgrade, Math.min(count, plan.count()), plan.level()));
        });
        menu.requestUpgrades(targetNode(), targets);
        drafts.clear();
        syncUpgradeButtons();
    }

    private void returnUpgrades() {
        boolean returning = pool().getBoolean("returning");
        drafts.clear();
        send(LineMenu.POOL_RETURN, targetNode(), 0, returning ? 1 : 0);
        syncUpgradeButtons();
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
        if (!help.equals(applyHelp)) {
            applyHelp = help;
            applyUpgrade.setTooltip(Tooltip.create(help));
        }
    }

    private static Component upgradeName(Upgrade upgrade) {
        return Component.translatableWithFallback("mcpl.pool.kind." + upgrade.getSerializedName(),
              Component.translatable(upgrade.getTranslationKey()).getString());
    }

    private List<Component> machineTooltip(int rank) {
        var stack = stackInfo(rank);
        var tooltip = new ArrayList<>(List.of(new ItemStack(type().item(rank)).getHoverName(),
              Component.translatable("mcpl.machine.stack_summary", tierLabel(rank), stack.count(), stack.idle(), stack.count() * type().channels(rank)),
              Component.translatable("mcpl.machine.slot_help"), Component.translatable("mcpl.machine.slot_recover"),
              Component.translatable("mcpl.machine.slot_recover_limit"), Component.translatable("mcpl.buffer.item_shortcut"),
              Component.translatable("mcpl.machine.slot_energy_loss")));
        if (rank == DeviceGroup.LARGE_VARIANT) {
            tooltip.add(2, Component.translatable("mcpl.machine.large_weight", MekDevices.deviceWeight(rank)));
        }
        return tooltip;
    }

    private List<Component> activeTooltip(Upgrade upgrade) {
        var counts = balance(upgrade);
        var stack = stackInfo(ALL_TIERS, upgrade);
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

    private void send(int action, int target, int count, int options) {
        if (menu.view().getLong("session") != 0) PacketDistributor.sendToServer(menu.request(action, target, count, options));
    }

    private static MekanismButton addButton(LineScreen screen, Consumer<GuiElement> addWidget, int x, int y, int width,
          Component label, Runnable action) {
        var button = new MekanismButton(screen, x, y, width, 12, label, (element, mx, my) -> {
            action.run();
            return true;
        }, null);
        addWidget.accept(button);
        return button;
    }

    void drawBackground(GuiGraphics graphics, int x, int y) {
        if (tab == Tab.UPGRADES && selectedUpgrade != null) {
            graphics.fill(x + 8, y + 40, x + 234, y + 73, 0xffbabeba);
            graphics.fill(x + 8, y + 94, x + 234, y + 123, 0xffaeaeae);
            int selectedX = x + upgradeX(supportedUpgrades().indexOf(selectedUpgrade) % UPGRADES_PER_PAGE);
            graphics.fill(selectedX, y + 40, selectedX + 30, y + 73, 0xffa6b5ad);
            graphics.fill(selectedX, y + 94, selectedX + 30, y + 123, 0xffa6b5ad);
        }
    }

    void draw(GuiGraphics graphics, Font font) {
        centered(graphics, font, Component.translatable("block.mekanism." + type().key()), WIDTH / 2, 8, WIDTH - 12);
        int tabLeft = tabX(tab);
        graphics.fill(tabLeft, 36, tabLeft + tabWidth(tab), 38, 0xff478271);
        switch (tab) {
            case MATERIALS -> drawMaterials(graphics, font);
            case EQUIPMENT -> drawEquipment(graphics, font);
            case UPGRADES -> drawUpgrades(graphics, font);
        }
        String power = LineDashboard.energyUsage(state().getLong("energy_used")).getString();
        int powerX = WIDTH - 8 - font.width(power);
        graphics.drawString(font, power, powerX, 225, 0xff333333, false);
        Component status = status();
        if (status != null) {
            String message = font.plainSubstrByWidth(status.getString(), Math.max(0, powerX - 13));
            graphics.drawString(font, message, 8, 225, 0xff333333, false);
        }
    }

    private void drawMaterials(GuiGraphics graphics, Font font) {
        graphics.fill(119, 43, 120, 109, 0xff9d9d9d);
        for (boolean input : new boolean[]{true, false}) {
            centered(graphics, font, Component.translatable(input ? "mcpl.machine.material_input" : "mcpl.machine.material_output"),
                  input ? 61 : 178, 46, 106);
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
        String reason = state().getString("reason");
        if (!reason.isEmpty()) centered(graphics, font, Component.translatable("mcpl.reason." + reason), WIDTH / 2, 122, WIDTH - 16);
    }

    private void drawEquipment(GuiGraphics graphics, Font font) {
        var variants = equipmentVariants();
        int first = tierPage * TIERS_PER_PAGE;
        int visible = Math.min(TIERS_PER_PAGE, variants.size() - first);
        for (int i = 0; i < visible; i++) {
            centered(graphics, font, tierLabel(variants.get(first + i)), machineX(i, visible), 82, 42);
        }
        drawPage(graphics, font, tierPage, variants.size(), TIERS_PER_PAGE);
        if (type().supportsFactories()) {
            graphics.fill(12, 95, 228, 96, 0xff9d9d9d);
            var view = installer();
            int from = view.getInt("from");
            int reserved = view.getInt("reserved");
            Component label = view.getInt("stock") == 0 ? Component.translatable("mcpl.factory.insert_installer")
                  : Component.translatable("mcpl.factory.from_to", tierLabel(from), tierLabel(from + 1));
            if (reserved > 0) label = label.copy().append(" · ").append(Component.translatable("mcpl.pool.device_count", reserved));
            String status = view.getString("status");
            label(graphics, font, label, 58, status.isEmpty() ? 109 : 103, 168);
            if (!status.isEmpty()) label(graphics, font, Component.translatable(status), 58, 115, 168);
        }
        var view = menu.view();
        var limits = Component.translatable("mcpl.machine.node_device_count", stackInfo(ALL_TIERS).count(), view.getInt("node_device_limit"))
              .append(" · ").append(Component.translatable("mcpl.machine.controller_device_count", view.getInt("device_slots_used"), view.getInt("device_limit")));
        centered(graphics, font, limits, WIDTH / 2, 129, WIDTH - 16);
    }

    private void drawUpgrades(GuiGraphics graphics, Font font) {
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
            long missing = missing(upgrade, pendingPlan(upgrade));
            if (missing > 0) {
                String count = "−" + missing;
                graphics.drawString(font, count, x + 15 - font.width(count) / 2, 115, 0xff8f2525, false);
            }
        }
        label(graphics, font, Component.translatable("mcpl.pool.active_title"), 13, 51, 38);
        label(graphics, font, Component.translatable("mcpl.pool.per_machine"), 13, 79, 38);
        label(graphics, font, Component.translatable("mcpl.pool.pending_title"), 13, 103, 38);
        centered(graphics, font, upgradeName(selectedUpgrade), 207, 62, 49);
        var stack = stackInfo(ALL_TIERS);
        var plan = proposedPlan(stack);
        var balance = balance(selectedUpgrade);
        int eligible = eligible(selectedUpgrade);
        Component coverage = eligible == 0 && MekDevices.isStackingUpgrade(selectedUpgrade)
              ? Component.translatable("mcpl.pool.no_eligible_factory")
              : plan.count() == eligible && !coverageExpanded ? Component.translatable("mcpl.pool.target_all", eligible)
                    : Component.translatable("mcpl.pool.target_partial", plan.count(), eligible);
        if (coverageExpanded) centered(graphics, font, coverage, 52, 124, 49);
        else label(graphics, font, coverage, 13, 124, 102);
        label(graphics, font, planStatus(plan, balance), 147, 124, 84);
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

    private static void drawPage(GuiGraphics graphics, Font font, int page, int count, int pageSize) {
        if (count > pageSize) {
            centered(graphics, font, Component.literal((page + 1) + "/" + Math.ceilDiv(count, pageSize)), 201, 46, 26);
        }
    }

    private Component status() {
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
        var pool = pool();
        long energy = pool.getLong("return_energy_shortfall");
        if (energy > 0) return Component.translatable("mcpl.error.upgrade_energy_excess", EnergyDisplay.of(energy).getTextComponent());
        if (tab != Tab.UPGRADES && pool.contains("plan_status")) {
            long missing = missingKinds();
            return missing > 0 ? Component.translatable("mcpl.pool.missing_kinds", missing) : queuedStatus(pool.getString("plan_status"));
        }
        return result.isEmpty() || result.equals("mcpl.ok.queued") || result.equals("mcpl.error.pool_shortage") ? null : Component.translatable(result);
    }

    void statusTooltip(GuiGraphics graphics, Font font, int left, int top, int mouseX, int mouseY) {
        if (mouseX < left + 8 || mouseY < top + 224 || mouseY >= top + 235) return;
        int powerWidth = font.width(LineDashboard.energyUsage(state().getLong("energy_used")));
        int available = WIDTH - 21 - powerWidth;
        if (mouseX >= left + 8 + available) return;
        Component message = status();
        if (message != null && font.width(message) > available) graphics.renderTooltip(font, message, mouseX, mouseY);
    }

    private static Component queuedStatus(String status) {
        if (status.equals("mcpl.ok.queued")) return Component.translatable("mcpl.pool.wait_batch");
        return Component.translatable(status.isEmpty() || status.equals("mcpl.error.pool_shortage") ? "mcpl.pool.wait_apply" : status);
    }

    private static void centered(GuiGraphics graphics, Font font, Component text, int x, int y, int width) {
        String label = font.plainSubstrByWidth(text.getString(), width);
        graphics.drawString(font, label, x - font.width(label) / 2, y, LABEL, false);
    }

    private static void label(GuiGraphics graphics, Font font, Component text, int x, int y, int width) {
        graphics.drawString(font, font.plainSubstrByWidth(text.getString(), width), x, y, LABEL, false);
    }
}
