package com.elfmcys.ysm.network.forge;

import com.elfmcys.ysm.YesSteveModel;
import com.elfmcys.ysm.buffer.UniBuffer;
import com.elfmcys.ysm.config.ClientConfig;
import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.model.domain.ModelFileIdentity;
import com.elfmcys.ysm.model.resource.client.remote.RemotePresentationFetcher;
import com.elfmcys.ysm.model.service.ClientModelService;
import com.elfmcys.ysm.model.session.client.ClientModelSession;
import com.elfmcys.ysm.model.session.client.RemoteCatalogActivation;
import com.elfmcys.ysm.model.session.client.state.ActivationSnapshot;
import com.elfmcys.ysm.model.session.client.state.RemotePublicationSnapshot;
import cc.sirrus.ysmlib.v2.sync.RevisionToken;
import com.elfmcys.ysm.network.NetworkHandler;
import com.elfmcys.ysm.network.protocol.NegotiatedSessionPolicy;
import com.elfmcys.ysm.proto.network.ChunkFragment;
import com.elfmcys.ysm.proto.network.IconFragment;
import com.elfmcys.ysm.proto.network.MetadataPrefixFragment;
import com.elfmcys.ysm.proto.network.PackCoverFragment;
import com.elfmcys.ysm.proto.network.PreviewFragment;
import com.elfmcys.ysm.proto.network.ResourceTransferFailure;
import com.elfmcys.ysm.proto.network.SessionDeltaFragment;
import com.elfmcys.ysm.proto.network.SessionFullFragment;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import net.minecraft.client.Minecraft;
import net.minecraft.network.NetworkManager;
import net.minecraft.util.text.TextComponentTranslation;

/**
 * Connection-scoped owner of the one current client model session.
 */
public final class ClientSessionRuntime {
    private static ConnectionState current;

    private ClientSessionRuntime() {
    }

    public static synchronized ClientModelSession beginConnection(NetworkManager connection) {
        Objects.requireNonNull(connection, "connection");
        closeCurrent();

        var models = ClientModelService.instance();
        var sessionOwner = models.beginConnection();
        final ClientModelSession session;
        try {
            var requestedMode = ClientConfig.NETWORK_SESSION_MODE;
            session = new ClientModelSession(requestedMode,
                    NetworkHandler.isChannelPresent(connection), models.catalog().catalog());
        } catch (Throwable failure) {
            models.disconnect(sessionOwner);
            throw failure;
        }
        var owner = new ConnectionState(
                connection, session, ClientSessionRuntime::sendCatalogDeltaFailureNotice,
                sessionOwner);
        current = owner;
        if (session.state() == ClientModelSession.State.NEGOTIATING) {
            owner.collectionPublication = new SessionCollectionPublication.Receiver(
                    SessionCollectionPublication.defaultAnimations());
            owner.assetTransfer = new ClientAssetTransfer(session);
            try {
                owner.activation = models.beginRemoteActivation(
                        owner.assetTransfer, owner.assetTransfer, sessionOwner);
            } catch (IOException | RuntimeException failure) {
                closeCurrent();
                throw new IllegalStateException("Failed to open remote model store", failure);
            }
        }
        if (!Minecraft.getMinecraft().isSingleplayer()) {
            owner.startMissingServerNotice();
        }
        return session;
    }

    public static synchronized ClientModelSession session() {
        if (current == null) {
            throw new IllegalStateException("No client model session");
        }
        return current.session;
    }

    static synchronized Optional<BusinessSession> businessSession() {
        return current == null ? Optional.empty() : Optional.ofNullable(current.businessSession);
    }

    static synchronized boolean canRequestSelection(Hash256 modelId, String texture) {
        return current != null && current.businessSession != null
                && current.session.canRequestSelection(modelId, texture);
    }

    /** A repacked local file may back a different network container for the same model. */
    public static synchronized ModelFileIdentity publicationIdentity(ModelFileIdentity local) {
        var identity = publishedIdentity(local.modelId());
        return identity == null ? local : identity;
    }

    static synchronized ModelFileIdentity publishedIdentity(Hash256 hash) {
        if (hash == null || current == null || current.closed) return null;
        return current.session.remoteSnapshot().map(snapshot -> snapshot.entries().get(hash))
                .map(entry -> entry.identity()).orElse(null);
    }

    public static synchronized Optional<ClientModelSession.State> state() {
        return current == null ? Optional.empty() : Optional.of(current.session.state());
    }

    public static synchronized Optional<Set<Hash256>>
    authoritativeGrants() {
        if (current == null || current.session.state() == ClientModelSession.State.LOCAL
                || current.session.state() == ClientModelSession.State.CLOSED) {
            return Optional.empty();
        }
        return Optional.of(current.session.remoteSnapshot()
                .map(RemotePublicationSnapshot::grants)
                .orElseGet(Set::of));
    }

    public static synchronized boolean runIfCurrent(NetworkManager connection, Runnable action) {
        Objects.requireNonNull(action, "action");
        if (current == null || current.connection != connection || current.closed) {
            return false;
        }
        action.run();
        return true;
    }

    static synchronized Optional<ClientModelSession.Response> onServerHello(
            NetworkManager connection, String transportVersion, boolean syncRoaming) {
        var owner = owner(connection);
        if (owner == null) {
            return Optional.empty();
        }
        var response = owner.session.onServerHello(transportVersion, syncRoaming);
        if (owner.session.state() == ClientModelSession.State.INTRINSIC_DEFAULT_ONLY) {
            failProtocolSession(owner);
            return response;
        }
        return response;
    }

    static synchronized void commitAcceptedSession(
            NetworkManager connection, boolean syncRoaming) {
        var owner = owner(connection);
        if (owner == null || owner.businessSession != null) {
            return;
        }
        owner.businessSession = new BusinessSession(
                connection, PlayerStateSessionPolicy.create(syncRoaming));
    }

    static synchronized void acceptSessionFullFragment(
            NetworkManager connection, SessionFullFragment message) {
        var owner = owner(connection);
        if (owner == null || owner.collectionPublication == null) {
            return;
        }
        applyCollectionResult(owner, message.transferId(),
                owner.collectionPublication.acceptFull(message,
                        owner.session.remoteSnapshot().orElse(null)));
    }

    static synchronized void acceptSessionDeltaFragment(
            NetworkManager connection, SessionDeltaFragment message) {
        var owner = owner(connection);
        if (owner == null || owner.collectionPublication == null) {
            return;
        }
        applyCollectionResult(owner, message.transferId(),
                owner.collectionPublication.acceptDelta(message,
                        owner.session.remoteSnapshot().orElse(null)));
    }

    static synchronized void acceptMetadataPrefixFragment(
            NetworkManager connection, MetadataPrefixFragment message) {
        var owner = owner(connection);
        if (owner != null && owner.assetTransfer != null) {
            owner.assetTransfer.acceptMetadata(message);
        }
    }

    static synchronized void acceptChunkFragment(
            NetworkManager connection, ChunkFragment message,
            UniBuffer data) {
        var owner = owner(connection);
        if (owner != null && owner.assetTransfer != null) {
            owner.assetTransfer.acceptChunk(message, data);
        }
    }

    static synchronized void acceptPreviewFragment(
            NetworkManager connection, PreviewFragment message,
            UniBuffer data) {
        var owner = owner(connection);
        if (owner != null && owner.assetTransfer != null) {
            owner.assetTransfer.acceptPreview(message, data);
        }
    }

    static synchronized void acceptIconFragment(
            NetworkManager connection, IconFragment message,
            UniBuffer data) {
        var owner = owner(connection);
        if (owner != null && owner.assetTransfer != null) {
            owner.assetTransfer.acceptIcon(message, data);
        }
    }

    static synchronized void acceptPackCoverFragment(
            NetworkManager connection, PackCoverFragment message,
            UniBuffer data) {
        var owner = owner(connection);
        if (owner != null && owner.assetTransfer != null) {
            owner.assetTransfer.acceptPackCover(message, data);
        }
    }

    private static void applyCollectionResult(
            ConnectionState owner, long transferId,
            SessionCollectionPublication.Result result) {
        if (result.status() == SessionCollectionPublication.Status.PENDING) {
            return;
        }
        if (result.status() == SessionCollectionPublication.Status.INTRINSIC_INVALID) {
            YesSteveModel.LOGGER.warn(
                    "Rejecting intrinsically invalid model-session publication transfer={}",
                    transferId, result.cause());
            failCatalogSession(owner);
            notifyCatalogDeltaFailure(owner.connection, result.status());
            return;
        }
        if (result.status() == SessionCollectionPublication.Status.BASELINE_DRIFT) {
            YesSteveModel.LOGGER.warn(
                    "Discarding model-session delta for stale baseline transfer={}",
                    transferId, result.cause());
            notifyCatalogDeltaFailure(owner.connection, result.status());
            return;
        }
        try {
            if (result.status() == SessionCollectionPublication.Status.FULL) {
                owner.session.publishFull(result.publication());
                owner.catalogDeltaFailureNotified = false;
            } else {
                if (result.missingRemovals() != 0) {
                    YesSteveModel.LOGGER.debug(
                            "Applied model-session delta with {} already-absent removal(s) transfer={}",
                            result.missingRemovals(), transferId);
                }
                owner.session.publishPublication(result.publication());
            }
            if (owner.activation == null) {
                throw new IllegalStateException("No remote activation owner");
            }
            activateCurrent(owner, owner.activation);
        } catch (RuntimeException invalid) {
            YesSteveModel.LOGGER.warn(
                    "Failed to publish model-session collection transfer={}",
                    transferId, invalid);
            failCatalogSession(owner);
        }
    }

    static synchronized void notifyCatalogDeltaFailure(
            NetworkManager connection, SessionCollectionPublication.Status status) {
        Objects.requireNonNull(status, "status");
        var owner = owner(connection);
        if (owner == null || owner.catalogDeltaFailureNotified
                || status != SessionCollectionPublication.Status.BASELINE_DRIFT
                && status != SessionCollectionPublication.Status.INTRINSIC_INVALID) {
            return;
        }
        var translationKey = switch (status) {
            case BASELINE_DRIFT -> "message.yes_steve_model.client.catalog_delta_drift";
            case INTRINSIC_INVALID -> "message.yes_steve_model.client.catalog_delta_invalid";
            default -> throw new AssertionError("handled above");
        };
        owner.catalogDeltaFailureNotified = true;
        try {
            owner.catalogDeltaFailureNotice.accept(translationKey);
        } catch (RuntimeException failure) {
            YesSteveModel.LOGGER.warn(
                    "Failed to show model-session delta failure notice", failure);
        }
    }

    private static void sendCatalogDeltaFailureNotice(String translationKey) {
        var player = Minecraft.getMinecraft().player;
        if (player != null) {
            player.sendMessage(new TextComponentTranslation(translationKey));
        }
    }

    static synchronized void acceptResourceTransferFailure(
            NetworkManager connection, ResourceTransferFailure failure) {
        var owner = owner(connection);
        if (owner != null && owner.assetTransfer != null) {
            owner.assetTransfer.fail(failure);
        }
    }

    private static void activateCurrent(
            ConnectionState connection, RemoteCatalogActivation activation) {
        var ticket = connection.session.activationTicket();
        var snapshot = ticket.snapshot();
        var expectedRevision = ticket.revision();
        // Do not publish a ticket snapshot before the connection/revision
        // fence has been checked.  The catalog listener is allowed to run
        // synchronously and can replace the connection while handling an
        // earlier publication.
        if (!isActivationCurrent(connection, activation, expectedRevision)) return;
        ClientModelService.instance().publishSessionActivation(snapshot);
        // Publication listeners can synchronously change the connection or revision.
        if (!isActivationCurrent(connection, activation, expectedRevision)) return;
        var next = activation.activate(snapshot,
                () -> isActivationCurrent(connection, activation, expectedRevision));
        if (!isActivationCurrent(connection, activation, expectedRevision)) {
            next.cancel(false);
            return;
        }
        // Subscribe first: grant-only revisions still need the same metadata flight.
        var previous = connection.activationSubscription;
        connection.activationSubscription = next;
        if (previous != null) previous.cancel(false);
        next.whenComplete((result, failure) -> {
            if (next.isCancelled()) return;
            Minecraft.getMinecraft().addScheduledTask(() ->
                    completeActivation(connection, activation, next, expectedRevision, result, failure));
        });
    }

    private static boolean isActivationCurrent(ConnectionState connection, RemoteCatalogActivation activation,
                                               RevisionToken expectedRevision) {
        return current == connection && !connection.closed && connection.activation == activation
                && connection.session.revision() == expectedRevision
                && connection.session.state() == ClientModelSession.State.ACTIVE;
    }

    private static synchronized void completeActivation(
            ConnectionState connection, RemoteCatalogActivation activation,
            CompletableFuture<ActivationSnapshot> subscription, RevisionToken expectedRevision,
            ActivationSnapshot snapshot,
            Throwable failure) {
        if (connection.activationSubscription != subscription
                || !isActivationCurrent(connection, activation, expectedRevision)) return;
        connection.activationSubscription = null;
        if (failure != null) {
            if (!superseded(failure)) {
                failCatalogSession(connection);
            }
            return;
        }
        try {
            if (!connection.session.publishActivation(expectedRevision, snapshot)) return;
            ClientModelService.instance().publishSessionActivation(
                    connection.session.activationSnapshot().orElseThrow());
        } catch (RuntimeException invalid) {
            failCatalogSession(connection);
        }
    }

    static boolean superseded(Throwable failure) {
        for (var current = failure; current != null; current = current.getCause()) {
            if (current instanceof CancellationException) {
                return true;
            }
        }
        return false;
    }

    public static synchronized void reopenCatalog() {
        retryTransient(null);
    }

    private static void retryTransient(Hash256 modelId) {
        if (current == null || current.activation == null
                || current.session.state() != ClientModelSession.State.ACTIVE) {
            return;
        }
        var retries = current.session.retryTransient(modelId);
        if (retries.isEmpty()) {
            return;
        }
        current.activation.restart(retries);
        activateCurrent(current, current.activation);
    }

    public static synchronized CompletableFuture<Void> fetchPresentation(
            List<RemotePresentationFetcher.Member> members,
            RemotePresentationFetcher.PresentationReceiver receiver) {
        if (current == null || current.session.state() != ClientModelSession.State.ACTIVE
                || current.assetTransfer == null) {
            return CompletableFuture.failedFuture(
                    new IOException("No active remote model session"));
        }
        return current.assetTransfer.fetch(members, receiver);
    }

    public static synchronized void failProtocolSession(NetworkManager connection) {
        var owner = owner(connection);
        if (owner != null) {
            failProtocolSession(owner);
        }
    }

    static synchronized void failCatalogSession(NetworkManager connection) {
        var owner = owner(connection);
        if (owner != null) {
            failCatalogSession(owner);
        }
    }

    public static synchronized void disconnect(NetworkManager connection) {
        if (current != null && current.connection == connection) {
            closeCurrent();
        }
    }

    private static ConnectionState owner(NetworkManager connection) {
        return current != null && current.connection == connection && !current.closed
                ? current : null;
    }

    private static void failProtocolSession(ConnectionState owner) {
        owner.businessSession = null;
        failCatalogSession(owner);
    }

    private static void failCatalogSession(ConnectionState owner) {
        if (current != owner || owner.closed) {
            return;
        }
        owner.session.failCompleteTransfer();
        ClientModelService.current().ifPresent(ClientModelService::failRemoteCatalog);
        owner.closeCatalogOwners();
    }

    private static boolean closeCurrent() {
        var owner = current;
        current = null;
        if (owner == null) {
            return false;
        }
        try {
            owner.close();
        } finally {
            try {
                ClientProtocolGateway.resetWorld();
            } finally {
                ClientModelService.instance().disconnect(owner.sessionOwner);
            }
        }
        return true;
    }

    private static final class ConnectionState implements AutoCloseable {
        private final NetworkManager connection;
        private final ClientModelSession session;
        private final Consumer<String> catalogDeltaFailureNotice;
        private final Object sessionOwner;
        private BusinessSession businessSession;
        private SessionCollectionPublication.Receiver collectionPublication;
        private ClientAssetTransfer assetTransfer;
        private RemoteCatalogActivation activation;
        private CompletableFuture<ActivationSnapshot> activationSubscription;
        private Thread missingServerNotice;
        private boolean catalogDeltaFailureNotified;
        private volatile boolean closed;

        private ConnectionState(NetworkManager connection, ClientModelSession session,
                                Consumer<String> catalogDeltaFailureNotice,
                                Object sessionOwner) {
            this.connection = connection;
            this.session = session;
            this.catalogDeltaFailureNotice = Objects.requireNonNull(
                    catalogDeltaFailureNotice, "catalogDeltaFailureNotice");
            this.sessionOwner = Objects.requireNonNull(sessionOwner, "sessionOwner");
        }

        private void startMissingServerNotice() {
            missingServerNotice = new Thread(() -> {
                try {
                    Thread.sleep(60_000);
                } catch (InterruptedException ignored) {
                    return;
                }
                if (closed) {
                    return;
                }
                Minecraft.getMinecraft().addScheduledTask(() -> runIfCurrent(connection, () -> {
                    var player = Minecraft.getMinecraft().player;
                    if (player != null && player.connection.getNetworkManager().isChannelOpen()
                            && session.state() == ClientModelSession.State.LOCAL
                            && !NetworkHandler.isChannelPresent(connection)) {
                        player.sendMessage(new TextComponentTranslation(
                                "message.yes_steve_model.client.server_not_found"));
                    }
                }));
            }, "YSM Missing Server Notice");
            missingServerNotice.setDaemon(true);
            missingServerNotice.start();
        }

        private void closeMissingServerNotice() {
            var producer = missingServerNotice;
            missingServerNotice = null;
            if (producer == null) {
                return;
            }
            producer.interrupt();
            var interrupted = false;
            while (producer.isAlive()) {
                try {
                    producer.join();
                } catch (InterruptedException ignored) {
                    interrupted = true;
                }
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        private void closeCatalogOwners() {
            var transfer = assetTransfer;
            var owner = activation;
            var publication = collectionPublication;
            assetTransfer = null;
            activation = null;
            collectionPublication = null;
            var subscription = activationSubscription;
            activationSubscription = null;
            if (subscription != null) subscription.cancel(false);
            if (transfer != null) {
                transfer.close();
            }
            if (owner != null) {
                owner.close();
            }
            if (publication != null) {
                publication.clear();
            }
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            businessSession = null;
            try {
                closeMissingServerNotice();
            } finally {
                try {
                    closeCatalogOwners();
                } finally {
                    session.close();
                }
            }
        }
    }

    record BusinessSession(NetworkManager connection, NegotiatedSessionPolicy policy) {
        BusinessSession {
            Objects.requireNonNull(connection, "connection");
            Objects.requireNonNull(policy, "policy");
        }
    }
}
