package com.elfmcys.ysm.model.session.client;

import cc.sirrus.ysmlib.v2.sync.ActivationPipeline;
import com.elfmcys.ysm.buffer.ArrayBuffer;
import com.elfmcys.ysm.format.AssetLoadException;
import com.elfmcys.ysm.model.catalog.content.CatalogContentBinding;
import com.elfmcys.ysm.model.catalog.content.ModelContent;
import com.elfmcys.ysm.model.catalog.snapshot.CatalogAccess;
import com.elfmcys.ysm.model.catalog.snapshot.CatalogIndexEntry;
import com.elfmcys.ysm.model.catalog.snapshot.CatalogIndexSnapshot;
import com.elfmcys.ysm.model.catalog.snapshot.CatalogRecord;
import com.elfmcys.ysm.model.catalog.snapshot.CatalogSnapshot;
import com.elfmcys.ysm.model.catalog.source.CatalogModelLocation;
import com.elfmcys.ysm.model.catalog.source.CatalogRootKind;
import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.model.domain.ModelFileIdentity;
import com.elfmcys.ysm.model.domain.ModelPath;
import com.elfmcys.ysm.model.resource.client.remote.RemoteMetadataFetcher;
import com.elfmcys.ysm.model.resource.client.remote.RemoteModelContent;
import com.elfmcys.ysm.model.resource.client.remote.RemoteModelStore;
import com.elfmcys.ysm.model.session.client.state.ActivationFailure;
import com.elfmcys.ysm.model.session.client.state.ActivationSnapshot;
import com.elfmcys.ysm.model.session.client.state.PublicationEntry;
import com.elfmcys.ysm.model.session.client.state.RemotePublicationSnapshot;
import com.elfmcys.ysm.model.storage.ManagedContainer;
import java.io.IOException;
import java.nio.file.FileSystemException;
import java.util.Comparator;
import cc.sirrus.ysmlib.v2.storage.RemoteBatch;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** One connection's active/local/cache/server activation pipeline. */
public final class RemoteCatalogActivation implements AutoCloseable {
    private final Supplier<CatalogIndexSnapshot> localIndex;
    private final RemoteModelStore store;
    private final RemoteMetadataFetcher fetcher;
    private final ActivationPipeline<Hash256, PublicationEntry, RemotePublicationSnapshot,
            ActivationSnapshot.State, ActivationSnapshot, RemoteBatch<Hash256, ModelFileIdentity, byte[]>> pipeline;
    private volatile CatalogSnapshot active;
    private volatile boolean closed;

    public RemoteCatalogActivation(Supplier<CatalogIndexSnapshot> localIndex,
                                   CatalogSnapshot active,
                                   RemoteModelStore store,
                                   RemoteMetadataFetcher fetcher,
                                   Executor workers) {
        this.localIndex = Objects.requireNonNull(localIndex, "localIndex");
        this.active = Objects.requireNonNull(active, "active");
        this.store = Objects.requireNonNull(store, "store");
        this.fetcher = Objects.requireNonNull(fetcher, "fetcher");
        // Publication access/path metadata can change without changing the
        // actual model container. Keep an in-flight V2 transfer for that case;
        // only the canonical model/container identity retires the work.
        pipeline = new ActivationPipeline<>(ClientModelSession.ADAPTER, new MetadataBackend(), workers,
                (left, right) -> left != null && right != null && left.identity().equals(right.identity()));
    }

    public CompletableFuture<ActivationSnapshot> activate(
            RemotePublicationSnapshot publication) {
        return activate(ActivationSnapshot.pending(
                Objects.requireNonNull(publication, "publication")));
    }

    public CompletableFuture<ActivationSnapshot> activate(ActivationSnapshot base) {
        return activate(base, () -> !closed);
    }

    /**
     * Activate for a connection-owned lifetime.  The host supplies the full
     * world/session/entity/owner-token fence; V2 keeps the shared transfer alive
     * for other subscribers but prevents this stale caller from publishing a
     * snapshot after a reconnect, world switch, or appearance replacement.
     */
    public CompletableFuture<ActivationSnapshot> activate(
            ActivationSnapshot base, BooleanSupplier current) {
        Objects.requireNonNull(base, "base");
        if (closed) return CompletableFuture.failedFuture(new CancellationException("Remote catalog activation is closed"));
        var lifetime = Objects.requireNonNull(current, "current");
        var subscription = pipeline.activate(base, () -> !closed && lifetime.getAsBoolean());
        // Keep the successfully resolved snapshot as the next probe source.
        // Clearing it on every completion made a later publication revision
        // reopen/revalidate containers that were already authoritative and
        // discarded usable ready entries when one sibling failed.
        subscription.thenAccept(snapshot -> {
            // A caller-local fence can expire after the shared pipeline has
            // completed.  Do not let that stale completion become the next
            // probe baseline for a later connection/session.
            if (!closed && lifetime.getAsBoolean()) active = snapshot.readyCatalog();
        });
        return subscription;
    }

    public void restart(Set<Hash256> modelIds) {
        if (closed) return;
        pipeline.restart(Objects.requireNonNull(modelIds, "modelIds"));
    }

    // Only newly opened handles are detached. Never close a borrowed local catalog representation.
    private static ActivationSnapshot.Ready ready(PublicationEntry entry, ManagedContainer content) {
        try (var owned = content.representation()) {
            return new ActivationSnapshot.Ready(entry, record(entry, content.withoutMetadataPrefix()));
        }
    }

    private static ActivationSnapshot.Ready ready(PublicationEntry entry, RemoteModelContent content) {
        try (var owned = content.representation()) {
            return new ActivationSnapshot.Ready(entry, record(entry, content.withoutMetadataPrefix()));
        }
    }

    private static ManagedContainer openCandidate(
            BooleanSupplier cancelled,
            CatalogIndexEntry candidate)
            throws AssetLoadException {
        try {
            if (cancelled.getAsBoolean()) {
                throw AssetLoadException.access("Remote catalog activation is closed");
            }
            return ManagedContainer.openIndexed(candidate);
        } catch (AssetLoadException failure) {
            if (failure.reason() == AssetLoadException.Reason.ACCESS) {
                throw failure;
            }
            return null;
        } catch (FileSystemException | SecurityException access) {
            throw AssetLoadException.access(
                    "Failed to access local model candidate: " + candidate.backingFile(),
                    access);
        } catch (IOException | RuntimeException invalidContent) {
            return null;
        }
    }

    private final class MetadataBackend implements ActivationPipeline.Backend<PublicationEntry,
            ActivationSnapshot.State, RemoteBatch<Hash256, ModelFileIdentity, byte[]>> {
        @Override public ActivationSnapshot.State probe(PublicationEntry entry, BooleanSupplier cancelled)
                throws IOException {
            var current = active.byModelId().get(entry.modelId());
            if (current != null && entry.identity().equals(
                    current.binding().content().representation().identity())) {
                return new ActivationSnapshot.Ready(entry, record(entry, current.binding().content()));
            }
            var currentIndex = Objects.requireNonNull(
                    localIndex.get(), "local index supplier returned null");
            var candidates = currentIndex.findCandidates(entry.identity());
            for (var candidate : candidates) {
                if (!candidate.identity().equals(entry.identity())) {
                    continue;
                }
                var content = openCandidate(cancelled, candidate);
                if (content != null) {
                    return ready(entry, content);
                }
            }
            // Never satisfy an authoritative publication with a merely
            // path-compatible or stale candidate.  The identity is the
            // publication contract; using a different local container here
            // would make the activation look ready while rendering bytes from
            // another revision/model.  Older code fell back to the current
            // ManagedContainer and to arbitrary index candidates, which also
            // allowed a cache hit from a previous server to cross the fence.
            var cached = store.probeMetadata(entry.identity());
            if (cached.isPresent()) {
                return ready(entry, cached.orElseThrow());
            }
            return null;
        }

        @Override public CompletableFuture<RemoteBatch<Hash256, ModelFileIdentity, byte[]>> fetch(List<PublicationEntry> missing) {
            var identities = missing.stream().map(PublicationEntry::identity)
                    .sorted(Comparator.comparing(ModelFileIdentity::containerId)).toList();
            return RemoteBatch.fetch(identities, ModelFileIdentity::containerId, IOException::new,
                    receiver -> fetcher.fetchMetadata(identities, (identity, prefix) ->
                            receiver.accept(identity, () -> {
                                byte[] data = new byte[prefix.size()];
                                prefix.nio().duplicate().get(data);
                                return data;
                            })));
        }

        @Override public ActivationSnapshot.State resolve(PublicationEntry entry, RemoteBatch<Hash256, ModelFileIdentity, byte[]> prefixes,
                                                           BooleanSupplier cancelled) throws IOException {
            var prefix = prefixes.find(entry.identity());
            if (prefix == null) throw new IOException("Missing exact metadata prefix");
            if (cancelled.getAsBoolean()) throw new CancellationException();
            return ready(entry, store.commitMetadataPrefix(entry.identity(), ArrayBuffer.borrow(prefix)));
        }

        @Override public ActivationSnapshot.State failure(PublicationEntry entry, Throwable cause) {
            var reason = cause instanceof AssetLoadException asset ? asset.reason()
                    : cause instanceof CancellationException || cause instanceof RejectedExecutionException
                    || cause instanceof FileSystemException || cause instanceof SecurityException
                    ? AssetLoadException.Reason.ACCESS : AssetLoadException.Reason.CONTENT;
            return failed(entry, reason, cause.getMessage());
        }
    }

    private static CatalogRecord record(PublicationEntry entry, ModelContent content) {
        var root = entry.access() == CatalogAccess.AUTHORIZED
                ? CatalogRootKind.AUTH : CatalogRootKind.CUSTOM;
        var location = new CatalogModelLocation(root, new ModelPath(entry.path().value()));
        return new CatalogRecord(location,
                new CatalogContentBinding(entry.modelId(), content));
    }

    private static ActivationSnapshot.Failed failed(
            PublicationEntry entry, AssetLoadException.Reason reason, String message) {
        var kind = reason == AssetLoadException.Reason.ACCESS
                ? ActivationFailure.Kind.TRANSIENT_ACCESS
                : ActivationFailure.Kind.DETERMINISTIC_CONTENT;
        return new ActivationSnapshot.Failed(entry, new ActivationFailure(kind,
                message == null || message.isBlank() ? "Model activation failed" : message));
    }

    @Override public void close() {
        closed = true;
        pipeline.close();
        active = CatalogSnapshot.empty();
    }
}
