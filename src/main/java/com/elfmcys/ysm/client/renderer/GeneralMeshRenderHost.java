package com.elfmcys.ysm.client.renderer;

import cc.sirrus.ysmlib.scene.*;
import cc.sirrus.ysmlib.scene.mmd.PmmDocument;
import com.elfmcys.ysm.YesSteveModel;
import com.elfmcys.ysm.api.rendering.v0.SceneView;
import com.elfmcys.ysm.api.rendering.v0.TargetKind;
import com.elfmcys.ysm.api.rendering.v0.event.RenderSceneEvent;
import com.elfmcys.ysm.geckolib3.geo.RenderContext;


import org.lwjgl.opengl.*;
import java.io.IOException;

/** One render-owner scratch buffer shared by all scene consumers; no content, cache, lease or playback authority. */
public final class GeneralMeshRenderHost implements AutoCloseable {
    private final SceneDisplayBuffer display;
    private final java.util.function.Consumer<RenderSceneEvent> events;
    private boolean closed;

    public GeneralMeshRenderHost(long maxCompositingBytes) { this(maxCompositingBytes,event->{ if(YesSteveModel.postEvent(event)) event.setCanceled(true); }); }
    public GeneralMeshRenderHost(long maxCompositingBytes,java.util.function.Consumer<RenderSceneEvent> events) {
        display=new SceneDisplayBuffer(maxCompositingBytes);this.events=java.util.Objects.requireNonNull(events);
    }

    public boolean render(GeneralMeshInstance instance, Object target, TargetKind kind, RenderContext context,
                       boolean firstPerson, SceneView view) {
        SceneRenderThread.requireCurrent();
        if(closed) throw new IllegalStateException("Scene render host is closed");
        var event=new RenderSceneEvent(target,kind,instance.assets(),instance.frame(),context,firstPerson,view,
                instance.projectFrame().orElse(null),
                selected->draw(instance,firstPerson,selected));
        try {
            events.accept(event);
            if (event.isCanceled()) return false;
            // Built-in shadow drawing is deliberately outside the current product boundary. An extension may
            // consume the event and use its source shadow/light channels; otherwise the pass is skipped safely.
            if(context.irisShadow()) return false;
            // Keep the event dispatch scope alive until the host has consumed
            // composition and depth.  endDispatch() invalidates depth() as
            // well as drawMaterials(), so calling it immediately after the
            // callback made the built-in pass fail before opening its depth
            // scope.
            try (var depth = event.depth().open(com.elfmcys.ysm.api.rendering.v0.SceneDepthContext.Mode.READ_WRITE)) {
            // PMM light is a project channel and is sampled by V2 together with
            // the frame.  Apply it only to the built-in draw; extensions still
            // receive the original host view and may choose their own policy.
            var projectView = projectLight(instance, event.view());
            if(instance.linearOutput()) {
                try { display.draw(destination(),event.composition(),()->draw(instance,firstPerson,projectView)); }
                catch(IOException | RuntimeException failure) {
                    // A single model or a host GL state mismatch must not take down
                    // the Minecraft render thread. The card/entity will recover on
                    // a later frame after the display buffer has restored bindings.
                    YesSteveModel.LOGGER.warn("Skipping generic mesh frame after scene compositing failure", failure);return false;
                }
            } else {
                // MMD's traditional shader intentionally evaluates encoded numeric color values.
                try {
                    destination(); // Do not write an unrelated shader-pack MRT using this ordinary-target adapter.
                    draw(instance,firstPerson,effectiveView(projectView,event.composition().opacity()));
                } catch (RuntimeException failure) {
                    YesSteveModel.LOGGER.warn("Skipping generic mesh frame after renderer failure", failure);return false;
                }
            }
            }
            return true;
        } finally { event.endDispatch(); }
    }

    private static void draw(GeneralMeshInstance instance,boolean firstPerson,SceneView view) {
        instance.render(firstPerson,new GltfSurfaceProgram.View(view.modelView(),view.projection(),view.toLight(),
                view.lightRadiance(),view.ambientIrradiance(),view.tint(),view.orthographic(),view.lightmap()));
    }

    private static SceneView projectLight(GeneralMeshInstance instance, SceneView view) {
        var frame = instance.projectFrame().orElse(null);
        if (frame == null || frame.light() == null) return view;
        var light = frame.light();
        var direction = light.direction();
        try {
            direction = direction.normalized();
        } catch (IllegalArgumentException ignored) {
            // Preserve the host light when a malformed optional PMM key has a
            // zero direction; the model remains renderable and V2 retains the
            // original project data for diagnostics.
            return view;
        }
        var color = light.color();
        return new SceneView(view.modelView(), view.projection(), direction, color,
                view.ambientIrradiance(), view.tint(), view.orthographic(), view.lightmap());
    }

    private static SceneView effectiveView(SceneView view, float opacity) {
        if (opacity == 1f) return view;
        var tint = view.tint();
        return new SceneView(view.modelView(), view.projection(), view.toLight(), view.lightRadiance(),
                view.ambientIrradiance(), new cc.sirrus.ysmlib.scene.FloatData(tint.get(0), tint.get(1), tint.get(2), tint.get(3) * opacity),
                view.orthographic(), view.lightmap());
    }

    /** Query the currently bound host target, including private GUI targets; never guess from Minecraft's main target. */
    private static SceneDisplayBuffer.Destination destination() {
        int framebuffer=GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        if(framebuffer==0 || GL11C.glGetInteger(GL20C.GL_DRAW_BUFFER0)!=GL30C.GL_COLOR_ATTACHMENT0
                || GL11C.glGetInteger(GL13C.GL_SAMPLES)>1)
            throw new IllegalArgumentException("Scene pass needs an explicit framebuffer adapter");
        for(int i=1;i<GL11C.glGetInteger(GL20C.GL_MAX_DRAW_BUFFERS);i++)
            if(GL11C.glGetInteger(GL20C.GL_DRAW_BUFFER0+i)!=GL11C.GL_NONE)
                throw new IllegalArgumentException("Scene MRT rendering requires an extension adapter");
        int color=textureAttachment(GL30C.GL_COLOR_ATTACHMENT0),depth=depthAttachment(GL30C.GL_DEPTH_ATTACHMENT);
        boolean stencil=GL30C.glGetFramebufferAttachmentParameteri(GL30C.GL_DRAW_FRAMEBUFFER,GL30C.GL_STENCIL_ATTACHMENT,
                GL30C.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE)!=GL11C.GL_NONE;
        if(stencil && depthAttachment(GL30C.GL_STENCIL_ATTACHMENT)!=depth)
            throw new IllegalArgumentException("Scene destination has a separate stencil attachment");
        int bound=GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        try {
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D,color);
            if(GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D,0,GL11C.GL_TEXTURE_INTERNAL_FORMAT)!=GL11C.GL_RGBA8)
                throw new IllegalArgumentException("Scene destination working space requires an extension adapter");
            return new SceneDisplayBuffer.Destination(framebuffer,color,depth,
                    GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D,0,GL11C.GL_TEXTURE_WIDTH),
                    GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D,0,GL11C.GL_TEXTURE_HEIGHT),stencil);
        } finally { GL11C.glBindTexture(GL11C.GL_TEXTURE_2D,bound); }
    }
    private static int depthAttachment(int point) {
        int type = GL30C.glGetFramebufferAttachmentParameteri(GL30C.GL_DRAW_FRAMEBUFFER, point,
                GL30C.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE);
        if (type == GL30C.GL_RENDERBUFFER) {
            return GL30C.glGetFramebufferAttachmentParameteri(GL30C.GL_DRAW_FRAMEBUFFER, point,
                    GL30C.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
        }
        return textureAttachment(point);
    }

    private static int textureAttachment(int point) {
        if(GL30C.glGetFramebufferAttachmentParameteri(GL30C.GL_DRAW_FRAMEBUFFER,point,GL30C.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE)!=GL11C.GL_TEXTURE
                || GL30C.glGetFramebufferAttachmentParameteri(GL30C.GL_DRAW_FRAMEBUFFER,point,GL30C.GL_FRAMEBUFFER_ATTACHMENT_TEXTURE_LEVEL)!=0)
            throw new IllegalArgumentException("Scene destination requires base-level texture attachments");
        return GL30C.glGetFramebufferAttachmentParameteri(GL30C.GL_DRAW_FRAMEBUFFER,point,GL30C.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
    }
    @Override public void close() {
        SceneRenderThread.requireCurrent();if(closed) return;closed=true;display.close();
    }
}
