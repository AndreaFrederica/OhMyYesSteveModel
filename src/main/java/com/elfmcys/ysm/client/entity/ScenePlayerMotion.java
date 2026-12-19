package com.elfmcys.ysm.client.entity;

import cc.sirrus.ysmlib.scene.ScenePackagePlayback.Selection;
import cc.sirrus.ysmlib.scene.SceneStateTransitions;
import cc.sirrus.ysmlib.scene.io.AssetFormatException;
import com.elfmcys.ysm.YesSteveModel;
import com.elfmcys.ysm.client.animation.GeneralAnimationActions;
import com.elfmcys.ysm.client.animation.GeneralAnimationMappingStore;
import com.elfmcys.ysm.client.renderer.GeneralMeshInstance;
import com.elfmcys.ysm.model.domain.SceneActionId;
import com.elfmcys.ysm.model.resource.client.ModelRenderTarget;
import net.minecraft.entity.player.EntityPlayer;
import java.util.Map;

/** Owned by the render target lease. The transition clock survives clip and physics changes. */
final class ScenePlayerMotion implements AutoCloseable {
    private final CustomPlayerEntity owner;
    private final ModelRenderTarget model;
    private final SceneStateTransitions transitions;
    private SceneStateTransitions.Active transition;
    private YsmAnimationDriver driver;
    private boolean retarget, failed;
    private String state = "";
    private long revision = -1;
    private double playbackOrigin;
    private double actionStart;
    private GeneralAnimationActions.Action action;
    private String request = "";

    ScenePlayerMotion(CustomPlayerEntity owner, GeneralMeshInstance scene) {
        this.owner = owner;
        model = owner.getModelRenderTarget();
        transitions = new SceneStateTransitions(scene.profile(), scene.assets().source(), model.generalMeshResources().animations());
    }

    double update(GeneralMeshInstance scene, float partial, double clock) {
        var player = owner.getEntity();
        String next = requestedState(player, partial, clock);
        var edge = transitions.update(next, clock);
        long version = GeneralAnimationMappingStore.revision();
        if (!next.equals(state) || version != revision || edge != transition) {
            state = next;
            revision = version;
            transition = edge;
            try {
                select(scene, clock);
            } catch (AssetFormatException | RuntimeException error) {
                YesSteveModel.LOGGER.warn("Cannot select scene motion {} for {}", state, model.modelHash(), error);
            }
        }
        boolean bound = retarget && drive(scene, partial, true);
        scene.interactionInputs(player, owner.getRoamingStruct(), clock, bound);
        if (!bound && scene.controllerLayerRequested()) {
            scene.controllerPose(Map.of());
            drive(scene, partial, false);
        }
        scene.look(player.rotationYawHead - player.renderYawOffset, player.rotationPitch);
        return Math.max(0, clock - playbackOrigin);
    }

    private void select(GeneralMeshInstance scene, double clock) throws AssetFormatException {
        var mapping = GeneralAnimationActions.mappings(model).get(state);
        var chosen = action != null ? action : GeneralAnimationActions.resolve(model, state);
        var clip = transition != null ? transition.animation() : chosen == null ? null : chosen.animation();
        boolean source = clip != null && clip.selection().sourceId().startsWith("@ysm/source/");
        boolean bind = !failed && transition == null && (source || mapping == null && action == null)
                && !scene.profile().retarget().sourceBones().isEmpty();
        if (!bind && (source || clip == null && (mapping == null || !mapping.selection().equals(Selection.REST)))) {
            clip = GeneralAnimationActions.automatic(model, state);
        }
        var target = bind || clip == null ? Selection.REST : clip.selection();
        boolean loop = transition == null && (chosen != null ? chosen.loop() : !state.equals("death") && !state.equals("attacked"));
        if (!(bind && retarget && target.equals(scene.selection()))) {
            double offset = action == null || bind || transition != null ? 0 : Math.max(0, clock - actionStart);
            if (!scene.selectLive(target, bind || clip == null ? null : clip.range(), loop, offset)) {
                playbackOrigin = clock - offset;
            }
        }
        if (!bind && retarget) scene.skeletonPose(Map.of(), Map.of());
        retarget = bind;
    }

    private boolean drive(GeneralMeshInstance scene, float partial, boolean body) {
        if (failed) return false;
        try {
            if (driver != null && !driver.current()) {
                close();
                scene.skeletonPose(Map.of(), Map.of());
            }
            if (driver == null) driver = new YsmAnimationDriver(owner, scene.profile().retarget().sourceModel());
            return driver.drive(scene, partial, body);
        } catch (RuntimeException error) {
            failed = true;
            revision = -1;
            close();
            scene.skeletonPose(Map.of(), Map.of());
            YesSteveModel.LOGGER.warn("Cannot drive scene skeleton for {}", model.modelHash(), error);
            return false;
        }
    }

    private String requestedState(EntityPlayer player, float partial, double clock) {
        if (owner.isPlayingExtraAnimation()) {
            String id = owner.getExtraAnimationName();
            if (!id.equals(request) || owner.shouldResetExtraAnimation()) {
                owner.clearExtraAnimationDirty();
                request = id;
                action = GeneralAnimationActions.resolve(model, id);
                var start = SceneActionId.startTick(id);
                actionStart = clock - (start.isPresent() ? Math.max(0, (player.world.getTotalWorldTime() - start.getAsLong() + partial) / 20d) : 0);
                revision = -1;
            }
            if (action != null && player.isEntityAlive()) {
                var range = action.animation().range();
                double duration = range.end() - range.start();
                if (action.loop() || duration <= 0 || clock - actionStart < duration) return request;
            }
            owner.finishSceneAction();
        }
        action = null;
        request = "";
        return locomotion(player);
    }

    static String locomotion(EntityPlayer player) {
        if (!player.isEntityAlive()) return "death";
        if (player.isPlayerSleeping()) return "sleep";
        if (player.isElytraFlying()) return "elytra_fly";
        if (player.capabilities.isFlying) return "fly";
        if (player.isOnLadder()) return player.motionY > .001 ? "ladder_up" : player.motionY < -.001 ? "ladder_down" : "ladder_stillness";
        boolean moving = Math.abs(player.distanceWalkedModified - player.prevDistanceWalkedModified) > .001f;
        if (player.isInWater() && !player.onGround) return moving ? "swim" : "swim_stand";
        if (player.hurtTime > 0) return "attacked";
        if (!player.onGround) return "jump";
        if (player.isSneaking()) return moving ? "sneak" : "sneaking";
        if (player.isSprinting()) return "run";
        return moving ? "walk" : "idle";
    }

    @Override public void close() {
        var old = driver;
        driver = null;
        if (old != null) old.close();
    }
}
