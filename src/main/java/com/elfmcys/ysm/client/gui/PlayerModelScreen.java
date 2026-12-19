package com.elfmcys.ysm.client.gui;

import com.elfmcys.ysm.client.gui.button.UiIcon;

import com.cleanroommc.modularui.api.IMuiScreen;
import com.cleanroommc.modularui.api.UpOrDown;
import com.cleanroommc.modularui.api.event.InputModifiers;
import com.cleanroommc.modularui.screen.ModularPanel;
import com.cleanroommc.modularui.screen.ModularScreen;
import com.cleanroommc.modularui.screen.UISettings;
import com.cleanroommc.modularui.widget.sizer.Area;
import com.cleanroommc.modularui.widgets.textfield.TextFieldWidget;
import com.elfmcys.ysm.client.ui.pages.catalog.CatalogPage;
import com.elfmcys.ysm.client.ui.pages.catalog.CatalogLayout;
import com.cleanroommc.modularui.drawable.Rectangle;
import com.elfmcys.ysm.capability.PlayerAnimatableCapabilityProvider;
import com.elfmcys.ysm.client.ClientProxy;
import com.elfmcys.ysm.client.gui.button.CatalogModelButton;
import com.elfmcys.ysm.client.gui.button.FailedCatalogModelButton;
import com.elfmcys.ysm.client.gui.button.PackButton;
import com.elfmcys.ysm.client.gui.button.StarButton;
import com.elfmcys.ysm.client.input.PlayerModelScreenKey;
import com.elfmcys.ysm.config.ClientConfig;
import com.elfmcys.ysm.config.Config;
import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.model.resource.client.ModelRenderTarget;
import com.elfmcys.ysm.model.resource.client.asset.ClientAssetBatch;
import com.elfmcys.ysm.client.ui.services.ModelPanelController;
import com.elfmcys.ysm.client.ui.store.ModelLibraryStore;
import com.elfmcys.ysm.util.GuiRenderUtil;
import com.elfmcys.ysm.util.InputCheckUtil;
import com.elfmcys.ysm.util.ModelIdUtil;
import com.elfmcys.ysm.client.lang.LanguageManager;
import com.elfmcys.ysm.model.domain.ModelFileIdentity;
import com.elfmcys.ysm.network.forge.ClientSessionRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.client.audio.PositionedSoundRecord;
import net.minecraft.client.entity.EntityPlayerSP;
import com.elfmcys.ysm.client.ui.pages.catalog.PreviewCamera;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.resources.I18n;
import net.minecraft.init.SoundEvents;
import net.minecraftforge.client.event.GuiScreenEvent;
import net.minecraftforge.common.MinecraftForge;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public class PlayerModelScreen extends Screen implements IMuiScreen {
    private final List<CustomGuiPlayerEntity> previews = new ArrayList<>();
    private CatalogLayout layout;
    private boolean detailOpen;
    private boolean layoutDirty;
    private Hash256 detailHash;
    private ModelFileIdentity detailIdentity;
    private ModelFileIdentity detailPublication;
    private List<String> textureNames = List.of();
    private final PreviewCamera camera = new PreviewCamera();
    private CustomGuiPlayerEntity detailPlayer;
    private ModelRenderTarget detailTarget;
    private String detailTexture;

    private final ModelLibraryStore browser = new ModelLibraryStore();
    private final ModelPanelController controller = new ModelPanelController(browser);
    private final List<CatalogModelButton> modelButtons = new ArrayList<>();
    private final List<FailedCatalogModelButton> failedButtons = new ArrayList<>();
    private final List<PackButton> packButtons = new ArrayList<>();
    @Nullable
    private CatalogModelButton focusedModelButton;
    private final CatalogDemandTracker demand = new CatalogDemandTracker(Minecraft.getSystemTime());
    private ClientAssetBatch pageAssets;
    private boolean pageSubmitted;
    private final LibraryScreen screen = new LibraryScreen();
    private String query = "";
    protected int x;
    protected int y;

    public PlayerModelScreen() {
        screen.getContext().setSettings(new UISettings());
        screen.construct(this);
    }

    protected PlayerTextureScreen getTextureScreen(PlayerModelScreen parent, Hash256 modelHash,
                                                    ModelRenderTarget renderTarget) {
        return new PlayerTextureScreen(parent, modelHash, renderTarget);
    }

    protected ModelInfoScreen getModelInfoScreen(PlayerModelScreen parent, ModelRenderTarget model) {
        return new ModelInfoScreen(parent, model);
    }

    protected void selectModel(Hash256 hash, String path, String texture, ModelRenderTarget renderTarget) {
        ModelPanelController.select(hash, texture);
    }

    @Override public @NotNull ModularScreen getScreen() { return screen; }

    @Override public void drawWorldBackground(int tint) { handleDrawBackground(tint, super::drawWorldBackground); }

    /** UF lays out the controls. Only the Minecraft-specific viewports use the vanilla button pass. */
    private final class LibraryScreen extends ModularScreen {
        private CatalogPage page;
        private TextFieldWidget search;

        LibraryScreen() {
            super("ysm", new ModularPanel("omysm_catalog").full()
                    .background(new Rectangle().color(0x8814181E))
                    .hoverBackground(new Rectangle().color(0x8814181E)));
        }

        @Override public void onOpen() {
            if (getDocument().getElementById("search") == null) {
                page = new CatalogPage(getDocument(), key -> I18n.format(key), PlayerModelScreen.this::dispatch);
                UfPanelHost.install(this, CatalogPage.template(), CatalogPage.components(), "pages/catalog/style.css");
            }
            page.layout(layout, detailOpen);
        }

        @Override public void onResize(int width, int height) {
            camera.reset();
            layout = CatalogLayout.fit(width, height);
            if (layout.inline()) detailOpen = false;
            browser.resizePage(layout.capacity());
            if (page != null && getDocument().getElementById("catalog") != null) page.layout(layout, detailOpen);
            super.onResize(width, height);
            search = (TextFieldWidget) widget("search");
            setQuery(query);
            controller.refresh(query, true);
            rebuildCards();
        }

        private com.cleanroommc.modularui.api.widget.IWidget widget(String id) {
            return UfPanelHost.widget(this, id);
        }

        Area area(String id) { return UfPanelHost.area(this, id); }

        void setQuery(String text) {
            search.getStringValue().setStringValue(text);
            search.setText(text);
            query = text;
        }

        @Override public void drawScreen() {
            GlStateManager.enableBlend();
            GlStateManager.tryBlendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                    GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO);
            GlStateManager.color(1, 1, 1, 1);
            super.drawScreen();
            var context = getContext();
            GlStateManager.disableLighting();
            GlStateManager.color(1, 1, 1, 1);
            drawPreview(context.getAbsMouseX(), context.getAbsMouseY(), context.getPartialTicks());
        }

        @Override public void drawForeground() {
            var context = getContext();
            drawCardTooltips(context.getAbsMouseX(), context.getAbsMouseY());
            super.drawForeground();
        }

        @Override public boolean onMousePressed(int button, InputModifiers modifiers) {
            int mx = getContext().getAbsMouseX(), my = getContext().getAbsMouseY();
            if ((layout.inline() || detailOpen) && camera.press(button, mx, my, viewport())) {
                getContext().removeFocus();
                return true;
            }
            if ((button == 0 || button == 1) && buttonList.stream().anyMatch(b ->
                    isMouseWithin(mx, my, b.x, b.y, b.width, b.height))) {
                getContext().removeFocus();
                try {
                    PlayerModelScreen.this.mouseClicked(mx, my, button);
                } catch (IOException e) { throw new java.io.UncheckedIOException(e); }
                return true;
            }
            return super.onMousePressed(button, modifiers);
        }

        @Override public boolean onMouseDrag(int button, long elapsed, InputModifiers modifiers) {
            return camera.drag(button, getContext().getAbsMouseX(), getContext().getAbsMouseY(), viewport())
                    || super.onMouseDrag(button, elapsed, modifiers);
        }

        @Override public boolean onMouseRelease(int button, InputModifiers modifiers) {
            return camera.release(button) || super.onMouseRelease(button, modifiers);
        }

        @Override public boolean onMouseScroll(UpOrDown direction, int amount, InputModifiers modifiers) {
            if ((layout.inline() || detailOpen) && viewport().contains(getContext().getAbsMouseX(), getContext().getAbsMouseY())) {
                camera.scroll(direction.modifier);
                return true;
            }
            if (!detailOpen && layout.grid().contains(getContext().getAbsMouseX(), getContext().getAbsMouseY())) {
                changePage(-direction.modifier);
                return true;
            }
            return super.onMouseScroll(direction, amount, modifiers);
        }
    }

    private void rebuildCards() {
        closePage();
        buttonList.removeIf(b -> b instanceof CatalogModelButton || b instanceof FailedCatalogModelButton
                || b instanceof PackButton || b instanceof StarButton);
        pageAssets = controller.createAssetBatch();
        if (layout.inline() || detailOpen) {
            var favorite = screen.area("favorite");
            addButton(new StarButton(favorite.x(), favorite.y()));
        }
        if (!layout.inline() && !detailOpen) releaseDetail();
        if (!detailOpen) addCatalogButtons(pageAssets);
        screen.page.refresh(browser, query, ClientConfig.SHOW_MODEL_ID_FIRST);
        maybeSubmitPage(Minecraft.getSystemTime());
    }

    private void navigate() {
        controller.refresh(query, true);
        showPage();
    }

    private void showPage() {
        demand.switchPage(Minecraft.getSystemTime());
        rebuildCards();
    }

    private void changePage(int delta) {
        int previous = browser.page();
        browser.page(previous + delta);
        if (previous != browser.page()) navigate();
    }

    private void dispatch(CatalogPage.Action action) {
        switch (action) {
            case CLOSE -> mc.displayGuiScreen(null);
            case DETAIL -> {
                if (!layout.inline()) {
                    detailOpen = !detailOpen;
                    layoutDirty = true;
                }
            }
            case ALL, AUTH, STAR, NOT_STAR -> {
                if (detailOpen) { detailOpen = false; layoutDirty = true; }
                browser.category(ModelLibraryStore.Category.valueOf(action.name()));
                if (!layoutDirty) navigate();
            }
            case BACK -> backToParent();
            case PREV -> changePage(-1);
            case NEXT -> changePage(1);
            case IDS -> {
                ClientConfig.SHOW_MODEL_ID_FIRST = !ClientConfig.SHOW_MODEL_ID_FIRST;
                Config.save();
                screen.page.refresh(browser, query, ClientConfig.SHOW_MODEL_ID_FIRST);
            }
            case FOLDER -> mc.displayGuiScreen(new OpenModelFolderScreen(this));
            case DOWNLOAD -> ClientProxy.openDownloadScreen(this);
            case SETTINGS -> mc.displayGuiScreen(new ConfigScreen(this));
            case NEXT_TEXTURE, PREVIOUS_TEXTURE -> {
                var cap = mc.player == null ? null : mc.player.getCapability(PlayerAnimatableCapabilityProvider.CAP, null);
                if (cap == null || detailHash == null || !detailHash.equals(cap.getModelHash())
                        || cap.getModelRenderTarget() != detailTarget || !ModelPanelController.accessible(detailIdentity)
                        || !detailPublication.equals(ClientSessionRuntime.publicationIdentity(detailIdentity))
                        || textureNames.size() < 2) return;
                String next = ModelPanelController.adjacentTexture(textureNames, cap.getTextureName(),
                        action == CatalogPage.Action.NEXT_TEXTURE ? 1 : -1);
                ModelPanelController.select(detailHash, next);
            }
            case INFO, PREVIEW -> {
                var cap = mc.player == null ? null : mc.player.getCapability(PlayerAnimatableCapabilityProvider.CAP, null);
                if (cap == null || cap.getModelRenderTarget() == null) return;
                var target = cap.getModelRenderTarget();
                if (!target.isPlayerTarget() || !target.modelHash().equals(cap.getModelHash())
                        || !ModelPanelController.accessible(target.identity())) return;
                if (action == CatalogPage.Action.INFO && target.info().hasMetadata()) {
                    mc.displayGuiScreen(getModelInfoScreen(this, target));
                } else if (action == CatalogPage.Action.PREVIEW && cap.getModelHash() != null) {
                    mc.displayGuiScreen(getTextureScreen(this, cap.getModelHash(), target));
                }
            }
        }
    }

    private void addCatalogButtons(ClientAssetBatch assets) {
        var player = mc == null ? null : mc.player;
        if (player == null) {
            return;
        }
        var cards = browser.cards();
        for (var slot = 0; slot < cards.size(); slot++) {
            var card = cards.get(slot);
            var area = layout.card(slot);
            int xStart = area.x(), yStart = area.y();
            if (card instanceof ModelLibraryStore.Pack folder) {
                var button = new PackButton(xStart, yStart, area.w(), area.h(), folder.labels(controller.locale()),
                        folder.descriptor(), assets, ignored -> {
                    screen.setQuery("");
                    browser.enterPack(folder.hierarchy());
                    navigate();
                });
                packButtons.add(button);
                addButton(button);
                continue;
            }
            if (card instanceof ModelLibraryStore.Model modelCard) {
                var entry = modelCard.entry();
                var needAuth = controller.locked(entry);
                while (previews.size() <= slot) previews.add(new CustomGuiPlayerEntity());
                var button = new CatalogModelButton(xStart, yStart, area.w(), area.h(), entry, needAuth,
                        assets, previews.get(slot), this::selectModel,
                        (hash, path, renderTarget) -> Minecraft.getMinecraft().displayGuiScreen(
                                getTextureScreen(this, hash, renderTarget)));
                modelButtons.add(button);
                addButton(button);
                continue;
            }
            if (card instanceof ModelLibraryStore.Failure failure) {
                var button = new FailedCatalogModelButton(
                        xStart, yStart, area.w(), area.h(), failure.entry());
                failedButtons.add(button);
                addButton(button);
            }
        }
    }

    private void drawPreview(int mouseX, int mouseY, float partialTick) {
        var nowMillis = Minecraft.getSystemTime();
        var hovered = modelButtons.stream()
                .filter(button -> button.isMouseOver(mouseX, mouseY))
                .map(CatalogModelButton::modelHash)
                .findFirst().orElse(null);
        demand.observeHover(hovered, nowMillis);
        var hoverGeneration = demand.hoverGeneration();
        modelButtons.forEach(button -> button.updateDemand(hoverGeneration,
                demand.mayBake(button.modelHash(), nowMillis)));
        drawActions(mouseX, mouseY);
        if (layout.inline() || detailOpen) {
            var area = screen.area("player");
            x = area.x();
            y = area.y();
            renderReferenceEntity(mouseX, mouseY, partialTick);
        }
        if (screen.search.getText().isEmpty() && !screen.search.isFocused()) {
            var search = screen.area("search");
            drawString(fontRenderer, I18n.format("gui.yes_steve_model.search"), search.x() + 4, search.y() + 5, 0xaaaaaa);
        }
        if (controller.loadingCount() > 0) drawString(fontRenderer, Integer.toString(controller.loadingCount()), layout.grid().x() + 4, layout.margin() + 29, 0xffffff);
    }

    private static final CatalogPage.Action[] ACTIONS = CatalogPage.Action.values();

    private void drawActions(int mx, int my) {
        for (var action : ACTIONS) {
            var icon = switch (action) {
                case STAR -> UiIcon.STARRED;
                case NOT_STAR -> UiIcon.STAR;
                case PREV, PREVIOUS_TEXTURE -> UiIcon.LEFT;
                case NEXT, NEXT_TEXTURE -> UiIcon.RIGHT;
                default -> UiIcon.valueOf(action.name());
            };
            UfPanelHost.drawToolIcon(screen, mc, action.key(), icon, screen.page.showsCaption(action), mx, my);
        }
    }

    private void drawCardTooltips(int mouseX, int mouseY) {
        for (var action : ACTIONS) {
            if (screen.page.showsCaption(action)) continue;
            if (UfPanelHost.hoveredTool(screen, action.key(), mouseX, mouseY))
                drawHoveringText(List.of(I18n.format("omysm.catalog." + action.key())), mouseX, mouseY);
        }
        modelButtons.forEach(button -> button.renderTooltip(this, mouseX, mouseY));
        failedButtons.forEach(button -> button.renderTooltip(this, mouseX, mouseY));
        buttonList.stream().filter(PackButton.class::isInstance).map(PackButton.class::cast)
                .forEach(button -> button.renderComponentTooltip(this, mouseX, mouseY));
    }

    private CatalogLayout.Box viewport() {
        var area = layout.detail();
        return new CatalogLayout.Box(area.x() + 5, area.y() + 22, area.w() - 10, area.h() - 77);
    }

    private void releaseDetail() {
        if (detailPlayer != null) detailPlayer.reset();
        detailPlayer = null;
        detailTarget = null;
        detailTexture = null;
        detailHash = null;
        detailIdentity = null;
        detailPublication = null;
        textureNames = List.of();
        camera.reset();
    }

    protected void renderReferenceEntity(int mouseX, int mouseY, float partialTick) {
        EntityPlayerSP player = Minecraft.getMinecraft().player;
        if (player == null) {
            return;
        }
        var area = screen.area("player");
        var cap = player.getCapability(PlayerAnimatableCapabilityProvider.CAP, null);
        var hash = cap == null ? null : cap.getModelHash();
        var view = viewport();
        drawString(fontRenderer, I18n.format("omysm.catalog.detail"), x + 6, y + 6, 0xBFBFBF);
        drawGradientRect(view.x(), view.y(), view.x() + view.w(), view.y() + view.h(), 0x45202020, 0x88303030);
        var target = cap == null ? null : cap.getModelRenderTarget();
        var entry = ModelPanelController.accessibleEntry(hash);
        if (target == null || entry == null || !target.isPlayerTarget()
                || !target.identity().equals(entry.displayRepresentation().identity())) {
            releaseDetail();
            return;
        }
        var publication = ClientSessionRuntime.publicationIdentity(target.identity());
        if (!target.identity().equals(detailIdentity) || !publication.equals(detailPublication)) {
            releaseDetail();
            detailHash = hash;
            detailIdentity = target.identity();
            detailPublication = publication;
            textureNames = ModelPanelController.textures(entry);
        }
        String texture = cap.getTextureName();
        if (texture == null || texture.isBlank()) texture = target.playerVariant();
        if (detailTarget != target || !Objects.equals(detailTexture, texture)) {
            if (detailPlayer == null) detailPlayer = new CustomGuiPlayerEntity();
            else detailPlayer.reset();
            detailPlayer.getPreviewInfo().setPreview(PreviewAnimationInfo.defaultClip(target));
            detailPlayer.updateModelAndTexture(hash, texture);
            detailTarget = target;
            detailTexture = texture;
        }
        ModelViewport.preview(view, camera, detailPlayer, partialTick, false);
        String name = target.getDisplayName(ModelIdUtil.getFileNameFromPath(controller.displayPath(hash)));
        int end = y + area.h();
        GuiRenderUtil.drawScrollingString(fontRenderer, name, x + 6, end - 54, x + area.w() - 6, end - 40, 0xFFF0F0F0, true);
        if (texture == null) return;
        int index = textureNames.indexOf(texture);
        String count = index < 0 ? "" : (index + 1) + " / " + textureNames.size();
        drawString(fontRenderer, I18n.format("omysm.catalog.texture_count") + "  " + count, x + 6, end - 37, 0xBFBFBF);
        String label = LanguageManager.getI18n(target, "files.player.texture." + texture, texture);
        GuiRenderUtil.drawScrollingString(fontRenderer, label, x + 26, end - 24, x + area.w() - 26, end - 5, 0xFFF0F0F0, true);
    }

    @Override
    public void updateScreen() {
        if (screen.search == null) return;
        if (layoutDirty) {
            layoutDirty = false;
            screen.onResize(width, height);
        }
        if (!query.equals(screen.search.getText())) {
            query = screen.search.getText();
            browser.resetPage();
            navigate();
        } else if (controller.refresh(query, false)
                || modelButtons.stream().anyMatch(CatalogModelButton::publicationChanged)) {
            showPage();
        }
        maybeSubmitPage(Minecraft.getSystemTime());
    }

    @Override
    public void mouseClicked(int mouseX, int mouseY, int button) throws IOException {
        boolean handled = false;
        for (var guiButton : this.buttonList) {
            if (guiButton instanceof CatalogModelButton modelButton &&
                    modelButton.mouseClicked(this.mc, mouseX, mouseY, button)) {
                if (button == RIGHT_MOUSE_BUTTON) return;
                if (button == 0) {
                    if (this.focusedModelButton != null && this.focusedModelButton != modelButton) {
                        this.focusedModelButton.setFocused(false);
                    }
                    this.focusedModelButton = modelButton;
                    modelButton.setFocused(true);
                }
                var event = new GuiScreenEvent.ActionPerformedEvent.Pre(this, guiButton, this.buttonList);
                if (MinecraftForge.EVENT_BUS.post(event)) break;
                guiButton = event.getButton();
                this.selectedButton = guiButton;
                guiButton.playPressSound(this.mc.getSoundHandler());
                this.actionPerformed(guiButton);
                if (this.equals(this.mc.currentScreen)) MinecraftForge.EVENT_BUS.post(new GuiScreenEvent.ActionPerformedEvent.Post(this, guiButton, this.buttonList));
                handled = true;
            }
        }

        var preSelected = this.selectedButton;
        this.selectedButton = null;
        super.mouseClicked(mouseX, mouseY, button);
        if (this.selectedButton != null) handled = true;
        this.selectedButton = preSelected;

        if (!handled && button == RIGHT_MOUSE_BUTTON && !browser.currentPack().isBlank()) {
            mc.getSoundHandler().playSound(PositionedSoundRecord.getMasterRecord(SoundEvents.UI_BUTTON_CLICK, 1));
            backToParent();
        }
    }

    @Override
    public void keyTyped(char typedChar, int keyCode) throws IOException {
        if (!screen.getContext().isFocused() && InputCheckUtil.matches(PlayerModelScreenKey.PLAYER_MODEL_KEY, keyCode)) {
            mc.displayGuiScreen(null);
        } else {
            super.keyTyped(typedChar, keyCode);
        }
    }

    @Override
    public void onGuiClosed() {
        releaseDetail();
        demand.close();
        closePage();
        super.onGuiClosed();
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }

    private void closeModelButtons() {
        focusedModelButton = null;
        modelButtons.forEach(CatalogModelButton::close);
        modelButtons.clear();
        failedButtons.clear();
    }

    private void closePage() {
        closeModelButtons();
        packButtons.forEach(PackButton::close);
        packButtons.clear();
        if (pageAssets != null) {
            pageAssets.close();
            pageAssets = null;
        }
        pageSubmitted = false;
    }

    private void backToParent() {
        if (!query.isEmpty()) {
            screen.setQuery("");
            browser.resetPage();
        } else browser.backToParent();
        navigate();
    }

    private void maybeSubmitPage(long nowMillis) {
        if (pageAssets == null || pageSubmitted) {
            return;
        }
        var hasRemoteMiss = pageAssets.hasRemoteRequests();
        if (!demand.maySubmitPage(hasRemoteMiss, nowMillis)) {
            return;
        }
        pageSubmitted = true;
        pageAssets.submit();
    }
}
