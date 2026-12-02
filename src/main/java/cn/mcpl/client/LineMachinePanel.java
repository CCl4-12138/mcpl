package cn.mcpl.client;

import cn.mcpl.core.DeviceGroup.Spec;
import cn.mcpl.game.LineFlow.Node;
import cn.mcpl.game.LineMenu;
import cn.mcpl.integration.MekDevices;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import mekanism.api.Upgrade;
import mekanism.client.SpecialColors;
import mekanism.client.gui.element.GuiElement;
import mekanism.client.gui.element.GuiInsetElement;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.slot.GuiSlot;
import mekanism.client.gui.element.slot.SlotType;
import mekanism.client.gui.element.window.GuiConfirmationDialog;
import mekanism.client.gui.element.window.GuiConfirmationDialog.DialogType;
import mekanism.client.gui.element.window.GuiWindow;
import mekanism.client.render.MekanismRenderer;
import mekanism.common.inventory.container.SelectedWindowData.WindowType;
import mekanism.common.util.MekanismUtils;
import mekanism.common.util.MekanismUtils.ResourceType;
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
    private final LineMenu menu;
    private Node node;
    private int groupId;
    private int upgradeAmount;
    private Spec groupAfterUpgrade;

    LineMachinePanel(LineMenu menu) { this.menu = menu; }

    void select(Node node) {
        this.node = node;
        groupId = 0;
        upgradeAmount = 0;
        groupAfterUpgrade = null;
    }

    MekDevices.Type type() { return node.device(); }

    void addWidgets(LineScreen screen, Consumer<GuiElement> addWidget) {
        addWidget.accept(new GuiSlot(SlotType.NORMAL, screen, 79, 43)
              .stored(() -> new ItemStack(type().item())).hover(slot -> machineTooltip())
              .setRenderHover(true).click((element, x, y) -> useMachineSlot()));
        addWidget.accept(new MekanismButton(screen, 38, 46, 22, 13, Component.literal("<"),
              (element, x, y) -> { selectGroup(-1); return true; }));
        addWidget.accept(new MekanismButton(screen, 116, 46, 22, 13, Component.literal(">"),
              (element, x, y) -> { selectGroup(1); return true; }));
        addWidget.accept(new MekanismButton(screen, 89, 99, 79, 13, Component.translatable("mcpl.machine.force_remove"),
              (element, x, y) -> {
                  var group = selected();
                  if (group.isEmpty() || !screen.getWindows().isEmpty()) return false;
                  int id = group.getInt("id"), count = group.getInt("count");
                  GuiConfirmationDialog.show(screen, Component.translatable("mcpl.machine.force_confirm", count),
                        () -> send(LineMenu.FORCE_NODE_REMOVE, id, count, 0), DialogType.DANGER);
                  return true;
              }));
        if (supportedUpgrades().isEmpty()) return;
        var tab = new GuiInsetElement<>(MekanismUtils.getResource(ResourceType.GUI, "upgrade.png"), screen, this,
              screen.getXSize(), 13, 26, 18, false) {
            @Override protected void colorTab(GuiGraphics graphics) { MekanismRenderer.color(graphics, SpecialColors.TAB_UPGRADE); }

            @Override public void onClick(double x, double y, int button) {
                if (!selected().isEmpty() && screen.getWindows().isEmpty()) screen.addWindow(new UpgradeWindow(screen));
            }

            @Override public void updateTooltip(int mouseX, int mouseY) {
                setTooltip(Tooltip.create(Component.translatable(selected().isEmpty() ? "mcpl.machine.upgrades_empty" : "mcpl.machine.upgrades")));
            }
        };
        addWidget.accept(tab);
    }

    void installFromInventory(int slot) { send(LineMenu.NODE_INSTALL, node.ordinal(), 0, slot); }

    private List<Component> machineTooltip() {
        var tooltip = new ArrayList<Component>();
        tooltip.add(Component.translatable("block.mekanism." + type().key()));
        var group = selected();
        if (!group.isEmpty()) {
            var levels = MekDevices.counts(spec(group));
            for (Upgrade upgrade : supportedUpgrades()) {
                tooltip.add(Component.translatable(upgrade.getTranslationKey()).append(" " + levels.getOrDefault(upgrade, 0)));
            }
        }
        tooltip.add(Component.translatable("mcpl.machine.slot_help"));
        tooltip.add(Component.translatable("mcpl.machine.slot_recover"));
        tooltip.add(Component.translatable("mcpl.machine.slot_energy_loss"));
        return tooltip;
    }

    private boolean useMachineSlot() {
        if (!menu.getCarried().isEmpty()) {
            installFromInventory(-1);
        } else {
            var group = selected();
            if (group.isEmpty()) return false;
            groupAfterUpgrade = null;
            boolean bulk = Screen.hasShiftDown();
            send(LineMenu.NODE_REMOVE, group.getInt("id"), bulk ? group.getInt("count") : 1, bulk ? 0 : 1);
        }
        return true;
    }

    private List<Upgrade> supportedUpgrades() {
        return List.of(Upgrade.SPEED, Upgrade.ENERGY, Upgrade.FILTER, Upgrade.MUFFLING).stream().filter(type()::supports).toList();
    }

    private List<CompoundTag> groups() {
        var groups = new ArrayList<CompoundTag>();
        for (Tag tag : menu.view().getList("groups", Tag.TAG_COMPOUND)) {
            var group = (CompoundTag) tag;
            if (type().key().equals(group.getString("type"))) groups.add(group);
        }
        return groups;
    }

    private CompoundTag selected() {
        var groups = groups();
        for (CompoundTag group : groups) if (group.getInt("id") == groupId) return group;
        if (groupAfterUpgrade != null) {
            for (CompoundTag group : groups) {
                if (!groupAfterUpgrade.equals(spec(group))) continue;
                groupId = group.getInt("id");
                groupAfterUpgrade = null;
                upgradeAmount = 0;
                return group;
            }
        }
        if (groups.isEmpty()) return new CompoundTag();
        groupId = groups.getFirst().getInt("id");
        return groups.getFirst();
    }

    private void selectGroup(int delta) {
        var groups = groups();
        if (!groups.isEmpty()) groupId = groups.get(Math.floorMod(groups.indexOf(selected()) + delta, groups.size())).getInt("id");
        upgradeAmount = 0;
        groupAfterUpgrade = null;
    }

    private int amount() {
        int count = selected().getInt("count");
        return upgradeAmount == 0 ? count : Math.min(count, upgradeAmount);
    }

    private boolean changeUpgrade(Upgrade upgrade, boolean remove) {
        var group = selected();
        if (group.isEmpty() || (!remove && menu.getCarried().isEmpty() && !Screen.hasShiftDown())) return false;
        groupAfterUpgrade = null;
        var spec = spec(group);
        int level = MekDevices.counts(spec).getOrDefault(upgrade, 0) + (remove ? -1 : 1);
        if (level >= 0 && level <= MekDevices.upgradeLimit(upgrade) && amount() == group.getInt("count")) {
            groupAfterUpgrade = MekDevices.withUpgrade(spec, upgrade, level);
        }
        int flags = (remove ? 16 : 0) | (!remove && menu.getCarried().isEmpty() ? 32 : 0);
        send(LineMenu.NODE_UPGRADE, group.getInt("id"), amount(), upgrade.ordinal() | flags);
        return true;
    }

    private static Spec spec(CompoundTag group) {
        return new Spec(group.getString("type"), group.getInt("speed"), group.getInt("energy"), group.getBoolean("filter"), group.getBoolean("quiet"));
    }

    private void send(int action, int target, int count, int options) {
        if (menu.view().getLong("session") != 0) PacketDistributor.sendToServer(menu.request(action, target, count, options));
    }

    void draw(GuiGraphics graphics, Font font) {
        centered(graphics, font, Component.translatable("block.mekanism." + type().key()), 88, 10, 160);
        var groups = groups();
        var group = selected();
        Component summary = groups.isEmpty() ? Component.translatable("mcpl.machine.empty")
              : Component.translatable("mcpl.machine.group", groups.indexOf(group) + 1, groups.size(), group.getInt("count"));
        centered(graphics, font, summary, 88, 66, 158);
        if (group.getInt("participants") > 0) {
            centered(graphics, font, Component.translatable("mcpl.field.progress", group.getInt("remaining"),
                  group.getInt("progress_min"), group.getInt("progress_max"), group.getInt("idle")), 88, 78, 158);
        } else {
            String reason = menu.view().getCompound("stages").getCompound(node.key()).getString("reason");
            centered(graphics, font, Component.translatable("mcpl.reason." + (reason.isEmpty() ? "idle" : reason)), 88, 78, 158);
        }
        String result = result();
        if (!result.isEmpty()) centered(graphics, font, Component.translatable(result), 88, 91, 158);
        graphics.drawString(font, Component.translatable("mcpl.machine.claim"), 9, 102, 0xff333333, false);
    }

    private String result() {
        var view = menu.view();
        if (view.getBoolean("frozen")) return "mcpl.error.frozen";
        if (type().key().equals(view.getString("result_node")) && view.getString("result").startsWith("mcpl.error.")) {
            return view.getString("result");
        }
        if (type().key().equals(view.getString("maintenance_node"))) return view.getString("maintenance");
        if (!type().key().equals(view.getString("result_node"))) return "";
        String result = view.getString("result");
        return result.equals("mcpl.ok.queued") ? view.getString("maintenance") : result;
    }

    private static void centered(GuiGraphics graphics, Font font, Component text, int x, int y, int width) {
        String label = font.plainSubstrByWidth(text.getString(), width);
        graphics.drawString(font, label, x - font.width(label) / 2, y, 0xff333333, false);
    }

    private final class UpgradeWindow extends GuiWindow {
        private static final int WIDTH = 160;
        private static final int HEIGHT = 117;
        private final List<Upgrade> upgrades = supportedUpgrades();

        UpgradeWindow(LineScreen screen) {
            super(screen, 8, 8, WIDTH, HEIGHT, WindowType.UNSPECIFIED);
            addChild(new MekanismButton(screen, relativeX + 10, relativeY + 26, 20, 14, Component.literal("−"),
                  (element, x, y) -> { upgradeAmount = Math.max(1, amount() - (Screen.hasShiftDown() ? 16 : 1)); return true; }));
            addChild(new MekanismButton(screen, relativeX + 130, relativeY + 26, 20, 14, Component.literal("+"),
                  (element, x, y) -> { upgradeAmount = Math.min(selected().getInt("count"), amount() + (Screen.hasShiftDown() ? 16 : 1)); return true; }));
            for (int i = 0; i < upgrades.size(); i++) {
                Upgrade upgrade = upgrades.get(i);
                int x = upgradeX(i);
                addChild(new GuiSlot(SlotType.NORMAL, screen, relativeX + x - 9, relativeY + 49)
                      .stored(() -> new ItemStack(MekDevices.upgradeItems().get(upgrade))).setRenderHover(true)
                      .hover(slot -> List.of(Component.translatable(upgrade.getTranslationKey()), Component.translatable("mcpl.machine.upgrade_input")))
                      .click((element, mouseX, mouseY) -> changeUpgrade(upgrade, false)));
                var remove = new MekanismButton(screen, relativeX + x - 10, relativeY + 81, 20, 13, Component.literal("−"),
                      (element, mouseX, mouseY) -> changeUpgrade(upgrade, true));
                remove.setTooltip(Tooltip.create(Component.translatable("mcpl.machine.upgrade_remove")));
                addChild(remove);
            }
        }

        private int upgradeX(int index) { return WIDTH / 2 + index * 32 - (upgrades.size() - 1) * 16; }

        @Override public void renderForeground(GuiGraphics graphics, int mouseX, int mouseY) {
            super.renderForeground(graphics, mouseX, mouseY);
            var font = gui().font();
            centered(graphics, font, Component.translatable("mcpl.machine.upgrades"), relativeX + WIDTH / 2, relativeY + 8, 116);
            centered(graphics, font, Component.translatable("mcpl.machine.upgrade_amount", amount(), selected().getInt("count")),
                  relativeX + WIDTH / 2, relativeY + 29, 94);
            var group = selected();
            for (int i = 0; i < upgrades.size(); i++) {
                Upgrade upgrade = upgrades.get(i);
                int level = switch (upgrade) {
                    case SPEED -> group.getInt("speed");
                    case ENERGY -> group.getInt("energy");
                    case FILTER -> group.getBoolean("filter") ? 1 : 0;
                    case MUFFLING -> group.getBoolean("quiet") ? 1 : 0;
                    default -> 0;
                };
                centered(graphics, font, Component.literal(level + "/" + MekDevices.upgradeLimit(upgrade)),
                      relativeX + upgradeX(i), relativeY + 69, 28);
            }
            String result = result();
            if (!result.isEmpty()) centered(graphics, font, Component.translatable(result), relativeX + WIDTH / 2, relativeY + 103, WIDTH - 12);
        }
    }
}
