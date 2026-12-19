package com.elfmcys.ysm.model.session.client;

import cc.sirrus.ysmlib.v2.sync.RevisionToken;
import com.elfmcys.ysm.model.catalog.snapshot.CatalogAccess;
import com.elfmcys.ysm.model.catalog.snapshot.CatalogSnapshot;
import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.model.session.client.state.ActivationFailure;
import com.elfmcys.ysm.model.session.client.state.ActivationSnapshot;
import com.elfmcys.ysm.model.session.client.state.RemotePublicationSnapshot;
import com.elfmcys.ysm.network.protocol.ProtocolVersion;
import com.elfmcys.ysm.network.session.SessionMode;
import com.elfmcys.ysm.version.VersionCompatibility;

import java.util.Map;
import cc.sirrus.ysmlib.v2.sync.PublicationSession;
import com.elfmcys.ysm.model.session.client.state.PublicationEntry;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Single-owner client authority state. Publication and activation commit on the client thread.
 */
public final class ClientModelSession {
    private final CatalogSnapshot localCatalog;
    private final CatalogSnapshot intrinsicDefault;
    private final PublicationSession<Hash256, PublicationEntry, RemotePublicationSnapshot,
            ActivationSnapshot.State, ActivationSnapshot> session;

    static final Adapter ADAPTER = new Adapter();

    static final class Adapter implements PublicationSession.Adapter<Hash256, PublicationEntry,
            RemotePublicationSnapshot, ActivationSnapshot.State, ActivationSnapshot> {
        public Map<Hash256, PublicationEntry> entries(RemotePublicationSnapshot value) { return value.entries(); }
        public RemotePublicationSnapshot publication(ActivationSnapshot value) { return value.publication(); }
        public Map<Hash256, ActivationSnapshot.State> states(ActivationSnapshot value) { return value.entries(); }
        public ActivationSnapshot.State pending(PublicationEntry entry) { return new ActivationSnapshot.Pending(entry); }
        public ActivationSnapshot.State rebind(PublicationEntry entry, ActivationSnapshot.State state) {
            if (state instanceof ActivationSnapshot.Ready ready) return new ActivationSnapshot.Ready(entry, ready.record());
            if (state instanceof ActivationSnapshot.Failed failed) return new ActivationSnapshot.Failed(entry, failed.failure());
            return pending(entry);
        }
        public boolean terminal(ActivationSnapshot.State state) { return !(state instanceof ActivationSnapshot.Pending); }
        public boolean retryable(ActivationSnapshot.State state) {
            return state instanceof ActivationSnapshot.Failed failed
                    && failed.failure().kind() == ActivationFailure.Kind.TRANSIENT_ACCESS;
        }
        public ActivationSnapshot snapshot(RemotePublicationSnapshot publication, Map<Hash256, ActivationSnapshot.State> states) {
            return new ActivationSnapshot(publication, states);
        }
    }

    public ClientModelSession(SessionMode mode, boolean channelPresent, CatalogSnapshot localCatalog) {
        Objects.requireNonNull(localCatalog, "localCatalog");
        session = new PublicationSession<>(mode == SessionMode.LOCAL, channelPresent, ADAPTER,
                (left, right) -> left != null && right != null
                        && left.identity().equals(right.identity()));
        this.localCatalog = state() == State.LOCAL ? localCatalog : CatalogSnapshot.empty();
        intrinsicDefault = localCatalog.intrinsicDefaultOnly();
    }

    public synchronized RevisionToken revision() { return session.revision(); }
    public synchronized State state() { return State.valueOf(session.phase().name()); }
    public synchronized PublicationSession.Ticket<ActivationSnapshot> activationTicket() { return session.ticket(); }
    public synchronized Optional<Response> onServerHello(String transportVersion, boolean syncRoaming) {
        return session.hello(transportVersion, syncRoaming, version -> VersionCompatibility.isCompatible(
                ProtocolVersion.TRANSPORT_VERSION, version, String::equals)).map(Response::new);
    }

    public synchronized void publishFull(RemotePublicationSnapshot snapshot) { session.publish(snapshot, true); }
    public synchronized void publishPublication(RemotePublicationSnapshot snapshot) { session.publish(snapshot, false); }
    public synchronized void publishActivation(ActivationSnapshot snapshot) {
        if (!session.activate(session.revision(), snapshot)) throw new IllegalStateException("Inactive session");
    }
    public synchronized boolean publishActivation(RevisionToken revision, ActivationSnapshot snapshot) {
        return session.activate(revision, snapshot);
    }
    public synchronized Set<Hash256> retryTransient(Hash256 modelId) { return session.retry(modelId); }
    public synchronized void failCompleteTransfer() { session.fail(); }
    public synchronized void close() { session.close(); }

    public synchronized Optional<RemotePublicationSnapshot> remoteSnapshot() {
        return session.snapshot().map(ActivationSnapshot::publication);
    }
    public synchronized Optional<ActivationSnapshot> activationSnapshot() { return session.snapshot(); }

    /** Check the same activation and grant snapshot immediately before a delayed switch. */
    public synchronized boolean canRequestSelection(Hash256 modelId, String texture) {
        if (state() != State.ACTIVE) return false;
        if (modelId == null) return true;
        var active = activationSnapshot().orElse(null);
        if (active == null) return false;
        var entry = active.entries().get(modelId);
        var record = intrinsicDefault.byModelId().get(modelId);
        // The resident default is resolved locally even if a malformed or
        // colliding remote publication contains the same model id.  Keep the
        // selection path consistent with CatalogSnapshot's local-default
        // precedence and never use remote authorization for this model.
        if (record == null && entry != null) {
            if (!(entry instanceof ActivationSnapshot.Ready ready)) return false;
            if (ready.publication().access() == CatalogAccess.AUTHORIZED
                    && !active.publication().grants().contains(modelId)) return false;
            record = ready.record();
        }
        if (record == null) return false;
        var view = record.binding().content().modelFile();
        return view != null && view.playerVariants().contains(texture);
    }

    public synchronized CatalogSnapshot catalog() {
        return switch (state()) {
            case LOCAL -> localCatalog;
            case ACTIVE -> session.ticket().snapshot().readyCatalog()
                    .withIntrinsicDefaultFrom(intrinsicDefault);
            case NEGOTIATING, INTRINSIC_DEFAULT_ONLY -> defaultOnly();
            case CLOSED -> CatalogSnapshot.empty();
        };
    }

    private CatalogSnapshot defaultOnly() {
        return CatalogSnapshot.empty().withIntrinsicDefaultFrom(intrinsicDefault);
    }

    public enum State {
        LOCAL,
        NEGOTIATING,
        ACTIVE,
        INTRINSIC_DEFAULT_ONLY,
        CLOSED
    }

    public record Response(boolean accepted) {
    }
}
