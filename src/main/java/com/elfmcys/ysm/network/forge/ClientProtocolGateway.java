package com.elfmcys.ysm.network.forge;

import com.elfmcys.ysm.capability.PlayerAnimatableCapability;
import com.elfmcys.ysm.client.demand.LocalPlayerDemand;
import com.elfmcys.ysm.config.ServerConfig;
import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.model.domain.ModelFileIdentity;
import com.elfmcys.ysm.model.resource.client.ResourceLease;
import com.elfmcys.ysm.model.resource.client.ResourceRequest;
import com.elfmcys.ysm.model.service.ClientModelService;
import com.elfmcys.ysm.network.NetworkHandler;
import com.elfmcys.ysm.network.protocol.EntityRefEncoder;
import com.elfmcys.ysm.network.protocol.ProtocolMessages;
import com.elfmcys.ysm.proto.network.EmitMolangSync;
import com.elfmcys.ysm.proto.network.EntityAnimationActionRequest;
import com.elfmcys.ysm.proto.network.Hand;
import com.elfmcys.ysm.proto.network.RouletteAnimationSelection;
import com.elfmcys.ysm.proto.network.SelectModelRequest;
import com.elfmcys.ysm.proto.network.StarredModelOperation;
import com.elfmcys.ysm.proto.network.SubmitRouletteExpressionRequest;
import com.elfmcys.ysm.proto.network.SwingHandRequest;
import com.elfmcys.ysm.proto.network.UpdateStarredModelRequest;
import it.unimi.dsi.fastutil.floats.FloatList;
import it.unimi.dsi.fastutil.objects.Object2FloatMap;
import java.nio.ByteBuffer;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.entity.Entity;
import net.minecraft.util.EnumHand;
import us.hebi.quickbuf.ProtoMessage;

public final class ClientProtocolGateway {
    private static final LocalPlayerStateReporter STATE_REPORTER = new LocalPlayerStateReporter();
    private static final LocalPlayerDemand MODEL_DEMAND = new LocalPlayerDemand(
            ClientProtocolGateway::monotonicMillis,
            new LocalPlayerDemand.ResourceAccess() {
                @Override
                public ModelFileIdentity identity(Hash256 modelId) {
                    var entry = ClientModelService.instance().catalog().find(modelId).orElse(null);
                    return entry == null ? null : ClientSessionRuntime.publicationIdentity(entry.displayRepresentation().identity());
                }

                @Override
                public ResourceRequest request(
                        Hash256 modelId, String textureId) {
                    return ClientModelService.instance().resourceRequest(modelId, textureId);
                }

                @Override
                public CompletableFuture<Optional<ResourceLease>>
                getOrStartOffline(ResourceRequest request) {
                    return ClientModelService.instance().getOrStartOffline(request);
                }

                @Override
                public ResourceLease getOrStart(
                        ResourceRequest request) {
                    return ClientModelService.instance().getOrStart(request);
                }
            },
            new LocalPlayerDemand.SelectionEffect() {
                @Override
                public boolean available(Hash256 modelId, String textureId) {
                    return NetworkHandler.isRemoteChannelPresent() && ServerConfig.CAN_SWITCH_MODEL
                            && ClientSessionRuntime.canRequestSelection(modelId, textureId);
                }

                @Override
                public void send(Hash256 modelId, String textureId) {
                    sendModelSelection(modelId, textureId);
                }
            });

    private ClientProtocolGateway() {
    }

    public static void tick(EntityPlayerSP player, PlayerAnimatableCapability capability) {
        MODEL_DEMAND.tick();
        STATE_REPORTER.tick(player, capability);
    }

    public static void resetWorld() {
        MODEL_DEMAND.reset();
        STATE_REPORTER.resetSession();
    }

    public static void playSelfAnimation(String animationId) {
        var player = net.minecraft.client.Minecraft.getMinecraft().player;
        if (player != null) {
            var cap = player.getCapability(com.elfmcys.ysm.capability.PlayerAnimatableCapabilityProvider.CAP, null);
            if (cap != null && cap.isSpm() && !NetworkHandler.isRemoteChannelPresent()) {
                cap.playExtraAnimation(animationId);
                return;
            }
            if (cap != null && cap.isGeneralMesh()) {
                if(animationId.startsWith("face/")) {
                    if(animationId.equals("face/release"))com.elfmcys.ysm.client.animation.GeneralExpressions.clear(cap);
                    else {String id=animationId;for(String name:cap.getModelRenderTarget().generalMeshResources().profile().features().expressions().keySet())if(id.equals("face/"+com.elfmcys.ysm.client.animation.GeneralExpressions.variable(name))){com.elfmcys.ysm.client.animation.GeneralExpressions.clear(cap);com.elfmcys.ysm.client.animation.GeneralExpressions.set(cap,name,1f);break;}}
                    return;
                }
                var action = com.elfmcys.ysm.client.animation.GeneralAnimationActions.resolve(cap.getModelRenderTarget(), animationId);
                if (action == null) return;
                if(com.elfmcys.ysm.client.animation.GeneralExpressions.faceOnly(cap.getModelRenderTarget().generalMeshResources().profile(),action.animation().selection().sourceId())){
                    com.elfmcys.ysm.client.animation.GeneralExpressions.clear(cap);com.elfmcys.ysm.client.animation.GeneralExpressions.play(cap,action.animation().selection().sourceId(),action.loop());return;
                }
                animationId = com.elfmcys.ysm.model.domain.SceneActionId.requestAt(
                        com.elfmcys.ysm.model.domain.SceneActionId.of(action.animation(), action.loop()),player.world.getTotalWorldTime(), System.nanoTime());
                if (!NetworkHandler.isRemoteChannelPresent()) { cap.playExtraAnimation(animationId);return; }
            }
        }
        STATE_REPORTER.setAnimation(animationId);
    }

    public static void stopSelfAnimation() {
        var player = net.minecraft.client.Minecraft.getMinecraft().player;
        if (player != null) {
            var cap = player.getCapability(com.elfmcys.ysm.capability.PlayerAnimatableCapabilityProvider.CAP, null);
            if (cap != null && cap.usesSceneRenderer()) cap.stopExtraAnimation();
        }
        STATE_REPORTER.setAnimation("");
    }

    public static void acceptAuthoritativeFull(Hash256 modelHash, String textureId, Integer roamingKey) {
        STATE_REPORTER.acceptAuthoritativeFull(modelHash, textureId, roamingKey);
    }

    public static void localPlayerCloned() {
        STATE_REPORTER.restartReportLifetime();
    }

    public static void playMaidAnimation(int entityId, int index, String classificationId) {
        send(ProtocolMessages.ENTITY_ANIMATION_ACTION_REQUEST_ID,
                EntityAnimationActionRequest.newBuilder()
                        .setTarget(EntityRefEncoder.encode(entityId))
                        .setPlay(RouletteAnimationSelection.newBuilder()
                                .setAnimationIndex(index)
                                .setClassificationId(classificationId)
                                .build())
                        .build());
    }

    public static void stopMaidAnimation(int entityId) {
        send(ProtocolMessages.ENTITY_ANIMATION_ACTION_REQUEST_ID,
                EntityAnimationActionRequest.newBuilder()
                        .setTarget(EntityRefEncoder.encode(entityId))
                        .setStop(true)
                        .build());
    }

    public static void selectModel(Hash256 hash, String textureId) {
        MODEL_DEMAND.select(hash, textureId);
    }

    private static void sendModelSelection(Hash256 hash, String textureId) {
        STATE_REPORTER.setAnimation("");
        var request = SelectModelRequest.newBuilder()
                .setTextureId(textureId);
        var published = ClientSessionRuntime.publishedIdentity(hash);
        if (published == null) {
            if (hash != null && !hash.equals(ClientModelService.instance().defaultRenderTarget().modelHash())) return;
            request.setIntrinsicDefault(true).setTextureId("");
        } else {
            request.setModelId(ByteBuffer.wrap(hash.bytes()))
                    .setContainerId(ByteBuffer.wrap(published.containerId().bytes()));
        }
        send(ProtocolMessages.SELECT_MODEL_REQUEST_ID, request.build());
    }

    private static long monotonicMillis() {
        return System.nanoTime() / 1_000_000L;
    }

    public static void updateStar(Hash256 hash, boolean add) {
        send(ProtocolMessages.UPDATE_STARRED_MODEL_REQUEST_ID,
                UpdateStarredModelRequest.newBuilder()
                        .setModelHash(ByteBuffer.wrap(hash.bytes()))
                        .setOperation(add ? StarredModelOperation.STARRED_MODEL_OPERATION_ADD
                                : StarredModelOperation.STARRED_MODEL_OPERATION_REMOVE)
                        .build());
    }

    public static void submitRouletteExpression(Entity entity, String expression) {
        send(ProtocolMessages.SUBMIT_ROULETTE_EXPRESSION_REQUEST_ID,
                SubmitRouletteExpressionRequest.newBuilder()
                        .setTarget(EntityRefEncoder.encode(entity.getEntityId()))
                        .setExpression(expression).build());
    }

    public static void emitMolangSync(FloatList values) {
        var message = EmitMolangSync.newBuilder();
        values.forEach((float value) -> message.addArguments(value));
        send(ProtocolMessages.EMIT_MOLANG_SYNC_ID, message.build());
    }

    public static void swingHand(EnumHand hand) {
        send(ProtocolMessages.SWING_HAND_REQUEST_ID, SwingHandRequest.newBuilder()
                .setHand(hand == EnumHand.MAIN_HAND ? Hand.HAND_MAIN : Hand.HAND_OFF)
                .build());
    }

    public static void reportRoamingChanges(int modelKey, Object2FloatMap<String> values) {
        // The reporter samples the authoritative local roaming structure on the next client tick.
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void send(int id, ProtoMessage message) {
        var spec = ProtocolMessages.REGISTRY.find(id).orElse(null);
        if (spec != null && spec.messageType().isInstance(message)
                && NetworkHandler.isRemoteChannelPresent()
                && ClientSessionRuntime.businessSession().isPresent()) {
            try {
                NetworkHandler.sendToServer(message);
            } catch (RuntimeException ignored) {
            }
        }
    }
}
