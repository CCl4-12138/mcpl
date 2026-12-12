package cn.mcpl.client.screen;

import cn.mcpl.core.DeviceIdentity;
import cn.mcpl.network.DebugLoadout;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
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
    private static final int TEXT = 0xff333333;
    private final LineScreen screen;
    private final List<Label> labels = new ArrayList<>();
    private final MekanismButton install;
    private final int feedbackY;
    private int nextY = 25;
    private static DebugLoadout recent;
    private int count = 1;
    private int factoryTier;
    private boolean preferLarge;
    private int speed;
    private int energy;
    private int empoweredSpeed;
    private int empoweredEnergy;
    private int requestedSequence;
    private int receivedSequence;
    private List<Component> feedback = List.of();

    private record Label(int y, Supplier<Component> text) {}

    LineDebugWindow(LineScreen screen) {
        super(screen, (screen.getXSize() - WIDTH) / 2, (screen.getYSize() - height(screen)) / 2, WIDTH, height(screen), WindowType.UNSPECIFIED);
        this.screen = screen;
        // 更换服务器后配置和附属可能变化，恢复上次提交值时重新按当前上限裁剪。
        if (recent != null) {
            count = Math.clamp(recent.count(), 1, Math.max(1, limit("node_device_limit")));
            factoryTier = Math.min(recent.factoryTier(), limit("debug_factory_limit"));
            preferLarge = recent.preferLarge() && screen.getMenu().view().getBoolean("debug_large");
            speed = Math.min(recent.speed(), limit("debug_speed_limit"));
            energy = Math.min(recent.energy(), limit("debug_energy_limit"));
            empoweredSpeed = Math.min(recent.empoweredSpeed(), limit("debug_empowered_speed_limit"));
            empoweredEnergy = Math.min(recent.empoweredEnergy(), limit("debug_empowered_energy_limit"));
        }
        quantity("mcpl.debug.device_count", () -> count, "node_device_limit", delta -> count = Math.clamp(count + delta, 1, limit("node_device_limit")), "");
        if (limit("debug_factory_limit") > 0) {
            adjustments(() -> Component.translatable("mcpl.debug.factory_tier", LineMachinePanel.tierLabel(DeviceIdentity.standard(factoryTier))),
                  delta -> factoryTier = Math.clamp(factoryTier + Integer.signum(delta), 0, limit("debug_factory_limit")), Tooltip.create(Component.translatable("mcpl.debug.factory_hint")));
        }
        if (screen.getMenu().view().getBoolean("debug_large")) {
            var large = new MekanismButton(screen, relativeX + 20, relativeY + nextY, WIDTH - 40, 16, largeLabel(),
                  (element, mouseX, mouseY) -> {
                      preferLarge = !preferLarge;
                      element.setMessage(largeLabel());
                      return true;
                  }, null);
            large.setTooltip(Tooltip.create(Component.translatable("mcpl.debug.large_hint")));
            addChild(large);
            nextY += 21;
        }
        quantity("mcpl.debug.speed_count", () -> speed, "debug_speed_limit", delta -> speed = Math.clamp(speed + delta, 0, limit("debug_speed_limit")), "");
        quantity("mcpl.debug.energy_count", () -> energy, "debug_energy_limit", delta -> energy = Math.clamp(energy + delta, 0, limit("debug_energy_limit")), "");
        if (limit("debug_empowered_speed_limit") > 0) {
            quantity("mcpl.debug.empowered_speed_count", () -> empoweredSpeed, "debug_empowered_speed_limit",
                  delta -> empoweredSpeed = Math.clamp(empoweredSpeed + delta, 0, limit("debug_empowered_speed_limit")), "mcpl.debug.empowered_hint");
        }
        if (limit("debug_empowered_energy_limit") > 0) {
            quantity("mcpl.debug.empowered_energy_count", () -> empoweredEnergy, "debug_empowered_energy_limit",
                  delta -> empoweredEnergy = Math.clamp(empoweredEnergy + delta, 0, limit("debug_empowered_energy_limit")), "mcpl.debug.empowered_hint");
        }
        install = button((WIDTH - 96) / 2, nextY + 2, 96, Component.translatable("mcpl.debug.install"), this::install);
        feedbackY = nextY + 23;
    }

    private static int height(LineScreen screen) {
        var view = screen.getMenu().view();
        int rows = 3;
        if (view.getInt("debug_factory_limit") > 0) rows++;
        if (view.getBoolean("debug_large")) rows++;
        if (view.getInt("debug_empowered_speed_limit") > 0) rows++;
        if (view.getInt("debug_empowered_energy_limit") > 0) rows++;
        return 85 + 21 * rows;
    }

    private Component largeLabel() {
        return Component.translatable(preferLarge ? "mcpl.debug.large_on" : "mcpl.debug.large_off");
    }

    private int limit(String key) {
        return screen.getMenu().view().getInt(key);
    }

    private void quantity(String key, IntSupplier value, String limit, IntConsumer change, String hint) {
        adjustments(() -> Component.translatable(key, value.getAsInt(), limit(limit)), change,
              hint.isEmpty() ? LineScreen.adjustmentTooltip() : Tooltip.create(Component.translatable(hint)));
    }

    private void adjustments(Supplier<Component> label, IntConsumer change, Tooltip tooltip) {
        button(8, nextY, 18, Component.literal("−"), () -> change.accept(-LineScreen.adjustmentStep())).setTooltip(tooltip);
        button(WIDTH - 26, nextY, 18, Component.literal("+"), () -> change.accept(LineScreen.adjustmentStep())).setTooltip(tooltip);
        labels.add(new Label(nextY + 4, label));
        nextY += 21;
    }

    private MekanismButton button(int x, int y, int width, Component label, Runnable action) {
        var button = new MekanismButton(screen, relativeX + x, relativeY + y, width, 16, label,
              (element, mouseX, mouseY) -> { action.run(); return true; }, null);
        addChild(button);
        return button;
    }

    private void install() {
        var menu = screen.getMenu();
        if (!menu.view().getBoolean("debug_enabled") || requestedSequence > receivedSequence) return;
        recent = new DebugLoadout(count, factoryTier, preferLarge, speed, energy, empoweredSpeed, empoweredEnergy);
        var packet = menu.debugFillRequest(recent);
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
        super.renderForeground(graphics, mouseX, mouseY);
        center(graphics, Component.translatable("mcpl.debug.title"), 8);
        for (var label : labels) center(graphics, label.text().get(), label.y());
        Component status = !enabled ? Component.translatable("mcpl.debug.disabled")
              : waiting ? Component.translatable("mcpl.debug.installing")
              : feedback.isEmpty() ? Component.translatable("mcpl.debug.hint") : feedback.getFirst();
        var text = gui().font().split(status, WIDTH - 16);
        for (int i = 0; i < Math.min(text.size(), 3); i++) {
            var line = text.get(i);
            graphics.drawString(gui().font(), line, relativeX + (WIDTH - gui().font().width(line)) / 2, relativeY + feedbackY + 10 * i, TEXT, false);
        }
    }

    private void center(GuiGraphics graphics, Component label, int y) {
        var font = gui().font();
        graphics.drawString(font, label, relativeX + (WIDTH - font.width(label)) / 2, relativeY + y, TEXT, false);
    }
}
