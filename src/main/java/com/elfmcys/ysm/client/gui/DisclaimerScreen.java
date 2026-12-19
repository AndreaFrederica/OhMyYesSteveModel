package com.elfmcys.ysm.client.gui;

import com.cleanroommc.modularui.api.IMuiScreen;
import com.cleanroommc.modularui.drawable.Rectangle;
import com.cleanroommc.modularui.screen.ModularPanel;
import com.cleanroommc.modularui.screen.ModularScreen;
import com.cleanroommc.modularui.screen.UISettings;
import com.elfmcys.ysm.client.gui.button.UiIcon;
import com.elfmcys.ysm.client.ui.pages.PanelDocument;
import com.elfmcys.ysm.client.ui.pages.disclaimer.DisclaimerPage;
import com.elfmcys.ysm.config.ClientConfig;
import com.elfmcys.ysm.config.Config;
import com.elfmcys.ysm.util.GuiRenderUtil;
import com.elfmcys.ysm.util.TextMeasureUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.resources.I18n;
import org.jetbrains.annotations.NotNull;

public class DisclaimerScreen extends Screen implements IMuiScreen {
    private final DisclaimerUiScreen screen = new DisclaimerUiScreen();
    private boolean read;

    public DisclaimerScreen() {
        super();
        this.read = !ClientConfig.DISCLAIMER_SHOW;
        screen.getContext().setSettings(new UISettings());
        screen.construct(this);
    }

    @Override
    public @NotNull ModularScreen getScreen() {
        return screen;
    }

    @Override
    public void drawWorldBackground(int tint) {
        handleDrawBackground(tint, super::drawWorldBackground);
    }

    private final class DisclaimerUiScreen extends ModularScreen {
        private DisclaimerPage page;

        DisclaimerUiScreen() {
            super("ysm", new ModularPanel("omysm_disclaimer").full().background(new Rectangle().color(0xC814181E)));
        }

        @Override
        public void onOpen() {
            if (getDocument().getElementById("disclaimer") == null) {
                page = new DisclaimerPage(getDocument(), I18n::format, DisclaimerScreen.this::dispatch);
                UfPanelHost.install(this, DisclaimerPage.template(), PanelDocument.components(),
                        "pages/disclaimer/style.css");
            }
            relayout();
        }

        @Override
        public void onResize(int width, int height) {
            relayout();
            super.onResize(width, height);
        }

        void relayout() {
            if (page == null || getDocument().getElementById("disclaimer") == null) return;
            int wrapWidth = Math.min(400, Math.max(288, width - 56));
            int textHeight = fontRenderer == null ? 90
                    : TextMeasureUtil.getListStringHeight(fontRenderer,
                            TextMeasureUtil.split(fontRenderer, I18n.format("gui.yes_steve_model.disclaimer.text"), wrapWidth), 0);
            page.layout(width, height, textHeight);
            page.refresh(read);
        }

        void refresh() {
            if (page != null && getDocument().getElementById("disclaimer") != null) {
                page.refresh(read);
            }
        }

        @Override
        public void drawScreen() {
            super.drawScreen();
            GlStateManager.disableLighting();
            GlStateManager.color(1, 1, 1, 1);
            var card = UfPanelHost.area(this, "card");
            GuiRenderUtil.drawWordWrap(fontRenderer, I18n.format("gui.yes_steve_model.disclaimer.text"),
                    card.x() + 16, card.y() + 16, 0xFFFFFFFF, true, card.w() - 32, 0);
            int mx = getContext().getAbsMouseX(), my = getContext().getAbsMouseY();
            UfPanelHost.drawToolIcon(this, mc, DisclaimerPage.Action.READ.key(),
                    read ? UiIcon.CHECK : UiIcon.INFO, true, mx, my);
            UfPanelHost.drawToolIcon(this, mc, DisclaimerPage.Action.CLOSE.key(),
                    read ? UiIcon.RIGHT : UiIcon.CLOSE, true, mx, my);
        }
    }

    private void dispatch(DisclaimerPage.Action action) {
        switch (action) {
            case READ -> {
                read = !read;
                screen.refresh();
            }
            case CLOSE -> {
                if (read) {
                    ClientConfig.DISCLAIMER_SHOW = false;
                    Config.save();
                    mc.displayGuiScreen(new PlayerModelScreen());
                } else {
                    mc.displayGuiScreen(null);
                }
            }
        }
    }

    @Override
    public void onGuiClosed() {
        Config.save();
        super.onGuiClosed();
    }

    @Override
    public void onResize(@NotNull Minecraft mc, int width, int height) {
        Config.save();
        super.onResize(mc, width, height);
    }
}
