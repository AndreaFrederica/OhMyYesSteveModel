package com.elfmcys.ysm.client.renderer;

import cc.sirrus.ysmlib.scene.*;
import com.elfmcys.ysm.api.rendering.v0.*;
import com.elfmcys.ysm.client.entity.CustomHumanoidEntity;
import com.elfmcys.ysm.client.entity.CustomPlayerEntity;
import com.elfmcys.ysm.client.event.ClientTickEvent;
import com.elfmcys.ysm.model.service.ClientModelService;
import com.elfmcys.ysm.util.RenderUtil;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.system.MemoryStack;

public final class SceneEntityRenderer {
    private SceneEntityRenderer() {}

    public static boolean render(CustomHumanoidEntity<?> owner, float partial, boolean ghost) throws java.io.IOException {
        return render(owner, partial, ghost, false);
    }

    public static boolean replacesHand(CustomPlayerEntity owner, float partial, boolean left, boolean empty)
            throws java.io.IOException {
        long sequence = ClientTickEvent.renderSequence();
        if (owner.isSpm()) {
            // The arm pass submits both sides; leave unbound or failed items to vanilla.
            if (!owner.spmArmsSubmitted(sequence) && !render(owner, partial, false, true)) return false;
            return empty || owner.spmItemSubmitted(sequence, left);
        }
        var instance = owner.getGeneralMeshInstance();
        if (instance == null) return false;
        if (!instance.hasFirstPersonWorldSubmission(sequence) && !render(owner, partial, false, true)) return false;
        return empty || (instance.firstPersonWorldItems() & (left ? 1 : 2)) != 0;
    }

    private static boolean render(CustomHumanoidEntity<?> owner, float partial, boolean ghost, boolean cameraRelative)
            throws java.io.IOException {
        var entity = owner.getEntity();
        var context = RenderUtil.extractRenderContext();
        if (owner.isSpm()) {
            var player = cameraRelative ? owner.spmArmPlayer() : owner.spmPlayer();
            boolean action = owner instanceof CustomPlayerEntity custom && custom.isPlayingExtraAnimation();
            if (player == null && !(cameraRelative && action)) return false;
            boolean preview = !cameraRelative && (owner instanceof com.elfmcys.ysm.client.gui.CustomGuiPlayerEntity
                    || context.inventory() || context.paperDoll() || context.offScreen());
            String state = !preview && owner instanceof CustomPlayerEntity custom ? custom.sceneLocomotion() : "idle";
            long frame = ClientTickEvent.renderSequence();
            long time = owner.spmTime(frame, entity.ticksExisted + (double) partial,
                    owner instanceof com.elfmcys.ysm.client.gui.CustomGuiPlayerEntity);
            var queries = new java.util.HashMap<String, Double>();
            queries.put("is_first_person", cameraRelative ? 1.0 : 0.0);
            queries.put("is_in_ui", preview ? 1.0 : 0.0);
            queries.put("life_time", time / 1e9);
            if (!preview && owner instanceof CustomPlayerEntity custom) custom.sceneQueries(queries, partial);
            String clip = "";
            boolean replay = false;
            if (owner instanceof com.elfmcys.ysm.client.gui.CustomGuiPlayerEntity gui) {
                var info = gui.getPreviewInfo();
                if (player == null) return false;
                clip = info.resolveClip(player.clips());
                replay = info.consumeReplay(clip);
            } else if (owner instanceof CustomPlayerEntity custom && action) {
                clip = custom.getExtraAnimationName();
                var body = cameraRelative ? owner.spmPlayer() : player;
                if (custom.shouldResetExtraAnimation()) {
                    custom.restartSpmAction(clip, .12);
                    custom.clearExtraAnimationDirty();
                }
                // Only the body defines the duration. An arm clip may be absent, shorter or loop forever.
                if (cameraRelative && body != null && body.clips().contains(clip)) {
                    body.play(clip, .12);
                    body.advance(frame, time, queries, body.locomotion(state));
                    if (body.finished(clip)) {
                        custom.finishSceneAction();
                        clip = "";
                    }
                }
            }
            if (player == null) return false;
            String motion = player.locomotion(state);
            if (!player.clips().contains(clip) || (preview && clip.equals(motion))) clip = "";
            if (replay && !clip.isEmpty()) player.restart(clip, .12);
            else player.play(clip, .12);
            try (var stack = MemoryStack.stackPush()) {
                var values = stack.mallocFloat(16);
                GL11C.glGetFloatv(GL11.GL_MODELVIEW_MATRIX, values);
                var view = new Matrix4f(values);
                if (cameraRelative) view.translate(0, -1.5f, 0);
                view.scale(owner.getWidthScale(), owner.getHeightScale(), owner.getWidthScale())
                        .rotateY((float) Math.PI);
                GL11C.glGetFloatv(GL11.GL_PROJECTION_MATRIX, values);
                var projection = new Matrix4f(values);
                owner.getModelRenderTarget().spmResources().draw(player, frame, time, queries, motion,
                        view, projection, preview ? SceneLightmap.NONE : lightmap(entity.getBrightnessForRender()),
                        ghost, cameraRelative);
                if (!preview && !cameraRelative && owner instanceof CustomPlayerEntity custom
                        && custom.isPlayingExtraAnimation() && player.finished(custom.getExtraAnimationName())) {
                    custom.finishSceneAction();
                }
                int items = preview || ghost ? 0 : SceneHeldItems.render(entity, player, frame, view, cameraRelative);
                if (cameraRelative) owner.submittedSpmArms(frame, items);
                return true;
            }
        }
        var instance = owner.getGeneralMeshInstance();
        if (instance == null) return false;
        boolean gui = owner instanceof com.elfmcys.ysm.client.gui.CustomGuiPlayerEntity;
        if (owner instanceof com.elfmcys.ysm.client.gui.CustomGuiPlayerEntity fake && !fake.prepareScenePreview(instance))
            return false;
        if (entity.world == null) return false;
        boolean preview = gui || context.inventory() || context.paperDoll() || context.offScreen();
        boolean first = cameraRelative || !preview && context.firstPersonMod() && !context.irisShadow();
        if (cameraRelative) {
            context = new com.elfmcys.ysm.geckolib3.geo.RenderContext(true, false, true, false, false, false, false);
        }
        long sequence = ClientTickEvent.renderSequence();
        if (!instance.sampled(sequence)) {
            double seconds = gui ? instance.previewTime() : instance.elapsed(entity.ticksExisted + (double)partial);
            if (!gui && owner instanceof CustomPlayerEntity player) {
                seconds = player.updateSceneMotion(instance, partial, seconds);
            } else {
                instance.interactionInputs(entity, owner instanceof CustomPlayerEntity player ? player.getRoamingStruct() : null,
                        seconds, false);
            }
            if (!preview) instance.updateHostPhysics(owner, partial, instance.worldClock());
            instance.sampleLive(sequence, seconds);
        }
        // PMM visibility is a V2 project channel sampled at the same timestamp
        // as geometry; invisible models must not submit world or hand draws.
        if (!instance.projectModelVisible()) return false;
        var frame = first ? instance.frame().firstPerson() : instance.frame().thirdPerson();
        try (var stack = MemoryStack.stackPush()) {
            var values = stack.mallocFloat(16);
            GL11C.glGetFloatv(GL11.GL_MODELVIEW_MATRIX, values);
            var itemView = new Matrix4f(values);
            if (cameraRelative) {
                float bodyYaw = entity.prevRenderYawOffset + partial * net.minecraft.util.math.MathHelper.wrapDegrees(
                        entity.renderYawOffset - entity.prevRenderYawOffset);
                float pitch = entity.prevRotationPitch + partial * (entity.rotationPitch - entity.prevRotationPitch);
                float yaw = entity.prevRotationYaw + partial * net.minecraft.util.math.MathHelper.wrapDegrees(
                        entity.rotationYaw - entity.prevRotationYaw);
                itemView.mul(SceneViewPlacement.cameraBodyRotation(pitch, yaw, bodyYaw))
                        .translate(SceneViewPlacement.cameraOffset(instance.profile().features().firstPerson(), entity.getEyeHeight()));
            }
            itemView.scale(owner.getWidthScale(), owner.getHeightScale(), owner.getWidthScale())
                    .rotateY((float)Math.PI).mul(instance.viewPlacement(first, cameraRelative));
            var modelView = new Matrix4f(itemView).mul(sourceToMeters(frame.coordinates()));
            GL11C.glGetFloatv(GL11.GL_PROJECTION_MATRIX, values);
            var projection = new Matrix4f(values);
            var view = new SceneView(new Matrix4(modelView.get(new float[16])), new Matrix4(projection.get(new float[16])),
                    new Vec3(.3f,.7f,1), new Vec3(1,1,1), new Vec3(.2f,.2f,.2f),
                    new FloatData(1,1,1,ghost ? .15f : 1), projection.m33()!=0,
                    preview ? SceneLightmap.NONE : lightmap(entity.getBrightnessForRender()));
            if (!ClientModelService.instance().sceneRenderer().render(instance, entity, TargetKind.PLAYER, context, first, view)) return false;
            int items = preview || ghost ? 0 : SceneHeldItems.render(entity, instance, itemView, first);
            if (first && entity == net.minecraft.client.Minecraft.getMinecraft().getRenderViewEntity()) {
                instance.submittedFirstPersonWorld(sequence, items);
            }
            return true;
        }
    }

    private static SceneLightmap lightmap(int packed) {
        int previous = GL11C.glGetInteger(GL13C.GL_ACTIVE_TEXTURE);
        try {
            GL13C.glActiveTexture(net.minecraft.client.renderer.OpenGlHelper.lightmapTexUnit);
            int texture = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
            return new SceneLightmap(texture, (packed >>> 4) & 15, (packed >>> 20) & 15);
        } finally {
            GL13C.glActiveTexture(previous);
        }
    }

    /** Explicit unit and handedness conversion, applied after the source's animation/physics in its own coordinates. */
    static Matrix4f sourceToMeters(SceneAsset.Coordinates coordinates) {
        float scale=(float)coordinates.metersPerUnit();
        if(!Float.isFinite(scale)||scale<=0) throw new IllegalArgumentException("Scene scale cannot be represented by the graphics host");
        var transform=new Matrix4f().scaling(scale,scale,coordinates.rightHanded()?scale:-scale);
        return switch(coordinates.upAxis()) {
            case "Y" -> transform;
            case "Z" -> transform.rotateX(-(float)Math.PI/2);
            case "X" -> transform.rotateZ((float)Math.PI/2);
            default -> throw new IllegalArgumentException("Scene requires an explicit source-axis adapter: "+coordinates.upAxis());
        };
    }
}
