package com.elfmcys.ysm.client.gui.button;

import com.elfmcys.ysm.util.GuiRenderUtil;
import net.minecraft.client.Minecraft;
import java.util.function.Consumer;

/** Shared face for model, folder and unavailable catalog entries. */
abstract class CatalogCardButton extends Button {
    protected final int cover;

    CatalogCardButton(int x, int y, int width, int height, String label, Consumer<Button> click) {
        super(x, y, width, height, label, click);
        cover = height - Math.clamp(Math.round(height * .14f), 16, 20);
    }

    protected void finishCard(Minecraft mc, boolean selected, boolean dimmed) {
        int end = x + width, bottom = y + height;
        drawRect(x, y + cover, end, bottom, 0xC6000000);
        GuiRenderUtil.drawScrollingString(mc.fontRenderer, getMessage(), x + 4, y + cover, end - 4, bottom, 0xFFF0F0F0, true);
        if (dimmed) drawRect(x, y, end, bottom, 0x9F222222);
        int border = selected ? 0xFFE05252 : isMouseOver() ? 0xFFF0F0F0 : 0x55FFFFFF;
        drawRect(x, y, end, y + 1, border);
        drawRect(x, bottom - 1, end, bottom, border);
        drawRect(x, y + 1, x + 1, bottom - 1, border);
        drawRect(end - 1, y + 1, end, bottom - 1, border);
        if (selected) {
            drawRect(end - 14, y, end, y + 14, border);
            UiIcon.CHECK.draw(mc, end - 14, y, 14, 0xFFFFFF);
        }
    }
}
