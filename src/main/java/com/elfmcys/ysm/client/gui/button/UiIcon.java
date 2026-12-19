package com.elfmcys.ysm.client.gui.button;

import com.elfmcys.ysm.YesSteveModel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.util.ResourceLocation;

/** Regenerate the atlas with tools/draw_icons.py after changing the symbol order. */
public enum UiIcon {
    FOLDER, DOWNLOAD, SETTINGS, CLOSE, ALL, AUTH, STAR, STARRED,
    BACK, LEFT, RIGHT, IDS, DETAIL, INFO, PREVIEW, CHECK,
    STOP, RESET, GROUND, UP, DOWN;

    private static final ResourceLocation ATLAS = new ResourceLocation(YesSteveModel.MOD_ID, "texture/ui/actions.png");

    public void draw(Minecraft mc, int x, int y, int size, int rgb) {
        mc.getTextureManager().bindTexture(ATLAS);
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO);
        GlStateManager.color((rgb >> 16 & 255) / 255f, (rgb >> 8 & 255) / 255f, (rgb & 255) / 255f, 1);
        Gui.drawScaledCustomSizeModalRect(x, y, ordinal() % 8 * 32 + 4, ordinal() / 8 * 32 + 4,
                24, 24, size, size, 256, 128);
        GlStateManager.color(1, 1, 1, 1);
        GlStateManager.disableBlend();
    }
}
