package com.elfmcys.ysm.client.gui;

import com.cleanroommc.modularui.api.IMuiScreen;
import com.cleanroommc.modularui.drawable.Rectangle;
import com.cleanroommc.modularui.screen.ModularPanel;
import com.cleanroommc.modularui.screen.ModularScreen;
import com.cleanroommc.modularui.screen.UISettings;
import com.elfmcys.ysm.client.gui.button.UiIcon;
import com.elfmcys.ysm.client.ui.pages.PanelDocument;
import com.elfmcys.ysm.client.ui.pages.download.DownloadPage;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.resources.I18n;
import org.jetbrains.annotations.NotNull;

public class DownloadScreen extends Screen implements IMuiScreen {
    private final PlayerModelScreen parent;
    private final DownloadUiScreen screen = new DownloadUiScreen();

    public DownloadScreen(PlayerModelScreen parent) {
        super();
        this.parent = parent;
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

    private final class DownloadUiScreen extends ModularScreen {
        private DownloadPage page;

        DownloadUiScreen() {
            super("ysm", new ModularPanel("omysm_download").full().background(new Rectangle().color(0xB8181C22)));
        }

        @Override
        public void onOpen() {
            if (getDocument().getElementById("download") == null) {
                page = new DownloadPage(getDocument(), I18n::format, action -> {
                    if (action == DownloadPage.Action.BACK) mc.displayGuiScreen(parent);
                });
                UfPanelHost.install(this, DownloadPage.template(), PanelDocument.components(),
                        "pages/download/style.css");
            }
            page.layout(width, height);
            page.refresh("Coming Soooooooooooooooooooooooooon™");
        }

        @Override
        public void onResize(int width, int height) {
            if (page != null && getDocument().getElementById("download") != null) {
                page.layout(width, height);
                page.refresh("Coming Soooooooooooooooooooooooooon™");
            }
            super.onResize(width, height);
        }

        @Override
        public void drawScreen() {
            super.drawScreen();
            GlStateManager.disableLighting();
            GlStateManager.color(1, 1, 1, 1);
            int mx = getContext().getAbsMouseX(), my = getContext().getAbsMouseY();
            UfPanelHost.drawToolIcon(this, mc, DownloadPage.Action.BACK.key(), UiIcon.BACK, true, mx, my);
        }
    }
}
