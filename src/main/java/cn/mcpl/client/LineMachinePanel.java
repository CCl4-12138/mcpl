package cn.mcpl.client;

import cn.mcpl.game.GraphDefinition;
import cn.mcpl.game.GraphMaterial.Medium;
import cn.mcpl.game.LineFlow.Node;
import cn.mcpl.game.LineMenu;
import cn.mcpl.integration.MekDevices;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;
import mekanism.api.Upgrade;
import mekanism.api.chemical.ChemicalStack;
import mekanism.client.gui.element.GuiElement;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.gauge.GaugeType;
import mekanism.client.gui.element.gauge.GuiChemicalGauge;
import mekanism.client.gui.element.gauge.GuiFluidGauge;
import mekanism.client.gui.element.slot.GuiSlot;
import mekanism.client.gui.element.slot.SlotType;
import mekanism.common.capabilities.chemical.VariableCapacityChemicalTank;
import mekanism.common.capabilities.fluid.VariableCapacityFluidTank;
import mekanism.common.tile.component.config.DataType;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.network.PacketDistributor;

final class LineMachinePanel {
    static final int WIDTH = 240;
    static final int HEIGHT = 238;
    private static final int MACHINE_Y = 39;
    private static final int UPGRADE_Y = 103;
    private final LineMenu menu;
    private final List<Consumer<CompoundTag>> tankUpdates = new ArrayList<>();
    private List<GraphDefinition.Port> tankPorts = List.of();
    private CompoundTag displayedTanks;
    private int tankInputs;
    private Node node;
    private cn.mcpl.game.GraphDefinition.Node graphNode;
    private int tier;
    private Upgrade selectedUpgrade;
    private int requestedCount = -1;
    private int requestedLevel = -1;

    LineMachinePanel(LineMenu menu) { this.menu = menu; }

    void select(Node node) {
        this.node = node;
        graphNode = null;
        tier = 0;
        chooseUpgrade(supportedUpgrades().stream().findFirst().orElse(null));
    }

    void select(cn.mcpl.game.GraphDefinition.Node node) {
        this.node = null;
        graphNode = node;
        tier = 0;
        chooseUpgrade(supportedUpgrades().stream().findFirst().orElse(null));
    }

    int targetNode() { return graphNode == null ? node.ordinal() : LineMenu.GRAPH_TARGET + graphNode.id(); }

    private CompoundTag state() {
        return graphNode == null ? menu.view() : menu.view().getCompound("graph_nodes").getCompound(Integer.toString(graphNode.id()));
    }

    MekDevices.Type type() { return graphNode == null ? node.device() : graphNode.machine().device(); }

    void addWidgets(LineScreen screen, Consumer<GuiElement> addWidget) {
        tankUpdates.clear();
        displayedTanks = null;
        tankPorts = graphNode == null ? List.of() : graphNode.ports().stream().filter(port -> port.material().medium() != Medium.ITEM)
              .sorted(Comparator.comparing(GraphDefinition.Port::input).reversed()).toList();
        tankInputs = (int) tankPorts.stream().filter(GraphDefinition.Port::input).count();
        for (int rank = 0; rank < tierCount(); rank++) {
            int selected = rank;
            int x = machineX(rank);
            addWidget.accept(new GuiSlot(SlotType.NORMAL, screen, x + 11, MACHINE_Y) {
                @Override protected void drawContents(GuiGraphics graphics) {
                    int count = stackInfo(selected).count();
                    if (count > 0) gui().renderItemWithOverlay(graphics, new ItemStack(type().item(selected)),
                          relativeX + 1, relativeY + 1, 1, count == 1 ? null : Integer.toString(count));
                }
            }
                  .hover(slot -> machineTooltip(selected)).setRenderHover(true)
                  .click((element, mx, my) -> useMachineSlot(selected)));
            addButton(screen, addWidget, x, 59, 41, tierLabel(rank), () -> chooseTier(selected));
        }
        if (type() == MekDevices.Type.ENRICHER) addInstaller(screen, addWidget);
        if (graphNode != null) {
            screen.addGraphSlot(addWidget, graphNode, true, 198, 19);
            screen.addGraphSlot(addWidget, graphNode, false, 220, 19);
            addTankGauges(screen, addWidget);
        }

        var upgrades = supportedUpgrades();
        for (int i = 0; i < upgrades.size(); i++) {
            Upgrade upgrade = upgrades.get(i);
            int x = upgradeX(i, upgrades.size());
            addWidget.accept(new GuiSlot(SlotType.NORMAL, screen, x, UPGRADE_Y)
                  .stored(() -> new ItemStack(MekDevices.upgradeItems().get(upgrade)))
                  .hover(slot -> poolTooltip(upgrade)).setRenderHover(true)
                  .click((element, mx, my) -> movePoolItem(upgrade)));
            addButton(screen, addWidget, x + 20, UPGRADE_Y, upgradeWidth(upgrades.size()),
                  Component.translatable("mcpl.pool.kind." + upgrade.getSerializedName()), () -> chooseUpgrade(upgrade));
        }
        if (!upgrades.isEmpty()) {
            addButton(screen, addWidget, 8, 123, 13, Component.literal("−"), () -> changeCount(-1)).setTooltip(LineScreen.adjustmentTooltip());
            addButton(screen, addWidget, 69, 123, 13, Component.literal("+"), () -> changeCount(1)).setTooltip(LineScreen.adjustmentTooltip());
            addButton(screen, addWidget, 88, 123, 13, Component.literal("−"), () -> changeLevel(-1)).setTooltip(LineScreen.adjustmentTooltip());
            addButton(screen, addWidget, 150, 123, 13, Component.literal("+"), () -> changeLevel(1)).setTooltip(LineScreen.adjustmentTooltip());
            addButton(screen, addWidget, 169, 123, 27, Component.translatable("mcpl.pool.apply"), this::apply);
            addButton(screen, addWidget, 199, 123, 33, Component.translatable("mcpl.pool.cancel_short"),
              () -> send(LineMenu.POOL_CANCEL, targetNode(), 0, 0));
        }
    }

    void syncTanks() {
        var view = menu.view();
        if (tankUpdates.isEmpty() || displayedTanks == view) return;
        displayedTanks = view;
        var state = state();
        tankUpdates.forEach(update -> update.accept(state));
    }

    private int tankX(int index) { return 71 + 48 * index + (index >= tankInputs ? 18 : 0); }

    private void addTankGauges(LineScreen screen, Consumer<GuiElement> addWidget) {
        var target = graphNode;
        for (int i = 0; i < tankPorts.size(); i++) {
            var port = tankPorts.get(i);
            int x = tankX(i);
            boolean small = target.machine() == GraphDefinition.Machine.SEPARATING && !port.input();
            int y = small ? 47 : 41;
            int height = small ? 31 : 37;
            var type = port.input() ? (i == 0 ? DataType.INPUT : DataType.INPUT_2)
                  : i == tankInputs ? DataType.OUTPUT_1 : DataType.OUTPUT_2;
            var style = (small ? GaugeType.SMALL : GaugeType.STANDARD).with(type);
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
                addWidget.accept(gauge.setLabel(port.material().name()));
            } else {
                var tank = VariableCapacityChemicalTank.createAllValid(() -> state().getLong(capacity), null);
                tankUpdates.add(current -> tank.setStack(new ChemicalStack(port.material().chemical(),
                      Math.min(current.getLong(key), current.getLong(capacity)))));
                var gauge = new GuiChemicalGauge(() -> tank, () -> List.of(tank), style, screen, x, y, 18, height) {
                    @Override public List<Component> getTooltipText() { return tankTooltip(target, port); }
                    @Override public void onClick(double x, double y, int button) { screen.openGraphTanks(target, 0, key); }
                };
                addWidget.accept(gauge.setLabel(port.material().name()));
            }
        }
        syncTanks();
    }

    private List<Component> tankTooltip(GraphDefinition.Node target, GraphDefinition.Port port) {
        var view = state();
        return List.of(Component.translatable("mcpl.gauge.amount", view.getLong(port.id()), view.getLong(port.id() + "_capacity")),
              GraphPanel.bufferFlow(menu, target, port));
    }

    private void addInstaller(LineScreen screen, Consumer<GuiElement> addWidget) {
        addWidget.accept(new GuiSlot(SlotType.NORMAL, screen, 8, 84) {
            @Override protected void drawContents(GuiGraphics graphics) {
                CompoundTag preview = installer();
                int stock = preview.getInt("stock");
                if (stock > 0) gui().renderItemWithOverlay(graphics, new ItemStack(MekDevices.factoryInstaller(preview.getInt("from"))),
                      relativeX + 1, relativeY + 1, 1, stock == 1 ? null : Integer.toString(stock));
            }
        }
              .hover(slot -> List.of(Component.translatable("mcpl.pilot.installer_help"),
                    Component.translatable("mcpl.pilot.installer_stock", installer().getInt("stock"), installer().getInt("reserved"))))
              .setRenderHover(true)
              .click((element, mx, my) -> {
                  boolean empty = menu.getCarried().isEmpty();
                  send(empty ? LineMenu.FACTORY_WITHDRAW : LineMenu.FACTORY_DEPOSIT, targetNode(), 0, empty ? (Screen.hasShiftDown() ? 1 : 0) : -1);
                  return true;
              }));
        addButton(screen, addWidget, 161, 87, 71, Component.translatable("mcpl.pilot.confirm_button"), () -> {
            if (screen.getWindows().isEmpty()) screen.addWindow(new LineFactoryInstallWindow(screen, targetNode(), this::state));
        });
    }

    boolean installFromInventory(int slot) {
        ItemStack stack = menu.slots.get(slot).getItem();
        for (int rank = 0; rank < tierCount(); rank++) {
            if (stack.is(type().item(rank))) {
                send(LineMenu.NODE_INSTALL, targetNode(), 0, slot);
                return true;
            }
        }
        return false;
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

    private void chooseTier(int rank) {
        if (tier == rank) return;
        tier = rank;
        chooseUpgrade(selectedUpgrade);
    }

    private void chooseUpgrade(Upgrade upgrade) {
        selectedUpgrade = upgrade;
        requestedCount = -1;
        requestedLevel = -1;
    }

    private boolean useMachineSlot(int rank) {
        chooseTier(rank);
        if (!menu.getCarried().isEmpty()) {
            if (!menu.getCarried().is(type().item(rank))) return false;
            send(LineMenu.NODE_INSTALL, targetNode(), 0, -1);
            return true;
        }
        int count = stackInfo(rank).count();
        if (count > 0) send(LineMenu.STACK_REMOVE, targetNode(), count, rank);
        return true;
    }

    private boolean movePoolItem(Upgrade upgrade) {
        if (selectedUpgrade != upgrade) chooseUpgrade(upgrade);
        if (menu.getCarried().isEmpty()) {
            send(LineMenu.POOL_WITHDRAW, targetNode(), upgrade.ordinal(), Screen.hasShiftDown() ? 1 : 0);
        } else {
            send(LineMenu.POOL_DEPOSIT, targetNode(), upgrade.ordinal(), -1);
        }
        return true;
    }

    private List<Upgrade> supportedUpgrades() {
        return List.of(Upgrade.SPEED, Upgrade.ENERGY, Upgrade.CHEMICAL, Upgrade.FILTER, Upgrade.MUFFLING).stream().filter(type()::supports).toList();
    }

    private int tierCount() { return type() == MekDevices.Type.ENRICHER ? 5 : 1; }
    private static int machineX(int rank) { return 8 + 46 * rank; }
    private static int upgradeX(int index, int count) { return 8 + (count == 4 ? 56 : 75) * index; }
    private static int upgradeWidth(int count) { return count == 4 ? 34 : 46; }

    static Component tierLabel(int tier) { return Component.translatable("mcpl.pilot.tier." + tier); }

    private record StackInfo(int count, int idle, int upgraded, int minLevel, int maxLevel) {}

    private StackInfo stackInfo(int rank) {
        int count = 0;
        int idle = 0;
        int upgraded = 0;
        int minLevel = Integer.MAX_VALUE;
        int maxLevel = 0;
        for (Tag tag : state().getList("groups", Tag.TAG_COMPOUND)) {
            var group = (CompoundTag) tag;
            if (!type().key().equals(group.getString("type")) || group.getInt("tier") != rank) continue;
            int devices = group.getInt("count");
            count += devices;
            idle += group.getInt("idle");
            int level = switch (selectedUpgrade) {
                case SPEED -> group.getInt("speed");
                case ENERGY -> group.getInt("energy");
                case CHEMICAL -> group.getInt("chemical");
                case FILTER -> group.getBoolean("filter") ? 1 : 0;
                case MUFFLING -> group.getBoolean("quiet") ? 1 : 0;
                case null, default -> 0;
            };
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
    private CompoundTag target() { return pool().getCompound("target"); }

    private boolean selectedTarget(CompoundTag target) {
        return !target.isEmpty() && target.getInt("group") == ~tier && selectedUpgrade != null
              && target.getInt("upgrade") == selectedUpgrade.ordinal();
    }

    private int count(StackInfo stack) {
        if (requestedCount >= 0) return Math.min(requestedCount, stack.count());
        var target = target();
        if (selectedTarget(target)) return target.getInt("count");
        return stack.upgraded() == 0 ? stack.count() : stack.upgraded();
    }

    private int level(StackInfo stack) {
        if (requestedLevel >= 0) return requestedLevel;
        var target = target();
        return selectedTarget(target) ? target.getInt("level") : stack.minLevel();
    }

    private void changeCount(int direction) {
        var stack = stackInfo(tier);
        requestedCount = Math.clamp(count(stack) + direction * LineScreen.adjustmentStep(), 0, stack.count());
    }

    private void changeLevel(int direction) {
        if (selectedUpgrade != null) {
            requestedLevel = Math.clamp(level(stackInfo(tier)) + direction * LineScreen.adjustmentStep(),
                  0, MekDevices.upgradeLimit(selectedUpgrade));
        }
    }

    private void apply() {
        var stack = stackInfo(tier);
        if (selectedUpgrade == null || stack.count() == 0) return;
        send(LineMenu.STACK_ALLOCATE, targetNode(), count(stack), tier << 8 | selectedUpgrade.ordinal() << 4 | level(stack));
    }

    private List<Component> machineTooltip(int rank) {
        var stack = stackInfo(rank);
        return List.of(new ItemStack(type().item(rank)).getHoverName(),
              Component.translatable("mcpl.machine.stack_summary", tierLabel(rank), stack.count(), stack.idle(), stack.count() * type().channels(rank)),
              Component.translatable("mcpl.machine.slot_help"), Component.translatable("mcpl.machine.slot_recover"),
              Component.translatable("mcpl.machine.slot_recover_limit"), Component.translatable("mcpl.machine.slot_energy_loss"));
    }

    private List<Component> poolTooltip(Upgrade upgrade) {
        var counts = balance(upgrade);
        return List.of(Component.translatable(upgrade.getTranslationKey()),
              Component.translatable("mcpl.pool.balance", counts.getInt("held"), counts.getInt("free"), counts.getInt("active"), counts.getInt("reserved")),
              Component.translatable("mcpl.pool.slot_help"), Component.translatable("mcpl.pool.tier_target_help"));
    }

    private void send(int action, int target, int count, int options) {
        if (menu.view().getLong("session") != 0) PacketDistributor.sendToServer(menu.request(action, target, count, options));
    }

    private static MekanismButton addButton(LineScreen screen, Consumer<GuiElement> addWidget, int x, int y, int width,
          Component label, Runnable action) {
        var button = new MekanismButton(screen, x, y, width, 12, label, (element, mx, my) -> {
            action.run();
            return true;
        });
        addWidget.accept(button);
        return button;
    }

    void draw(GuiGraphics graphics, Font font) {
        centered(graphics, font, menu.enrichment() ? menu.definition().title()
              : Component.translatable("block.mekanism." + type().key()), WIDTH / 2, 8, WIDTH - 12);
        for (int rank = 0; rank < tierCount(); rank++) {
            int x = machineX(rank);
            if (rank == tier) graphics.fill(x + 1, 70, x + 40, 72, 0xff478271);
        }
        var stack = stackInfo(tier);
        var summary = Component.translatable("mcpl.machine.stack_summary", tierLabel(tier), stack.count(), stack.idle(), stack.count() * type().channels(tier));
        if (tankPorts.isEmpty()) {
            centered(graphics, font, summary, WIDTH / 2, 74, WIDTH - 16);
        } else {
            centered(graphics, font, summary, 167, 26, 128);
            for (int i = 0; i < tankPorts.size(); i++) {
                centered(graphics, font, tankPorts.get(i).material().name(), tankX(i) + 9, 80, 45);
            }
            if (tankInputs > 0 && tankInputs < tankPorts.size()) {
                centered(graphics, font, Component.literal("→"), (tankX(tankInputs - 1) + 18 + tankX(tankInputs)) / 2, 55, 18);
            }
        }
        if (type() == MekDevices.Type.ENRICHER) {
            var preview = installer();
            int from = preview.getInt("from");
            Component label = preview.getInt("stock") == 0 ? Component.translatable("mcpl.pilot.insert_installer")
                  : Component.translatable("mcpl.pilot.installer").append(" · ")
                        .append(Component.translatable("mcpl.pilot.from_to", tierLabel(from), tierLabel(from + 1)));
            centered(graphics, font, label, 92, 89, 128);
        } else {
            String reason = graphNode != null ? state().getString("reason")
                  : menu.view().getCompound("stages").getCompound(node.key()).getString("reason");
            if (tankPorts.isEmpty() && !reason.isEmpty()) centered(graphics, font, Component.translatable("mcpl.reason." + reason), 146, 50, 161);
            Component hint = selectedUpgrade == null || stack.upgraded() == 0 ? Component.translatable("mcpl.machine.upgrades")
                  : Component.translatable("mcpl.pool.stack_levels", stack.upgraded(), stack.minLevel(), stack.maxLevel());
            centered(graphics, font, hint, WIDTH / 2, 89, WIDTH - 16);
        }
        var upgrades = supportedUpgrades();
        for (int i = 0; i < upgrades.size(); i++) {
            Upgrade upgrade = upgrades.get(i);
            int x = upgradeX(i, upgrades.size()), width = upgradeWidth(upgrades.size());
            if (upgrade == selectedUpgrade) graphics.fill(x + 20, 113, x + 20 + width, 115, 0xff478271);
            var counts = balance(upgrade);
            centered(graphics, font, Component.literal(counts.getInt("free") + "/" + counts.getInt("held")), x + 20 + width / 2, 115, width);
        }
        if (selectedUpgrade != null) {
            centered(graphics, font, Component.translatable("mcpl.pool.count_short", count(stack)), 45, 125, 46);
            centered(graphics, font, Component.translatable("mcpl.pool.level", level(stack)), 125, 125, 47);
        }
        Component status = status();
        if (status != null) centered(graphics, font, status, WIDTH / 2, 224, WIDTH - 16);
    }

    private Component status() {
        var view = menu.view();
        if (view.getBoolean("frozen")) return Component.translatable("mcpl.error.frozen");
        String result = view.getString("result");
        String key = graphNode == null ? type().key() : Integer.toString(graphNode.id());
        if (!key.equals(view.getString("result_node"))) result = "";
        if (result.startsWith("mcpl.error.") && !result.equals("mcpl.error.pool_shortage")) return Component.translatable(result);
        var target = target();
        if (!target.isEmpty()) {
            Component label = target.getInt("group") < 0 ? tierLabel(~target.getInt("group"))
                  : Component.translatable("mcpl.machine.legacy_target");
            Component state = target.getInt("missing") > 0 ? Component.translatable("mcpl.pool.missing", target.getInt("missing"))
                  : Component.translatable(target.getString("status"));
            return label.copy().append(" · ").append(state);
        }
        return result.isEmpty() || result.equals("mcpl.ok.queued") || result.equals("mcpl.error.pool_shortage") ? null : Component.translatable(result);
    }

    private static void centered(GuiGraphics graphics, Font font, Component text, int x, int y, int width) {
        String label = font.plainSubstrByWidth(text.getString(), width);
        graphics.drawString(font, label, x - font.width(label) / 2, y, 0xff333333, false);
    }
}
