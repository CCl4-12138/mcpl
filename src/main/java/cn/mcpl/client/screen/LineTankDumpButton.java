package cn.mcpl.client.screen;

import cn.mcpl.client.graph.GraphPanel;
import cn.mcpl.graph.GraphDefinition;
import cn.mcpl.graph.GraphDefinition.Machine;
import cn.mcpl.graph.GraphDefinition.Node;
import cn.mcpl.graph.GraphDefinition.Port;
import cn.mcpl.line.menu.LineMenu;
import mekanism.client.gui.element.GuiTexturedElement;
import mekanism.client.gui.element.window.GuiConfirmationDialog;
import mekanism.common.util.MekanismUtils;
import mekanism.common.util.MekanismUtils.ResourceType;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

/** 单次排空按钮，主界面使用紧凑图标，节点页保留文字贴图和同一套确认流程。 */
final class LineTankDumpButton extends GuiTexturedElement {
    private final LineScreen screen;
    private final Node node;
    private final Port port;
    private final GraphDefinition graph;

    LineTankDumpButton(LineScreen screen, Node node, Port port, int x, int y) {
        this(screen, node, port, x, y, false);
    }

    LineTankDumpButton(LineScreen screen, Node node, Port port, int x, int y, boolean compact) {
        super(MekanismUtils.getResource(ResourceType.GUI, compact ? "gas_mode_dump.png" : "dump.png"),
              screen, x, y, compact ? 10 : 21, 10);
        this.screen = screen;
        this.node = node;
        this.port = port;
        graph = screen.getMenu().graphDefinition();
        clickSound = BUTTON_CLICK_SOUND;
    }

    private long amount() {
        return screen.graphCount(node, port.id());
    }

    private String unavailableReason() {
        var menu = screen.getMenu();
        return menu.graphDefinition() != graph ? "mcpl.error.selection"
              : unavailableReason(screen, port, amount(), menu.view().getLong("graph_revision"));
    }

    @Override public void drawBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTicks) {
        super.drawBackground(graphics, mouseX, mouseY, partialTicks);
        active = unavailableReason() == null;
        if (!active) graphics.setColor(0.55f, 0.55f, 0.55f, 1);
        graphics.blit(getResource(), relativeX, relativeY, 0, 0, width, height, width, height);
        if (!active) graphics.setColor(1, 1, 1, 1);
    }

    @Override public void updateTooltip(int mouseX, int mouseY) {
        String reason = unavailableReason();
        setTooltip(Tooltip.create(reason == null
              ? Component.translatable("mcpl.buffer.dump_label", GraphPanel.materialLabel(screen.getMenu(), node, port))
              : Component.translatable(reason)));
    }

    @Override public void onClick(double mouseX, double mouseY, int button) {
        var menu = screen.getMenu();
        if (screen.getWindows().isEmpty() && menu.graphDefinition() == graph) {
            confirm(screen, node, port, 0, amount(), menu.view().getLong("graph_revision"));
        }
    }

    static String unavailableReason(LineScreen screen, Port port, long amount, long revision) {
        var view = screen.getMenu().view();
        if (view.getLong("session") == 0 || view.getLong("graph_revision") != revision) return "mcpl.error.selection";
        if (view.getBoolean("frozen")) return "mcpl.error.frozen";
        if (amount <= 0) return "mcpl.error.empty";
        if (!port.material().canDump()) return "mcpl.error.protected_material";
        return view.getBoolean("paused") ? null : "mcpl.error.pause_required";
    }

    static void confirm(LineScreen screen, Node node, Port port, int towerId, long amount, long revision) {
        if (unavailableReason(screen, port, amount, revision) != null) return;
        String title = node.machine() == Machine.EVAPORATING && !port.input() && towerId == 0
              ? "mcpl.buffer.dump_tower_outputs_confirm" : "mcpl.buffer.dump_confirm";
        GuiConfirmationDialog.show(screen, Component.translatable(title, GraphPanel.materialLabel(screen.getMenu(), node, port), amount),
              () -> {
                  if (screen.getMenu().view().getLong("graph_revision") == revision) {
                      screen.send(LineMenu.GRAPH_DUMP, node.portSelection(port), towerId, amount);
                  }
              }, GuiConfirmationDialog.DialogType.DANGER);
    }
}
