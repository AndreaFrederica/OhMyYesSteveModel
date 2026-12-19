package com.elfmcys.ysm.format.schema.model;

import com.elfmcys.ysm.buffer.ArrayBuffer;
import com.elfmcys.ysm.buffer.BufferType;
import com.elfmcys.ysm.buffer.UniBuffer;
import com.elfmcys.ysm.format.container.AssetContainerConstant;
import com.elfmcys.ysm.format.container.AssetContainerReader;
import com.elfmcys.ysm.format.container.AssetContainerView;
import com.elfmcys.ysm.format.container.ChunkDecoding;
import com.elfmcys.ysm.format.container.InlineChunkReader;
import com.elfmcys.ysm.format.schema.file.AssetFileConstant;
import com.elfmcys.ysm.format.schema.file.AssetFileView;
import com.elfmcys.ysm.model.catalog.SpmModelImporter;
import com.elfmcys.ysm.format.schema.file.ChunkDataSource;
import com.elfmcys.ysm.format.schema.model.views.CommonAssetView;
import com.elfmcys.ysm.format.schema.model.views.ModelInfoView;
import com.elfmcys.ysm.format.schema.model.views.RenderTargetView;
import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.model.domain.ModelFileIdentity;
import com.elfmcys.ysm.model.domain.RenderTargetIds;
import com.elfmcys.ysm.natives.image.Image;
import com.elfmcys.ysm.natives.image.ImageSource;
import com.elfmcys.ysm.proto.mixel.manifest.Manifest;
import com.elfmcys.ysm.proto.mixel.manifest.asset.RenderTargetKind;
import com.elfmcys.ysm.proto.mixel.manifest.info.Info;
import com.elfmcys.ysm.proto.mixel.manifest.info.PreviewSource;
import com.elfmcys.ysm.util.ProtoBytes;
import com.elfmcys.ysm.util.ProtoUtil;
import java.io.IOException;
import java.nio.channels.SeekableByteChannel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.SequencedSet;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.jetbrains.annotations.Nullable;

public class ModelFileView {
    private final boolean supported;
    private final ModelSchema schema;
    private final SequencedSet<String> playerVariants;

    private final AssetFileView fileView;
    private final ModelInfoView metadataView;
    private final List<RenderTargetView> renderTargets;
    private final Map<String, RenderTargetView> renderTargetsById;
    private final CommonAssetView commonView;
    private final Manifest manifest;
    private final Hash256 modelId;
    private final PreviewSource thumbnailPreviewSource;
    private final PreviewSource iconPreviewSource;

    public ModelFileView(SeekableByteChannel file) throws IOException {
        this(ModelFileIdentityReader.readContainer(file),
                ModelFileIdentityReader.classifyAccess(file));
    }

    private ModelFileView(AssetContainerView assetView, SeekableByteChannel file) throws IOException {
        this(assetView, ModelFileIdentityReader.read(assetView), readManifest(assetView, file));
    }

    private ModelFileView(AssetContainerView assetView,
                          ModelFileIdentity identity,
                          ManifestData manifestData) throws IOException {
        supported = true;
        schema = ModelSchema.require(assetView.getSchema());

        this.manifest = manifestData.manifest();
        this.modelId = manifestModelId(manifest);
        if (!modelId.equals(identity.modelId())) {
            throw new IOException("Manifest model identity does not match container property");
        }
        this.thumbnailPreviewSource = thumbnailSource(manifest.info());
        this.iconPreviewSource = iconSource(manifest.info());

        this.fileView = new AssetFileView(assetView);
        commonView = new CommonAssetView(manifest.commonAssets(), this.fileView);
        validatePreviewSource("Thumbnail", thumbnailPreviewSource,
                assetView.getChunkInfo(ModelFileConstant.THUMB_BUTTON_CHUNK_NAME) != null);
        validatePreviewSource("Icon", iconPreviewSource,
                assetView.getChunkInfo(ModelFileConstant.THUMB_ICON_CHUNK_NAME) != null);
        var cpm = assetView.getChunkInfo(ModelFileConstant.CPM_SOURCE_CHUNK_NAME);
        String origin = manifest.info().properties().originVer();
        boolean declaresCpm = "cpm-legacy".equals(origin) || "cpm-remake".equals(origin);
        if (declaresCpm != (cpm != null) || (cpm != null && schema != ModelSchema.MC))
            throw new IOException("CPM source does not match declared model format");
        if (cpm != null) {
            long size = cpm.encoding().isEmpty() ? cpm.size() : cpm.decodeSize();
            if (size <= 0 || size > cc.sirrus.ysmlib.v2.CpmSources.MAX_BYTES)
                throw new IOException("CPM source exceeds package budget");
        }
        validatePlayerRenderTarget(manifest, schema);
        if (schema == ModelSchema.SPM_SOURCE) {
            var target = manifest.renderTargets().get(0);
            var chunk = assetView.getChunkInfo(AssetFileConstant.BLOB_CHUNK_PREFIX + target.blobId());
            if (chunk == null) throw new IOException("Missing SPM source blob");
            SpmModelImporter.checkSize(chunk.size());
            if (!chunk.encoding().isEmpty()) SpmModelImporter.checkSize(chunk.decodeSize());
        }
        metadataView = new ModelInfoView(manifest.info(),
                ModelManifestLookup.target(manifest, RenderTargetIds.PLAYER), this.fileView);
        var targets = new ArrayList<RenderTargetView>(manifest.renderTargets().size());
        var byId = new LinkedHashMap<String, RenderTargetView>();
        for (var target : manifest.renderTargets()) {
            var view = new RenderTargetView(this.fileView, target);
            if (view.id().isBlank() || byId.putIfAbsent(view.id(), view) != null) {
                throw new IOException("Duplicate or empty render target id: " + view.id());
            }
            if (view.kind() == RenderTargetKind.RENDER_TARGET_KIND_UNSPECIFIED) {
                throw new IOException("Render target has no kind: " + view.id());
            }
            targets.add(view);
        }
        renderTargets = List.copyOf(targets);
        renderTargetsById = Map.copyOf(byId);
        var player = byId.get(RenderTargetIds.PLAYER);
        var keys = new LinkedHashSet<String>();
        switch (schema) {
            case SPM_SOURCE -> keys.addAll(player.variantKeys());
            case GENERAL_MESH -> keys.add(RenderTargetIds.GENERAL_MESH_VARIANT);
            case MC -> player.getTextureNames().stream().sorted().forEachOrdered(keys::add);
        }
        playerVariants = Collections.unmodifiableSequencedSet(keys);
    }

    static void validatePlayerRenderTarget(Manifest manifest) throws IOException {
        validatePlayerRenderTarget(manifest, ModelSchema.MC);
    }

    static void validatePlayerRenderTarget(Manifest manifest, ModelSchema schema) throws IOException {
        if (manifest.renderTargets().isEmpty()) {
            throw new IOException("Model contains no player render target");
        }
        var properties = manifest.info().properties();
        if ((schema == ModelSchema.SPM_SOURCE) != "spm-source".equals(properties.originVer()))
            throw new IOException("SPM source origin does not match schema");
        var found = false;
        for (var target : manifest.renderTargets()) {
            var targetId = target.targetId();
            var kind = target.kind();
            if (schema == ModelSchema.SPM_SOURCE) {
                if (properties.free() || kind != RenderTargetKind.RENDER_TARGET_KIND_PLAYER
                        || manifest.renderTargets().size() != 1 || !targetId.equals(RenderTargetIds.PLAYER)
                        || !target.textures().isEmpty() || target.blobId() <= 0
                        || target.sourceEntry().isBlank() || target.variants().isEmpty()) {
                    throw new IOException("Invalid SPM player source");
                }
                SpmModelImporter.checkEntry(target.sourceEntry());
                var keys = new java.util.HashSet<String>();
                for (var variant : target.variants()) {
                    var key = variant.variantKey();
                    if (key.isBlank() || !keys.add(key)) throw new IOException("Invalid SPM variant key");
                    var clips = new java.util.HashSet<String>();
                    for (var clip : variant.clips()) {
                        if (!SpmModelImporter.allowedClip(clip) || !clips.add(clip))
                            throw new IOException("Invalid SPM clip");
                    }
                }
                if (!target.variants().get(0).variantKey().equals(manifest.info().settings().defaultTexture().orElse("")))
                    throw new IOException("SPM default variant mismatch");
            }
            if (schema == ModelSchema.GENERAL_MESH) {
                if (!target.textures().isEmpty()) {
                    throw new IOException("General mesh materials belong to the scene package: " + targetId);
                }
                if (target.blobId() <= 0) {
                    throw new IOException("General mesh target requires a scene package blob: " + targetId);
                }
            }
            if (!target.textures().isEmpty()) {
                for (var texture : target.textures().object2ObjectEntrySet()) {
                    if (texture.getKey().isEmpty()) {
                        throw new IOException("Render target has an empty texture key: "
                                + targetId);
                    }
                }
            }
            if (targetId.equals(RenderTargetIds.PLAYER)) {
                if (kind != RenderTargetKind.RENDER_TARGET_KIND_PLAYER) {
                    throw new IOException("Player render target has invalid kind: " + kind);
                }
                if (schema == ModelSchema.MC && target.textures().isEmpty()) {
                    throw new IOException("Player render target has no texture");
                }
                found = true;
            } else if (kind == RenderTargetKind.RENDER_TARGET_KIND_PLAYER) {
                throw new IOException("Player render target has invalid id: " + targetId);
            }
        }
        if (!found) {
            throw new IOException("Model contains no player render target");
        }
    }

    static void validatePreviewSource(String name,
                                      PreviewSource source,
                                      boolean hasImage) throws IOException {
        if (source == null) {
            throw new IOException(name + " has an unknown preview source");
        }
        if (source == PreviewSource.PREVIEW_SOURCE_UNSPECIFIED) {
            if (hasImage) {
                throw new IOException(name + " chunk has no preview source");
            }
        } else if (!hasImage) {
            throw new IOException(name + " preview source has no image chunk: " + source);
        }
    }

    static PreviewSource thumbnailSource(Info info) {
        return info.thumbnailSource().orElse(
                PreviewSource.PREVIEW_SOURCE_UNSPECIFIED);
    }

    static PreviewSource iconSource(Info info) {
        return info.iconSource().orElse(
                PreviewSource.PREVIEW_SOURCE_UNSPECIFIED);
    }

    public static ModelFileView readMetadata(UniBuffer metadataPrefix) throws IOException {
        try (var bytes = metadataPrefix.acquireArray()) {
            var assetView = AssetContainerReader.readPreamble(
                    bytes.array(), bytes.arrayOffset(), bytes.size());
            var manifestChunk = requireMetadataLayout(assetView);
            var prefixSize = Math.addExact(manifestChunk.offset(), manifestChunk.size());
            if (bytes.size() != prefixSize) {
                throw new IOException("Metadata prefix has an invalid byte range");
            }
            var stored = ArrayBuffer.borrow(bytes.array(),
                    bytes.arrayOffset() + manifestChunk.offset(), manifestChunk.size());
            ChunkDecoding.validateDirectPayload(stored, manifestChunk);
            var manifest = Manifest.parseFrom(ProtoUtil.source(stored));
            return new ModelFileView(assetView, ModelFileIdentityReader.read(assetView),
                    new ManifestData(manifest));
        }
    }

    private static ManifestData readManifest(AssetContainerView assetView, SeekableByteChannel file) throws IOException {
        var chunk = requireMetadataLayout(assetView);
        try (var data = InlineChunkReader.readPayload(file, chunk, BufferType.ARRAY)) {
            if (data.size() == 0) {
                throw new IOException("No manifest data found");
            }
            if (!(data instanceof ArrayBuffer arrayBuffer)) {
                throw new IOException("Model manifest is not array-backed");
            }
            var manifest = Manifest.parseFrom(ProtoUtil.source(arrayBuffer));
            return new ManifestData(manifest);
        }
    }

    public static AssetContainerView.ChunkInfo requireMetadataLayout(
            AssetContainerView assetView) throws IOException {
        var manifest = assetView.getChunkInfo(ModelFileConstant.MANIFEST_CHUNK_NAME);
        if (manifest == null || manifest.size() <= 0) {
            throw new IOException("No manifest data found");
        }
        if (!manifest.encoding().isEmpty() || manifest.decodeSize() != 0) {
            throw new IOException("Manifest must use direct storage");
        }
        var verification = assetView.getChunkInfo(
                AssetContainerConstant.VERIFICATION_CHUNK_TYPE);
        if (verification == null
                || manifest.offset() != Math.addExact(
                Math.addExact(verification.offset(), verification.size()), manifest.alignSize())) {
            throw new IOException("Manifest must be the first ordinary chunk");
        }
        for (var chunk : assetView.getChunkTable().values()) {
            if (!chunk.type().equals(AssetContainerConstant.VERIFICATION_CHUNK_TYPE)
                    && !chunk.type().equals(ModelFileConstant.MANIFEST_CHUNK_NAME)
                    && chunk.offset() < manifest.offset()) {
                throw new IOException("Manifest must be the first ordinary chunk");
            }
        }
        return manifest;
    }

    public boolean supported() {
        return supported;
    }

    public ModelSchema schema() {
        return schema;
    }

    public AssetFileView getFileView() {
        return fileView;
    }

    public @Nullable Image readThumbnail(BooleanSupplier cancelled, ChunkDataSource source)
            throws IOException {
        return fileView.readImageChunk(
                cancelled, source, ModelFileConstant.THUMB_BUTTON_CHUNK_NAME);
    }

    public @Nullable ImageSource thumbnailSource(ChunkDataSource source) throws IOException {
        return fileView.imageChunkSource(source, ModelFileConstant.THUMB_BUTTON_CHUNK_NAME);
    }

    public @Nullable ImageSource thumbnailSource(BooleanSupplier cancelled, ChunkDataSource source)
            throws IOException {
        return fileView.imageChunkSource(
                cancelled, source, ModelFileConstant.THUMB_BUTTON_CHUNK_NAME);
    }

    public PreviewSource getThumbnailPreviewSource() {
        return thumbnailPreviewSource;
    }

    public PreviewSource getIconPreviewSource() {
        return iconPreviewSource;
    }

    public @Nullable Image readIcon(BooleanSupplier cancelled, ChunkDataSource source)
            throws IOException {
        return fileView.readImageChunk(
                cancelled, source, ModelFileConstant.THUMB_ICON_CHUNK_NAME);
    }

    public @Nullable ImageSource iconSource(ChunkDataSource source) throws IOException {
        return fileView.imageChunkSource(source, ModelFileConstant.THUMB_ICON_CHUNK_NAME);
    }

    public @Nullable ImageSource iconSource(BooleanSupplier cancelled, ChunkDataSource source)
            throws IOException {
        return fileView.imageChunkSource(
                cancelled, source, ModelFileConstant.THUMB_ICON_CHUNK_NAME);
    }

    public ModelInfoView getMetadata() {
        return metadataView;
    }

    public List<RenderTargetView> getRenderTargets() {
        return renderTargets;
    }

    public @Nullable RenderTargetView getRenderTarget(String targetId) {
        return renderTargetsById.get(targetId);
    }

    public RenderTargetView requireRenderTarget(String targetId) {
        var target = getRenderTarget(targetId);
        if (target == null) {
            throw new IllegalArgumentException("Model contains no render target: " + targetId);
        }
        return target;
    }

    /** Preserve SPM source order. Scene materials are not selectable variants. */
    public SequencedSet<String> playerVariants() {
        return playerVariants;
    }

    public String defaultPlayerVariant() {
        return ModelManifestLookup.chooseTexture(this, RenderTargetIds.PLAYER, "");
    }

    public String playerVariantOrDefault(String requested) {
        return requested != null && playerVariants.contains(requested) ? requested : defaultPlayerVariant();
    }

    public RenderTargetView getPlayer() {
        return requireRenderTarget(RenderTargetIds.PLAYER);
    }

    public CommonAssetView getCommon() {
        return commonView;
    }

    public Manifest getManifest() {
        return manifest;
    }

    public Hash256 getModelHash() throws IOException {
        return modelId;
    }

    private static Hash256 manifestModelId(Manifest manifest) throws IOException {
        var properties = manifest.info().properties();
        if (properties.modelId().remaining() != Hash256.SIZE) {
            throw new IOException("Manifest contains no valid full model hash");
        }
        return new Hash256(ProtoBytes.copy(properties.modelId()));
    }

    private record ManifestData(Manifest manifest) {
    }
}
