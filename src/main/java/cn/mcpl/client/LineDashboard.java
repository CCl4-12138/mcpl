package cn.mcpl.client;

import cn.mcpl.game.FusionPort;
import java.util.List;
import java.util.Optional;
import mekanism.api.RelativeSide;
import mekanism.api.chemical.ChemicalStack;
import mekanism.client.gui.GuiUtils;
import mekanism.client.gui.GuiUtils.TilingDirection;
import mekanism.client.render.MekanismRenderer;
import mekanism.client.render.MekanismRenderer.FluidTextureType;
import mekanism.common.lib.transmitter.TransmissionType;
import mekanism.common.util.MekanismUtils;
import mekanism.common.util.MekanismUtils.ResourceType;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.fluids.FluidStack;

final class LineDashboard {
    static final int WIDTH = 212;
    static final int HEIGHT = 148;
    static final List<TransmissionType> MEDIA = List.of(TransmissionType.FLUID, TransmissionType.CHEMICAL, TransmissionType.ENERGY);
    private static final int TEXT = 0xff333333;
    private static final int DIM_TEXT = 0xff515151;
    private static final int TANK_Y = 46;
    private static final int TANK_WIDTH = 24;
    private static final int TANK_HEIGHT = 42;
    private static final ResourceLocation CONFIG_ICON = MekanismUtils.getResource(ResourceType.GUI, "configuration.png");

    private record Gauge(FusionPort port, int x) {}
    private record Face(RelativeSide side, int x, int y) {}

    private static final List<Gauge> GAUGES = List.of(new Gauge(FusionPort.WATER, 23),
          new Gauge(FusionPort.FUEL, 82), new Gauge(FusionPort.OXYGEN, 128));
    private static final List<Face> FACES = List.of(new Face(RelativeSide.TOP, 83, 51),
          new Face(RelativeSide.LEFT, 35, 71), new Face(RelativeSide.FRONT, 83, 71), new Face(RelativeSide.RIGHT, 131, 71),
          new Face(RelativeSide.BACK, 35, 91), new Face(RelativeSide.BOTTOM, 83, 91));

    private LineDashboard() {}

    static void frame(GuiGraphics graphics, int x, int y, int width, int height) {
        graphics.fill(x + 2, y + 2, x + width, y + height, 0xff191919);
        graphics.fill(x, y, x + width - 2, y + height - 2, 0xffbcbcbc);
        graphics.fill(x, y, x + width - 3, y + 2, 0xfff4f4f4);
        graphics.fill(x, y + 2, x + 2, y + height - 3, 0xfff4f4f4);
        graphics.fill(x + width - 3, y + 2, x + width - 2, y + height - 2, 0xff707070);
        graphics.fill(x + 2, y + height - 3, x + width - 2, y + height - 2, 0xff707070);
    }

    static void draw(GuiGraphics graphics, Font font, Component title, CompoundTag view) {
        centered(graphics, font, title, WIDTH / 2, 10, TEXT);
        recess(graphics, 10, 27, 192, 83);
        graphics.fill(63, 32, 64, 106, 0xffa0a0a0);
        graphics.fill(163, 32, 164, 106, 0xffa0a0a0);
        centered(graphics, font, Component.translatable("mcpl.dashboard.inputs"), 36, 34, TEXT);
        centered(graphics, font, Component.translatable("mcpl.dashboard.outputs"), 117, 34, TEXT);
        for (Gauge gauge : GAUGES) drawGauge(graphics, font, view, gauge);

        recess(graphics, 177, 46, 13, 42);
        int chargeHeight = scaled(FusionPort.ENERGY, view, 38);
        if (chargeHeight > 0) graphics.fillGradient(179, 86 - chargeHeight, 188, 86, 0xff94ec8b, 0xff38863e);
        centered(graphics, font, Component.translatable("mcpl.dashboard.energy"), 183, 90, TEXT);
        drawAmount(graphics, font, FusionPort.ENERGY, view, 183);

        boolean enabled = view.getBoolean("enabled");
        String result = view.getString("result");
        String status = view.getBoolean("frozen") ? "mcpl.error.frozen"
              : !result.isEmpty() && !result.equals("mcpl.ok.queued") ? result
              : FusionPort.WATER.capacity(view) == 0 ? "mcpl.reason.idle"
              : enabled ? "mcpl.status.enabled" : view.getBoolean("paused") ? "mcpl.status.paused" : "mcpl.dashboard.redstone_wait";
        graphics.fill(11, 115, 15, 119, enabled ? 0xff3e852f : 0xffa86d25);
        String statusText = font.plainSubstrByWidth(Component.translatable(status).getString(), 181);
        graphics.drawString(font, statusText, 19, 113, TEXT, false);
    }

    private static void drawGauge(GuiGraphics graphics, Font font, CompoundTag view, Gauge gauge) {
        FusionPort port = gauge.port();
        int x = gauge.x();
        recess(graphics, x, TANK_Y, TANK_WIDTH, TANK_HEIGHT);
        graphics.renderOutline(x + 1, TANK_Y + 1, TANK_WIDTH - 2, TANK_HEIGHT - 2, color(port));
        int filled = scaled(port, view, TANK_HEIGHT - 4);
        if (filled > 0) {
            TextureAtlasSprite sprite;
            if (port.fluid() != null) {
                var stack = new FluidStack(port.fluid(), 1);
                sprite = MekanismRenderer.getFluidTexture(stack, FluidTextureType.STILL);
                MekanismRenderer.color(graphics, stack);
            } else {
                var stack = new ChemicalStack(port.chemical(), 1);
                sprite = MekanismRenderer.getChemicalTexture(stack);
                MekanismRenderer.color(graphics, stack);
            }
            GuiUtils.drawTiledSprite(graphics, x + 2, TANK_Y + TANK_HEIGHT - 2, 0,
                  TANK_WIDTH - 4, filled, sprite, 16, 16, 0, TilingDirection.UP_RIGHT);
            MekanismRenderer.resetColor(graphics);
        }
        for (int tick = 1; tick < 5; tick++) {
            int y = TANK_Y + 2 + tick * (TANK_HEIGHT - 4) / 5;
            graphics.fill(x + 2, y, x + (tick == 3 ? 12 : 8), y + 1, 0xb6222222);
        }
        int center = x + TANK_WIDTH / 2;
        centered(graphics, font, name(port), center, 90, TEXT);
        drawAmount(graphics, font, port, view, center);
    }

    private static void drawAmount(GuiGraphics graphics, Font font, FusionPort port, CompoundTag view, int center) {
        String amount = LineGraph.compact(port.amount(view)).replace(".0k", "k").replace(".0M", "M");
        String unit = port == FusionPort.ENERGY ? " J" : " mB";
        centered(graphics, font, Component.literal(amount + unit), center, 100, TEXT);
    }

    static void drawSides(GuiGraphics graphics, Font font, CompoundTag view, TransmissionType medium) {
        centered(graphics, font, Component.translatable("mcpl.side.title"), WIDTH / 2, 10, TEXT);
        Direction facing = Direction.byName(view.getString("facing"));
        for (Face face : FACES) {
            FusionPort port = portFor(face, medium);
            recess(graphics, face.x(), face.y(), 46, 18);
            if (port != null) graphics.fill(face.x() + 2, face.y() + 2, face.x() + 44, face.y() + 4, color(port));
            Component label = Component.translatable("mcpl.side.face." + face.side().getSerializedName());
            if (port != null) label = Component.translatable("mcpl.side.badge." + port.key());
            centered(graphics, font, label, face.x() + 23, face.y() + 6, port == null ? DIM_TEXT : TEXT);
        }
        if (facing != null) centered(graphics, font, Component.translatable("mcpl.side.facing", direction(facing)), WIDTH / 2, 116, TEXT);
        centered(graphics, font, Component.translatable("mcpl.side.fixed"), WIDTH / 2, 131, DIM_TEXT);
    }

    static void tooltip(GuiGraphics graphics, Font font, CompoundTag view, int x, int y, int localX, int localY) {
        for (Gauge gauge : GAUGES) {
            if (!inside(localX, localY, gauge.x() - 4, TANK_Y, TANK_WIDTH + 8, 57)) continue;
            FusionPort port = gauge.port();
            graphics.renderTooltip(font, List.of(name(port), Component.translatable(port.input() ? "mcpl.dashboard.inputs" : "mcpl.dashboard.outputs"),
                  Component.translatable("mcpl.gauge.amount", port.amount(view), port.capacity(view))), Optional.empty(), x, y);
            return;
        }
        if (inside(localX, localY, 166, 46, 34, 63)) {
            graphics.renderTooltip(font, Component.translatable("mcpl.field.charge", FusionPort.ENERGY.amount(view), FusionPort.ENERGY.capacity(view)), x, y);
        }
    }

    static void sideTooltip(GuiGraphics graphics, Font font, CompoundTag view, TransmissionType medium, int x, int y, int localX, int localY) {
        Direction facing = Direction.byName(view.getString("facing"));
        if (facing == null) return;
        for (Face face : FACES) {
            if (!inside(localX, localY, face.x(), face.y(), 46, 18)) continue;
            FusionPort port = portFor(face, medium);
            Component title = Component.translatable("mcpl.side.face." + face.side().getSerializedName())
                  .append(" · ").append(direction(face.side().getDirection(facing)));
            graphics.renderTooltip(font, List.of(title, Component.translatable("mcpl.side.role." + (port == null ? "none" : port.key()))),
                  Optional.empty(), x, y);
            return;
        }
    }

    private static FusionPort portFor(Face face, TransmissionType medium) {
        FusionPort port = FusionPort.forFace(face.side());
        return port != null && port.medium() == medium ? port : null;
    }

    private static Component direction(Direction direction) {
        return Component.translatable("mcpl.direction." + direction.getSerializedName());
    }

    private static Component name(FusionPort port) { return Component.translatable("mcpl.gauge." + port.key()); }

    private static int scaled(FusionPort port, CompoundTag view, int height) {
        long amount = port.amount(view), capacity = port.capacity(view);
        return amount <= 0 || capacity <= 0 ? 0 : Math.max(1, (int) Math.round(Math.min(1, (double) amount / capacity) * height));
    }

    private static boolean inside(int mouseX, int mouseY, int x, int y, int width, int height) {
        return mouseX >= x && mouseY >= y && mouseX < x + width && mouseY < y + height;
    }

    private static int color(FusionPort port) {
        return switch (port) {
            case WATER -> 0xff315c90;
            case FUEL -> 0xff80508c;
            case OXYGEN -> 0xff347b85;
            case ENERGY -> 0xff438c3d;
        };
    }

    private static void recess(GuiGraphics graphics, int x, int y, int width, int height) {
        graphics.fill(x, y, x + width, y + height, 0xff969696);
        graphics.fill(x, y, x + width - 1, y + 1, 0xff575757);
        graphics.fill(x, y, x + 1, y + height - 1, 0xff575757);
        graphics.fill(x + 1, y + height - 1, x + width, y + height, 0xffe3e3e3);
        graphics.fill(x + width - 1, y + 1, x + width, y + height, 0xffe3e3e3);
    }

    private static void centered(GuiGraphics graphics, Font font, Component text, int x, int y, int color) {
        graphics.drawString(font, text, x - font.width(text) / 2, y, color, false);
    }

    enum TabIcon { FLOW, SIDES, RECOVERY }

    static final class Tab extends Button {
        private final TabIcon icon;

        Tab(int x, int y, Component label, TabIcon icon, Runnable action) {
            super(x, y, 23, 22, label, ignored -> action.run(), DEFAULT_NARRATION);
            this.icon = icon;
            setTooltip(Tooltip.create(label));
        }

        @Override protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            frame(graphics, getX(), getY(), getWidth(), getHeight());
            int x = getX() + 3, y = getY() + 3;
            graphics.fill(x, y, x + 16, y + 16, isHoveredOrFocused() ? 0xffdfdfdf : 0xff9b9b9b);
            if (icon == TabIcon.SIDES) {
                graphics.blit(CONFIG_ICON, x - 1, y - 1, 0, 0, 18, 18, 18, 18);
            } else if (icon == TabIcon.RECOVERY) {
                graphics.renderItem(new ItemStack(Items.CHEST), x, y);
            } else {
                graphics.fill(x + 4, y + 4, x + 12, y + 6, TEXT);
                graphics.fill(x + 10, y + 6, x + 12, y + 12, TEXT);
                graphics.fill(x + 2, y + 2, x + 7, y + 7, 0xff357b7e);
                graphics.fill(x + 9, y + 10, x + 14, y + 15, 0xff357b7e);
            }
        }
    }
}
