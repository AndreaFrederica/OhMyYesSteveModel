package com.elfmcys.ysm.client.entity;

import com.elfmcys.ysm.client.animation.molang.MolangEventWrapper;
import com.elfmcys.ysm.client.controller.collections.PlayerControllerCollection;
import com.elfmcys.ysm.geckolib3.core.AnimationState;
import com.elfmcys.ysm.geckolib3.core.molang.value.IValue;
import com.elfmcys.ysm.geckolib3.geo.RenderContext;
import com.elfmcys.ysm.molang.runtime.Struct;
import com.elfmcys.ysm.model.resource.client.ModelRenderTarget;
import com.elfmcys.ysm.network.NetworkHandler;
import com.elfmcys.ysm.network.forge.ClientProtocolGateway;
import com.elfmcys.ysm.util.PersonView;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.entity.player.EntityPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.List;

public abstract class CustomPlayerEntity extends CustomHumanoidEntity<EntityPlayer> implements IRoamingEntity {
    protected final boolean localPlayer;

    protected boolean isPlayingExtraAnimation = false;
    protected String extraAnimationName = "idle";
    protected boolean isExtraAnimationDirty = false;

    private List<IValue> syncHandler = null;

    public CustomPlayerEntity(EntityPlayer player, boolean localPlayer, boolean asyncUpdate) {
        super(player, asyncUpdate);
        this.localPlayer = localPlayer;
        if (player instanceof EntityPlayerSP) {
            setInitialized();
        }
    }

    @Override
    protected void onSetupAnimationController() {
        getModelRenderTarget().playerResources().playerControllerFactory().accept(this);
    }

    @Override
    public boolean determineImmutableContext(RenderContext context) {
        if (!super.determineImmutableContext(context)) {
            return false;
        }
        // 例外：local player 渲染 iris 阴影时应恒为第三人称，不能视为 immutable
        return !context.irisShadow() || !localPlayer
                || Minecraft.getMinecraft().gameSettings.thirdPersonView != PersonView.FIRST_PERSON;
    }

    @Nullable
    public Struct getRoamingStruct() {
        return null;
    }

    public boolean isLocalPlayer() {
        return localPlayer;
    }

    @Override
    protected void onModelRenderTargetLoaded(ModelRenderTarget newModel) {
        super.onModelRenderTargetLoaded(newModel);
        syncHandler = newModel.assets().eventHandlers().get(MolangEventWrapper.SYNC);
    }

    @Override
    protected void resetModelRenderTarget() {
        super.resetModelRenderTarget();
        syncHandler = null;
    }

    @Override
    protected void resetGeoModel() {
        super.resetGeoModel();
        isPlayingExtraAnimation = false;
        extraAnimationName = "idle";
        isExtraAnimationDirty = false;
    }

    public final double updateSceneMotion(com.elfmcys.ysm.client.renderer.GeneralMeshInstance scene,
                                          float partial, double clock) {
        var holder = getResourceHolder();
        if (holder.motion == null) holder.motion = new ScenePlayerMotion(this, scene);
        return holder.motion.update(scene, partial, clock);
    }

    public final String sceneLocomotion() {
        return ScenePlayerMotion.locomotion(getEntity());
    }

    public final void sceneQueries(java.util.Map<String, Double> queries, float partial) {
        var player = getEntity();
        double distance = Math.abs(player.distanceWalkedModified - player.prevDistanceWalkedModified);
        queries.put("limb_swing", (double) (player.limbSwing - player.limbSwingAmount * (1 - partial)));
        queries.put("limb_swing_amount", (double) (player.prevLimbSwingAmount + (player.limbSwingAmount - player.prevLimbSwingAmount) * partial));
        queries.put("is_riding", player.isRiding() ? 1d : 0d);
        queries.put("is_moving", distance > .001 ? 1.0 : 0.0);
        queries.put("modified_distance_moved", (double) player.distanceWalkedModified);
        queries.put("vertical_speed", player.motionY * 20);
        queries.put("is_on_ground", player.onGround ? 1.0 : 0.0);
        queries.put("is_in_water", player.isInWater() ? 1.0 : 0.0);
        queries.put("is_sneaking", player.isSneaking() ? 1.0 : 0.0);
        queries.put("is_sprinting", player.isSprinting() ? 1.0 : 0.0);
        queries.put("is_sleeping", player.isPlayerSleeping() ? 1.0 : 0.0);
        queries.put("is_gliding", player.isElytraFlying() ? 1.0 : 0.0);
        queries.put("is_flying", player.capabilities.isFlying ? 1.0 : 0.0);
        queries.put("is_alive", player.isEntityAlive() ? 1.0 : 0.0);
        queries.put("head_y_rotation", (double) (player.rotationYawHead - player.renderYawOffset));
        queries.put("head_x_rotation", (double) player.rotationPitch);
        com.elfmcys.ysm.client.animation.GeneralItemContext.putProceduralQueries(player, queries, partial);
    }

    public final void finishSceneAction() {
        if (!isPlayingExtraAnimation()) return;
        stopExtraAnimation();
        clearExtraAnimationDirty();
        if (isLocalPlayer() && NetworkHandler.isRemoteChannelPresent()) ClientProtocolGateway.stopSelfAnimation();
    }

    public void playExtraAnimation(String animationName) {
        if (isSpm() ? getModelRenderTarget().spmResources().clips().contains(animationName) : isGeneralMesh() ? com.elfmcys.ysm.client.animation.GeneralAnimationActions.resolve(
                getModelRenderTarget(), animationName) != null : getAnimation(animationName) != null) {
            this.extraAnimationName = animationName;
            this.isPlayingExtraAnimation = true;
            this.isExtraAnimationDirty = true;
        } else {
            this.isPlayingExtraAnimation = false;
        }
    }

    public void clearExtraAnimationDirty() {
        this.isExtraAnimationDirty = false;
    }

    public boolean isPlayingExtraAnimation() {
        return isPlayingExtraAnimation;
    }

    public boolean shouldResetExtraAnimation() {
        return isExtraAnimationDirty;
    }

    public String getExtraAnimationName() {
        return this.extraAnimationName;
    }

    public void stopExtraAnimation() {
        this.isPlayingExtraAnimation = false;
    }

    @Override
    protected void preAnimationSetup(float seekTime, boolean shouldTick) {
        super.preAnimationSetup(seekTime, shouldTick);
        // 设置 roaming 变量
        getAnimationProcessor().putRemoteStruct(getRoamingStruct());
    }

    @Override
    protected void postAnimationSetup(float seekTime, boolean shouldTick) {
        super.postAnimationSetup(seekTime, shouldTick);
        if (localPlayer && shouldTick) {
            if (isPlayingExtraAnimation() && getCodedAnimationStates(PlayerControllerCollection.CAP_CONTROLLER) == AnimationState.IDLE) {
                finishSceneAction();
            }
        }
    }

    public void molangSync(FloatArrayList args) {
        if (syncHandler != null) {
            executeMolangExp(MolangEventWrapper.wrap(syncHandler, args), true, false, null);
        }
    }
}
