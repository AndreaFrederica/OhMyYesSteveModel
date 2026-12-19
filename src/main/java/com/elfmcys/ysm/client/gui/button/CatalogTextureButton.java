package com.elfmcys.ysm.client.gui.button;

import com.elfmcys.ysm.client.gui.PreviewAnimationInfo;
import com.elfmcys.ysm.client.event.RegisterEntityRenderersEvent;
import com.elfmcys.ysm.client.gui.CustomGuiPlayerEntity;
import com.elfmcys.ysm.client.lang.LanguageManager;
import com.elfmcys.ysm.model.resource.client.AcquireResult;
import com.elfmcys.ysm.model.resource.client.ModelRenderTarget;
import com.elfmcys.ysm.model.service.ClientModelService;
import com.elfmcys.ysm.model.resource.client.ResourceLease;
import com.elfmcys.ysm.model.resource.client.ResourceRequest;
import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.client.gui.ModelViewport;
import com.elfmcys.ysm.client.ui.pages.catalog.CatalogLayout.Box;
import com.elfmcys.ysm.util.RenderUtil;
import net.minecraft.client.Minecraft;
import org.jetbrains.annotations.Nullable;


public final class CatalogTextureButton extends CatalogCardButton implements AutoCloseable {
    private final Hash256 modelHash;
    private final String path;
    private final String texture;
    private final CustomGuiPlayerEntity entity;
    private final SelectionHandler selection;
    private final ResourceRequest request;
    private @Nullable ResourceLease lease;
    private @Nullable ModelRenderTarget renderTarget;
    private @Nullable Throwable error;
    private boolean closed;

    private boolean selected;

    public void selected(String current) { selected = texture.equals(current); }

    public CatalogTextureButton(Box box, Hash256 modelHash, String path, String texture,
                                CustomGuiPlayerEntity entity, SelectionHandler selection) {
        super(box.x(), box.y(), box.w(), box.h(), texture, ignored -> { });
        this.modelHash = modelHash;
        this.path = path;
        this.texture = texture;
        this.entity = entity;
        this.selection = selection;
        var service = ClientModelService.instance();
        request = service.resourceRequest(modelHash, texture);
        lease = service.getOrStart(request);
    }

    @Override
    public void onPress() {
        updateLazyFailure();
        if (!closed && error == null) selection.select(modelHash, path, texture, renderTarget);
    }

    @Override
    public void renderWidget(Minecraft mc, int mouseX, int mouseY, float partialTick) {
        updateLazyFailure();
        this.drawGradientRect(x, y, x + width, y + height, 0xFF434242, 0xFF434242);
        if (renderTarget == null || error != null) {
            var text = error == null ? ".".repeat((int) ((Minecraft.getSystemTime() / 250L) % 4L)) : "!";
            this.drawCenteredString(mc.fontRenderer, text, x + width / 2,
                    y + (height - 20) / 2, error == null ? 0xFFF3EFE0 : 0xFFFF5555);
        } else {
            renderEntity(partialTick);
        }
        finishCard(mc, selected, error != null);
    }

    private void updateLazyFailure() {
        pollLease();
        if (lease != null && !lease.isCurrent(request)) {
            releaseLease();
            renderTarget = null;
            error = new IllegalStateException("The model content changed while this page was open");
            return;
        }
        if (error != null || renderTarget == null || renderTarget.playerResources() == null) {
            return;
        }
        var resources = renderTarget.playerResources();
        if (resources.animations().hasFailures()
                || resources.fpArmAnimations().hasFailures()) {
            error = new IllegalStateException("One or more preview animations failed to load");
        }
        if (error != null) {
            releaseLease();
            renderTarget = null;
        }
    }

    private void pollLease() {
        if (closed || lease == null || renderTarget != null || error != null) {
            return;
        }
        var result = lease.poll();
        if (result instanceof AcquireResult.Failed failed) {
            error = failed.failure().cause();
            releaseLease();
        } else if (result instanceof AcquireResult.Ready ready) {
            renderTarget = ready.target();
            entity.reset();
            entity.getPreviewInfo().setPreview(PreviewAnimationInfo.defaultClip(renderTarget));
            entity.updateModelAndTexture(modelHash, texture);
        }
    }

    @Override
    public void close() {
        closed = true;
        entity.reset();
        releaseLease();
        renderTarget = null;
    }

    private void releaseLease() {
        var current = lease;
        lease = null;
        if (current != null) {
            current.cancelPending();
        }
    }

    private void renderEntity(float partialTick) {
        ModelViewport.draw(new Box(x, y, width, cover), () -> RenderUtil.renderModelInGui(
                x + width / 2f, y + cover - 3f, cover * .38f, partialTick, entity,
                RegisterEntityRenderersEvent.getPlayerRenderer(), false, true));
    }

    @Override protected String getMessage() {
        return renderTarget == null ? texture : LanguageManager.getI18n(renderTarget, "files.player.texture." + texture, texture);
    }

    @FunctionalInterface
    public interface SelectionHandler {
        void select(Hash256 hash, String path, String texture, @Nullable ModelRenderTarget renderTarget);
    }
}
