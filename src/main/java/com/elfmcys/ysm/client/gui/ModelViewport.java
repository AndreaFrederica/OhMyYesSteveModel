package com.elfmcys.ysm.client.gui;

import com.elfmcys.ysm.client.event.RegisterEntityRenderersEvent;
import com.elfmcys.ysm.client.ui.pages.catalog.CatalogLayout.Box;
import com.elfmcys.ysm.client.ui.pages.catalog.PreviewCamera;
import com.cleanroommc.modularui.screen.viewport.GuiContext;
import com.elfmcys.ysm.util.RenderUtil;

/** OMYSM camera and entity adapter. UF owns clipping and depth state. */
public final class ModelViewport {
    private ModelViewport() {}

    public static void draw(Box view, Runnable render) {
        GuiContext.getDefault().draw3D(view.x(), view.y(), view.w(), view.h(), render);
    }

    public static void preview(Box view, PreviewCamera camera, CustomGuiPlayerEntity entity, float partialTick, boolean ground) {
        float scale = Math.min(view.w() * .52f, view.h() * .39f) * camera.zoom();
        draw(view, () -> RenderUtil.renderTextureScreenEntity(view.x() + view.w() / 2f + camera.panX(),
                view.y() + view.h() / 2f + camera.panY() + scale * .16f,
                scale, camera.pitch(), camera.yaw(), partialTick, entity,
                RegisterEntityRenderersEvent.getPlayerRenderer(), ground));
    }
}
