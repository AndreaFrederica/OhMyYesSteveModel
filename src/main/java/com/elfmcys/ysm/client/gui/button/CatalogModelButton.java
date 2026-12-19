package com.elfmcys.ysm.client.gui.button;

import com.elfmcys.ysm.capability.StarModelsCapabilityProvider;
import com.elfmcys.ysm.capability.PlayerAnimatableCapabilityProvider;
import com.elfmcys.ysm.client.event.RegisterEntityRenderersEvent;
import com.elfmcys.ysm.client.gui.CustomGuiPlayerEntity;
import com.elfmcys.ysm.client.gui.Screen;
import com.elfmcys.ysm.model.resource.client.asset.ClientAssetBatch;
import com.elfmcys.ysm.model.resource.client.ModelRenderTarget;
import com.elfmcys.ysm.model.catalog.client.entry.ClientCatalogEntry;
import com.elfmcys.ysm.client.texture.TextureHolder;
import com.elfmcys.ysm.config.ClientConfig;
import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.model.domain.ModelFileIdentity;
import com.elfmcys.ysm.network.forge.ClientSessionRuntime;
import com.elfmcys.ysm.client.ui.services.ModelPanelController;
import com.elfmcys.ysm.util.ModelIdUtil;
import com.elfmcys.ysm.util.RenderUtil;
import com.elfmcys.ysm.util.TextMeasureUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.resources.I18n;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import com.elfmcys.ysm.client.gui.ModelViewport;
import com.elfmcys.ysm.client.ui.pages.catalog.CatalogLayout.Box;

import java.util.ArrayList;

/** A catalog entry that progresses from loading indicator to preview image to a full local renderTarget. */
public final class CatalogModelButton extends CatalogCardButton implements AutoCloseable {

    private final ClientCatalogEntry entry;
    private final ModelFileIdentity publication;
    private final CustomGuiPlayerEntity entity;
    private final boolean needAuth;
    private final SelectionHandler selection;
    private final RenderTargetHandler openRenderTarget;
    private final String pathName;
    private final CatalogModelCardState state;

    private boolean focused;

    public CatalogModelButton(int x, int y, int width, int height, ClientCatalogEntry entry, boolean needAuth,
                              ClientAssetBatch assets,
                              CustomGuiPlayerEntity entity, SelectionHandler selection,
                              RenderTargetHandler openRenderTarget) {
        super(x, y, width, height, name(entry), ignored -> { });
        this.entry = entry;
        publication = ClientSessionRuntime.publicationIdentity(entry.displayRepresentation().identity());
        this.entity = entity;
        this.needAuth = needAuth;
        this.selection = selection;
        this.openRenderTarget = openRenderTarget;
        this.pathName = ModelIdUtil.getFileNameFromPath(entry.displayPath());
        this.state = new CatalogModelCardState(assets, entry, entity);
    }

    public boolean publicationChanged() {
        return !publication.equals(ClientSessionRuntime.publicationIdentity(entry.displayRepresentation().identity()));
    }

    private boolean selectable() {
        return !publicationChanged() && ModelPanelController.accessible(entry.displayRepresentation().identity());
    }

    public Hash256 modelHash() {
        return entry.modelHash();
    }

    public @Nullable ModelRenderTarget renderTarget() {
        return state.renderTarget();
    }

    public void updateDemand(long hoverGeneration, boolean bakeEligible) {
        state.updateDemand(hoverGeneration, bakeEligible);
    }

    @Override
    public String getMessage() {
        return ClientConfig.SHOW_MODEL_ID_FIRST ? pathName : super.getMessage();
    }

    @Override
    public void onPress() {
        if (!needAuth && selectable()) {
            selection.select(entry.modelHash(), entry.displayPath(), entry.defaultTexture(), state.renderTarget());
        }
    }

    @Deprecated
    @Override
    public boolean mousePressed(@NotNull Minecraft mc, int mouseX, int mouseY) {
        return false;
    }

    public boolean mouseClicked(Minecraft mc, int mouseX, int mouseY, int button) {
        boolean pressed = !needAuth && super.mousePressed(mc, mouseX, mouseY)
                && selectable();

        var renderTarget = state.renderTarget();
        if (button == 1 && pressed && renderTarget != null
                && renderTarget.identity().equals(entry.displayRepresentation().identity())) {
            openRenderTarget.open(entry.modelHash(), entry.displayPath(), renderTarget);
        }

        return pressed;
    }

    @Override
    public void renderWidget(Minecraft mc, int mouseX, int mouseY, float partialTick) {
        state.updatePreviewAnimations(isMouseOver(), focused, Minecraft.getSystemTime());
        var cap = mc.player == null ? null : mc.player.getCapability(PlayerAnimatableCapabilityProvider.CAP, null);
        boolean selected = cap != null && modelHash().equals(cap.getModelHash());
        int color = selected ? 0xC03A3A3A : isMouseOver() ? 0xD0444444 : 0xB0323232;
        this.drawGradientRect(x, y, x + width, y + height, color, color);
        var renderTarget = state.renderTarget();
        if (renderTarget != null) {
            renderImage(mc, state.background());
            renderEntity(partialTick);
            renderImage(mc, state.foreground());
        } else {
            var preview = state.preview();
            if (preview != null) {
                renderImage(mc, preview);
            } else {
                renderLoading(mc);
            }
        }
        finishCard(mc, selected, needAuth);
        if (!selected && !needAuth) renderStar(mc);
    }

    public void renderTooltip(GuiScreen screen, int mouseX, int mouseY) {
        if (!isMouseOver()) {
            return;
        }
        var locale = Minecraft.getMinecraft().getLanguageManager().getCurrentLanguage().getLanguageCode();
        var input = CatalogModelTooltipFormatter.input(entry, locale, state.loadError());
        var lines = CatalogModelTooltipFormatter.format(input, GuiScreen.isShiftKeyDown(), I18n::format);
        var wrapped = new ArrayList<String>();
        for (var line : lines) {
            wrapped.addAll(TextMeasureUtil.split(screen.mc.fontRenderer,
                    line.color() + line.text(),
                    CatalogModelTooltipFormatter.MAX_WIDTH));
        }
        screen.drawHoveringText(wrapped, mouseX, mouseY);
    }

    @Override
    public void close() {
        state.close();
    }

    private void renderEntity(float partialTick) {
        ModelViewport.draw(new Box(x, y, width, cover), () -> RenderUtil.renderModelInGui(
                x + width / 2f, y + cover - 3f, cover * .38f, partialTick, entity,
                RegisterEntityRenderersEvent.getPlayerRenderer(), entry.info().getSettings().disablePreviewRotation(), true));
    }

    private void renderImage(Minecraft mc, @Nullable TextureHolder image) {
        if (image == null) {
            return;
        }
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA, GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO);
        mc.getTextureManager().bindTexture(image.id());
        drawModalRectWithCustomSizedTexture(x, y, 0, 0, width, height, width, height);
        GlStateManager.disableBlend();
    }

    private void renderLoading(Minecraft mc) {
        var phase = (int) ((Minecraft.getSystemTime() / 250L) % 4L);
        var dots = ".".repeat(phase);
        this.drawCenteredString(mc.fontRenderer, dots, x + width / 2,
                y + cover / 2, 0xFFF3EFE0);
    }

    private void renderStar(Minecraft mc) {
        var player = mc.player;
        if (player != null) {
            var stars = player.getCapability(StarModelsCapabilityProvider.STAR_MODELS_CAP, null);
            if (stars != null) {
                if (stars.containModel(entry.modelHash())) {
                    UiIcon.STARRED.draw(mc, x + width - 16, y + 2, 14, 0xFFD166);
                }
            }
        }
    }

    private static String name(ClientCatalogEntry entry) {
        return CatalogModelTooltipFormatter.displayName(entry,
                Minecraft.getMinecraft().getLanguageManager().getCurrentLanguage().getLanguageCode());
    }

    public void setFocused(boolean focused) {
        this.focused = focused;
    }

    public boolean isMouseOver(int mouseX, int mouseY) {
        return Screen.isMouseWithin(mouseX, mouseY, x, y, width, height);
    }

    @FunctionalInterface
    public interface SelectionHandler {
        void select(Hash256 hash, String path, String texture, @Nullable ModelRenderTarget renderTarget);
    }

    @FunctionalInterface
    public interface RenderTargetHandler {
        void open(Hash256 hash, String path, ModelRenderTarget renderTarget);
    }
}
