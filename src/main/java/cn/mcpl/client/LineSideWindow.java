package cn.mcpl.client;

import cn.mcpl.game.FusionPort;
import java.util.EnumMap;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import mekanism.api.RelativeSide;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.window.GuiWindow;
import mekanism.client.gui.tooltip.TooltipUtils;
import mekanism.common.inventory.container.SelectedWindowData.WindowType;
import mekanism.common.lib.transmitter.TransmissionType;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.jetbrains.annotations.Nullable;

final class LineSideWindow extends GuiWindow {
    private static final int WIDTH = 170;
    private static final int HEIGHT = 135;
    private static final int FACE_WIDTH = 46;
    private static final int FACE_HEIGHT = 18;

    private record Face(RelativeSide side, int x, int y) {}

    private static final List<Face> FACES = List.of(new Face(RelativeSide.TOP, 62, 47),
          new Face(RelativeSide.LEFT, 14, 67), new Face(RelativeSide.FRONT, 62, 67), new Face(RelativeSide.RIGHT, 110, 67),
          new Face(RelativeSide.BACK, 14, 87), new Face(RelativeSide.BOTTOM, 62, 87));

    private final Supplier<CompoundTag> view;
    private final EnumMap<TransmissionType, MekanismButton> tabs = new EnumMap<>(TransmissionType.class);
    private TransmissionType medium;

    LineSideWindow(LineScreen screen, Supplier<CompoundTag> view, TransmissionType medium, Consumer<TransmissionType> onSelect) {
        super(screen, (screen.getXSize() - WIDTH) / 2, 8, WIDTH, HEIGHT, WindowType.UNSPECIFIED);
        this.view = view;
        interactionStrategy = InteractionStrategy.NONE;
        int x = relativeX + 10;
        for (TransmissionType type : List.of(TransmissionType.FLUID, TransmissionType.CHEMICAL, TransmissionType.ENERGY)) {
            tabs.put(type, addChild(new MekanismButton(screen, x, relativeY + 24, 48, 16,
                  Component.translatable(type.getTranslationKey()), (element, mouseX, mouseY) -> {
                      show(type);
                      onSelect.accept(type);
                      return true;
                  }, null)));
            x += 51;
        }
        show(medium);
    }

    private void show(TransmissionType type) {
        medium = type;
        tabs.forEach((key, button) -> button.active = key != type);
    }

    @Override public void renderForeground(GuiGraphics graphics, int mouseX, int mouseY) {
        super.renderForeground(graphics, mouseX, mouseY);
        centered(graphics, Component.translatable("mcpl.side.title"), WIDTH / 2, 7);
        for (Face face : FACES) {
            FusionPort port = portOn(face);
            int x = relativeX + face.x(), y = relativeY + face.y();
            graphics.fill(x, y, x + FACE_WIDTH, y + FACE_HEIGHT, 0xff969696);
            graphics.renderOutline(x, y, FACE_WIDTH, FACE_HEIGHT, 0xff606060);
            if (port != null) graphics.fill(x + 2, y + 2, x + FACE_WIDTH - 2, y + 4, color(port));
            Component label = port == null ? faceName(face) : Component.translatable("mcpl.side.badge." + port.key());
            centered(graphics, label, face.x() + FACE_WIDTH / 2, face.y() + 6);
        }
        Direction facing = Direction.byName(view.get().getString("facing"));
        if (facing != null) centered(graphics, Component.translatable("mcpl.side.facing", direction(facing)), WIDTH / 2, 110);
        centered(graphics, Component.translatable("mcpl.side.fixed"), WIDTH / 2, 122);
    }

    @Override public void updateTooltip(int mouseX, int mouseY) {
        Direction facing = Direction.byName(view.get().getString("facing"));
        if (facing != null) {
            for (Face face : FACES) {
                int x = getX() + face.x(), y = getY() + face.y();
                if (mouseX < x || mouseX >= x + FACE_WIDTH || mouseY < y || mouseY >= y + FACE_HEIGHT) continue;
                FusionPort port = portOn(face);
                setTooltip(TooltipUtils.create(List.of(faceName(face).append(" · ").append(direction(face.side().getDirection(facing))),
                      Component.translatable("mcpl.side.role." + (port == null ? "none" : port.key())))));
                return;
            }
        }
        clearTooltip();
    }

    private @Nullable FusionPort portOn(Face face) {
        FusionPort port = FusionPort.forFace(face.side());
        return port != null && port.medium() == medium ? port : null;
    }

    private static MutableComponent faceName(Face face) {
        return Component.translatable("mcpl.side.face." + face.side().getSerializedName());
    }

    private static Component direction(Direction direction) {
        return Component.translatable("mcpl.direction." + direction.getSerializedName());
    }

    private void centered(GuiGraphics graphics, Component text, int x, int y) {
        var font = gui().font();
        graphics.drawString(font, text, relativeX + x - font.width(text) / 2, relativeY + y, 0xff333333, false);
    }

    private static int color(FusionPort port) {
        return switch (port) {
            case WATER -> 0xff315c90;
            case FUEL -> 0xff80508c;
            case OXYGEN -> 0xff347b85;
            case ENERGY -> 0xff438c3d;
        };
    }
}
