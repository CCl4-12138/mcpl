package cn.mcpl.client.graph;

import cn.mcpl.client.screen.LineScreen;
import cn.mcpl.graph.GraphDefinition.Link;
import java.util.function.Consumer;
import mekanism.client.gui.element.GuiElement;
import mekanism.client.gui.element.button.MekanismButton;
import mekanism.client.gui.element.text.GuiTextField;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

/** 管理选中连线的优先级输入、控件焦点和草稿更新。 */
final class GraphWirePriority {
    private final GraphEditorDraft draft;
    private final Consumer<Component> feedback;
    private Link selected;
    private GuiTextField field;
    private MekanismButton reset;

    GraphWirePriority(GraphEditorDraft draft, Consumer<Component> feedback) {
        this.draft = draft;
        this.feedback = feedback;
    }

    void addWidgets(LineScreen screen, Consumer<GuiElement> add) {
        // 窗口重建时继续保留正在输入的数值。
        String text = selected == null ? "" : field.getText();
        field = new GuiTextField(screen, 65, 218, 44, 15);
        field.setMaxLength(5);
        // 输入过程允许只有负号。整数格式和数值范围在写入草稿时一起校验。
        field.setInputValidator(c -> c == '-' || c >= '0' && c <= '9');
        field.setText(text);
        field.setEnterHandler(() -> {
            if (commit() && selected != null) field.setText(Integer.toString(selected.priority()));
        });
        field.setTooltip(Tooltip.create(rangeHint()));
        reset = new MekanismButton(screen, 115, 218, 72, 14, Component.translatable("mcpl.graph.priority_reset"),
              (element, mx, my) -> {
                  field.setText("0");
                  commit();
                  return true;
              }, null);
        updateVisibility();
        add.accept(field);
        add.accept(reset);
    }

    Link selected() { return selected; }

    /** 切换选中的连线。清空选中时隐藏输入框，并放弃尚未提交的内容。 */
    void select(Link link) {
        selected = link;
        if (field != null) {
            if (link != null) field.setText(Integer.toString(link.priority()));
            updateVisibility();
        }
    }

    /**
     * 校验输入并写回草稿。没有选中连线时允许调用方继续。
     * 数值无效时保留原优先级并显示范围提示，调用方可以据此中止点击或提交。
     */
    boolean commit() {
        if (selected == null) return true;
        Link updated;
        try {
            updated = selected.withPriority(Integer.parseInt(field.getText()));
        } catch (IllegalArgumentException invalid) {
            feedback.accept(rangeHint());
            return false;
        }
        if (!updated.equals(selected)) {
            draft.replace(selected, updated);
            selected = updated;
        }
        feedback.accept(Component.empty());
        return true;
    }

    private void updateVisibility() {
        boolean shown = selected != null;
        field.visible = field.active = reset.visible = reset.active = shown;
        // Mekanism 文本框单独处理点击，隐藏时也要停用内部输入框并清除焦点。
        field.setVisible(shown);
        if (!shown) field.setFocused(false);
    }

    private static Component rangeHint() {
        return Component.translatable("mcpl.graph.priority_range", Link.MIN_PRIORITY, Link.MAX_PRIORITY);
    }
}
