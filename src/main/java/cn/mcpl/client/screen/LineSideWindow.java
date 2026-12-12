package cn.mcpl.client.screen;

import cn.mcpl.client.graph.GraphPanel;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDefinition.Kind;
import cn.mcpl.graph.GraphDefinition.Node;
import cn.mcpl.graph.LinePort;
import cn.mcpl.line.menu.LineMenu;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntPredicate;
import java.util.function.Supplier;
import mekanism.api.RelativeSide;
import mekanism.api.text.EnumColor;
import mekanism.client.SpecialColors;
import mekanism.client.gui.GuiUtils;
import mekanism.client.gui.element.GuiInsetElement;
import mekanism.client.gui.element.button.BasicColorButton;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.button.MekanismImageButton;
import mekanism.client.gui.element.window.GuiWindow;
import mekanism.client.gui.tooltip.TooltipUtils;
import mekanism.client.render.MekanismRenderer;
import mekanism.common.MekanismLang;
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
import org.lwjgl.glfw.GLFW;

public final class LineSideWindow extends GuiWindow {
    private static final int WIDTH = 150;
    private static final int HEIGHT = 126;

    private final Supplier<CompoundTag> view;
    private final List<LinePort> ports;
    private TransmissionType medium;
    private final @Nullable Selection selection;
    private final @Nullable Set<RelativeSide> powerFaces;
    private @Nullable MekanismButton ejectButton;

    private record Selection(Node node, Set<RelativeSide> energyFaces, IntPredicate automaticPort, IntPredicate inferredPort,
                             Function<RelativeSide, List<Node>> bindings, Consumer<RelativeSide> apply) {
        boolean isCurrent(RelativeSide face) { return node.face().equals(face.getSerializedName()); }
        boolean hasEnergy(RelativeSide face) { return energyFaces.contains(face); }
        boolean compatible(Node binding) {
            return GraphDefinition.canShareFace(node, inferredPort.test(node.id()), binding, inferredPort.test(binding.id()));
        }
    }

    LineSideWindow(LineScreen screen, TransmissionType medium, Consumer<TransmissionType> onSelect) {
        this(screen, screen.getMenu()::view, null, null);
        var media = List.of(TransmissionType.ITEM, TransmissionType.FLUID, TransmissionType.CHEMICAL, TransmissionType.ENERGY)
              .stream().filter(type -> ports.stream().anyMatch(port -> port.medium() == type)).toList();
        this.medium = media.contains(medium) ? medium : media.getFirst();
        int y = relativeY + 6;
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
            y += 28;
        }
        ejectButton = addChild(new MekanismImageButton(screen, relativeX + WIDTH - 20, relativeY + 6, 14, getButtonLocation("auto_eject"),
              (element, x, mouseY) -> {
                  screen.send(LineMenu.TOGGLE_EJECT, 0, 0, LineSideWindow.this.medium.ordinal());
                  return true;
              }) {
            @Override public boolean isValidClickButton(int button) {
                return button == GLFW.GLFW_MOUSE_BUTTON_LEFT;
            }
        }).setTooltip(MekanismLang.AUTO_EJECT);
    }

    public LineSideWindow(LineScreen screen, Node node, Set<RelativeSide> energyFaces, IntPredicate automaticPort, IntPredicate inferredPort,
          Function<RelativeSide, List<Node>> bindings, Consumer<RelativeSide> onSelect) {
        this(screen, screen.getMenu()::view, new Selection(node, energyFaces, automaticPort, inferredPort, bindings, onSelect), null);
    }

    public LineSideWindow(LineScreen screen, Set<RelativeSide> powerFaces) {
        this(screen, screen.getMenu()::view, null, powerFaces);
        addChild(new MekanismButton(screen, relativeX + 101, relativeY + 108, 41, 14,
              Component.translatable("mcpl.side.power_all"), (element, x, y) -> {
                  powerFaces.addAll(List.of(RelativeSide.values()));
                  return true;
              }, null));
    }

    private LineSideWindow(LineScreen screen, Supplier<CompoundTag> view, @Nullable Selection selection, @Nullable Set<RelativeSide> powerFaces) {
        super(screen, (screen.getXSize() - WIDTH) / 2, 12, WIDTH, HEIGHT, WindowType.UNSPECIFIED);
        this.view = view;
        this.selection = selection;
        this.powerFaces = powerFaces;
        ports = List.copyOf(screen.getMenu().ports());
        interactionStrategy = InteractionStrategy.NONE;
        addFace(screen, RelativeSide.TOP, 64, 36);
        addFace(screen, RelativeSide.LEFT, 40, 60);
        addFace(screen, RelativeSide.FRONT, 64, 60);
        addFace(screen, RelativeSide.RIGHT, 88, 60);
        addFace(screen, RelativeSide.BACK, 40, 84);
        addFace(screen, RelativeSide.BOTTOM, 64, 84);
    }

    private void addFace(LineScreen screen, RelativeSide face, int x, int y) {
        addChild(new BasicColorButton(screen, relativeX + x, relativeY + y, 22, () -> faceColor(face),
              (element, mouseX, mouseY) -> selectFace(face), null) {
            @Override public boolean isValidClickButton(int button) { return canSelect(face) && super.isValidClickButton(button); }
            @Override protected int getButtonTextureY(boolean hovered) { return super.getButtonTextureY(canSelect(face) && hovered); }

            @Override public void drawBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
                super.drawBackground(graphics, mouseX, mouseY, partialTick);
                var item = neighbor(face);
                int left = getRelativeX(), top = getRelativeY();
                int count = bindingCount(face);
                if (selection != null && selection.isCurrent(face) || powerFaces != null && powerFaces.contains(face)) {
                    graphics.renderOutline(left - 1, top - 1, 24, 24, 0xfffce083);
                } else if (count > 0 && selection == null && powerFaces == null) {
                    graphics.renderOutline(left, top, 22, 22, 0xff323232);
                }
                if (!item.isEmpty()) {
                    if (selection == null && powerFaces == null && count == 0) GuiUtils.renderItem(graphics, item, left + 3, top + 3, 1, font(), null, true);
                    else GuiUtils.renderItem(graphics, item, left + 4, top + 2, 0.625F, font(), null, false);
                }
                if (count > 0) {
                    graphics.fill(left + 13, top + 2, left + 21, top + 11, 0xff3c3528);
                    graphics.drawString(font(), Integer.toString(count), left + 14, top + 2, 0xffffcd61, false);
                }
                if (selection != null || powerFaces != null) {
                    String label = faceName(face).getString();
                    float scale = Math.min(0.8F, 18F / Math.max(1, font().width(label)));
                    var pose = graphics.pose();
                    pose.pushPose();
                    pose.translate(left + 11, top + (item.isEmpty() && count == 0 ? 8 : 14), 0);
                    pose.scale(scale, scale, 1);
                    graphics.drawString(font(), label, -font().width(label) / 2, 0, 0xffffffff, true);
                    pose.popPose();
                    if (selection != null && selection.isCurrent(face)) graphics.renderOutline(left + 1, top + 1, 20, 20, 0xffffcd61);
                }
            }

            @Override public void updateTooltip(int mouseX, int mouseY) {
                var facing = Direction.byName(view.get().getString("facing"));
                var title = faceName(face);
                if (facing != null) title.append(" · ").append(direction(face.getDirection(facing)));
                var tooltip = new ArrayList<Component>(3);
                tooltip.add(title);
                appendFaceDetails(tooltip, screen, face);
                var item = neighbor(face);
                if (!item.isEmpty()) tooltip.add(item.getHoverName());
                setTooltip(TooltipUtils.create(tooltip));
            }
        });
    }

    private boolean canSelect(RelativeSide face) {
        if (powerFaces != null) return powerFaces.size() > 1 || !powerFaces.contains(face);
        return selection != null && selection.bindings().apply(face).stream().allMatch(selection::compatible);
    }

    private boolean selectFace(RelativeSide face) {
        if (!canSelect(face)) return false;
        if (powerFaces != null) {
            if (!powerFaces.remove(face)) powerFaces.add(face);
            return true;
        }
        if (selection == null) return false;
        selection.apply().accept(face);
        close();
        return true;
    }

    private int bindingCount(RelativeSide face) {
        if (powerFaces != null) return 0;
        if (selection != null) {
            return selection.bindings().apply(face).size() + (selection.isCurrent(face) ? 1 : 0);
        }
        if (medium == TransmissionType.ENERGY) return 0;
        return (int) portsOn(face).stream().filter(port -> port.medium() == medium).count();
    }

    private void appendFaceDetails(List<Component> tooltip, LineScreen screen, RelativeSide face) {
        if (powerFaces != null) {
            tooltip.add(Component.translatable(!canSelect(face) ? "mcpl.side.power_required"
                  : powerFaces.contains(face) ? "mcpl.side.power_disable" : "mcpl.side.power_enable"));
            return;
        }
        if (selection != null) {
            if (selection.isCurrent(face)) tooltip.add(Component.translatable("mcpl.side.current"));
            else if (canSelect(face)) tooltip.add(Component.translatable(bindingCount(face) == 0 ? "mcpl.side.available" : "mcpl.side.share"));
            for (var binding : selection.bindings().apply(face)) {
                String key = selection.compatible(binding) ? "mcpl.side.binding" : "mcpl.side.conflict";
                tooltip.add(Component.translatable(key, binding.id(), nodeLabel(binding, selection.automaticPort().test(binding.id()))));
            }
            if (selection.hasEnergy(face)) tooltip.add(Component.translatable("mcpl.side.role.energy"));
            return;
        }
        var bindings = portsOn(face);
        if (bindings.stream().noneMatch(port -> port.medium() == medium)) {
            tooltip.add(Component.translatable("mcpl.side.role.other_category", typeName(medium)));
        }
        for (var port : bindings) {
            var graphNode = screen.getMenu().graphDefinition().nodes().stream().filter(node ->
                  node.external() && port.key().equals(Integer.toString(node.id()))).findFirst().orElse(null);
            if (port.medium() == TransmissionType.ENERGY) {
                tooltip.add(Component.translatable("mcpl.side.role.energy"));
            } else if (graphNode != null) {
                Component label = nodeLabel(graphNode, screen.getMenu().graphDefinition().automaticPort(graphNode.id())
                      || GraphPanel.materialPending(screen.getMenu(), graphNode, graphNode.externalPort()));
                tooltip.add(Component.translatable("mcpl.side.binding", graphNode.id(), label));
            }
        }
    }

    private static Component nodeLabel(Node node, boolean automaticPort) {
        if (automaticPort || node.ports().isEmpty()) {
            var medium = node.externalMedium();
            if (medium == cn.mcpl.graph.GraphMaterial.Medium.ITEM) {
                return Component.translatable(node.kind() == Kind.INPUT ? "mcpl.graph.auto_item_inlet" : "mcpl.graph.auto_item_outlet");
            }
            return Component.translatable(node.kind() == Kind.INPUT ? "mcpl.graph.auto_inlet" : "mcpl.graph.auto_outlet", medium.nameLabel());
        }
        return GraphPanel.externalTitle(node.kind(), node.externalMedium()).append(" · ").append(node.externalPort().material().name());
    }

    private static net.minecraft.network.chat.MutableComponent faceName(RelativeSide face) {
        return Component.translatable("mcpl.side.face." + face.getSerializedName());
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
        if (powerFaces != null) {
            centered(graphics, Component.translatable("mcpl.graph.energy_face"), 7);
            centered(graphics, Component.translatable("mcpl.graph.energy_selected", powerFaces.size(), RelativeSide.values().length), 21);
            graphics.drawString(gui().font(), Component.translatable("mcpl.side.power_draft"), relativeX + 8, relativeY + 111, 0xff333333, false);
            return;
        }
        if (selection != null) {
            centered(graphics, Component.translatable("mcpl.side.choose"), 7);
            centered(graphics, nodeLabel(selection.node(), selection.automaticPort().test(selection.node().id())), 21);
            centered(graphics, Component.translatable("mcpl.side.draft"), 112);
            return;
        }
        centered(graphics, Component.translatable("mcpl.side.category", typeName(medium)), 7);
        if (ejectButton != null) {
            ejectButton.active = ports.stream().anyMatch(port -> port.medium() == medium && !port.input());
            boolean enabled = view.get().getCompound("auto_eject").getBoolean(medium.getTransmission());
            centered(graphics, Component.translatable(!ejectButton.active ? "mcpl.side.eject_unavailable"
                  : enabled ? "mcpl.side.eject_on" : "mcpl.side.eject_off"), 22);
        }
        Direction facing = Direction.byName(view.get().getString("facing"));
        if (facing != null) {
            centered(graphics, Component.translatable("mcpl.side.facing", direction(facing)).append("  ·  ")
                  .append(Component.translatable("mcpl.side.edit_in_graph")), 112);
        }
    }

    private List<LinePort> portsOn(RelativeSide face) {
        return ports.stream().filter(port -> port.face() == face).toList();
    }

    private static Component typeName(TransmissionType type) {
        return Component.translatable(type.getTranslationKey());
    }

    private static Component direction(Direction direction) {
        return Component.translatable("mcpl.direction." + direction.getSerializedName());
    }

    private void centered(GuiGraphics graphics, Component text, int y) {
        var font = gui().font();
        String label = font.plainSubstrByWidth(text.getString(), WIDTH - 14);
        graphics.drawString(font, label, relativeX + (WIDTH - font.width(label)) / 2, relativeY + y, 0xff333333, false);
    }

    private EnumColor faceColor(RelativeSide face) {
        if (powerFaces != null) return (powerFaces.contains(face) ? DataType.ENERGY : DataType.NONE).getColor();
        if (selection == null) return bindingColor(face);
        if (!canSelect(face)) return EnumColor.DARK_GRAY;
        if (!selection.isCurrent(face)) return EnumColor.GRAY;
        return (selection.node().kind() == Kind.INPUT ? DataType.INPUT : DataType.OUTPUT_1).getColor();
    }

    private EnumColor bindingColor(RelativeSide face) {
        var bindings = portsOn(face).stream().filter(port -> port.medium() == medium).toList();
        if (bindings.isEmpty()) return DataType.NONE.getColor();
        if (medium == TransmissionType.ENERGY) return DataType.ENERGY.getColor();
        boolean input = bindings.stream().anyMatch(LinePort::input);
        boolean output = bindings.stream().anyMatch(port -> !port.input());
        if (input && output) return DataType.INPUT_OUTPUT.getColor();
        if (input) return DataType.INPUT.getColor();
        var first = ports.stream().filter(port -> port.medium() == medium && !port.input()).findFirst().orElseThrow();
        return first.face() == face ? DataType.OUTPUT_1.getColor() : DataType.OUTPUT_2.getColor();
    }
}
