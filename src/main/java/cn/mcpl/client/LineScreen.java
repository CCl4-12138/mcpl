package cn.mcpl.client;

import cn.mcpl.McplMod;
import cn.mcpl.game.LineMenu;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;

@EventBusSubscriber(modid = McplMod.MOD_ID, value = Dist.CLIENT)
public final class LineScreen extends AbstractContainerScreen<LineMenu> {
    public LineScreen(LineMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageWidth = 232;
        imageHeight = 146;
    }

    @SubscribeEvent
    public static void register(RegisterMenuScreensEvent event) {
        event.register(McplMod.LINE_MENU.get(), LineScreen::new);
    }

    @Override protected void init() {
        super.init();
        addRenderableWidget(Button.builder(Component.translatable("mcpl.control.pause"), button -> click(0))
              .bounds(leftPos + 12, topPos + 112, 100, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("mcpl.control.redstone"), button -> click(1))
              .bounds(leftPos + 120, topPos + 112, 100, 20).build());
    }

    private void click(int button) {
        if (minecraft != null && minecraft.gameMode != null) minecraft.gameMode.handleInventoryButtonClick(menu.containerId, button);
    }

    @Override protected void renderBg(GuiGraphics graphics, float delta, int x, int y) {
        graphics.fill(leftPos, topPos, leftPos + imageWidth, topPos + imageHeight, 0xff152331);
        graphics.renderOutline(leftPos, topPos, imageWidth, imageHeight, 0xff52677a);
    }

    @Override protected void renderLabels(GuiGraphics graphics, int x, int y) {
        graphics.drawString(font, title, 12, 10, 0xffe6f2ff, false);
        String[] keys = {"water", "energy", "fuel", "oxygen"};
        for (int index = 0; index < keys.length; index++) {
            graphics.drawString(font, Component.translatable("mcpl.field." + keys[index], menu.value(index)),
                  12, 32 + 15 * index, 0xffcbd9e6, false);
        }
        graphics.drawString(font, Component.translatable(menu.paused() ? "mcpl.status.paused" : "mcpl.status.enabled"),
              12, 94, 0xffbddfe8, false);
    }
}
