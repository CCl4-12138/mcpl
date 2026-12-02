package cn.mcpl.client;

import cn.mcpl.game.FusionLayout;
import cn.mcpl.game.LineBlueprint;
import cn.mcpl.game.LineMenu;
import java.util.ArrayList;
import java.util.List;
import mekanism.api.RelativeSide;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.text.GuiTextField;
import mekanism.client.gui.element.window.GuiWindow;
import mekanism.common.inventory.container.SelectedWindowData.WindowType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

final class FusionOptionsWindow extends GuiWindow {
    private static final int WIDTH = 210;
    private final LineMenu menu;
    private final FusionLayout initial;
    private final long revision;
    private final GuiTextField name;
    private final List<FusionLayout.Binding> ports;
    private boolean discard;
    private boolean copied;

    FusionOptionsWindow(LineScreen screen) {
        super(screen, (screen.getXSize() - WIDTH) / 2, 22, WIDTH, 167, WindowType.UNSPECIFIED);
        menu = screen.getMenu();
        initial = menu.fusionLayout();
        revision = menu.view().getLong("graph_revision");
        discard = initial.discardOxygen();
        ports = new ArrayList<>(initial.bindings());
        name = new GuiTextField(screen, relativeX + 47, relativeY + 26, WIDTH - 56, 14);
        name.setMaxLength(64);
        name.setText(initial.name());
        addChild(name);
        for (int i = 0; i < ports.size(); i++) {
            int index = i;
            button(screen, 150, 45 + 14 * i, 51, Component.translatable("mcpl.graph.face"), () -> cycle(index));
        }
        button(screen, 9, 105, WIDTH - 18, Component.translatable("mcpl.fusion.toggle_oxygen"), () -> discard = !discard);
        button(screen, 9, 136, 71, Component.translatable("mcpl.graph.apply"), this::apply);
        button(screen, 129, 136, 72, Component.translatable("mcpl.blueprint.copy"), () -> {
            Minecraft.getInstance().keyboardHandler.setClipboard(new LineBlueprint(menu.fusionLayout()).encode());
            copied = true;
        });
    }

    private void button(LineScreen screen, int x, int y, int width, Component label, Runnable action) {
        addChild(new MekanismButton(screen, relativeX + x, relativeY + y, width, 13, label,
              (element, mx, my) -> { action.run(); return true; }));
    }

    private void cycle(int index) {
        var old = ports.get(index);
        var sides = RelativeSide.values();
        int start = 0;
        while (!sides[start].getSerializedName().equals(old.side())) start++;
        for (int step = 1; step < sides.length; step++) {
            String side = sides[(start + step) % sides.length].getSerializedName();
            var candidate = new ArrayList<>(ports);
            candidate.set(index, new FusionLayout.Binding(old.port(), side));
            try {
                new FusionLayout(name.getText(), initial.cards(), initial.links(), candidate, discard);
                ports.set(index, candidate.get(index));
                return;
            } catch (IllegalArgumentException ignored) {
                // Another port already occupies this face for this medium.
            }
        }
    }

    private void apply() {
        copied = false;
        menu.requestFusion(new FusionLayout(name.getText().trim(), initial.cards(), initial.links(), ports, discard), revision);
    }

    @Override public void renderForeground(GuiGraphics graphics, int mouseX, int mouseY) {
        super.renderForeground(graphics, mouseX, mouseY);
        text(graphics, Component.translatable("mcpl.fusion.options"), 28, 10, 169);
        text(graphics, Component.translatable("mcpl.graph.name"), 9, 29, 36);
        for (int i = 0; i < ports.size(); i++) {
            var port = ports.get(i);
            Component label = Component.translatable("mcpl.gauge." + port.port()).append(" · ")
                  .append(Component.translatable("mcpl.side.face." + port.side()));
            text(graphics, label, 9, 48 + 14 * i, 135);
        }
        text(graphics, Component.translatable(discard ? "mcpl.fusion.oxygen_discard" : "mcpl.fusion.oxygen_keep"), 9, 123, WIDTH - 18);
        String result = copied ? "mcpl.blueprint.copied" : menu.view().getString("result");
        if (!result.isEmpty()) text(graphics, Component.translatable(result), 9, 153, WIDTH - 18);
    }

    private void text(GuiGraphics graphics, Component value, int x, int y, int width) {
        graphics.drawString(gui().font(), gui().font().plainSubstrByWidth(value.getString(), width), relativeX + x, relativeY + y, 0xff333333, false);
    }
}
