package com.elfmcys.ysm.client.gui;

import com.cleanroommc.modularui.api.IMuiScreen;
import com.cleanroommc.modularui.drawable.Rectangle;
import com.cleanroommc.modularui.screen.ModularPanel;
import com.cleanroommc.modularui.screen.ModularScreen;
import com.cleanroommc.modularui.screen.UISettings;
import com.elfmcys.ysm.client.gui.button.UiIcon;
import com.elfmcys.ysm.client.ui.pages.PanelDocument;
import com.elfmcys.ysm.client.ui.pages.folder.OpenFolderPage;
import com.elfmcys.ysm.model.catalog.source.ModelCatalogSources;
import com.elfmcys.ysm.util.GuiRenderUtil;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.resources.I18n;
import org.jetbrains.annotations.NotNull;

public class OpenModelFolderScreen extends Screen implements IMuiScreen {
    private final PlayerModelScreen parent;
    private final FolderScreen screen = new FolderScreen();

    protected OpenModelFolderScreen(PlayerModelScreen screen) {
        super();
        this.parent = screen;
        this.screen.getContext().setSettings(new UISettings());
        this.screen.construct(this);
    }

    @Override
    public @NotNull ModularScreen getScreen() {
        return screen;
    }

    @Override
    public void drawWorldBackground(int tint) {
        handleDrawBackground(tint, super::drawWorldBackground);
    }

    private final class FolderScreen extends ModularScreen {
        private OpenFolderPage page;

        FolderScreen() {
            super("ysm", new ModularPanel("omysm_folder").full().background(new Rectangle().color(0xB8181C22)));
        }

        @Override
        public void onOpen() {
            if (getDocument().getElementById("folder") == null) {
                page = new OpenFolderPage(getDocument(), I18n::format, OpenModelFolderScreen.this::dispatch);
                UfPanelHost.install(this, OpenFolderPage.template(), PanelDocument.components(), "pages/folder/style.css");
            }
            page.layout(width, height);
            page.refresh();
        }

        @Override
        public void onResize(int width, int height) {
            if (page != null && getDocument().getElementById("folder") != null) {
                page.layout(width, height);
                page.refresh();
            }
            super.onResize(width, height);
        }

        @Override
        public void drawScreen() {
            super.drawScreen();
            GlStateManager.disableLighting();
            GlStateManager.color(1, 1, 1, 1);
            var card = UfPanelHost.area(this, "card");
            GuiRenderUtil.drawWordWrap(fontRenderer, I18n.format("gui.yes_steve_model.open_model_folder.tips"),
                    card.x() + 16, card.y() + 18, 0xFFFFFF, true, card.w() - 32, 0);
            int mx = getContext().getAbsMouseX(), my = getContext().getAbsMouseY();
            UfPanelHost.drawToolIcon(this, mc, OpenFolderPage.Action.OPEN.key(), UiIcon.FOLDER, true, mx, my);
            UfPanelHost.drawToolIcon(this, mc, OpenFolderPage.Action.BACK.key(), UiIcon.BACK, true, mx, my);
        }
    }

    private void dispatch(OpenFolderPage.Action action) {
        switch (action) {
            case OPEN -> OpenGlHelper.openFile(ModelCatalogSources.customPath().toFile());
            case BACK -> mc.displayGuiScreen(parent);
        }
    }
}
