package cn.mcpl.client.screen;

import cn.mcpl.line.menu.LineMenu;
import java.util.function.IntPredicate;
import mekanism.client.gui.element.slot.GuiSlot;
import mekanism.client.gui.element.slot.SlotType;
import org.lwjgl.glfw.GLFW;

/** 统一控制器虚拟槽的鼠标手势，实际物品数量由服务端按当前库存决定。 */
class LineItemSlot extends GuiSlot {
    private final IntPredicate action;

    LineItemSlot(LineScreen screen, int x, int y, IntPredicate action) {
        super(SlotType.NORMAL, screen, x, y);
        this.action = action;
        setRenderHover(true);
        click((element, mx, my) -> action.test(LineScreen.slotTakeOptions()));
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        // Mek 的 GuiSlot 默认 active=false，点击由槽自身处理。沿用它的内框范围并排除隐藏槽。
        if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            return visible && x >= getX() + borderSize() && y >= getY() + borderSize()
                  && x < getRight() - borderSize() && y < getBottom() - borderSize() && action.test(LineMenu.SLOT_RIGHT);
        }
        return super.mouseClicked(x, y, button);
    }
}
