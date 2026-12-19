package com.elfmcys.ysm.api.rendering.v0.event;

import cc.sirrus.ysmlib.scene.ScenePackageAssets;
import cc.sirrus.ysmlib.scene.ScenePackagePlayback;
import com.elfmcys.ysm.api.rendering.v0.SceneView;
import com.elfmcys.ysm.api.rendering.v0.SceneDepthContext;
import com.elfmcys.ysm.api.rendering.v0.SceneComposition;
import com.elfmcys.ysm.api.rendering.v0.TargetKind;
import cc.sirrus.ysmlib.scene.mmd.PmmProjectFrame;
import cc.sirrus.ysmlib.scene.mmd.PmmDocument;
import com.elfmcys.ysm.geckolib3.geo.RenderContext;
import net.minecraftforge.fml.common.eventhandler.Cancelable;
import net.minecraftforge.fml.common.eventhandler.Event;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * General-mesh pass on YSM's mod event bus, after queued host geometry has been flushed.
 * Assets and evaluated camera/light/shadow/material channels are immutable and may be retained.
 * The draw callback is borrowed only during event dispatch; it never advances animation or physics.
 * An extension replacing the framebuffer/material pipeline cancels this event and draws its own pass.
 */
@Cancelable
public final class RenderSceneEvent extends Event {
    private final Object target;
    private final TargetKind targetKind;
    private final ScenePackageAssets assets;
    private final ScenePackagePlayback.Frame frame;
    private final PmmProjectFrame projectFrame;
    private final RenderContext context;
    private final boolean firstPerson;
    private final SceneDepthContext depth;
    private SceneComposition composition = SceneComposition.BASE;
    private SceneView view;
    private Consumer<SceneView> materialDraw;

    public RenderSceneEvent(Object target, TargetKind targetKind, ScenePackageAssets assets,
                            ScenePackagePlayback.Frame frame, RenderContext context, boolean firstPerson,
                            SceneView view, Consumer<SceneView> materialDraw) {
        this(target, targetKind, assets, frame, context, firstPerson, view, null, materialDraw);
    }
    public RenderSceneEvent(Object target, TargetKind targetKind, ScenePackageAssets assets,
                            ScenePackagePlayback.Frame frame, RenderContext context, boolean firstPerson,
                            SceneView view, PmmProjectFrame projectFrame, Consumer<SceneView> materialDraw) {
        this.target=Objects.requireNonNull(target);this.targetKind=Objects.requireNonNull(targetKind);
        this.assets=Objects.requireNonNull(assets);this.frame=Objects.requireNonNull(frame);
        this.context=Objects.requireNonNull(context);this.firstPerson=firstPerson;
        this.projectFrame=projectFrame;
        this.view=Objects.requireNonNull(view);this.materialDraw=Objects.requireNonNull(materialDraw);
        this.depth = new SceneDepthContext();
    }
    public Object target() { return target; }
    public TargetKind targetKind() { return targetKind; }
    public ScenePackageAssets assets() { return assets; }
    public ScenePackagePlayback.Frame frame() { return frame; }
    /** Optional PMM project state sampled with {@link #frame()}. */
    public java.util.Optional<PmmProjectFrame> projectFrame() { return java.util.Optional.ofNullable(projectFrame); }
    /** Project channels are exposed as immutable same-frame values so extensions
     * do not need to duplicate PMM DTOs or resample the playback session. */
    public java.util.Optional<PmmDocument.CameraKey> pmmCamera() {
        return projectFrame == null ? java.util.Optional.empty() : java.util.Optional.ofNullable(projectFrame.camera());
    }
    public java.util.Optional<PmmDocument.LightKey> pmmLight() {
        return projectFrame == null ? java.util.Optional.empty() : java.util.Optional.ofNullable(projectFrame.light());
    }
    public java.util.Optional<PmmDocument.ShadowKey> pmmShadow() {
        return projectFrame == null ? java.util.Optional.empty() : java.util.Optional.ofNullable(projectFrame.shadow());
    }
    public java.util.Optional<PmmDocument.AccessoryState> pmmAccessory(int index) {
        return projectFrame == null ? java.util.Optional.empty()
                : java.util.Optional.ofNullable(projectFrame.accessories().get(index));
    }
    public RenderContext context() { return context; }
    public boolean firstPerson() { return firstPerson; }
    public SceneView view() { return view; }
    /** Standard nestable depth-state context for custom scene passes. */
    public SceneDepthContext depth() { requireDispatch(); return depth; }
    public SceneComposition composition() { return composition; }
    public void setComposition(SceneComposition composition) {
        requireDispatch(); this.composition = Objects.requireNonNull(composition, "composition");
    }
    public void setOpacity(float opacity) {
        setComposition(new SceneComposition(composition.layer(), opacity, composition.filter()));
    }
    public void setView(SceneView view) { requireDispatch();this.view=Objects.requireNonNull(view); }
    /** Draw into the extension's current target. The extension owns that target's color-space conversion. */
    public void drawMaterials(SceneView view) { requireDispatch();materialDraw.accept(Objects.requireNonNull(view)); }
    /** Host ends the borrowed callback even when an extension throws. */
    public void endDispatch() { materialDraw=null; }
    private void requireDispatch() {
        if(materialDraw==null) throw new IllegalStateException("Scene draw callback has expired");
    }
}
