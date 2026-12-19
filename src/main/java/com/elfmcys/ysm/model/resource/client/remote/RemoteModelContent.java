package com.elfmcys.ysm.model.resource.client.remote;

import com.elfmcys.ysm.buffer.BufferType;
import com.elfmcys.ysm.buffer.UniBuffer;
import com.elfmcys.ysm.format.container.AssetContainerView;
import com.elfmcys.ysm.format.schema.file.ChunkDataSource;
import com.elfmcys.ysm.format.schema.model.ModelFileConstant;
import com.elfmcys.ysm.format.schema.model.views.SoundStreamView;
import com.elfmcys.ysm.model.catalog.content.ModelContent;
import com.elfmcys.ysm.model.domain.ModelRepresentation;
import cc.sirrus.ysmlib.v2.CanonicalAssetIdentity;
import java.io.IOException;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** Verified remote metadata with cache-first, on-demand chunk access. */
public final class RemoteModelContent implements ModelContent {
    private final ModelRepresentation representation;
    private final ChunkDataSource chunks;
    private final ChunkDataSource cachedChunks;
    private final RemoteModelStore store;

    RemoteModelContent(ModelRepresentation representation, ChunkDataSource chunks,
                       ChunkDataSource cachedChunks, RemoteModelStore store) {
        this.representation = Objects.requireNonNull(representation, "representation");
        this.chunks = Objects.requireNonNull(chunks, "chunks");
        this.cachedChunks = Objects.requireNonNull(cachedChunks, "cachedChunks");
        this.store = Objects.requireNonNull(store, "store");
    }

    /** The client catalog needs the parsed view and chunk source, not a native server-send buffer.
     * The caller still owns the original representation. */
    public RemoteModelContent withoutMetadataPrefix() {
        return new RemoteModelContent(representation.withoutMetadataPrefix(), chunks, cachedChunks, store);
    }

    @Override
    public ModelRepresentation representation() {
        return representation;
    }

    /** Canonical V2 identity for this immutable metadata representation. The
     * publication revision is supplied by the owning session. The container
     * identity is the authoritative BLAKE3-256 fingerprint. */
    public CanonicalAssetIdentity canonicalIdentity(long revision) {
        var view=representation.view();
        return new CanonicalAssetIdentity(
                representation.modelId().toString(),
                representation.containerId().toString(),
                representation.modelId().toString(),
                revision,
                view.schema().name(),
                view.getMetadata().originVersion(),
                "blake3:" + representation.containerId());
    }

    @Override
    public ChunkDataSource chunks() {
        return chunks;
    }

    public <T> CompletableFuture<T> loadRenderTarget(
            BooleanSupplier cancelled, String targetId, String textureName,
            RemoteChunkFetcher fetcher, Executor workers,
            Function<ModelContent, T> load) {
        return loadRenderTarget(cancelled, targetId, textureName, fetcher, workers, load, ignored -> {});
    }

    public <T> CompletableFuture<T> loadRenderTarget(
            BooleanSupplier cancelled, String targetId, String textureName,
            RemoteChunkFetcher fetcher, Executor workers,
            Function<ModelContent, T> load, java.util.function.Consumer<T> discard) {
        return store.loadRenderTarget(
                this, targetId, textureName, cancelled, fetcher, workers, load, discard);
    }

    public <T> CompletableFuture<T> loadSound(
            BooleanSupplier cancelled, SoundStreamView sound,
            RemoteChunkFetcher fetcher, Executor workers,
            Function<ModelContent, T> load, java.util.function.Consumer<T> discard) {
        Objects.requireNonNull(sound, "sound");
        return store.loadChunks(this, cancelled, fetcher, workers,
                List.of(sound.chunkInfo()), load, discard);
    }

    public void publish(AssetContainerView.ChunkInfo chunk, UniBuffer bytes) throws IOException {
        store.publishChunk(canonicalIdentity(0), chunk, bytes);
    }

    /** Opens this exact representation only when every lazy chunk is cached and verified. */
    public Optional<ModelContent> openCached(BooleanSupplier cancelled) {
        Objects.requireNonNull(cancelled, "cancelled");
        var asset = representation.view().getFileView().getAssetView();
        var manifest = Objects.requireNonNull(
                asset.getChunkInfo(ModelFileConstant.MANIFEST_CHUNK_NAME), "manifest");
        var metadataEnd = Math.addExact(manifest.offset(), manifest.size());
        var lazyChunks = asset.getChunkTable().values().stream()
                .filter(chunk -> chunk.offset() >= metadataEnd)
                .sorted(Comparator.comparingInt(
                                AssetContainerView.ChunkInfo::offset)
                        .thenComparing(
                                AssetContainerView.ChunkInfo::type))
                .toList();

        try {
            for (var chunk : lazyChunks) {
                try (var ignored = cachedChunks.readStoredVerified(chunk, BufferType.ARRAY)) {
                    if (cancelled.getAsBoolean()) {
                        throw new CancellationException(
                                "Cached model verification was cancelled");
                    }
                }
            }
            return cancelled.getAsBoolean()
                    ? Optional.empty()
                    : Optional.of(new CachedModelContent(representation, cachedChunks));
        } catch (IOException | CancellationException unavailable) {
            return Optional.empty();
        }
    }

    RemoteModelContent withChunks(ChunkDataSource source) {
        return new RemoteModelContent(representation, source, cachedChunks, store);
    }

    private record CachedModelContent(ModelRepresentation representation,
                                      ChunkDataSource chunks) implements ModelContent {
    }
}
