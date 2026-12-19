package com.elfmcys.ysm.client.gui;

import com.cleanroommc.modularui.api.IMuiScreen;
import com.cleanroommc.modularui.api.UpOrDown;
import com.cleanroommc.modularui.api.event.InputModifiers;
import com.cleanroommc.modularui.drawable.Rectangle;
import com.cleanroommc.modularui.screen.ModularPanel;
import com.cleanroommc.modularui.screen.ModularScreen;
import com.cleanroommc.modularui.screen.UISettings;
import com.elfmcys.ysm.YesSteveModel;
import com.elfmcys.ysm.client.gui.button.AuthorButton;
import com.elfmcys.ysm.client.gui.button.Button;
import com.elfmcys.ysm.client.gui.button.UiIcon;
import com.elfmcys.ysm.client.lang.LanguageManager;
import com.elfmcys.ysm.client.texture.CustomTexture;
import com.elfmcys.ysm.client.texture.CustomTextureManager;
import com.elfmcys.ysm.client.ui.pages.PanelDocument;
import com.elfmcys.ysm.client.ui.pages.info.ModelInfoPage;
import com.elfmcys.ysm.format.schema.model.views.ModelInfoView;
import com.elfmcys.ysm.model.resource.client.ModelRenderTarget;
import com.elfmcys.ysm.model.resource.client.asset.ClientAssetBatch;
import com.elfmcys.ysm.model.resource.client.asset.ModelAssetSelector;
import com.elfmcys.ysm.model.service.ClientModelService;
import com.elfmcys.ysm.proto.mixel.manifest.info.Author;
import com.elfmcys.ysm.util.PlatformUtil;
import com.elfmcys.ysm.util.TextMeasureUtil;
import com.google.common.collect.ImmutableMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiConfirmOpenLink;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.resources.I18n;
import net.minecraft.util.ResourceLocation;
import org.apache.commons.lang3.StringUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class ModelInfoScreen extends Screen implements IMuiScreen {
    private static final ResourceLocation DEFAULT_AVATAR = new ResourceLocation(YesSteveModel.MOD_ID, "texture/default_avatar.png");
    private static final Map<String, String> LINK_TYPE_PRESET = ImmutableMap.of(
            "home", I18n.format("gui.yes_steve_model.url.home"),
            "donate", I18n.format("gui.yes_steve_model.url.donate")
    );
    private final List<CustomTexture> loadedAvatars = new ArrayList<>();
    private final Map<Integer, AuthorButton> authorButtons = new HashMap<>();
    private final List<String> linkUrls = new ArrayList<>();
    private final InfoScreen screen = new InfoScreen();

    private final PlayerModelScreen parent;
    private final ModelRenderTarget model;
    private final ModelInfoView modelInfo;
    private int startAuthorIndex = 0;
    private ClientAssetBatch pageAssets;
    private int x;
    private int y;

    public ModelInfoScreen(PlayerModelScreen parent, ModelRenderTarget model) {
        super();
        this.parent = parent;
        this.model = model;
        this.modelInfo = model.info();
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

    private final class InfoScreen extends ModularScreen {
        private ModelInfoPage page;

        InfoScreen() {
            super("ysm", new ModularPanel("omysm_info").full().background(new Rectangle().color(0xB8181C22)));
        }

        @Override
        public void onOpen() {
            if (getDocument().getElementById("info") == null) {
                page = new ModelInfoPage(getDocument(), I18n::format, ModelInfoScreen.this::dispatch);
                UfPanelHost.install(this, ModelInfoPage.template(), PanelDocument.components(), "pages/info/style.css");
            }
            page.layout(width, height);
            rebuildAuthors();
        }

        @Override
        public void onResize(int width, int height) {
            if (page != null && getDocument().getElementById("info") != null) {
                page.layout(width, height);
            }
            super.onResize(width, height);
            rebuildAuthors();
        }

        void refreshControls(boolean hasPrev, boolean hasNext, List<String> linkLabels) {
            if (page != null && getDocument().getElementById("info") != null) {
                page.refresh(hasPrev, hasNext, linkLabels);
            }
        }

        @Override
        public void drawScreen() {
            super.drawScreen();
            GlStateManager.disableLighting();
            GlStateManager.color(1, 1, 1, 1);
            var context = getContext();
            int mx = context.getAbsMouseX(), my = context.getAbsMouseY();
            UfPanelHost.drawToolIcon(this, mc, ModelInfoPage.Action.PREV.key(), UiIcon.LEFT, false, mx, my);
            UfPanelHost.drawToolIcon(this, mc, ModelInfoPage.Action.NEXT.key(), UiIcon.RIGHT, false, mx, my);
            UfPanelHost.drawToolIcon(this, mc, ModelInfoPage.Action.BACK.key(), UiIcon.BACK, true, mx, my);
            drawTips();
            for (var button : buttonList) {
                button.drawButton(mc, mx, my, context.getPartialTicks());
            }
        }

        @Override
        public void drawForeground() {
            super.drawForeground();
            int mx = getContext().getAbsMouseX(), my = getContext().getAbsMouseY();
            if (UfPanelHost.hoveredTool(this, ModelInfoPage.Action.PREV.key(), mx, my)) {
                drawHoveringText(List.of(I18n.format("gui.yes_steve_model.pre_page")), mx, my);
                return;
            }
            if (UfPanelHost.hoveredTool(this, ModelInfoPage.Action.NEXT.key(), mx, my)) {
                drawHoveringText(List.of(I18n.format("gui.yes_steve_model.next_page")), mx, my);
                return;
            }
            buttonList.stream().filter(AuthorButton.class::isInstance)
                    .forEach(r -> ((AuthorButton) r).renderToolTip(ModelInfoScreen.this, mx, my));
        }

        @Override
        public boolean onMouseScroll(UpOrDown direction, int amount, InputModifiers modifiers) {
            int mx = getContext().getAbsMouseX(), my = getContext().getAbsMouseY();
            int delta = direction.isUp() ? 1 : -1;
            for (var guiButton : buttonList) {
                if (guiButton instanceof AuthorButton authorButton && authorButton.mouseScrolled(mx, my, delta)) {
                    return true;
                }
            }
            return super.onMouseScroll(direction, amount, modifiers);
        }
    }

    private void dispatch(ModelInfoPage.Action action) {
        var metadata = this.modelInfo.getMetadata();
        List<Author> authors = metadata == null ? List.of() : metadata.authors();
        switch (action) {
            case PREV -> {
                if (startAuthorIndex > 0) {
                    startAuthorIndex = Math.max(0, startAuthorIndex - 5);
                    rebuildAuthors();
                }
            }
            case NEXT -> {
                if (startAuthorIndex + 5 < authors.size()) {
                    startAuthorIndex += 5;
                    rebuildAuthors();
                }
            }
            case LINK_0 -> {
                if (!linkUrls.isEmpty()) openUrl(linkUrls.get(0));
            }
            case LINK_1 -> {
                if (linkUrls.size() > 1) openUrl(linkUrls.get(1));
            }
            case BACK -> mc.displayGuiScreen(parent);
        }
    }

    private void rebuildAuthors() {
        closePage();
        buttonList.clear();
        linkUrls.clear();
        pageAssets = ClientModelService.instance().createAssetBatch();
        this.x = (width - 420) / 2;
        this.y = (height - 235) / 2;

        var metadata = this.modelInfo.getMetadata();
        List<Author> authors = metadata == null ? List.of() : metadata.authors();
        if (authors.size() <= startAuthorIndex) {
            startAuthorIndex = 0;
        }

        for (int i = 0; i < 5; i++) {
            int index = startAuthorIndex + i;
            if (index >= authors.size()) {
                for (; i < 5; i++) {
                    addButton(AuthorButton.empty(this.x + 25 + 75 * i, this.y + 15, this));
                }
                continue;
            }
            var author = authors.get(index);
            var button = new AuthorButton(this.x + 25 + 75 * i, this.y + 15,
                    author, model, DEFAULT_AVATAR, index, this);
            authorButtons.put(index, button);
            addButton(button);
            requestAvatar(index, button, pageAssets);
        }
        pageAssets.submit();

        var linkLabels = new ArrayList<String>(2);
        if (metadata != null) {
            for (int i = 0; i < Math.min(metadata.links().size(), 2); i++) {
                var link = metadata.links().get(i);
                var displayText = LINK_TYPE_PRESET.getOrDefault(link.key(), link.key());
                linkLabels.add(displayText);
                linkUrls.add(link.value_());
            }
        }
        screen.refreshControls(startAuthorIndex > 0, startAuthorIndex + 5 < authors.size(), linkLabels);
    }

    private void drawTips() {
        var metadata = this.modelInfo.getMetadata();
        if (metadata == null) return;
        String tips = LanguageManager.getI18n(model, "metadata.tips", metadata.tips().orElse(""));
        List<String> splitDesc = TextMeasureUtil.split(fontRenderer, tips, 270);
        int offset = 0;
        for (String desc : splitDesc) {
            this.drawString(fontRenderer, desc, this.x + 30, this.y + 154 + offset, 0xFFFFFFFF);
            offset += fontRenderer.FONT_HEIGHT;
            if (offset > fontRenderer.FONT_HEIGHT * 7) {
                break;
            }
        }
    }

    private void openUrl(@Nullable String homeUrl) {
        if (homeUrl != null && StringUtils.isNoneBlank(homeUrl)) {
            this.mc.displayGuiScreen(new GuiConfirmOpenLink((yes, _) -> {
                if (yes) {
                    PlatformUtil.openLink(homeUrl);
                }
                this.mc.displayGuiScreen(this);
            }, homeUrl, Button.ID, true));
        }
    }

    private void requestAvatar(int index, AuthorButton button, ClientAssetBatch assets) {
        var manifest = ClientModelService.instance().catalog().find(model.modelHash())
                .map(entry -> entry.displayRepresentation().view().getManifest()).orElse(null);
        var metadata = manifest == null ? null : manifest.info().metadataUnsafe();
        if (metadata == null || metadata.authors().isEmpty()
                || index >= metadata.authors().size()
                || !metadata.authors().get(index).hasAvatar()) {
            return;
        }
        assets.presentation(model.modelHash(),
                        ModelAssetSelector.PresentationAsset.AUTHOR_AVATAR, index)
                .whenComplete((source, error) -> Minecraft.getMinecraft().addScheduledTask(() -> {
                    if (pageAssets != assets || authorButtons.get(index) != button) {
                        return;
                    }
                    if (source != null) {
                        var texture = ClientModelService.instance().createTexture(source);
                        loadedAvatars.add(texture);
                        button.setAvatar(CustomTextureManager.register(texture).id());
                    } else if (!isCancellation(error)) {
                        if (error == null) {
                            YesSteveModel.LOGGER.debug("Failed to load author avatar {}: unknown error", index);
                        } else {
                            YesSteveModel.LOGGER.debug("Failed to load author avatar {}", index, unwrap(error));
                        }
                    }
                }));
    }

    @Override
    public void onGuiClosed() {
        closePage();
        super.onGuiClosed();
    }

    private void closePage() {
        var closingAssets = pageAssets;
        pageAssets = null;
        loadedAvatars.forEach(CustomTextureManager::release);
        loadedAvatars.clear();
        authorButtons.clear();
        if (closingAssets != null) {
            closingAssets.close();
        }
    }

    private static boolean isCancellation(@Nullable Throwable error) {
        return unwrap(error) instanceof CancellationException;
    }

    private static Throwable unwrap(@Nullable Throwable error) {
        while ((error instanceof CompletionException || error instanceof ExecutionException)
                && error.getCause() != null) {
            error = error.getCause();
        }
        return error;
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }
}
