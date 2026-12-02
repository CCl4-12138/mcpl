package cn.mcpl.client;

import cn.mcpl.game.LineFlow.Node;
import cn.mcpl.game.LineMenu;
import cn.mcpl.integration.MekDevices;
import java.util.List;
import java.util.function.Consumer;
import mekanism.api.Upgrade;
import mekanism.client.gui.element.GuiElement;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.slot.GuiSlot;
import mekanism.client.gui.element.slot.SlotType;
import mekanism.client.gui.element.window.GuiConfirmationDialog;
import mekanism.client.gui.element.window.GuiConfirmationDialog.DialogType;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;

final class LineMachinePanel {
    static final int WIDTH = 240;
    static final int HEIGHT = 238;
    private static final int MACHINE_Y = 39;
    private static final int UPGRADE_Y = 103;
    private final LineMenu menu;
    private Node node;
    private int tier;
    private Upgrade selectedUpgrade;
    private int requestedCount = -1;
    private int requestedLevel = -1;

    LineMachinePanel(LineMenu menu) { this.menu = menu; }

    void select(Node node) {
        this.node = node;
        tier = 0;
        chooseUpgrade(supportedUpgrades().stream().findFirst().orElse(null));
    }

    MekDevices.Type type() { return node.device(); }

    void addWidgets(LineScreen screen, Consumer<GuiElement> addWidget) {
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
        addButton(screen, addWidget, 161, 72, 71, Component.translatable("mcpl.machine.force_remove"), () -> forceRemove(screen));
        if (menu.enrichment()) addInstaller(screen, addWidget);

        var upgrades = supportedUpgrades();
        for (int i = 0; i < upgrades.size(); i++) {
            Upgrade upgrade = upgrades.get(i);
            int x = upgradeX(i);
            addWidget.accept(new GuiSlot(SlotType.NORMAL, screen, x, UPGRADE_Y)
                  .stored(() -> new ItemStack(MekDevices.upgradeItems().get(upgrade)))
                  .hover(slot -> poolTooltip(upgrade)).setRenderHover(true)
                  .click((element, mx, my) -> movePoolItem(upgrade)));
            addButton(screen, addWidget, x + 20, UPGRADE_Y, 46,
                  Component.translatable("mcpl.pool.kind." + upgrade.getSerializedName()), () -> chooseUpgrade(upgrade));
        }
        if (!upgrades.isEmpty()) {
            addButton(screen, addWidget, 8, 123, 13, Component.literal("−"), () -> changeCount(-1));
            addButton(screen, addWidget, 69, 123, 13, Component.literal("+"), () -> changeCount(1));
            addButton(screen, addWidget, 88, 123, 13, Component.literal("−"), () -> changeLevel(-1));
            addButton(screen, addWidget, 150, 123, 13, Component.literal("+"), () -> changeLevel(1));
            addButton(screen, addWidget, 169, 123, 27, Component.translatable("mcpl.pool.apply"), this::apply);
            addButton(screen, addWidget, 199, 123, 33, Component.translatable("mcpl.pool.cancel_short"),
                  () -> send(LineMenu.POOL_CANCEL, node.ordinal(), 0, 0));
        }
        var cancel = addButton(screen, addWidget, 175, 205, 57, Component.translatable("mcpl.machine.cancel_return"), () -> {
            if (type().key().equals(menu.view().getString("maintenance_node"))) send(LineMenu.CANCEL_MAINTENANCE, 0, 0, 0);
        });
        cancel.setTooltip(Tooltip.create(Component.translatable("mcpl.machine.cancel_return_help")));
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
                  send(empty ? LineMenu.FACTORY_WITHDRAW : LineMenu.FACTORY_DEPOSIT, 0, 0, empty ? (Screen.hasShiftDown() ? 1 : 0) : -1);
                  return true;
              }));
        addButton(screen, addWidget, 161, 87, 71, Component.translatable("mcpl.pilot.confirm_button"), () -> {
            if (screen.getWindows().isEmpty()) screen.addWindow(new LineFactoryInstallWindow(screen));
        });
    }

    boolean installFromInventory(int slot) {
        ItemStack stack = menu.slots.get(slot).getItem();
        for (int rank = 0; rank < tierCount(); rank++) {
            if (stack.is(type().item(rank))) {
                send(LineMenu.NODE_INSTALL, node.ordinal(), 0, slot);
                return true;
            }
        }
        return false;
    }

    boolean depositFromInventory(int slot) {
        ItemStack stack = menu.slots.get(slot).getItem();
        for (Upgrade upgrade : supportedUpgrades()) {
            if (stack.is(MekDevices.upgradeItems().get(upgrade))) {
                send(LineMenu.POOL_DEPOSIT, node.ordinal(), upgrade.ordinal(), slot);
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
            send(LineMenu.NODE_INSTALL, node.ordinal(), 0, -1);
            return true;
        }
        int count = stackInfo(rank).count();
        if (count == 0) return true;
        boolean bulk = Screen.hasShiftDown();
        send(LineMenu.STACK_REMOVE, node.ordinal(), bulk ? count : 1, rank << 1 | (bulk ? 0 : 1));
        return true;
    }

    private void forceRemove(LineScreen screen) {
        int count = stackInfo(tier).count();
        if (count == 0 || !screen.getWindows().isEmpty()) return;
        int rank = tier;
        GuiConfirmationDialog.show(screen, Component.translatable("mcpl.machine.force_confirm", count),
              () -> send(LineMenu.STACK_FORCE_REMOVE, node.ordinal(), count, rank << 1), DialogType.DANGER);
    }

    private boolean movePoolItem(Upgrade upgrade) {
        if (selectedUpgrade != upgrade) chooseUpgrade(upgrade);
        if (menu.getCarried().isEmpty()) {
            send(LineMenu.POOL_WITHDRAW, node.ordinal(), upgrade.ordinal(), Screen.hasShiftDown() ? 1 : 0);
        } else {
            send(LineMenu.POOL_DEPOSIT, node.ordinal(), upgrade.ordinal(), -1);
        }
        return true;
    }

    private List<Upgrade> supportedUpgrades() {
        return List.of(Upgrade.SPEED, Upgrade.ENERGY, Upgrade.FILTER, Upgrade.MUFFLING).stream().filter(type()::supports).toList();
    }

    private int tierCount() { return menu.enrichment() ? 5 : 1; }
    private static int machineX(int rank) { return 8 + 46 * rank; }
    private static int upgradeX(int index) { return 8 + 75 * index; }

    static Component tierLabel(int tier) { return Component.translatable("mcpl.pilot.tier." + tier); }

    private record StackInfo(int count, int idle, int upgraded, int minLevel, int maxLevel) {}

    private StackInfo stackInfo(int rank) {
        int count = 0;
        int idle = 0;
        int upgraded = 0;
        int minLevel = Integer.MAX_VALUE;
        int maxLevel = 0;
        for (Tag tag : menu.view().getList("groups", Tag.TAG_COMPOUND)) {
            var group = (CompoundTag) tag;
            if (!type().key().equals(group.getString("type")) || group.getInt("tier") != rank) continue;
            int devices = group.getInt("count");
            count += devices;
            idle += group.getInt("idle");
            int level = switch (selectedUpgrade) {
                case SPEED -> group.getInt("speed");
                case ENERGY -> group.getInt("energy");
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

    private CompoundTag pool() { return menu.view().getCompound("upgrade_pools").getCompound(type().key()); }
    private CompoundTag installer() { return menu.view().getCompound("installers"); }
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
        requestedCount = Math.clamp(count(stack) + direction * (Screen.hasShiftDown() ? 16 : 1), 0, stack.count());
    }

    private void changeLevel(int direction) {
        if (selectedUpgrade != null) requestedLevel = Math.clamp(level(stackInfo(tier)) + direction, 0, MekDevices.upgradeLimit(selectedUpgrade));
    }

    private void apply() {
        var stack = stackInfo(tier);
        if (selectedUpgrade == null || stack.count() == 0) return;
        send(LineMenu.STACK_ALLOCATE, node.ordinal(), count(stack), tier << 8 | selectedUpgrade.ordinal() << 4 | level(stack));
    }

    private List<Component> machineTooltip(int rank) {
        var stack = stackInfo(rank);
        return List.of(new ItemStack(type().item(rank)).getHoverName(),
              Component.translatable("mcpl.machine.stack_summary", tierLabel(rank), stack.count(), stack.idle(), stack.count() * type().channels(rank)),
              Component.translatable("mcpl.machine.slot_help"), Component.translatable("mcpl.machine.slot_recover"),
              Component.translatable("mcpl.machine.slot_energy_loss"));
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
        centered(graphics, font, menu.enrichment() ? Component.translatable("block.mcpl.enrichment_line")
              : Component.translatable("block.mekanism." + type().key()), WIDTH / 2, 8, WIDTH - 12);
        for (int rank = 0; rank < tierCount(); rank++) {
            int x = machineX(rank);
            if (rank == tier) graphics.fill(x + 1, 70, x + 40, 72, 0xff478271);
        }
        var stack = stackInfo(tier);
        centered(graphics, font, Component.translatable("mcpl.machine.stack_summary", tierLabel(tier), stack.count(),
              stack.idle(), stack.count() * type().channels(tier)), 82, 74, 150);
        if (menu.enrichment()) {
            var preview = installer();
            int from = preview.getInt("from");
            Component label = preview.getInt("stock") == 0 ? Component.translatable("mcpl.pilot.insert_installer")
                  : Component.translatable("mcpl.pilot.installer").append(" · ")
                        .append(Component.translatable("mcpl.pilot.from_to", tierLabel(from), tierLabel(from + 1)));
            centered(graphics, font, label, 92, 89, 128);
        } else {
            String reason = menu.view().getCompound("stages").getCompound(node.key()).getString("reason");
            if (!reason.isEmpty()) centered(graphics, font, Component.translatable("mcpl.reason." + reason), 146, 50, 161);
            Component hint = selectedUpgrade == null || stack.upgraded() == 0 ? Component.translatable("mcpl.machine.upgrades")
                  : Component.translatable("mcpl.pool.stack_levels", stack.upgraded(), stack.minLevel(), stack.maxLevel());
            centered(graphics, font, hint, WIDTH / 2, 89, WIDTH - 16);
        }
        var upgrades = supportedUpgrades();
        for (int i = 0; i < upgrades.size(); i++) {
            Upgrade upgrade = upgrades.get(i);
            int x = upgradeX(i);
            if (upgrade == selectedUpgrade) graphics.fill(x + 20, 113, x + 66, 115, 0xff478271);
            var counts = balance(upgrade);
            centered(graphics, font, Component.literal(counts.getInt("free") + "/" + counts.getInt("held")), x + 43, 115, 46);
        }
        if (selectedUpgrade != null) {
            centered(graphics, font, Component.translatable("mcpl.pool.count_short", count(stack)), 45, 125, 46);
            centered(graphics, font, Component.translatable("mcpl.pool.level", level(stack)), 125, 125, 47);
        }
        graphics.drawString(font, Component.translatable("mcpl.machine.claim"), 176, 138, 0xff333333, false);
        Component status = status();
        if (status != null) centered(graphics, font, status, WIDTH / 2, 224, WIDTH - 16);
    }

    private Component status() {
        var view = menu.view();
        if (view.getBoolean("frozen")) return Component.translatable("mcpl.error.frozen");
        String result = view.getString("result");
        if (!type().key().equals(view.getString("result_node"))) result = "";
        if (result.startsWith("mcpl.error.") && !result.equals("mcpl.error.pool_shortage")) return Component.translatable(result);
        if (type().key().equals(view.getString("maintenance_node"))) return Component.translatable(view.getString("maintenance"));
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
