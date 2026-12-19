package com.elfmcys.ysm.network.forge;

import com.elfmcys.ysm.YesSteveModel;
import com.elfmcys.ysm.buffer.ArrayBuffer;
import com.elfmcys.ysm.buffer.UniBuffer;
import com.elfmcys.ysm.capability.AuthModelsCapabilityProvider;
import com.elfmcys.ysm.capability.ModelInfoCapability;
import com.elfmcys.ysm.capability.ModelInfoCapabilityProvider;
import com.elfmcys.ysm.capability.ModelSelectionService;
import com.elfmcys.ysm.config.ServerConfig;
import com.elfmcys.ysm.model.catalog.snapshot.CatalogSnapshot;
import com.elfmcys.ysm.model.catalog.snapshot.ServerCatalog;
import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.model.service.ServerModelService;
import com.elfmcys.ysm.model.session.server.ServerModelSession;
import com.elfmcys.ysm.model.session.server.state.Selection;
import com.elfmcys.ysm.model.storage.ManagedContainer;
import com.elfmcys.ysm.network.NetworkHandler;
import com.elfmcys.ysm.network.NetworkPayload;
import com.elfmcys.ysm.network.dispatch.SessionPublicationPacket;
import com.elfmcys.ysm.network.protocol.ProtocolVersion;
import com.elfmcys.ysm.proto.network.ChunkFragment;
import com.elfmcys.ysm.proto.network.IconFragment;
import com.elfmcys.ysm.proto.network.MetadataPrefixFragment;
import com.elfmcys.ysm.proto.network.MetadataPrefixRequest;
import com.elfmcys.ysm.proto.network.ModelChunkRequest;
import com.elfmcys.ysm.proto.network.PackCoverFragment;
import com.elfmcys.ysm.proto.network.PresentationPageRequest;
import com.elfmcys.ysm.proto.network.PreviewFragment;
import com.elfmcys.ysm.proto.network.ResourceTransferCancel;
import com.elfmcys.ysm.proto.network.ResourceTransferFailure;
import com.elfmcys.ysm.proto.network.SelectModelRequest;
import com.elfmcys.ysm.proto.network.SelectModelResult;
import com.elfmcys.ysm.proto.network.SelectionStatus;
import com.elfmcys.ysm.proto.network.ServerHello;
import com.elfmcys.ysm.proto.network.SessionDecision;
import com.elfmcys.ysm.proto.network.SessionDeltaFragment;
import com.elfmcys.ysm.proto.network.SessionFullFragment;
import com.elfmcys.ysm.proto.network.SessionResponse;
import com.elfmcys.ysm.util.ProtoBytes;
import java.util.HashSet;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.NetworkManager;
import us.hebi.quickbuf.ProtoMessage;

/** Typed model-session handlers; game-state publication is gated onto the owner thread. */
public final class SessionProtocolHandler {
    private SessionProtocolHandler() {
    }

    public static void sendServerHello(EntityPlayerMP player) {
        if (!NetworkHandler.isPlayerChannelPresent(player)) {
            return;
        }
        var requestedSyncRoaming = !ServerConfig.LOW_BANDWIDTH_USAGE;
        var session = ServerModelService.instance().offerSession(player, requestedSyncRoaming);
        if (!session.pending()) {
            return;
        }
        NetworkHandler.sendToClientPlayer(ServerHello.newBuilder()
                .setProtocolVersion(ProtocolVersion.TRANSPORT_VERSION)
                .setSyncRoaming(session.syncRoaming()).build(), player);
    }

    public static void handleServerHello(NetworkPayload<ServerHello> payload,
                                         Supplier<NetworkEvent.Context> contextSupplier) {
        try (payload) {
            requireNoAttachment(payload, "ServerHello");
            var message = payload.protobuf();
            var context = contextSupplier.get();
            var connection = context.getNetworkManager();
            context.enqueueWork(() -> ClientSessionRuntime.runIfCurrent(connection, () -> {
                var response = ClientSessionRuntime.onServerHello(
                        connection, message.protocolVersion(), message.syncRoaming()).orElse(null);
                if (response == null) {
                    return;
                }
                NetworkHandler.sendToServer(
                        SessionResponse.newBuilder()
                                .setDecision(response.accepted()
                                        ? com.elfmcys.ysm.proto.network.SessionDecision
                                        .SESSION_DECISION_ACCEPT
                                        : com.elfmcys.ysm.proto.network.SessionDecision
                                        .SESSION_DECISION_DECLINE).build());
                if (response.accepted()) {
                    ClientSessionRuntime.commitAcceptedSession(
                            connection, message.syncRoaming());
                }
            }));
        }
    }

    public static void handleSessionResponse(
            NetworkPayload<SessionResponse> payload,
            Supplier<NetworkEvent.Context> contextSupplier) {
        try (payload) {
            requireNoAttachment(payload, "SessionResponse");
            var context = contextSupplier.get();
            var sender = context.getSender();
            if (sender == null) {
                return;
            }
            var connection = context.getNetworkManager();
            var service = ServerModelService.current().orElse(null);
            var owner = service == null ? null
                    : service.session(sender, connection).orElse(null);
            if (owner != null) {
                var message = payload.protobuf();
                context.enqueueWork(() -> service.runIfCurrent(sender, connection, owner,
                        () -> acceptSession(sender, service, owner, message)));
            }
        }
    }

    public static void handleSessionFullFragment(
            NetworkPayload<SessionFullFragment> payload,
            Supplier<NetworkEvent.Context> contextSupplier) {
        try (payload) {
            requireNoAttachment(payload, "SessionFullFragment");
            var message = payload.protobuf();
            var context = contextSupplier.get();
            var connection = context.getNetworkManager();
            context.enqueueWork(() -> ClientSessionRuntime.acceptSessionFullFragment(
                    connection, message));
        }
    }

    public static void handleSessionDeltaFragment(
            NetworkPayload<SessionDeltaFragment> payload,
            Supplier<NetworkEvent.Context> contextSupplier) {
        try (payload) {
            requireNoAttachment(payload, "SessionDeltaFragment");
            var message = payload.protobuf();
            var context = contextSupplier.get();
            var connection = context.getNetworkManager();
            context.enqueueWork(() -> ClientSessionRuntime.acceptSessionDeltaFragment(
                    connection, message));
        }
    }

    public static void handleMetadataPrefixRequest(
            NetworkPayload<MetadataPrefixRequest> payload,
            Supplier<NetworkEvent.Context> contextSupplier) {
        try (payload) {
            requireNoAttachment(payload, "MetadataPrefixRequest");
            var request = payload.protobuf();
            var context = contextSupplier.get();
            var sender = context.getSender();
            if (sender == null) {
                return;
            }
            var connection = context.getNetworkManager();
            var service = ServerModelService.current().orElse(null);
            var owner = service == null ? null
                    : service.session(sender, connection).orElse(null);
            if (owner != null) {
                context.enqueueWork(() ->
                        service.acceptMetadataPrefixRequest(
                                sender, connection, owner, request));
            }
        }
    }

    public static void handleModelChunkRequest(
            NetworkPayload<ModelChunkRequest> payload,
            Supplier<NetworkEvent.Context> contextSupplier) {
        try (payload) {
            requireNoAttachment(payload, "ModelChunkRequest");
            var request = payload.protobuf();
            var context = contextSupplier.get();
            var sender = context.getSender();
            if (sender == null) {
                return;
            }
            var connection = context.getNetworkManager();
            var service = ServerModelService.current().orElse(null);
            var owner = service == null ? null
                    : service.session(sender, connection).orElse(null);
            if (owner != null) {
                context.enqueueWork(() ->
                        service.acceptModelChunkRequest(sender, connection, owner, request));
            }
        }
    }

    public static void handlePresentationPageRequest(
            NetworkPayload<PresentationPageRequest> payload,
            Supplier<NetworkEvent.Context> contextSupplier) {
        try (payload) {
            requireNoAttachment(payload, "PresentationPageRequest");
            var request = payload.protobuf();
            var context = contextSupplier.get();
            var sender = context.getSender();
            if (sender == null) {
                return;
            }
            var connection = context.getNetworkManager();
            var service = ServerModelService.current().orElse(null);
            var owner = service == null ? null
                    : service.session(sender, connection).orElse(null);
            if (owner != null) {
                context.enqueueWork(() ->
                        service.acceptPresentationPageRequest(
                                sender, connection, owner, request));
            }
        }
    }

    public static void handleResourceTransferCancel(
            NetworkPayload<ResourceTransferCancel> payload,
            Supplier<NetworkEvent.Context> contextSupplier) {
        try (payload) {
            requireNoAttachment(payload, "ResourceTransferCancel");
            var context = contextSupplier.get();
            var sender = context.getSender();
            if (sender == null) {
                return;
            }
            var connection = context.getNetworkManager();
            var service = ServerModelService.current().orElse(null);
            var owner = service == null ? null
                    : service.session(sender, connection).orElse(null);
            if (owner != null) {
                var transferId = payload.protobuf().dataTransferId();
                context.enqueueWork(() ->
                        service.cancelResourceTransfer(
                                sender, connection, owner, transferId));
            }
        }
    }

    public static void handleResourceTransferFailure(
            NetworkPayload<ResourceTransferFailure> payload,
            Supplier<NetworkEvent.Context> contextSupplier) {
        try (payload) {
            requireNoAttachment(payload, "ResourceTransferFailure");
            var message = payload.protobuf();
            var context = contextSupplier.get();
            var connection = context.getNetworkManager();
            context.enqueueWork(() -> ClientSessionRuntime.acceptResourceTransferFailure(
                    connection, message));
        }
    }

    public static void handleMetadataPrefixFragment(
            NetworkPayload<MetadataPrefixFragment> payload,
            Supplier<NetworkEvent.Context> contextSupplier) {
        try (payload) {
            requireNoAttachment(payload, "MetadataPrefixFragment");
            var message = payload.protobuf();
            var context = contextSupplier.get();
            var connection = context.getNetworkManager();
            context.enqueueWork(() -> ClientSessionRuntime.acceptMetadataPrefixFragment(
                    connection, message));
        }
    }

    public static void handleChunkFragment(
            NetworkPayload<ChunkFragment> payload,
            Supplier<NetworkEvent.Context> contextSupplier) {
        var message = payload.protobuf();
        var context = contextSupplier.get();
        var connection = context.getNetworkManager();
        var data = payload.raw().orElseThrow(() ->
                new IllegalArgumentException("ChunkFragment requires an attachment")).acquire();
        payload.close();
        context.enqueueWork(() -> {
            try (data) {
                ClientSessionRuntime.acceptChunkFragment(connection, message, data);
            }
        });
    }

    public static void handlePreviewFragment(
            NetworkPayload<PreviewFragment> payload,
            Supplier<NetworkEvent.Context> contextSupplier) {
        handlePresentationFragment(payload, contextSupplier,
                ClientSessionRuntime::acceptPreviewFragment);
    }

    public static void handleIconFragment(
            NetworkPayload<IconFragment> payload,
            Supplier<NetworkEvent.Context> contextSupplier) {
        handlePresentationFragment(payload, contextSupplier,
                ClientSessionRuntime::acceptIconFragment);
    }

    public static void handlePackCoverFragment(
            NetworkPayload<PackCoverFragment> payload,
            Supplier<NetworkEvent.Context> contextSupplier) {
        handlePresentationFragment(payload, contextSupplier,
                ClientSessionRuntime::acceptPackCoverFragment);
    }

    public static void handleSelectModelRequest(
            NetworkPayload<SelectModelRequest> payload,
            Supplier<NetworkEvent.Context> contextSupplier) {
        try (payload) {
            requireNoAttachment(payload, "SelectModelRequest");
            var context = contextSupplier.get();
            var sender = context.getSender();
            if (sender == null) {
                return;
            }
            var connection = context.getNetworkManager();
            var service = ServerModelService.current().orElse(null);
            var owner = service == null ? null
                    : service.session(sender, connection).orElse(null);
            if (owner != null) {
                var message = payload.protobuf();
                var revision = owner.publicationRevision();
                context.enqueueWork(() -> service.runIfCurrent(sender, connection, owner, () -> {
                    if (revision != owner.publicationRevision()) {
                        NetworkHandler.sendToClientPlayer(SelectModelResult.newBuilder()
                                .setStatus(SelectionStatus.SELECTION_STATUS_INVALID_REQUEST).build(), sender);
                        return;
                    }
                    select(sender, owner, message);
                }));
            }
        }
    }

    public static void handleSelectModelResult(
            NetworkPayload<SelectModelResult> payload,
            Supplier<NetworkEvent.Context> contextSupplier) {
        try (payload) {
            requireNoAttachment(payload, "SelectModelResult");
            var message = payload.protobuf();
            var context = contextSupplier.get();
            var connection = context.getNetworkManager();
            context.enqueueWork(() -> ClientSessionRuntime.runIfCurrent(connection, () -> {
                if (message.status()
                        == SelectionStatus.SELECTION_STATUS_UNSPECIFIED) {
                    YesSteveModel.LOGGER.warn(
                            "Ignoring model selection result with unspecified status");
                }
            }));
        }
    }

    public static void refreshGrants(EntityPlayerMP player) {
        refreshGrants(player, true);
    }

    public static boolean applyCommandSelection(EntityPlayerMP player,
                                                ModelInfoCapability persistence,
                                                Selection.Model selection,
                                                boolean ignoreGrants) {
        var service = ServerModelService.current().orElse(null);
        var session = service == null ? null : service.session(player).orElse(null);
        var intrinsicDefault = session != null && session.serverCatalog()
                .defaultModel().map(ManagedContainer::modelId)
                .filter(selection.modelId()::equals).isPresent();
        if (session != null && session.active() && intrinsicDefault) {
            if (session.select(new Selection.IntrinsicDefault())
                    != ServerModelSession.SelectionResult.ACCEPTED) {
                return false;
            }
        } else if (session != null && session.active()
                && session.selectForced(selection, ignoreGrants)
                != ServerModelSession.SelectionResult.ACCEPTED) {
            return false;
        }
        persistence.setCommandSelection(selection.modelId(), selection.textureId(),
                ignoreGrants && !intrinsicDefault);
        persistence.stopAnimation(player);
        return true;
    }

    private static void refreshGrants(EntityPlayerMP player, boolean publish) {
        var session = ServerModelService.current()
                .flatMap(service -> service.session(player)).orElse(null);
        if (session == null) {
            return;
        }
        var beforeGrants = session.grants();
        var beforeSelection = session.selection();
        var capability = player.getCapability(AuthModelsCapabilityProvider.AUTH_MODELS_CAP, null);
        if (capability != null) {
            session.setGrants(capability.getAuthModels().stream()
                    .filter(session::containsModel).collect(Collectors.toSet()));
            if (beforeSelection instanceof Selection.Model
                    && session.selection() instanceof Selection.IntrinsicDefault) {
                ControlHandler.applyAcceptedModelSelection(player, null, "", publish);
            }
            if (publish && session.hasPublishedCatalog()
                    && !beforeGrants.equals(session.grants())) {
                sendAuthorityDelta(player);
            }
        }
    }

    private static void acceptSession(
            EntityPlayerMP player, ServerModelService service, ServerModelSession session,
            SessionResponse response) {
        if (response.decision()
                == SessionDecision.SESSION_DECISION_DECLINE) {
            session.decline();
            return;
        }
        if (response.decision()
                != SessionDecision.SESSION_DECISION_ACCEPT
                || !session.activate()) {
            return;
        }
        refreshGrants(player, false);
        var serverCatalog = service.catalog().orElseThrow();
        var defaultModelId = serverCatalog.defaultModel()
                .map(ManagedContainer::modelId).orElse(null);
        var capability = player.getCapability(
                ModelInfoCapabilityProvider.MODEL_INFO_CAP, null);
        if (capability != null) {
            if (ModelSelectionService.resolve(capability, serverCatalog).isEmpty()) {
                session.select(new Selection.IntrinsicDefault());
                return;
            }
            var modelId = capability.getModelId();
            if (modelId != null && modelId.equals(defaultModelId)) {
                session.select(new Selection.IntrinsicDefault());
            } else if (modelId != null && session.selectForced(new Selection.Model(
                    modelId, capability.getSelectTexture()), capability.ignoresGrantsFor(modelId))
                    != ServerModelSession.SelectionResult.ACCEPTED) {
                ControlHandler.applyAcceptedModelSelection(player, null, "", false);
            }
        }
        // The intrinsic default is not published as a selectable remote
        // entry, but it must remain in server-side authority for validation,
        // default resolution and player-state reporting.
        var catalog = SessionCollectionPublication.distributableCatalog(serverCatalog.catalog())
                .withIntrinsicDefaultFrom(serverCatalog.catalog());
        var beforeSelection = session.selection();
        final ServerModelSession.CatalogTransition transition;
        try {
            transition = session.commitCatalog(catalog);
        } catch (RuntimeException invalidPublication) {
            YesSteveModel.LOGGER.error(
                    "Failed to commit initial model-session authority for {}",
                    player.getGameProfile().getName(), invalidPublication);
            return;
        }
        if (beforeSelection instanceof Selection.Model
                && transition.current().selection() instanceof Selection.IntrinsicDefault) {
            ControlHandler.applyAcceptedModelSelection(player, null, "", false);
        }
        PlayerStateHandler.sendAuthoritativeFull(player, false);
        sendPublication(player, service, session,
                SessionCollectionPublication.fullFragments(transition.current(),
                        session.allocatePublicationId()),
                "initial model-session publication");
    }

    public static void publishCatalog(EntityPlayerMP player, CatalogSnapshot globalCatalog) {
        var service = ServerModelService.current().orElse(null);
        var session = service == null ? null : service.session(player).orElse(null);
        if (service == null || session == null || !session.active()
                || !session.hasPublishedCatalog()) {
            return;
        }
        var requestedGrants = new HashSet<Hash256>();
        var authModels = player.getCapability(
                AuthModelsCapabilityProvider.AUTH_MODELS_CAP, null);
        if (authModels != null) requestedGrants.addAll(authModels.getAuthModels());
        // Keep the process-resident intrinsic default in this connection's
        // authority even though it is intentionally omitted from wire
        // publication.
        var catalog = SessionCollectionPublication.distributableCatalog(globalCatalog)
                .withIntrinsicDefaultFrom(globalCatalog);
        var previousSelection = session.selection();
        final ServerModelSession.CatalogTransition transition;
        try {
            transition = session.commitCatalog(catalog, requestedGrants);
        } catch (RuntimeException invalidPublication) {
            YesSteveModel.LOGGER.error("Failed to commit model-session authority for {}",
                    player.getGameProfile().getName(), invalidPublication);
            return;
        }
        var modelInfo = player.getCapability(ModelInfoCapabilityProvider.MODEL_INFO_CAP, null);
        // Resolve against the authority just committed for this connection,
        // not against the process-global reload source.  The latter can be
        // newer/different while a publication transition is being assembled.
        if (modelInfo != null) ModelSelectionService.resolve(modelInfo, session.serverCatalog());
        if (previousSelection instanceof Selection.Model
                && transition.current().selection() instanceof Selection.IntrinsicDefault) {
            ControlHandler.applyAcceptedModelSelection(player, null, "");
        }
        if (!SessionCollectionPublication.hasDelta(transition)) {
            return;
        }
        var transferId = session.allocatePublicationId();
        sendPublication(player, service, session,
                SessionCollectionPublication.deltaFragments(transition, transferId),
                "model-session catalog delta");
    }

    private static void sendAuthorityDelta(EntityPlayerMP player) {
        var service = ServerModelService.current().orElse(null);
        var session = service == null ? null : service.session(player).orElse(null);
        if (service == null || session == null || !session.active()
                || !session.hasPublishedCatalog()) {
            return;
        }
        var transferId = session.allocatePublicationId();
        sendPublication(player, service, session,
                SessionCollectionPublication.authorityDeltaFragments(
                        session.authority(), transferId),
                "model-session authority delta");
    }

    private static void sendPublication(
            EntityPlayerMP player, ServerModelService service, ServerModelSession session,
            List<? extends ProtoMessage<?>> messages, String description) {
        if (messages.isEmpty()) {
            return;
        }
        SessionPublicationPacket packet = null;
        try {
            packet = new SessionPublicationPacket(messages);
            if (!service.dispatch().enqueue(session, service.transport(player, session),
                    List.of(packet))) {
                packet.close();
                packet = null;
                YesSteveModel.LOGGER.warn("{} was rejected by dispatch admission for {}",
                        description, player.getGameProfile().getName());
            }
        } catch (RuntimeException failure) {
            if (packet != null) {
                packet.close();
            }
            YesSteveModel.LOGGER.warn("Failed to enqueue {} for {}", description,
                    player.getGameProfile().getName(), failure);
        }
    }

    private static <T extends ProtoMessage<T>> void requireNoAttachment(
            NetworkPayload<T> payload, String messageName) {
        if (payload.raw().isPresent()) {
            throw new IllegalArgumentException(messageName + " cannot have an attachment");
        }
    }

    private static <T extends ProtoMessage<T>> void handlePresentationFragment(
            NetworkPayload<T> payload, Supplier<NetworkEvent.Context> contextSupplier,
            PresentationFragmentConsumer<T> consumer) {
        var message = payload.protobuf();
        var context = contextSupplier.get();
        var connection = context.getNetworkManager();
        var data = payload.raw().map(UniBuffer::acquire)
                .orElseGet(() -> ArrayBuffer.allocate(0));
        payload.close();
        context.enqueueWork(() -> {
            try (data) {
                consumer.accept(connection, message, data);
            }
        });
    }

    private static void select(
            EntityPlayerMP player, ServerModelSession session,
            SelectModelRequest request) {
        Selection selection;
        try {
            if (request.hasIntrinsicDefault() && request.intrinsicDefault() && !request.containerId().hasRemaining()) {
                selection = new Selection.IntrinsicDefault();
            } else if (request.hasModelId()
                    && request.modelId().remaining() == Hash256.SIZE
                    && request.containerId().remaining() == Hash256.SIZE) {
                var modelId = new Hash256(ProtoBytes.copy(request.modelId()));
                var container = new Hash256(ProtoBytes.copy(request.containerId()));
                selection = session.findPublished(container)
                        .filter(record -> modelId.equals(record.entry().modelId()))
                        .map(record -> new Selection.Model(modelId, request.textureId())).orElse(null);
            } else {
                selection = null;
            }
        } catch (IllegalArgumentException invalid) {
            selection = null;
        }
        var beforeSelection = session.selection();
        var result = selection == null || !ServerConfig.CAN_SWITCH_MODEL
                ? ServerModelSession.SelectionResult.INVALID_REQUEST : session.select(selection);
        if (result == ServerModelSession.SelectionResult.ACCEPTED) {
            ControlHandler.applyAcceptedModelSelection(player,
                    selection instanceof Selection.Model model ? model.modelId() : null,
                    selection instanceof Selection.Model model ? model.textureId() : "");
        } else if (beforeSelection instanceof Selection.Model
                && session.selection() instanceof Selection.IntrinsicDefault) {
            ControlHandler.applyAcceptedModelSelection(player, null, "");
        }
        NetworkHandler.sendToClientPlayer(SelectModelResult.newBuilder()
                .setStatus(switch (result) {
                    case ACCEPTED -> SelectionStatus.SELECTION_STATUS_ACCEPTED;
                    case UNAUTHORIZED -> com.elfmcys.ysm.proto.network.SelectionStatus
                            .SELECTION_STATUS_UNAUTHORIZED;
                    case NOT_FOUND -> SelectionStatus.SELECTION_STATUS_NOT_FOUND;
                    case INVALID_REQUEST -> com.elfmcys.ysm.proto.network.SelectionStatus
                            .SELECTION_STATUS_INVALID_REQUEST;
                }).build(), player);
    }

    @FunctionalInterface
    private interface PresentationFragmentConsumer<T extends ProtoMessage<T>> {
        void accept(NetworkManager connection, T message,
                    UniBuffer data);
    }
}
