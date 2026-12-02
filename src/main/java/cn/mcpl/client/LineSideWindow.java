package cn.mcpl.client;

import cn.mcpl.game.LinePort;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import mekanism.api.RelativeSide;
import mekanism.api.text.EnumColor;
import mekanism.client.SpecialColors;
import mekanism.client.gui.GuiUtils;
import mekanism.client.gui.element.GuiInsetElement;
import mekanism.client.gui.element.button.BasicColorButton;
import mekanism.client.gui.element.window.GuiWindow;
import mekanism.client.gui.tooltip.TooltipUtils;
import mekanism.client.render.MekanismRenderer;
import mekanism.common.inventory.container.SelectedWindowData.WindowType;
import mekanism.common.lib.transmitter.TransmissionType;
import mekanism.common.tile.component.config.DataType;
import mekanism.common.util.MekanismUtils;
import mekanism.common.util.MekanismUtils.ResourceType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

final class LineSideWindow extends GuiWindow {
    private static final int WIDTH = 150;
    private static final int HEIGHT = 126;

    private final Supplier<CompoundTag> view;
    private final java.util.List<LinePort> ports;
    private TransmissionType medium;
    private final boolean editable;

    LineSideWindow(LineScreen screen, Supplier<CompoundTag> view, TransmissionType medium, Consumer<TransmissionType> onSelect) {
        super(screen, (screen.getXSize() - WIDTH) / 2, 12, WIDTH, HEIGHT, WindowType.UNSPECIFIED);
        this.view = view;
        editable = screen.getMenu().definition() == cn.mcpl.game.LineDefinition.EMPTY;
        ports = List.copyOf(screen.getMenu().ports());
        var media = ports.stream().map(LinePort::medium).distinct().toList();
        this.medium = media.contains(medium) ? medium : media.getFirst();
        interactionStrategy = InteractionStrategy.NONE;
        int y = relativeY + 26;
        for (TransmissionType type : media) {
            var tab = new GuiInsetElement<>(MekanismUtils.getResource(ResourceType.GUI, type.getTransmission() + ".png"), screen,
                  type, relativeX - 26, y, 26, 18, true) {
                @Override protected void colorTab(GuiGraphics graphics) {
                    MekanismRenderer.color(graphics, switch (type) {
                        case FLUID -> SpecialColors.TAB_FLUID_CONFIG;
                        case CHEMICAL -> SpecialColors.TAB_CHEMICAL_CONFIG;
                        case ITEM -> SpecialColors.TAB_ITEM_CONFIG;
                        default -> SpecialColors.TAB_ENERGY_CONFIG;
                    });
                }

                @Override public void onClick(double mouseX, double mouseY, int button) {
                    LineSideWindow.this.medium = type;
                    onSelect.accept(type);
                }
            };
            tab.setTooltip(TooltipUtils.create(typeName(type)));
            addChild(tab);
            y += 27;
        }
        addFace(screen, RelativeSide.TOP, 64, 36);
        addFace(screen, RelativeSide.LEFT, 40, 60);
        addFace(screen, RelativeSide.FRONT, 64, 60);
        addFace(screen, RelativeSide.RIGHT, 88, 60);
        addFace(screen, RelativeSide.BACK, 40, 84);
        addFace(screen, RelativeSide.BOTTOM, 64, 84);
    }

    private void addFace(LineScreen screen, RelativeSide face, int x, int y) {
        addChild(new BasicColorButton(screen, relativeX + x, relativeY + y, 22, () -> color(portOn(face)),
              (element, mouseX, mouseY) -> false, null) {
            @Override public boolean isValidClickButton(int button) { return false; }
            @Override protected int getButtonTextureY(boolean hovered) { return super.getButtonTextureY(false); }

            @Override public void drawBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
                super.drawBackground(graphics, mouseX, mouseY, partialTick);
                var item = neighbor(face);
                if (!item.isEmpty()) GuiUtils.renderItem(graphics, item, getRelativeX() + 3, getRelativeY() + 3, 1, font(), null, true);
            }

            @Override public void updateTooltip(int mouseX, int mouseY) {
                var facing = Direction.byName(view.get().getString("facing"));
                var title = Component.translatable("mcpl.side.face." + face.getSerializedName());
                if (facing != null) title.append(" · ").append(direction(face.getDirection(facing)));
                var port = portOn(face);
                var tooltip = new ArrayList<Component>(3);
                tooltip.add(title);
                var graphNode = port == null ? null : screen.getMenu().graphDefinition().nodes().stream().filter(node ->
                      node.external() && port.key().equals(Integer.toString(node.id()))).findFirst().orElse(null);
                tooltip.add(port == null ? Component.translatable("mcpl.side.role.other_category", typeName(medium))
                      : graphNode == null ? Component.translatable("mcpl.side.role." + port.key())
                      : Component.translatable(port.input() ? "mcpl.graph.kind.INPUT" : "mcpl.graph.kind.OUTPUT").append(" · ")
                            .append(graphNode.externalPort().material().name()));
                var item = neighbor(face);
                if (!item.isEmpty()) tooltip.add(item.getHoverName());
                setTooltip(TooltipUtils.create(tooltip));
            }
        });
    }

    private ItemStack neighbor(RelativeSide face) {
        var state = view.get();
        var facing = Direction.byName(state.getString("facing"));
        var level = Minecraft.getInstance().level;
        if (facing == null || level == null || !state.contains("position")) return ItemStack.EMPTY;
        var pos = BlockPos.of(state.getLong("position")).relative(face.getDirection(facing));
        if (!level.hasChunkAt(pos)) return ItemStack.EMPTY;
        return level.getBlockState(pos).getBlock().asItem().getDefaultInstance();
    }

    @Override public void renderForeground(GuiGraphics graphics, int mouseX, int mouseY) {
        super.renderForeground(graphics, mouseX, mouseY);
        centered(graphics, Component.translatable("mcpl.side.category", typeName(medium)), 7);
        Direction facing = Direction.byName(view.get().getString("facing"));
        if (facing != null) {
            centered(graphics, Component.translatable("mcpl.side.facing", direction(facing)).append("  ·  ")
                  .append(Component.translatable(editable
                        ? "mcpl.side.edit_in_graph" : "mcpl.side.read_only")), 112);
        }
    }

    private @Nullable LinePort portOn(RelativeSide face) {
        return ports.stream().filter(port -> port.medium() == medium && port.face() == face).findFirst().orElse(null);
    }

    private static Component typeName(TransmissionType type) {
        return Component.translatable(type.getTranslationKey());
    }

    private static Component direction(Direction direction) {
        return Component.translatable("mcpl.direction." + direction.getSerializedName());
    }

    private void centered(GuiGraphics graphics, Component text, int y) {
        var font = gui().font();
        graphics.drawString(font, text, relativeX + (WIDTH - font.width(text)) / 2, relativeY + y, 0xff333333, false);
    }

    private EnumColor color(@Nullable LinePort port) {
        if (port == null) return DataType.NONE.getColor();
        if (port.medium() == TransmissionType.ENERGY) return DataType.ENERGY.getColor();
        if (port.input()) return DataType.INPUT.getColor();
        var first = ports.stream().filter(candidate -> candidate.medium() == port.medium() && !candidate.input()).findFirst();
        return first.orElseThrow() == port ? DataType.OUTPUT_1.getColor() : DataType.OUTPUT_2.getColor();
    }
}
