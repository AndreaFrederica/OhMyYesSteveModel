package com.elfmcys.ysm.client.entity;

import com.elfmcys.ysm.client.animation.AnimationParallelTicker;
import cc.sirrus.ysmlib.cpm.CpmPoseSession;
import com.elfmcys.ysm.geckolib3.model.AnimatedGeoBone;
import com.elfmcys.ysm.client.animation.debug.CustomDebugSource;
import com.elfmcys.ysm.client.animation.molang.MolangEventWrapper;
import com.elfmcys.ysm.client.animation.molang.PhysicsManager;
import com.elfmcys.ysm.client.event.RenderDebugAnimationScreenEvent;
import com.elfmcys.ysm.model.resource.client.AcquireResult;
import com.elfmcys.ysm.model.resource.client.ModelRenderTarget;
import com.elfmcys.ysm.model.service.ClientModelService;
import com.elfmcys.ysm.model.resource.client.ResourceLease;
import com.elfmcys.ysm.model.resource.client.ResourceRequest;
import com.elfmcys.ysm.client.sound.stream.AudioStreamProvider;
import com.elfmcys.ysm.geckolib3.core.event.predicate.AnimationEvent;
import com.elfmcys.ysm.geckolib3.core.molang.context.DebugSource;
import com.elfmcys.ysm.geckolib3.core.molang.value.IValue;
import com.elfmcys.ysm.geckolib3.core.processor.DebugInfo;
import com.elfmcys.ysm.geckolib3.geo.GeoRenderData;
import com.elfmcys.ysm.geckolib3.geo.RenderContext;
import com.elfmcys.ysm.geckolib3.geo.render.built.GeoModel;
import com.elfmcys.ysm.geckolib3.model.AnimatableEntity;
import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.model.domain.RenderTargetIds;
import com.elfmcys.ysm.util.Closeable;
import com.elfmcys.ysm.util.RenderUtil;
import com.elfmcys.ysm.util.ThreadTools;
import com.elfmcys.ysm.util.UnsafeUtil;
import net.minecraft.entity.Entity;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Future;

/**
 * 自动管理当前 model id 和 model container，并在找不到指定模型时 fallback 到默认模型
 */
public abstract class CustomEntity<T extends Entity> extends AnimatableEntity<T> {
    private static volatile boolean cpmItemNamesRegistered;
    private static volatile java.util.Map<String, Double> cpmItemConstants = java.util.Map.of();
    private CpmPoseSession cpmPoseSession;
    private float cpmPartialTicks;
    private final EntityModelBinding modelBinding;
    private ModelRenderTarget currentModelRenderTarget;
    private boolean modelFallback;
    private int lastCheckUpdateTime;
    @Nullable
    private PhysicsManager alterPhysicsManager;
    @Nullable
    private DebugInfo debugInfo;
    @Nullable
    private List<IValue> deferHandler;

    @Nullable
    private Future<GeoRenderData> asyncTask;

    protected CustomEntity(T entity, boolean asyncUpdate) {
        this(entity, asyncUpdate, new EntityModelBinding());
    }

    CustomEntity(T entity, boolean asyncUpdate, EntityModelBinding modelBinding) {
        super(entity);
        this.modelBinding = Objects.requireNonNull(modelBinding, "modelBinding");
        if (asyncUpdate) {
            AnimationParallelTicker.add(this);
        }
    }

    @Override
    public PhysicsManager getPhysicsManager(AnimationEvent<?> event) {
        var context = event.getRenderContext();
        if (context.immutable() || context.firstPersonMod() || context.paperDoll()) {
            return physicsManager;
        }
        if (alterPhysicsManager == null) {
            alterPhysicsManager = new PhysicsManager();
        }
        return alterPhysicsManager;
    }

    @Nullable
    public List<IValue> getMolangDeferHandler() {
        return deferHandler;
    }

    public void setDebugInfo(@Nullable DebugInfo debugInfo) {
        this.debugInfo = debugInfo;
    }

    @Override
    protected void preAnimationSetup(float seekTime, boolean shouldTick) {
        super.preAnimationSetup(seekTime, shouldTick);
        // 更新调试信息
        if (debugInfo != null) {
            var processor = getAnimationProcessor();
            processor.enqueueMolangTask(evaluator -> {
                debugInfo.evaluatePre(evaluator);
                return null;
            }, false, true, null);
            processor.enqueueMolangTask(evaluator -> {
                debugInfo.evaluatePost(evaluator);
                return null;
            }, false, false, null);
        }
    }

    public void checkModelUpdate() {
        if (lastCheckUpdateTime < entity.ticksExisted) {
            checkModelRenderTargetUpdate();
            lastCheckUpdateTime = entity.ticksExisted;
        }
    }

    public final ModelRenderTarget getModelRenderTarget() {
        return currentModelRenderTarget;
    }

    protected final void updateModelHash(Hash256 modelHash) {
        modelBinding.updateModelHash(
                modelHash, requestedRenderTargetId(), requestedTextureName());
        checkModelRenderTargetUpdate();
    }

    private void checkModelRenderTargetUpdate() {
        modelBinding.synchronize(
                requestedRenderTargetId(), requestedTextureName(), fallbackRenderTargetId(), this::createResourceHolder);
        applyBoundResource();
    }

    protected final void installReadyForPreview(ResourceRequest request,
                                                ResourceLease lease) {
        modelBinding.installReadyForPreview(request, lease, this::createResourceHolder);
        applyBoundResource();
    }

    private void applyBoundResource() {
        var resourceHolder = modelBinding.resourceHolder();
        if (resourceHolder != null) {
            if ((resourceHolder.model != currentModelRenderTarget || resourceHolder.fallback != modelFallback) && resourceHolder.isLoaded()) {
                waitForAsyncUpdate();
                currentModelRenderTarget = resourceHolder.model;
                modelFallback = resourceHolder.fallback;
                if (usesSceneRenderer()) resetGeoModel();
                onModelRenderTargetLoaded(currentModelRenderTarget);
                if (usesSceneRenderer()) return;
                loadGeoModel(getYsmGeoModel(), currentModelRenderTarget.assets().eventHandlers());
            }
        } else if (currentModelRenderTarget != null) {
            resetModelRenderTarget();
        }
    }

    @Nullable
    protected abstract ResourceHolder createResourceHolder(ResourceLease lease, boolean isFallback);

    protected String requestedTextureName() {
        return "";
    }

    protected String requestedRenderTargetId() {
        return RenderTargetIds.PLAYER;
    }

    protected String fallbackRenderTargetId() {
        return requestedRenderTargetId();
    }

    protected final ResourceHolder getResourceHolder() {
        return modelBinding.resourceHolder();
    }

    /** Applies CPM's per-entity expression/script pose after the regular YSM frame. */
    private void applyCpmPose(float partialTicks) {
        var session = cpmPoseSession;
        if (session == null || getModelHash() == null || getLoadedGeoModel() == null) return;
        // The two CPM generations expose different Euler channels.  Legacy
        // CustomModel calls setEulerAnglesRad(yaw=source.x,
        // pitch=source.y, roll=source.z), while Modern/Remake's
        // ModelBone.instantiate() swaps those channels before constructing
        // its quaternion. Keep the source document beside the pose session so
        // this bridge never infers a format from bone names or screenshots.

        boolean legacyCpm = currentModelRenderTarget.cpmAsset().legacy();
        double cpmAge = (this instanceof IPreviewEntity
                ? com.elfmcys.ysm.client.event.ClientTickEvent.getTickCount()
                : entity.ticksExisted) + (double) partialTicks;
        var inputs = new java.util.LinkedHashMap<String, Double>();
        inputs.put("age", cpmAge);
        inputs.put("time", inputs.get("age"));
        inputs.put("partial", (double) partialTicks);
        inputs.put("scale", 1d);
        boolean firstPerson = entity == net.minecraft.client.Minecraft.getMinecraft().getRenderViewEntity()
                && net.minecraft.client.Minecraft.getMinecraft().gameSettings.thirdPersonView == 0;
        inputs.put("is_first_person", firstPerson ? 1d : 0d);
        if (entity instanceof net.minecraft.entity.EntityLivingBase living) {
            inputs.put("limb_swing", (double) (living.limbSwing - living.limbSwingAmount * (1 - partialTicks)));
            inputs.put("limb_swing_amount", (double) (living.prevLimbSwingAmount + (living.limbSwingAmount - living.prevLimbSwingAmount) * partialTicks));
            inputs.put("anim_position", inputs.get("limb_swing"));
            inputs.put("anim_speed", inputs.get("limb_swing_amount"));
            // CustomModel 1.12 expression names (the Lib keeps the newer
            // CPM names above as well).
            inputs.put("limb_speed", inputs.get("limb_swing_amount"));
            inputs.put("head_pitch", (double) living.rotationPitch);
            inputs.put("head_yaw", (double) living.rotationYawHead);
            inputs.put("body_yaw", (double) living.renderYawOffset);
            inputs.put("is_crouching", living.isSneaking() ? 1d : 0d);
            inputs.put("is_sneaking", living.isSneaking() ? 1d : 0d);
            inputs.put("is_riding", living.isRiding() ? 1d : 0d);
            inputs.put("is_sprinting", living.isSprinting() ? 1d : 0d);
            inputs.put("is_hurt", living.hurtTime > 0 ? 1d : 0d);
            inputs.put("is_climbing", living.isOnLadder() ? 1d : 0d);
            inputs.put("is_on_ground", living.onGround ? 1d : 0d);
            inputs.put("is_wet", living.isWet() ? 1d : 0d);
            inputs.put("is_in_water", living.isInWater() ? 1d : 0d);
            inputs.put("pose_sleeping", living.isPlayerSleeping() ? 1d : 0d);
            inputs.put("pose_swimming", 0d);
            inputs.put("pose_fall_flying", living.isElytraFlying() ? 1d : 0d);
            inputs.put("pose_spin_attack", 0d);
            inputs.put("is_alive", living.isEntityAlive() ? 1d : 0d);
            inputs.put("is_burning", living.isBurning() ? 1d : 0d);
            inputs.put("is_glowing", living.isGlowing() ? 1d : 0d);
            inputs.put("is_in_lava", living.isInLava() ? 1d : 0d);
            inputs.put("is_invisible", living.isInvisible() ? 1d : 0d);
            inputs.put("is_camera_first_person", firstPerson ? 1d : 0d);
            inputs.put("current_pose", cpmPoseId(living));
            inputs.put("pose.standing", 0d); inputs.put("pose.fall_flying", 1d);
            inputs.put("pose.sleeping", 2d); inputs.put("pose.swimming", 3d);
            inputs.put("pose.spin_attack", 4d); inputs.put("pose.sneaking", 5d);
            inputs.put("pose.dying", 6d);
            inputs.put("motion_x", living.motionX);
            inputs.put("motion_y", living.motionY);
            inputs.put("motion_z", living.motionZ);
            inputs.put("speed_x", living.motionX);
            inputs.put("speed_y", living.motionY);
            inputs.put("speed_z", living.motionZ);
            inputs.put("hurt_time", (double) living.hurtTime - partialTicks);
            inputs.put("pos_y", living.posY);
            inputs.put("pos_x", living.posX);
            inputs.put("pos_z", living.posZ);
            inputs.put("yaw", (double) living.rotationYaw);
            inputs.put("pitch", (double) living.rotationPitch);
            inputs.put("health", (double) living.getHealth());
            inputs.put("max_health", (double) living.getMaxHealth());
            var main = living.getHeldItemMainhand();
            var off = living.getHeldItemOffhand();
            var left = living.getPrimaryHand() == net.minecraft.util.EnumHandSide.LEFT ? main : off;
            var right = living.getPrimaryHand() == net.minecraft.util.EnumHandSide.RIGHT ? main : off;
            inputs.put("left_hand_empty", left.isEmpty() ? 1d : 0d);
            inputs.put("right_hand_empty", right.isEmpty() ? 1d : 0d);
            inputs.put("main_hand_empty", main.isEmpty() ? 1d : 0d);
            inputs.put("off_hand_empty", off.isEmpty() ? 1d : 0d);
            inputs.put("helmet_empty", living.getItemStackFromSlot(net.minecraft.inventory.EntityEquipmentSlot.HEAD).isEmpty() ? 1d : 0d);
            inputs.put("chestplate_empty", living.getItemStackFromSlot(net.minecraft.inventory.EntityEquipmentSlot.CHEST).isEmpty() ? 1d : 0d);
            inputs.put("leggings_empty", living.getItemStackFromSlot(net.minecraft.inventory.EntityEquipmentSlot.LEGS).isEmpty() ? 1d : 0d);
            inputs.put("boots_empty", living.getItemStackFromSlot(net.minecraft.inventory.EntityEquipmentSlot.FEET).isEmpty() ? 1d : 0d);
            inputs.put("inv.helmet", cpmItemId(living.getItemStackFromSlot(net.minecraft.inventory.EntityEquipmentSlot.HEAD)));
            inputs.put("inv.chestplate", cpmItemId(living.getItemStackFromSlot(net.minecraft.inventory.EntityEquipmentSlot.CHEST)));
            inputs.put("inv.leggings", cpmItemId(living.getItemStackFromSlot(net.minecraft.inventory.EntityEquipmentSlot.LEGS)));
            inputs.put("inv.boots", cpmItemId(living.getItemStackFromSlot(net.minecraft.inventory.EntityEquipmentSlot.FEET)));
            inputs.put("inv.offhand", cpmItemId(off));
            inputs.put("inv.mainhand", cpmItemId(main));
            inputs.put("left_hand_item_id", cpmItemId(left));
            inputs.put("right_hand_item_id", cpmItemId(right));
            inputs.put("main_hand_item_id", cpmItemId(main));
            inputs.put("off_hand_item_id", cpmItemId(off));
            inputs.put("helmet_empty_id", cpmItemId(living.getItemStackFromSlot(net.minecraft.inventory.EntityEquipmentSlot.HEAD)));
            inputs.put("chestplate_empty_id", cpmItemId(living.getItemStackFromSlot(net.minecraft.inventory.EntityEquipmentSlot.CHEST)));
            inputs.put("leggings_empty_id", cpmItemId(living.getItemStackFromSlot(net.minecraft.inventory.EntityEquipmentSlot.LEGS)));
            inputs.put("boots_empty_id", cpmItemId(living.getItemStackFromSlot(net.minecraft.inventory.EntityEquipmentSlot.FEET)));
            if (living instanceof net.minecraft.entity.player.EntityPlayer player) {
                inputs.put("food_level", (double) player.getFoodStats().getFoodLevel());
                inputs.put("saturation_level", (double) player.getFoodStats().getSaturationLevel());
                for (int i = 0; i < player.inventory.mainInventory.size(); i++) {
                    var stack = player.inventory.mainInventory.get(i);
                    inputs.put("inventory_" + i + "_empty", stack.isEmpty() ? 1d : 0d);
                    inputs.put("inventory_" + i + "_id", cpmItemId(stack));
                }
            }
            // Legacy expressions compare inv.* with item.<path> constants.
            // Registering the compact path keeps the Lib evaluator Minecraft
            // independent while preserving the upstream numeric semantics.
            if (!cpmItemNamesRegistered) synchronized (CustomEntity.class) {
                if (!cpmItemNamesRegistered) {
                    var constants = new java.util.LinkedHashMap<String, Double>();
                    for (var entry : net.minecraft.item.Item.REGISTRY) {
                        int id = net.minecraft.item.Item.getIdFromItem(entry);
                        if (entry.getRegistryName() == null) continue;
                        cc.sirrus.ysmlib.cpm.CpmItemNames.register(id, entry.getRegistryName().toString());
                        constants.put("item." + entry.getRegistryName().getPath(), (double) id);
                    }
                    cpmItemConstants = java.util.Map.copyOf(constants);
                    cpmItemNamesRegistered = true;
                }
            }
            inputs.putAll(cpmItemConstants);
        }
        // Modern CPM scripts can read and modify the live vanilla skeleton
        // through model.getBone("head"), etc.  Feed the Lib the post-YSM
        // animation values before evaluating the script; otherwise the
        // script starts from zero every frame and authored locomotion is lost.
        if (!legacyCpm) session.setHostPose(cpmHostPose(session));
        var poses = session.tick(cpmAge, inputs);
        // CPM owns emission clocks in the per-entity Lib session.  Drain once
        // after evaluation so GUI/secondary passes cannot duplicate events.
        for (var particle : session.drainParticles())
            com.elfmcys.ysm.client.particle.ParticleSpawner.spawnCpmParticle(entity, particle);
        for (var entry : poses.entrySet()) {
            var name = session.renderBoneName(entry.getKey());
            var view = getBone(com.elfmcys.ysm.geckolib3.core.molang.util.StringPool.computeIfAbsent(name));
            if (!(view instanceof AnimatedGeoBone bone)) continue;
            var pose = entry.getValue();
            var position = pose.position();
            var rotation = pose.rotation();
            var scale = pose.scale();
            if (session.hostBones().containsKey(entry.getKey())) {
                // Legacy skeleton.*_all entries only replace the vanilla
                // ModelRenderer rotation point. Their zero rotation/scale
                // defaults must not erase the normal YSM locomotion pose.
                bone.setPosition((float) position[0], (float) position[1], (float) position[2]);
                if (!legacyCpm) {
                    bone.setRotation((float) -Math.toRadians(rotation[0]),
                            (float) -Math.toRadians(rotation[1]),
                            (float) Math.toRadians(rotation[2]));
                    bone.setScale((float) scale[0], (float) scale[1], (float) scale[2]);
                    bone.setHidden(!pose.visible());
                }
                continue;
            }
            // JavaModelState turns attributes into the CPM ModelBone
            // translation (-attrX, +attrY, +attrZ) / 16.  CPM's original
            // Bone.update() uses (-x, -y, +z) / 16, so the bridge stores the
            // source values as (x, -y, z) pixels here.  The renderer performs
            // the only pixel-to-block conversion.
            // AnimatedGeoBone stores CPM translations in authored pixels;
            // JavaModelState performs the single pixel-to-block conversion
            // while building the pose matrix.  Dividing here would shrink
            // every legacy local offset by another factor of sixteen.
            if (legacyCpm) CpmLegacyRenderPoseAdapter.apply(bone, pose);
            else CpmModernRenderPoseAdapter.apply(bone, pose);
            var color = pose.color();
            bone.setColor(clampCpmColor(color[0]), clampCpmColor(color[1]), clampCpmColor(color[2]));
            bone.setTransparency(Math.max(0, Math.min(255, (int) Math.round(pose.alpha() * 255))));
            bone.setGlow(pose.emissive() ? 15 : -1);
        }
        if (!firstPerson) {
            double armAngle = legacyCpm
                    ? com.elfmcys.ysm.config.ClientConfig.CPM_LEGACY_ARM_ANGLE
                    : com.elfmcys.ysm.config.ClientConfig.CPM_REMAKE_ARM_ANGLE;
            if (armAngle != 0d) {
                float rad = (float) Math.toRadians(armAngle);
                if (getBone(com.elfmcys.ysm.geckolib3.core.molang.util.StringPool.computeIfAbsent("LeftArm")) instanceof AnimatedGeoBone leftArm) {
                    leftArm.setRotationZ(leftArm.getRotationZ() - rad);
                }
                if (getBone(com.elfmcys.ysm.geckolib3.core.molang.util.StringPool.computeIfAbsent("RightArm")) instanceof AnimatedGeoBone rightArm) {
                    rightArm.setRotationZ(rightArm.getRotationZ() + rad);
                }
            }
        }
    }

    private java.util.Map<String, CpmPoseSession.BonePose> cpmHostPose(CpmPoseSession session) {
        var result = new java.util.LinkedHashMap<String, CpmPoseSession.BonePose>();
        session.hostBones().forEach((script, name) -> cpmHostPose(result, script, name));
        return result;
    }

    private void cpmHostPose(java.util.Map<String, CpmPoseSession.BonePose> target,
                             String scriptName, String ysmName) {
        var view = getBone(com.elfmcys.ysm.geckolib3.core.molang.util.StringPool.computeIfAbsent(ysmName));
        if (!(view instanceof AnimatedGeoBone bone)) return;
        target.put(scriptName, new CpmPoseSession.BonePose(
                new double[]{bone.getPositionX(), bone.getPositionY(), bone.getPositionZ()},
                // CpmPoseSession takes host rotations in radians and
                // converts them to CPM's degree based script channels.  The
                // YSM model frame is reflected on X, so CPM observes the
                // inverse reflected rotation on all three axes.
                new double[]{-bone.getRotationX(),
                        -bone.getRotationY(),
                        bone.getRotationZ()},
                new double[]{bone.getScaleX(), bone.getScaleY(), bone.getScaleZ()},
                !bone.areCubesHidden(), new double[]{1, 1, 1}, 1, false));
    }

    /**
     * CPM expressions are a post-animation layer.  AnimatableEntity extracts
     * GeoRenderData immediately after tickAnimation(), so applying the pose
     * from update() would leave the current frame one tick behind.  The
     * post-animation hook is the last point at which bone state can still be
     * included in the render snapshot and also runs for asynchronous updates.
     */
    @Override
    protected void postAnimationSetup(float seekTime, boolean shouldTick) {
        super.postAnimationSetup(seekTime, shouldTick);
        applyCpmPose(currentFramePartialTicks());
    }

    private float currentFramePartialTicks() {
        return cpmPartialTicks;
    }

    private static int clampCpmColor(double value) {
        return Math.max(0, Math.min(255, (int) Math.round(value * 255)));
    }

    private static double cpmItemId(net.minecraft.item.ItemStack stack) {
        return stack == null || stack.isEmpty() ? 0d
                : net.minecraft.item.Item.getIdFromItem(stack.getItem());
    }

    private static double cpmPoseId(net.minecraft.entity.EntityLivingBase living) {
        if (living.isElytraFlying()) return 1d;
        if (living.isPlayerSleeping()) return 2d;
        if (living.isSneaking()) return 5d;
        if (!living.isEntityAlive()) return 6d;
        return 0d;
    }

    protected void onModelRenderTargetLoaded(ModelRenderTarget newModel) {
        // The previous target may already be detached when an asynchronous
        // load fails or is superseded.  Release its CPM pose session before
        // consulting the new holder; otherwise a null holder path leaves the
        // old script/physics state alive and it can continue retaining the
        // old model source.
        if (cpmPoseSession != null) {
            cpmPoseSession.close();
            cpmPoseSession = null;
        }
        var resourceHolder = modelBinding.resourceHolder();
        if (resourceHolder == null) {
            return;
        }
        deferHandler = newModel.assets().eventHandlers().get(MolangEventWrapper.DEFER);
        // A fallback render target is valid even when no model has been selected.
        // Its binding hash is null, and it must not create a CPM session.
        var modelHash = getModelHash();
        if (!modelFallback && modelHash != null && newModel.cpmAsset() != null)
            cpmPoseSession = newModel.cpmAsset().openPoseSession().orElse(null);
    }

    protected void resetModelRenderTarget() {
        waitForAsyncUpdate();
        modelBinding.releaseRenderTarget();
        currentModelRenderTarget = null;
        deferHandler = null;
        if (cpmPoseSession != null) {
            cpmPoseSession.close();
            cpmPoseSession = null;
        }
        modelFallback = false;
        resetGeoModel();
    }

    @Override
    protected void resetGeoModel() {
        super.resetGeoModel();
        alterPhysicsManager = null;
        lastCheckUpdateTime = 0;
    }

    public void reset() {
        modelBinding.clearModel();
        initialize = false;
        resetModelRenderTarget();
    }

    // getGeoModel 跟女仆的 IGeoEntity 冲突了，所以叫这个
    protected abstract GeoModel getYsmGeoModel();

    public final Hash256 getModelHash() {
        return modelBinding.modelHash();
    }

    /** Presentation path for GUI and third-party string APIs; never used as model identity. */
    public final String getModelId() {
        var modelHash = modelBinding.modelHash();
        return modelHash == null ? "default" : ClientModelService.instance().displayPath(modelHash);
    }

    @Override
    public boolean isModelPresent() {
        var resourceHolder = modelBinding.resourceHolder();
        return resourceHolder != null && !resourceHolder.fallback && resourceHolder.isLoaded();
    }

    @Override
    @Nullable
    public final IValue getUserFunction(String name) {
        return getModelRenderTarget().assets().userFunctions().get(name);
    }

    @Override
    public Optional<AudioStreamProvider> getSoundStream(String name) {
        var target = currentModelRenderTarget;
        if (target == null) {
            return Optional.empty();
        }
        var source = target.assets().sounds().get(name);
        if (source == null) {
            return Optional.empty();
        }
        return Optional.of(ClientModelService.instance().createSoundPlayback(source));
    }

    @Override
    public DebugSource getDebugSource() {
        if (RenderDebugAnimationScreenEvent.isEnabled()) {
            return CustomDebugSource.INSTANCE;
        } else {
            return null;
        }
    }

    public void beginAsyncUpdate(final float partialTicks) {
        waitForAsyncUpdate();
        if (!canUpdateAsync()) return;
        cpmPartialTicks = partialTicks;
        UnsafeUtil.getUnsafe().storeFence();
        asyncTask = ThreadTools.submit(() -> {
            try {
                return super.update(partialTicks, RenderContext.levelImmutable());
            } finally {
                UnsafeUtil.getUnsafe().storeFence();
            }
        });
    }

    @Override
    @Nullable
    protected GeoRenderData update(float partialTicks, RenderContext context) {
        RenderUtil.assertOnMinecraftThread();
        var resolvedContext = resolveRenderContext(context);
        if (resolvedContext.immutable() && asyncTask != null) {
            var result = awaitAsyncUpdate();
            if (result != null) {
                return result;
            }
        }
        waitForAsyncUpdate();
        checkModelUpdate();
        cpmPartialTicks = partialTicks;
        return super.update(partialTicks, resolvedContext);
    }

    public void waitForAsyncUpdate() {
        awaitAsyncUpdate();
    }

    private @Nullable GeoRenderData awaitAsyncUpdate() {
        if (asyncTask != null) {
            GeoRenderData result = null;
            try {
                result = asyncTask.get();
                UnsafeUtil.getUnsafe().loadFence();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Throwable e) {
                e.printStackTrace();
            }
            asyncTask = null;
            return result;
        }
        return null;
    }

    public boolean canUpdateAsync() {
        return !usesSceneRenderer();
    }

    public final boolean usesSceneRenderer() { return isGeneralMesh() || isSpm(); }

    public final boolean isSpm() {
        return currentModelRenderTarget != null && currentModelRenderTarget.spmResources() != null;
    }

    public final cc.sirrus.ysmlib.v2.ModelPlayer spmPlayer() {
        var holder = getResourceHolder();
        if (!isSpm() || holder == null || holder.model != currentModelRenderTarget || holder.closed) return null;
        if (holder.player == null) holder.player = holder.model.spmResources().player();
        return holder.player;
    }

    public final cc.sirrus.ysmlib.v2.ModelPlayer spmArmPlayer() {
        var holder = getResourceHolder();
        if (!isSpm() || holder == null || holder.model != currentModelRenderTarget || holder.closed) return null;
        if (holder.arms == null) holder.arms = holder.model.spmResources().armPlayer();
        return holder.arms;
    }

    /** Consume one host action for both existing players irrespective of which pass renders first. */
    public final void restartSpmAction(String clip, double blend) {
        var holder = getResourceHolder();
        if (holder == null || holder.closed || holder.model != currentModelRenderTarget) return;
        if (holder.player != null && holder.player.clips().contains(clip)) holder.player.restart(clip, blend);
        if (holder.arms != null && holder.arms.clips().contains(clip)) holder.arms.restart(clip, blend);
    }

    public final boolean spmArmsSubmitted(long frame) {
        var holder = getResourceHolder();
        return holder != null && !holder.closed && holder.model == currentModelRenderTarget && holder.armFrame == frame;
    }

    public final boolean spmItemSubmitted(long frame, boolean left) {
        var holder = getResourceHolder();
        return holder != null && !holder.closed && holder.model == currentModelRenderTarget
                && holder.armFrame == frame && (holder.armItems & (left ? 1 : 2)) != 0;
    }

    public final void submittedSpmArms(long frame, int items) {
        var holder = getResourceHolder();
        if (holder != null && !holder.closed && holder.model == currentModelRenderTarget) {
            holder.armFrame = frame;
            holder.armItems = items;
        }
    }

    public final long spmTime(long frame, double gameTick, boolean gui) {
        var holder = getResourceHolder();
        if (holder == null || holder.closed || holder.model != currentModelRenderTarget) return 0;
        if (holder.clockFrame != frame) {
            long now = gui ? System.nanoTime() : (long) (gameTick * 50_000_000);
            if (holder.clockFrame >= 0) holder.activeTime += Math.max(0, now - holder.previousTime);
            holder.clockFrame = frame;
            holder.previousTime = now;
        }
        return holder.activeTime;
    }

    public final boolean isGeneralMesh() {
        return currentModelRenderTarget != null && currentModelRenderTarget.generalMeshResources() != null;
    }

    public final com.elfmcys.ysm.client.renderer.GeneralMeshInstance getGeneralMeshInstance()
            throws java.io.IOException {
        var holder = getResourceHolder();
        if (!isGeneralMesh() || holder == null || holder.model != currentModelRenderTarget || holder.closed) return null;
        if (holder.scene == null) {
            holder.scene = com.elfmcys.ysm.client.renderer.GeneralMeshInstance.live(holder.model.generalMeshResources());
        }
        return holder.scene;
    }

    protected static class ResourceHolder implements Closeable {
        private cc.sirrus.ysmlib.v2.ModelPlayer player, arms;
        private long armFrame = -1;
        private int armItems;
        private long clockFrame = -1, previousTime, activeTime;
        private com.elfmcys.ysm.client.renderer.GeneralMeshInstance scene;
        ScenePlayerMotion motion;
        private final ResourceLease lease;
        public final ModelRenderTarget model;
        public final boolean fallback;
        private boolean closed;

        protected ResourceHolder(ResourceLease lease, boolean fallback) {
            this.lease = lease;
            if (!(lease.poll() instanceof AcquireResult.Ready ready)) {
                throw new IllegalArgumentException("Resource holder requires a ready lease");
            }
            this.model = ready.target();
            this.fallback = fallback;
        }

        public boolean isLoaded() {
            return true;
        }

        ResourceLease lease() {
            return lease;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (player != null || arms != null) {
                try (var body = player; var hands = arms) {
                    player = arms = null;
                } finally { lease.close(); }
                return;
            }
            var oldMotion = motion;
            motion = null;
            var old = scene;
            scene = null;
            if (old == null) {
                lease.close();
                return;
            }
            var mc = net.minecraft.client.Minecraft.getMinecraft();
            Runnable release = () -> {
                try {
                    if (oldMotion != null) oldMotion.close();
                } finally {
                    try { old.close(); } finally { lease.close(); }
                }
            };
            if (mc.isCallingFromMinecraftThread()) release.run();
            else mc.addScheduledTask(release);
        }

    }
}
