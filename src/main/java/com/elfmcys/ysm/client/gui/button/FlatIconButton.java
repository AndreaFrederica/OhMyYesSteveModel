package com.elfmcys.ysm.client.gui.button;

import net.minecraft.client.Minecraft;

import java.util.function.Consumer;

public class FlatIconButton extends FlatColorButton {
    private final UiIcon icon;

    public FlatIconButton(int x, int y, int width, int height, UiIcon icon, Consumer<Button> onPress) {
        super(x, y, width, height, "", onPress);
        this.icon = icon;
    }

    @Override
    public void renderWidget(Minecraft mc, int mouseX, int mouseY, float pPartialTick) {
        super.renderWidget(mc, mouseX, mouseY, pPartialTick);
        icon.draw(mc, x + (width - 14) / 2, y + (height - 14) / 2, 14, !enabled ? 0x888888 : isMouseOver() ? 0xFF8585 : 0xFFFFFF);
    }
}
