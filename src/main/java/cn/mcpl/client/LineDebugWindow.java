package cn.mcpl.client;

import java.util.List;
import java.util.function.IntConsumer;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.window.GuiWindow;
import mekanism.common.inventory.container.SelectedWindowData.WindowType;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.neoforged.neoforge.network.PacketDistributor;

final class LineDebugWindow extends GuiWindow {
    private static final int WIDTH = 168;
    private static final int HEIGHT = 148;
    private static final int TEXT = 0xff333333;
    private final LineScreen screen;
    private final MekanismButton install;
    private int count = 1;
    private int speed;
    private int energy;
    private int requestedSequence;
    private int receivedSequence;
    private List<Component> feedback = List.of();

    LineDebugWindow(LineScreen screen) {
        super(screen, (screen.getXSize() - WIDTH) / 2, 18, WIDTH, HEIGHT, WindowType.UNSPECIFIED);
        this.screen = screen;
        adjustments(25, delta -> count = Math.clamp(count + delta, 1, limit("node_device_limit")));
        adjustments(46, delta -> speed = Math.clamp(speed + delta, 0, limit("debug_speed_limit")));
        adjustments(67, delta -> energy = Math.clamp(energy + delta, 0, limit("debug_energy_limit")));
        install = button((WIDTH - 96) / 2, 90, 96, Component.translatable("mcpl.debug.install"), this::install);
    }

    private int limit(String key) {
        return screen.getMenu().view().getInt(key);
    }

    private void adjustments(int y, IntConsumer change) {
        button(8, y, 18, Component.literal("−"), () -> change.accept(-LineScreen.adjustmentStep())).setTooltip(LineScreen.adjustmentTooltip());
        button(WIDTH - 26, y, 18, Component.literal("+"), () -> change.accept(LineScreen.adjustmentStep())).setTooltip(LineScreen.adjustmentTooltip());
    }

    private MekanismButton button(int x, int y, int width, Component label, Runnable action) {
        var button = new MekanismButton(screen, relativeX + x, relativeY + y, width, 16, label,
              (element, mouseX, mouseY) -> { action.run(); return true; });
        addChild(button);
        return button;
    }

    private void install() {
        var menu = screen.getMenu();
        if (!menu.view().getBoolean("debug_enabled") || requestedSequence > receivedSequence) return;
        var packet = menu.debugFillRequest(count, speed, energy);
        requestedSequence = packet.sequence();
        feedback = List.of();
        install.setTooltip((Tooltip) null);
        PacketDistributor.sendToServer(packet);
    }

    @Override public void renderForeground(GuiGraphics graphics, int mouseX, int mouseY) {
        var view = screen.getMenu().view();
        var reply = view.getCompound("debug_reply");
        if (requestedSequence > receivedSequence && reply.getInt("sequence") == requestedSequence) {
            receivedSequence = requestedSequence;
            feedback = ComponentSerialization.CODEC.listOf().parse(NbtOps.INSTANCE, reply.get("messages")).result().orElse(List.of());
            if (feedback.size() > 1) {
                var details = Component.empty().append(feedback.getFirst());
                for (var message : feedback.subList(1, feedback.size())) details.append("\n").append(message);
                install.setTooltip(Tooltip.create(details));
            }
        }
        boolean enabled = view.getBoolean("debug_enabled");
        boolean waiting = requestedSequence > receivedSequence;
        install.active = enabled && !waiting;
        int deviceLimit = Math.max(1, limit("node_device_limit"));
        int speedLimit = limit("debug_speed_limit");
        int energyLimit = limit("debug_energy_limit");
        count = Math.min(count, deviceLimit);
        speed = Math.min(speed, speedLimit);
        energy = Math.min(energy, energyLimit);
        super.renderForeground(graphics, mouseX, mouseY);
        center(graphics, Component.translatable("mcpl.debug.title"), 8);
        center(graphics, Component.translatable("mcpl.debug.device_count", count, deviceLimit), 29);
        center(graphics, Component.translatable("mcpl.debug.speed_count", speed, speedLimit), 50);
        center(graphics, Component.translatable("mcpl.debug.energy_count", energy, energyLimit), 71);
        Component status = !enabled ? Component.translatable("mcpl.debug.disabled")
              : waiting ? Component.translatable("mcpl.debug.installing")
              : feedback.isEmpty() ? Component.translatable("mcpl.debug.hint") : feedback.getFirst();
        var text = gui().font().split(status, WIDTH - 16);
        for (int i = 0; i < Math.min(text.size(), 3); i++) {
            var line = text.get(i);
            graphics.drawString(gui().font(), line, relativeX + (WIDTH - gui().font().width(line)) / 2, relativeY + 111 + 10 * i, TEXT, false);
        }
    }

    private void center(GuiGraphics graphics, Component label, int y) {
        var font = gui().font();
        graphics.drawString(font, label, relativeX + (WIDTH - font.width(label)) / 2, relativeY + y, TEXT, false);
    }
}
