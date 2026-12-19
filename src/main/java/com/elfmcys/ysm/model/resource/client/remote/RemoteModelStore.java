package com.elfmcys.ysm.model.resource.client.remote;

import cc.sirrus.ysmlib.v2.storage.RemoteLoads;
import cc.sirrus.ysmlib.v2.storage.RemoteObjectStore;
import cc.sirrus.ysmlib.v2.storage.RemoteCacheBudget;
import cc.sirrus.ysmlib.v2.storage.AtomicObjectStore;
import com.elfmcys.ysm.AssetPaths;
import com.elfmcys.ysm.YesSteveModel;
import com.elfmcys.ysm.buffer.ArrayBuffer;
import com.elfmcys.ysm.buffer.BufferType;
import com.elfmcys.ysm.buffer.UniBuffer;
import com.elfmcys.ysm.format.AssetLoadException;
import com.elfmcys.ysm.format.container.AssetContainerConstant;
import com.elfmcys.ysm.format.container.AssetContainerView;
import com.elfmcys.ysm.format.container.ChunkDecoding;
import com.elfmcys.ysm.format.schema.file.AssetFileConstant;
import com.elfmcys.ysm.format.schema.file.ChunkDataSource;
import com.elfmcys.ysm.format.schema.model.ModelFileConstant;
import com.elfmcys.ysm.format.schema.model.ModelFileView;
import com.elfmcys.ysm.format.schema.model.ModelManifestLookup;
import com.elfmcys.ysm.model.catalog.content.ModelContent;
import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.model.domain.ModelFileIdentity;
import com.elfmcys.ysm.model.domain.ModelRepresentation;
import com.elfmcys.ysm.model.storage.AtomicSharedCache;
import com.elfmcys.ysm.natives.Zstd;
import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import cc.sirrus.ysmlib.v2.storage.RemoteBatch;
import cc.sirrus.ysmlib.v2.CanonicalAssetIdentity;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** Deterministic, index-free cache for verified remote representations. */
public final class RemoteModelStore implements AutoCloseable {
    private final Path root;
    private final RemoteObjectStore objects;
    private final RemoteCacheBudget budget;
    private final CacheReadObserver afterCacheRead;
    private volatile boolean closed;
    private final RemoteLoads<Request, RemoteBatch<String, ChunkKey, byte[]>> loads;

    private record ChunkKey(String type, String encoding, int offset, int size, int decoded,
                            int flags, int alignment, int shift, Hash256 hash) {
        ChunkKey(AssetContainerView.ChunkInfo chunk) {
            this(chunk.type(), chunk.encoding(), chunk.offset(), chunk.size(), chunk.decodeSize(),
                    chunk.flags(), chunk.alignSize(), chunk.alignmentShift(),
                    chunk.hash() == null ? null : new Hash256(chunk.hash()));
        }
    }
    private record Request(ModelFileIdentity identity, RemoteChunkFetcher fetcher, List<ChunkKey> chunks) {
        @Override public boolean equals(Object other) {
            return other instanceof Request request && fetcher == request.fetcher
                    && identity.equals(request.identity) && chunks.equals(request.chunks);
        }
        @Override public int hashCode() { return Objects.hash(identity, System.identityHashCode(fetcher), chunks); }
    }

    public RemoteModelStore(Path root) throws IOException {
        this(root, AtomicSharedCache::moveCommitted, ignored -> { });
    }

    RemoteModelStore(Path root, AtomicMove atomicMove,
                     CacheReadObserver afterCacheRead) throws IOException {
        this.objects = new RemoteObjectStore(root, atomicMove::move);
        this.root = objects.root();
        this.budget = new RemoteCacheBudget(this.root, 2L << 30);
        this.loads = new RemoteLoads<>(budget);
        this.afterCacheRead = Objects.requireNonNull(afterCacheRead, "afterCacheRead");
    }

    public static RemoteModelStore create(Path gameDirectory) throws IOException {
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        return new RemoteModelStore(AssetPaths.remoteRoot(gameDirectory));
    }

    public Path root() {
        return root;
    }

    public synchronized void publishChunk(Hash256 modelId, AssetContainerView.ChunkInfo chunk,
                                          byte[] storedBytes) throws IOException {
        publishChunk(modelId, chunk, ArrayBuffer.borrow(storedBytes));
    }

    public synchronized void publishChunk(Hash256 modelId, AssetContainerView.ChunkInfo chunk,
                                          UniBuffer storedBytes) throws IOException {
        requireOpen();
        Objects.requireNonNull(modelId, "modelId");
        Objects.requireNonNull(chunk, "chunk");
        if (chunk.hash() == null || chunk.hash().length != Hash256.SIZE) {
            throw AssetLoadException.content("Remote chunk has no content hash");
        }
        ChunkDecoding.validateStored(storedBytes, chunk);
        persistVerified(modelId, chunk, storedBytes);
    }

    /** Publish under the same content-addressed identity used by RemoteLoads.
     * The legacy model-only overload remains for migration readers and older
     * callers, but new content instances must use this path. */
    public synchronized void publishChunk(CanonicalAssetIdentity identity,
                                          AssetContainerView.ChunkInfo chunk,
                                          UniBuffer storedBytes) throws IOException {
        requireOpen();
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(chunk, "chunk");
        if (chunk.hash() == null || chunk.hash().length != Hash256.SIZE) {
            throw AssetLoadException.content("Remote chunk has no content hash");
        }
        ChunkDecoding.validateStored(storedBytes, chunk);
        persistVerified(identity, chunk, storedBytes);
    }

    private synchronized void persistVerified(Hash256 modelId, AssetContainerView.ChunkInfo chunk,
                                               UniBuffer storedBytes) throws IOException {
        requireOpen();
        try {
            publishAtomic(
                    chunkPath(modelId, new Hash256(chunk.hash()), chunk.encoding()), storedBytes,
                    temporary -> {
                        try (var persisted = read(temporary, BufferType.NATIVE)) {
                            ChunkDecoding.validateStored(persisted, chunk);
                        }
                        return true;
                    });
        } catch (IOException error) {
            throw AssetLoadException.access("Failed to publish remote chunk", error);
        }
    }

    private synchronized void persistVerified(CanonicalAssetIdentity identity,
                                               AssetContainerView.ChunkInfo chunk,
                                               UniBuffer storedBytes) throws IOException {
        requireOpen();
        try {
            publishAtomic(
                    budget.chunkPath(identity, new Hash256(chunk.hash()).toString(), ChunkDecoding.isZstd(chunk)), storedBytes,
                    temporary -> {
                        try (var persisted = read(temporary, BufferType.NATIVE)) {
                            ChunkDecoding.validateStored(persisted, chunk);
                        }
                        return true;
                    });
        } catch (IOException error) {
            throw AssetLoadException.access("Failed to publish canonical remote chunk", error);
        }
    }

    /** Single-file metadata lookup. This method never calls the network fetcher. */
    public synchronized Optional<RemoteModelContent> probeMetadata(
            ModelFileIdentity identity) throws IOException {
        requireOpen();
        Objects.requireNonNull(identity, "identity");
        var paths = metadataPaths(identity);
        for (int pathIndex = 0; pathIndex < paths.size(); pathIndex++) {
            var path = paths.get(pathIndex);
            try {
                try (var metadataPrefix = read(path, BufferType.NATIVE)) {
                    var verified = validateMetadata(identity, metadataPrefix);
                    budget.accessed(path);
                    if (pathIndex > 0) promoteCanonicalMetadata(identity, verified);
                    return Optional.of(verified);
                }
            } catch (NoSuchFileException missing) {
                // Try the migration path below.
            } catch (AssetLoadException invalid) {
                if (invalid.reason() == AssetLoadException.Reason.ACCESS) {
                    throw invalid;
                }
                // A corrupt canonical object must not hide a still-valid
                // legacy migration object.  The legacy path is probed only
                // after canonical validation fails; if it is the last path,
                // the metadata is genuinely unavailable.
                if (pathIndex + 1 < paths.size()) {
                    continue;
                }
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    /** Best-effort one-way migration; a valid legacy hit must remain usable if
     * the cache directory is temporarily read-only. */
    private void promoteCanonicalMetadata(ModelFileIdentity identity,
                                          RemoteModelContent content) {
        try (var prefix = content.representation().metadataPrefix().orElseThrow()) {
            publishAtomic(budget.metadataPath(content.canonicalIdentity(0)), prefix, temporary -> {
                try (var persisted = read(temporary, BufferType.NATIVE)) {
                    var verified = validateMetadata(identity, persisted);
                    verified.representation().close();
                }
                return true;
            });
        } catch (IOException | RuntimeException migrationFailure) {
            YesSteveModel.LOGGER.debug("Unable to promote legacy remote metadata model={} container={}",
                    identity.modelId(), identity.containerId(), migrationFailure);
        }
    }

    /** Validation completes before the atomic replacement that publishes the new prefix. */
    public synchronized RemoteModelContent commitMetadataPrefix(
            ModelFileIdentity identity, UniBuffer metadataPrefix) throws IOException {
        requireOpen();
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(metadataPrefix, "metadataPrefix");
        if (metadataPrefix.size() <= 0
                || metadataPrefix.size() > AssetContainerConstant.MAX_FILE_SIZE) {
            throw AssetLoadException.content("Remote metadata prefix size is invalid");
        }
        var content = validateMetadata(identity, metadataPrefix);
        try {
            publishAtomic(budget.metadataPath(content.canonicalIdentity(0)), metadataPrefix, temporary -> {
                try (var persisted = read(temporary, BufferType.NATIVE)) {
                    var verified = validateMetadata(identity, persisted);
                    verified.representation().close();
                }
                return true;
            });
        } catch (IOException | SecurityException access) {
            content.representation().close();
            throw AssetLoadException.access("Failed to commit remote metadata prefix", access);
        }
        return content;
    }

    public RemoteModelContent openContent(ModelFileIdentity identity)
            throws IOException {
        return probeMetadata(identity).orElseThrow(() ->
                AssetLoadException.access("Remote metadata is not cached"));
    }

    <T> CompletableFuture<T> loadRenderTarget(
            RemoteModelContent content, String targetId, String textureName,
            BooleanSupplier cancelled, RemoteChunkFetcher fetcher,
            Executor workers, Function<ModelContent, T> load, java.util.function.Consumer<T> discard) {
        return loadChunks(content, cancelled, fetcher, workers,
                () -> renderTargetChunks(content, targetId, textureName), load, discard);
    }

    <T> CompletableFuture<T> loadChunks(
            RemoteModelContent content,
            BooleanSupplier cancelled, RemoteChunkFetcher fetcher,
            Executor workers, List<AssetContainerView.ChunkInfo> chunks,
            Function<ModelContent, T> load, java.util.function.Consumer<T> discard) {
        var immutableChunks = List.copyOf(chunks);
        return loadChunks(content, cancelled, fetcher, workers,
                () -> immutableChunks, load, discard);
    }

    private <T> CompletableFuture<T> loadChunks(
            RemoteModelContent content,
            BooleanSupplier cancelled, RemoteChunkFetcher fetcher,
            Executor workers, ChunkPlan chunks,
            Function<ModelContent, T> load, java.util.function.Consumer<T> discard) {
        Objects.requireNonNull(content, "content");
        Objects.requireNonNull(cancelled, "cancelled");
        Objects.requireNonNull(workers, "workers");
        Objects.requireNonNull(chunks, "chunks");
        Objects.requireNonNull(load, "load");
        Objects.requireNonNull(discard, "discard");
        if (closed) {
            return CompletableFuture.failedFuture(
                    AssetLoadException.access("Remote model store is closed"));
        }
        var identity = content.representation().identity();
        var canonical=content.canonicalIdentity(0);
        return loads.<AssetContainerView.ChunkInfo, T>load(budget.objectGroup(canonical), workers, cancelled,
                retired -> probeChunks(content, chunks.get(), retired),
                missing -> new Request(identity, fetcher, missing.stream().map(ChunkKey::new).toList()),
                missing -> fetcher == null ? CompletableFuture.failedFuture(
                        AssetLoadException.access("Remote chunk fetcher is unavailable")) : fetchBatch(identity, fetcher, missing),
                (missing, batch, abandoned) -> verifyAndPublish(identity.modelId(), canonical, missing, batch, abandoned),
                (missing, batch, retired) -> {
                    if (missing.isEmpty()) return loadIfOpen(content, load, discard);
                    try (var overlay = new VerifiedChunks(content.chunks(), batch)) {
                        return loadIfOpen(content.withChunks(overlay), load, discard);
                    }
                }, discard);
    }

    private <T> T loadIfOpen(ModelContent content, Function<ModelContent, T> load,
                             java.util.function.Consumer<T> discard) {
        if (closed) {
            throw new CompletionException(
                    AssetLoadException.access("Remote model store is closed"));
        }
        T value = load.apply(content);
        if (closed) {
            try {
                discard.accept(value);
            } catch (Throwable discardFailure) {
                throw new CompletionException(new IllegalStateException(
                        "Failed to discard a load completed after remote store shutdown",
                        discardFailure));
            }
            throw new CompletionException(
                    AssetLoadException.access("Remote model store closed during load"));
        }
        return value;
    }

    private static List<AssetContainerView.ChunkInfo> probeChunks(
            RemoteModelContent content, List<AssetContainerView.ChunkInfo> descriptors,
            BooleanSupplier cancelled) throws IOException {
        if (cancelled.getAsBoolean()) {
            throw new CancellationException("Model activation was cancelled");
        }
        var missing = new ArrayList<AssetContainerView.ChunkInfo>();
        for (var chunk : descriptors) {
            if (cancelled.getAsBoolean()) {
                throw new CancellationException("Model activation was cancelled");
            }
            try (var ignored = content.chunks().readStoredVerified(
                    chunk, BufferType.ARRAY)) {
                // A verified hit remains subject to the load's own exact read validation.
            } catch (IOException unavailable) {
                missing.add(chunk);
            }
        }
        if (cancelled.getAsBoolean()) throw new CancellationException("Remote load retired");
        return missing;
    }

    private static List<AssetContainerView.ChunkInfo> renderTargetChunks(
            RemoteModelContent content, String targetId, String textureName)
            throws IOException {
        var view = content.representation().view();
        var target = view.requireRenderTarget(targetId);
        var selected = ModelManifestLookup.chooseTexture(
                view, targetId, textureName);
        var descriptors = new LinkedHashMap<String, AssetContainerView.ChunkInfo>();
        addBlob(descriptors, view, target.descriptor().blobId());
        if (view.schema() == com.elfmcys.ysm.format.schema.model.ModelSchema.MC) {
            var texture = target.textureDescriptor(selected);
            addBlob(descriptors, view, texture.uv().blobId());
            if (texture.hasNormal()) addBlob(descriptors, view, texture.normalUnsafe().blobId());
            if (texture.hasSpecular()) addBlob(descriptors, view, texture.specularUnsafe().blobId());
        }
        var common = view.getManifest().commonAssets();
        if (common.stringsBlobId() > 0) {
            addBlob(descriptors, view, common.stringsBlobId());
        }
        var cpmSource = view.getFileView().getAssetView()
                .getChunkInfo(ModelFileConstant.CPM_SOURCE_CHUNK_NAME);
        if (cpmSource != null) {
            descriptors.putIfAbsent(cpmSource.type(), cpmSource);
        }
        return descriptors.values().stream()
                .sorted(Comparator.comparing(AssetContainerView.ChunkInfo::type))
                .toList();
    }

    private static CompletableFuture<RemoteBatch<String, ChunkKey, byte[]>> fetchBatch(
            ModelFileIdentity identity, RemoteChunkFetcher fetcher,
            List<AssetContainerView.ChunkInfo> missing) {
        return RemoteBatch.fetch(missing.stream().map(ChunkKey::new).toList(), ChunkKey::type,
                AssetLoadException::content, receiver -> fetcher.fetch(identity, missing, (chunk, bytes) -> {
                    var key = new ChunkKey(chunk);
                    if (key.hash() == null || bytes.size() != key.size())
                        throw AssetLoadException.content("Unexpected remote chunk or length");
                    receiver.accept(key, () -> {
                        byte[] data = new byte[bytes.size()];
                        bytes.nio().duplicate().get(data);
                        return data;
                    });
                }));
    }

    private void verifyAndPublish(Hash256 model, CanonicalAssetIdentity canonical, List<AssetContainerView.ChunkInfo> missing,
                                  RemoteBatch<String, ChunkKey, byte[]> batch, BooleanSupplier abandoned) throws IOException {
        batch.verifyAndPublish(missing, ChunkKey::new, abandoned,
                (chunk, bytes) -> ChunkDecoding.validateStored(ArrayBuffer.borrow(bytes), chunk),
                (chunk, bytes) -> {
                    try {
                        persistVerified(canonical, chunk, ArrayBuffer.borrow(bytes));
                    } catch (IOException cacheFailure) {
                        YesSteveModel.LOGGER.warn("Failed to persist verified remote model chunk model={} chunk={}",
                                model, chunk.type(), cacheFailure);
                    }
                });
    }

    /** The batch is shared; never hand out a writable alias of its backing arrays. */
    private static final class VerifiedChunks implements ChunkDataSource, AutoCloseable {
        private final ChunkDataSource fallback;
        private volatile RemoteBatch<String, ChunkKey, byte[]> batch;

        VerifiedChunks(ChunkDataSource fallback, RemoteBatch<String, ChunkKey, byte[]> batch) {
            this.fallback = fallback;
            this.batch = batch;
        }

        private ArrayBuffer stored(AssetContainerView.ChunkInfo chunk) throws IOException {
            var current = batch;
            if (current == null) return null;
            var bytes = current.find(new ChunkKey(chunk));
            return bytes == null ? null : ArrayBuffer.borrow(bytes);
        }

        @Override public UniBuffer readPayload(AssetContainerView.ChunkInfo chunk, BufferType type) throws IOException {
            var bytes = stored(chunk);
            if (bytes == null) return fallback.readPayload(chunk, type);
            if (ChunkDecoding.isZstd(chunk)) return ChunkDecoding.decodeZstd(bytes, chunk, type);
            return type == BufferType.NATIVE ? bytes.acquireNative() : bytes.copy();
        }

        @Override public UniBuffer readStoredVerified(AssetContainerView.ChunkInfo chunk, BufferType type) throws IOException {
            var bytes = stored(chunk);
            if (bytes == null) return fallback.readStoredVerified(chunk, type);
            return type == BufferType.NATIVE ? bytes.acquireNative() : bytes.copy();
        }

        @Override public void close() { batch = null; }
    }

    private static void addBlob(Map<String, AssetContainerView.ChunkInfo> descriptors,
                                ModelFileView view,
                                int blobId) throws IOException {
        var name = AssetFileConstant.BLOB_CHUNK_PREFIX + blobId;
        var chunk = view.getFileView().getAssetView().getChunkInfo(name);
        if (chunk == null) {
            throw AssetLoadException.content("Model activation chunk is missing: " + name);
        }
        descriptors.putIfAbsent(name, chunk);
    }

    @Override
    public void close() {
        synchronized (this) { closed = true; }
        loads.close();
    }

    private void requireOpen() throws IOException {
        if (closed) {
            throw AssetLoadException.access("Remote model store is closed");
        }
    }

    private RemoteModelContent validateMetadata(ModelFileIdentity identity,
                                                UniBuffer metadataPrefix)
            throws IOException {
        try {
            var representation = ModelRepresentation.fromMetadataPrefix(
                    identity, metadataPrefix);
            var asset = representation.view().getFileView().getAssetView();
            if (!identity.containerId().equals(asset.getContainerId())) {
                representation.close();
                throw AssetLoadException.content("Remote metadata container id mismatch");
            }
            var canonical=new CanonicalAssetIdentity(identity.modelId().toString(),identity.containerId().toString(),
                    identity.modelId().toString(),0,representation.view().schema().name(),representation.view().getMetadata().originVersion(),
                    "blake3:"+identity.containerId());
            var chunks = new StoreChunkDataSource(identity, canonical);
            return new RemoteModelContent(representation, chunks, chunks, this);
        } catch (AssetLoadException failure) {
            throw failure;
        } catch (IOException | RuntimeException invalid) {
            throw AssetLoadException.content("Invalid remote metadata prefix", invalid);
        }
    }

    ChunkDataSource chunkSource(ModelFileIdentity identity) {
        var canonical=new CanonicalAssetIdentity(identity.modelId().toString(),identity.containerId().toString(),
                identity.modelId().toString(),0,"legacy","unknown","blake3:"+identity.containerId());
        return new StoreChunkDataSource(identity, canonical);
    }

    Path metadataPath(ModelFileIdentity identity) {
        return budget.canonicalMetadataPath(identity.modelId().toString(), identity.containerId().toString());
    }

    private List<Path> metadataPaths(ModelFileIdentity identity) {
        var canonical = metadataPath(identity);
        var legacy = budget.metadataPath(identity.modelId().toString(), identity.containerId().toString());
        return canonical.equals(legacy) ? List.of(canonical) : List.of(canonical, legacy);
    }

    Path chunkPath(Hash256 modelId, Hash256 hash, String encoding) {
        return budget.chunkPath(modelId.toString(), hash.toString(), "zstd".equals(encoding));
    }

    private void publishAtomic(Path target, UniBuffer bytes,
                               AtomicSharedCache.CacheValidator validator) throws IOException {
        try {
            objects.publish(budget, target, bytes.nio(), validator);
        } finally {
            java.lang.ref.Reference.reachabilityFence(bytes);
        }
    }

    @FunctionalInterface
    private interface ChunkPlan {
        List<AssetContainerView.ChunkInfo> get() throws IOException;
    }

    private final class StoreChunkDataSource implements ChunkDataSource {
        private record CachedRead(UniBuffer bytes, Path path) implements AutoCloseable {
            @Override public void close() { bytes.close(); }
        }
        private final ModelFileIdentity identity;
        private final CanonicalAssetIdentity canonical;

        private StoreChunkDataSource(ModelFileIdentity identity, CanonicalAssetIdentity canonical) {
            this.identity = Objects.requireNonNull(identity, "identity");
            this.canonical = Objects.requireNonNull(canonical, "canonical");
        }

        @Override
        public UniBuffer readPayload(AssetContainerView.ChunkInfo chunk,
                                     BufferType bufferType) throws IOException {
            return readCached(chunk, bufferType, true);
        }

        @Override
        public UniBuffer readStoredVerified(AssetContainerView.ChunkInfo chunk,
                                            BufferType bufferType) throws IOException {
            return readCached(chunk, bufferType, false);
        }

        private UniBuffer readCached(AssetContainerView.ChunkInfo chunk, BufferType type,
                                     boolean payload) throws IOException {
            requireOpen();
            if (ModelFileConstant.MANIFEST_CHUNK_NAME.equals(chunk.type())) {
                throw AssetLoadException.content(
                        "Manifest is included in the metadata prefix");
            }
            if (chunk.hash() == null || chunk.hash().length != Hash256.SIZE) {
                throw AssetLoadException.content("Remote chunk has no content hash");
            }
            var path = budget.chunkPath(canonical, new Hash256(chunk.hash()).toString(), ChunkDecoding.isZstd(chunk));
            boolean compressed = ChunkDecoding.isZstd(chunk);
            // Atomic replacements never mutate an opened file. Validate the owned snapshot
            // outside the store monitor so unrelated models can decode concurrently.
            try (var cached = readCachedPath(path, compressed && payload ? BufferType.ARRAY : type, chunk, payload)) {
                var stored=cached.bytes();
                var accessedPath=cached.path();
                requireOpen();
                if (!compressed) {
                    ChunkDecoding.validateStored(stored, chunk);
                } else {
                    // Cached Zstd frames can differ in stored size for the same logical hash.
                    // The decoded buffer is already verified; do not inflate the same frame twice.
                    UniBuffer decoded;
                    try {
                        decoded = Zstd.decompressAndValidate(stored, chunk.decodeSize(), chunk.hash(),
                                payload ? type : BufferType.ARRAY);
                    } catch (RuntimeException invalid) {
                        throw AssetLoadException.content("Invalid cached zstd chunk: " + chunk.type(), invalid);
                    }
                    try (decoded) {
                        if (payload) {
                            requireOpen();
                            budget.accessed(accessedPath);
                            return decoded.acquire();
                        }
                    }
                }
                requireOpen();
                budget.accessed(accessedPath);
                return stored.acquire();
            } catch (NoSuchFileException missing) {
                throw AssetLoadException.access("Remote chunk is not cached: " + chunk.type(), missing);
            }
        }

        private CachedRead readCachedPath(Path canonicalPath, BufferType type,
                                         AssetContainerView.ChunkInfo chunk, boolean payload) throws IOException {
            try {
                return new CachedRead(read(canonicalPath, type),canonicalPath);
            } catch (NoSuchFileException canonicalMissing) {
                // Preserve the pre-V2 cache as a read-only migration source.
                var legacy=chunkPath(identity.modelId(), new Hash256(chunk.hash()), chunk.encoding());
                return new CachedRead(read(legacy, type),legacy);
            }
        }
    }

    private UniBuffer read(Path path, BufferType type) throws IOException {
        try {
            return objects.read(path, AssetContainerConstant.MAX_FILE_SIZE,
                    size -> UniBuffer.allocate(size, type), UniBuffer::nio, UniBuffer::close,
                    afterCacheRead::observe);
        } catch (NoSuchFileException | AssetLoadException error) {
            throw error;
        } catch (AtomicObjectStore.InvalidObjectException invalid) {
            throw AssetLoadException.content(invalid.getMessage(), invalid);
        } catch (IOException | SecurityException failure) {
            throw AssetLoadException.access("Failed to read cached remote data", failure);
        }
    }

    @FunctionalInterface
    interface AtomicMove {
        void move(Path temporary, Path target) throws IOException;
    }

    @FunctionalInterface
    interface CacheReadObserver {
        void observe(Path path) throws IOException;
    }

}
