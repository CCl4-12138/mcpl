package cn.mcpl.client.graph;

import cn.mcpl.client.integration.JechSearch;
import cn.mcpl.client.screen.LineScreen;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.text.GuiTextField;
import mekanism.client.gui.element.window.GuiWindow;
import mekanism.common.inventory.container.SelectedWindowData.WindowType;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

final class GraphPickerWindow<T> extends GuiWindow {
    private static final int WIDTH = 242;
    private static final int ROWS = 7;

    record Option<T>(T value, Component title, String key) {}

    private final LineScreen screen;
    private final String title;
    private final List<Option<T>> choices;
    private final List<MekanismButton> rows = new ArrayList<>();
    private List<Option<T>> filtered;
    private final MekanismButton previous;
    private final MekanismButton next;
    private int page;

    GraphPickerWindow(LineScreen screen, String title, String searchHint, List<Option<T>> options, Consumer<T> accept) {
        super(screen, (screen.getXSize() - WIDTH) / 2, 35, WIDTH, 192, WindowType.UNSPECIFIED);
        this.screen = screen;
        this.title = title;
        choices = List.copyOf(options);
        filtered = choices;
        var filter = new GuiTextField(screen, relativeX + 9, relativeY + 22, WIDTH - 18, 15);
        filter.setMaxLength(96);
        filter.setTooltip(Tooltip.create(Component.translatable(searchHint)));
        addChild(filter);
        for (int row = 0; row < ROWS; row++) {
            int index = row;
            rows.add(button(9, 42 + row * 17, WIDTH - 18, Component.empty(), () -> {
                int i = page * ROWS + index;
                if (i < filtered.size()) {
                    close();
                    accept.accept(filtered.get(i).value());
                }
            }));
        }
        previous = button(9, 164, 26, Component.literal("<"), () -> { page--; refresh(); });
        next = button(WIDTH - 35, 164, 26, Component.literal(">"), () -> { page++; refresh(); });
        filter.setResponder(query -> {
            String normalized = query.toLowerCase(Locale.ROOT).strip();
            String[] tokens = normalized.split("\\s+");
            filtered = normalized.isEmpty() ? choices : choices.stream().filter(option -> matches(option, tokens)).toList();
            page = 0;
            refresh();
        });
        refresh();
    }

    private static boolean matches(Option<?> option, String[] tokens) {
        String title = option.title().getString().toLowerCase(Locale.ROOT);
        String key = option.key().toLowerCase(Locale.ROOT);
        for (String token : tokens) {
            if (!title.contains(token) && !key.contains(token) && !JechSearch.contains(title, token)) return false;
        }
        return true;
    }

    private MekanismButton button(int x, int y, int width, Component text, Runnable click) {
        var button = new MekanismButton(screen, relativeX + x, relativeY + y, width, 15, text,
              (element, mx, my) -> { click.run(); return true; }, null);
        addChild(button);
        return button;
    }

    private void refresh() {
        previous.active = page > 0;
        next.active = (page + 1) * ROWS < filtered.size();
        for (int i = 0; i < rows.size(); i++) {
            var button = rows.get(i);
            int index = page * ROWS + i;
            button.visible = button.active = index < filtered.size();
            if (button.visible) {
                var option = filtered.get(index);
                button.setMessage(Component.literal(gui().font().plainSubstrByWidth(option.title().getString(), WIDTH - 30)));
                var preview = option.title().copy();
                if (option.value() instanceof cn.mcpl.graph.GraphRecipes.Choice recipe) {
                    preview = Component.empty();
                    for (var port : recipe.ports()) {
                        preview.append(GraphPanel.externalTitle(port.input() ? cn.mcpl.graph.GraphDefinition.Kind.INPUT : cn.mcpl.graph.GraphDefinition.Kind.OUTPUT, port.material().medium())).append(" · ").append(port.material().name()).append("\n");
                    }
                } else preview.append("\n");
                button.setTooltip(Tooltip.create(preview.append(option.key())));
            }
        }
    }

    @Override public void renderForeground(GuiGraphics graphics, int mouseX, int mouseY) {
        super.renderForeground(graphics, mouseX, mouseY);
        graphics.drawCenteredString(gui().font(), Component.translatable(title), relativeX + WIDTH / 2, relativeY + 8, 0xff333333);
        Component count = filtered.isEmpty() ? Component.translatable("mcpl.graph.no_matches")
              : Component.literal((page + 1) + " / " + Math.ceilDiv(filtered.size(), ROWS));
        graphics.drawCenteredString(gui().font(), count, relativeX + WIDTH / 2, relativeY + 168, 0xff333333);
    }
}
