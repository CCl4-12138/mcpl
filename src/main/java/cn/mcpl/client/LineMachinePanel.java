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
    private int tier;

    LineMachinePanel(LineMenu menu) { this.menu = menu; }

    void select(Node node) {
        this.node = node;
        groupId = 0;
        tier = 0;
    }

    MekDevices.Type type() { return node.device(); }

    void addWidgets(LineScreen screen, Consumer<GuiElement> addWidget) {
        addWidget.accept(new GuiSlot(SlotType.NORMAL, screen, 79, 43)
              .stored(() -> new ItemStack(type().item(tier))).hover(slot -> machineTooltip())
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
                if (screen.getWindows().isEmpty()) screen.addWindow(new UpgradeWindow(screen));
            }

            @Override public void updateTooltip(int mouseX, int mouseY) {
                setTooltip(Tooltip.create(Component.translatable("mcpl.machine.upgrades")));
            }
        };
        addWidget.accept(tab);
    }

    void installFromInventory(int slot) { send(LineMenu.NODE_INSTALL, node.ordinal(), 0, slot); }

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

    private List<Component> machineTooltip() {
        var tooltip = new ArrayList<Component>();
        tooltip.add(new ItemStack(type().item(tier)).getHoverName());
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
            if (type().key().equals(group.getString("type")) && group.getInt("tier") == tier) groups.add(group);
        }
        return groups;
    }

    private CompoundTag selected() {
        var groups = groups();
        for (CompoundTag group : groups) if (group.getInt("id") == groupId) return group;
        if (groups.isEmpty()) return new CompoundTag();
        groupId = groups.getFirst().getInt("id");
        return groups.getFirst();
    }

    private void selectGroup(int delta) {
        var groups = groups();
        if (!groups.isEmpty()) groupId = groups.get(Math.floorMod(groups.indexOf(selected()) + delta, groups.size())).getInt("id");
    }

    private static Spec spec(CompoundTag group) {
        return new Spec(group.getString("type"), group.getInt("speed"), group.getInt("energy"), group.getBoolean("filter"),
              group.getBoolean("quiet"), group.getInt("tier"));
    }

    void addFactoryTiers(LineScreen screen, Consumer<GuiElement> addWidget) {
        for (int i = 0; i <= 4; i++) {
            int level = i;
            addWidget.accept(new MekanismButton(screen, 175, 26 + i * 18, 48, 16, tierLabel(i),
                  (element, x, y) -> {
                      tier = level;
                      groupId = 0;
                      return true;
                  }));
        }
    }

    static Component tierLabel(int tier) { return Component.translatable("mcpl.pilot.tier." + tier); }

    private void drawFactoryTiers(GuiGraphics graphics, Font font) {
        graphics.fill(169, 26, 170, 223, 0xff969696);
        centered(graphics, font, Component.translatable("mcpl.pilot.count_channels"), 217, 10, 86);
        var list = menu.view().getList("groups", Tag.TAG_COMPOUND);
        int[] counts = new int[5];
        for (Tag raw : list) {
            var entry = (CompoundTag) raw;
            if (type().key().equals(entry.getString("type"))) counts[entry.getInt("tier")] += entry.getInt("count");
        }
        for (int i = 0; i <= 4; i++) {
            centered(graphics, font, Component.literal((i == tier ? "• " : "") + counts[i] + "/" + counts[i] * type().channels(i)),
                  243, 30 + 18 * i, 36);
        }
    }

    private CompoundTag pool() { return menu.view().getCompound("upgrade_pools").getCompound(type().key()); }

    private CompoundTag balance(Upgrade upgrade) { return pool().getCompound(upgrade.getSerializedName()); }

    private void send(int action, int target, int count, int options) {
        if (menu.view().getLong("session") != 0) PacketDistributor.sendToServer(menu.request(action, target, count, options));
    }

    void draw(GuiGraphics graphics, Font font) {
        centered(graphics, font, menu.enrichment() ? Component.translatable("block.mcpl.enrichment_line")
              : Component.translatable("block.mekanism." + type().key()), 88, 10, 160);
        if (menu.enrichment()) drawFactoryTiers(graphics, font);
        var groups = groups();
        var group = selected();
        Component summary = groups.isEmpty() ? Component.translatable("mcpl.machine.empty")
              : Component.translatable("mcpl.machine.ordinary", tierLabel(tier), groups.stream().mapToInt(entry -> entry.getInt("count")).sum(),
                    groups.indexOf(group) + 1, groups.size(), group.getInt("count"));
        centered(graphics, font, summary, 88, 66, 158);
        if (group.getInt("participants") > 0) {
            centered(graphics, font, Component.translatable("mcpl.field.progress", group.getInt("remaining"),
                  group.getInt("progress_min"), group.getInt("progress_max"), group.getInt("idle")), 88, 78, 158);
        } else {
            String reason = menu.enrichment() ? menu.view().getString("workshop_status")
                  : menu.view().getCompound("stages").getCompound(node.key()).getString("reason");
            centered(graphics, font, Component.translatable("mcpl.reason." + (reason.isEmpty() ? "idle" : reason)), 88, 78, 158);
        }
        String result = result();
        if (!result.isEmpty()) centered(graphics, font, Component.translatable(result), 88, 91, 158);
        graphics.drawString(font, Component.translatable("mcpl.machine.claim"), 9, 102, 0xff333333, false);
    }

    private String result() {
        var view = menu.view();
        if (view.getBoolean("frozen")) return "mcpl.error.frozen";
        if (type().key().equals(view.getString("result_node")) && view.getString("result").startsWith("mcpl.error.")
              && !view.getString("result").equals("mcpl.error.pool_shortage")) {
            return view.getString("result");
        }
        if (type().key().equals(view.getString("maintenance_node"))) return view.getString("maintenance");
        if (!type().key().equals(view.getString("result_node"))) return "";
        String result = view.getString("result");
        if (result.equals("mcpl.error.pool_shortage") || result.equals("mcpl.ok.maintained")) return "";
        return result.equals("mcpl.ok.queued") ? view.getString("maintenance") : result;
    }

    private static void centered(GuiGraphics graphics, Font font, Component text, int x, int y, int width) {
        String label = font.plainSubstrByWidth(text.getString(), width);
        graphics.drawString(font, label, x - font.width(label) / 2, y, 0xff333333, false);
    }

    private final class UpgradeWindow extends GuiWindow {
        private static final int WIDTH = 160;
        private static final int HEIGHT = 140;
        private final List<Upgrade> upgrades = supportedUpgrades();
        private Upgrade requested = upgrades.getFirst();
        private int requestedLevel;
        private int requestedCount;

        UpgradeWindow(LineScreen screen) {
            super(screen, 8, 5, WIDTH, HEIGHT, WindowType.UNSPECIFIED);
            requestedCount = selected().getInt("count");
            requestedLevel = currentLevel(requested);
            CompoundTag previous = pool().getCompound("target");
            if (!previous.isEmpty() && previous.getInt("group") == selected().getInt("id")) {
                requested = Upgrade.values()[previous.getInt("upgrade")];
                requestedCount = previous.getInt("count");
                requestedLevel = previous.getInt("level");
            }
            for (int i = 0; i < upgrades.size(); i++) {
                Upgrade upgrade = upgrades.get(i);
                int y = relativeY + 24 + i * 17;
                addChild(new GuiSlot(SlotType.NORMAL, screen, relativeX + 9, y)
                      .stored(() -> new ItemStack(MekDevices.upgradeItems().get(upgrade))).setRenderHover(true)
                      .hover(slot -> poolTooltip(upgrade))
                      .click((element, mouseX, mouseY) -> movePoolItem(upgrade)));
                addChild(new MekanismButton(screen, relativeX + 31, y + 1, 61, 15,
                      Component.translatable("mcpl.pool.kind." + upgrade.getSerializedName()),
                      (element, x, mouseY) -> {
                          requested = upgrade;
                          requestedLevel = currentLevel(upgrade);
                          return true;
                      }));
            }
            addButton(screen, 8, 94, 15, Component.literal("−"), () -> changeCount(-1));
            addButton(screen, 87, 94, 15, Component.literal("+"), () -> changeCount(1));
            addButton(screen, 8, 111, 15, Component.literal("−"), () -> changeLevel(-1));
            addButton(screen, 87, 111, 15, Component.literal("+"), () -> changeLevel(1));
            addButton(screen, 107, 94, 45, Component.translatable("mcpl.pool.apply"), this::apply);
            addButton(screen, 107, 111, 45, Component.translatable("mcpl.pool.cancel"), () -> {
                if (!pool().getCompound("target").isEmpty()) send(LineMenu.POOL_CANCEL, node.ordinal(), 0, 0);
            });
        }

        private void addButton(LineScreen screen, int x, int y, int width, Component label, Runnable apply) {
            addChild(new MekanismButton(screen, relativeX + x, relativeY + y, width, 14, label,
                  (element, mouseX, mouseY) -> { apply.run(); return true; }));
        }

        private int currentLevel(Upgrade upgrade) {
            var group = selected();
            return group.isEmpty() ? 0 : MekDevices.counts(spec(group)).getOrDefault(upgrade, 0);
        }

        private void changeCount(int delta) {
            int count = selected().getInt("count");
            if (count != 0) requestedCount = Math.clamp(requestedCount + delta * (Screen.hasShiftDown() ? 16 : 1), 1, count);
        }

        private void changeLevel(int delta) {
            requestedLevel = Math.clamp(requestedLevel + delta, 0, MekDevices.upgradeLimit(requested));
        }

        private void apply() {
            var group = selected();
            if (!group.isEmpty() && requestedCount > 0 && requestedCount <= group.getInt("count")) {
                send(LineMenu.POOL_APPLY, group.getInt("id"), requestedCount, requested.ordinal() << 4 | requestedLevel);
            }
        }

        private boolean movePoolItem(Upgrade upgrade) {
            if (menu.getCarried().isEmpty()) {
                send(LineMenu.POOL_WITHDRAW, node.ordinal(), upgrade.ordinal(), Screen.hasShiftDown() ? 1 : 0);
            } else {
                send(LineMenu.POOL_DEPOSIT, node.ordinal(), upgrade.ordinal(), -1);
            }
            return true;
        }

        private List<Component> poolTooltip(Upgrade upgrade) {
            var counts = balance(upgrade);
            return List.of(Component.translatable(upgrade.getTranslationKey()),
                  Component.translatable("mcpl.pool.balance", counts.getInt("held"), counts.getInt("free"), counts.getInt("active"), counts.getInt("reserved")),
                  Component.translatable("mcpl.pool.slot_help"));
        }

        @Override public void renderForeground(GuiGraphics graphics, int mouseX, int mouseY) {
            super.renderForeground(graphics, mouseX, mouseY);
            var font = gui().font();
            centered(graphics, font, Component.translatable("mcpl.machine.upgrades"), relativeX + WIDTH / 2, relativeY + 8, 116);
            centered(graphics, font, Component.translatable("mcpl.pool.free_total"), relativeX + 124, relativeY + 14, 64);
            for (int i = 0; i < upgrades.size(); i++) {
                Upgrade upgrade = upgrades.get(i);
                var counts = balance(upgrade);
                String prefix = upgrade == requested ? "• " : "";
                centered(graphics, font, Component.literal(prefix + counts.getInt("free") + "/" + counts.getInt("held")),
                      relativeX + 124, relativeY + 28 + 17 * i, 64);
            }
            centered(graphics, font, Component.translatable("mcpl.pool.device_count", requestedCount), relativeX + 55, relativeY + 97, 62);
            centered(graphics, font, Component.translatable("mcpl.pool.level", requestedLevel), relativeX + 55, relativeY + 114, 62);
            CompoundTag target = pool().getCompound("target");
            Component status = target.isEmpty() ? Component.translatable(result())
                  : target.getInt("missing") > 0 ? Component.translatable("mcpl.pool.missing", target.getInt("missing"))
                  : Component.translatable(target.getString("status"));
            centered(graphics, font, status, relativeX + WIDTH / 2, relativeY + 129, WIDTH - 12);
        }
    }
}
