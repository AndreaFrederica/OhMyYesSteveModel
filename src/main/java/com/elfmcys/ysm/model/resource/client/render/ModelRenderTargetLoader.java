package com.elfmcys.ysm.model.resource.client.render;

import com.elfmcys.ysm.client.animation.molang.CustomMolangParser;
import com.elfmcys.ysm.client.model.locator.PlayerLocator;
import com.elfmcys.ysm.format.AssetLoadException;
import com.elfmcys.ysm.format.schema.file.AssetFileConstant;
import com.elfmcys.ysm.format.schema.file.ChunkDataSource;
import com.elfmcys.ysm.model.resource.client.GeneralMeshModelResources;
import com.elfmcys.ysm.buffer.BufferType;
import com.elfmcys.ysm.format.schema.model.ModelFileConstant;
import cc.sirrus.ysmlib.YsmRuntime;
import cc.sirrus.ysmlib.v2.ModelLibrary.CpmAsset;
import com.elfmcys.ysm.format.schema.file.PBRImageSources;
import com.elfmcys.ysm.format.schema.model.ModelFileView;
import com.elfmcys.ysm.format.schema.model.ModelManifestLookup;
import com.elfmcys.ysm.format.schema.model.views.RenderTargetView;
import com.elfmcys.ysm.geckolib3.core.molang.value.IValue;
import com.elfmcys.ysm.geckolib3.file.AnimationControllerFile;
import com.elfmcys.ysm.geckolib3.geo.render.built.GeoModel;
import com.elfmcys.ysm.model.catalog.content.DefaultAnimationKey;
import com.elfmcys.ysm.model.catalog.content.ModelContent;
import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.model.domain.ModelRepresentation;
import com.elfmcys.ysm.model.resource.client.AnimationStore;
import com.elfmcys.ysm.model.resource.client.BakeProfile;
import com.elfmcys.ysm.model.resource.client.ModelRenderTarget;
import com.elfmcys.ysm.model.resource.client.ModelResourceFailures;
import com.elfmcys.ysm.model.resource.client.PlayerModelVariant;
import com.elfmcys.ysm.model.resource.client.ResourceFailure;
import com.elfmcys.ysm.model.resource.client.SoundSource;
import com.elfmcys.ysm.model.resource.client.data.CommonAssetData;
import com.elfmcys.ysm.model.resource.client.data.ModelRenderTargetBuildInput;
import com.elfmcys.ysm.model.resource.client.data.PlayerModelData;
import com.elfmcys.ysm.model.resource.client.data.ProjectileModelData;
import com.elfmcys.ysm.model.resource.client.data.RenderTargetData;
import com.elfmcys.ysm.model.resource.client.data.VehicleModelData;
import com.elfmcys.ysm.proto.mixel.asset.model.ModelData;
import com.elfmcys.ysm.proto.mixel.asset.model.data.AnimationFile;
import com.elfmcys.ysm.proto.mixel.asset.strings.StringData;
import com.elfmcys.ysm.proto.mixel.common.Image;
import com.elfmcys.ysm.proto.mixel.manifest.asset.PBRTextureSet;
import com.elfmcys.ysm.proto.mixel.manifest.asset.RenderTarget;
import com.elfmcys.ysm.proto.mixel.manifest.asset.RenderTargetKind;
import com.elfmcys.ysm.util.FifoHashMap;
import com.elfmcys.ysm.util.ResourceTransaction;
import it.unimi.dsi.fastutil.objects.Object2ReferenceOpenHashMap;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import us.hebi.quickbuf.ProtoSource;

/** Builds the current Java model render target from a model container view. */
public final class ModelRenderTargetLoader {
    private static final int CURRENT_RAW_UV_VERSION = 29;

    private final BuildStage buildStage;
    private final BakeProfile bakeProfile;

    public ModelRenderTargetLoader(BakedModelCache bakedModels, BakedAnimationCache bakedAnimations,
                              Executor workers, DefaultAnimationRuntime defaultAnimations) {
        this.buildStage = new DefaultBuildStage(
                bakedModels, bakedAnimations, workers, defaultAnimations);
        this.bakeProfile = new BakeProfile(bakedModels.profileKey() + "/"
                + BakedAnimationCache.profileKey() + "/raw-uv-" + CURRENT_RAW_UV_VERSION);
    }

    public BakeProfile bakeProfile() {
        return bakeProfile;
    }

    public LoadResult load(BooleanSupplier cancelled, ModelContent content,
                    RenderTargetKey key, boolean defaultModel,
                    ModelResourceFailures resourceFailures) {
        return load(cancelled, content, key, defaultModel, false, resourceFailures);
    }

    public LoadResult load(BooleanSupplier cancelled, ModelContent content,
                    RenderTargetKey key, boolean defaultModel, boolean cacheOnly,
                    ModelResourceFailures resourceFailures) {
        var representation = content.representation();
        var chunks = content.chunks();
        try {
            requireActive(cancelled);
            var view = representation.view();
            final RenderTargetView target;
            final String selectedTexture;
            try {
                target = view.requireRenderTarget(key.targetId());
                selectedTexture = ModelManifestLookup.chooseTexture(
                        view, key.targetId(), key.selectedTexture());
            } catch (IllegalArgumentException failure) {
                throw AssetLoadException.content(
                        "Invalid model render target selection", failure);
            }
            if (view.schema() != com.elfmcys.ysm.format.schema.model.ModelSchema.MC) {
                requireActive(cancelled);
                try (var resources = new ResourceTransaction()) {
                    var payload = switch (view.schema()) {
                        case SPM_SOURCE -> resources.own(new com.elfmcys.ysm.client.renderer.SpmRenderResources(
                                target.openModel(cancelled, chunks, representation.modelId()), selectedTexture, cancelled));
                        case GENERAL_MESH -> {
                            var limits = GeneralMeshModelResources.DEFAULT_LIMITS;
                            yield resources.own(GeneralMeshModelResources.prepare(
                                    () -> target.readScenePackage(cancelled, chunks, limits), limits, cancelled,
                                    GeneralSceneCache.get(), event -> {}));
                        }
                        case MC -> throw new IllegalStateException("Unexpected MC payload");
                    };
                    requireActive(cancelled);
                    var data = DefaultBuildStage.commonAssets(representation, view, null);
                    var common = new com.elfmcys.ysm.model.resource.client.CommonAsset(
                            data.sounds(), new Object2ReferenceOpenHashMap<>(data.userFunctions()),
                            new Object2ReferenceOpenHashMap<>());
                    var result = new ModelRenderTarget(representation.identity(), key.targetId(), payload,
                            common, view.getMetadata());
                    return new LoadResult.Ready(publishCandidate(cancelled, resources, new ModelCandidate(result, null)));
                }
            }
            var request = new LoadRequest(representation, view, target,
                    target.textureDescriptor(selectedTexture),
                    target.textureSources(cancelled, chunks, selectedTexture), key.targetId(), selectedTexture,
                    defaultModel, cacheOnly, resourceFailures);
            requireActive(cancelled);
            var definition = request.target().readDefinition(cancelled, chunks);
            var commonStrings = readCommonStrings(cancelled, request.view(), chunks);
            var cpm = key.targetId().equals(com.elfmcys.ysm.model.domain.RenderTargetIds.PLAYER)
                    ? restoreCpmSource(cancelled, representation, view, chunks) : null;
            requireActive(cancelled);
            var candidate = buildStage.build(cancelled, new LoadedTarget(request, definition, commonStrings, cpm));
            return new LoadResult.Ready(candidate);
        } catch (AssetLoadException | CancellationException failure) {
            return failure(failure);
        } catch (IOException failure) {
            return failure(AssetLoadException.content(
                    "Failed to load model render target", failure));
        } catch (IllegalArgumentException failure) {
            return failure(AssetLoadException.content(
                    "Failed to build model render target", failure));
        }
    }

    private static CpmAsset restoreCpmSource(BooleanSupplier cancelled,
                                          ModelRepresentation representation,
                                          ModelFileView view,
                                          ChunkDataSource chunks) throws IOException {
        var chunk = view.getFileView().getAssetView()
                .getChunkInfo(ModelFileConstant.CPM_SOURCE_CHUNK_NAME);
        if (chunk == null) return null;
        try (var payload = view.getFileView().readPayload(cancelled, chunks,
                ModelFileConstant.CPM_SOURCE_CHUNK_NAME, BufferType.ARRAY)) {
            if (!(payload instanceof com.elfmcys.ysm.buffer.ArrayBuffer array)) {
                throw new IOException("CPM source chunk is not array-backed");
            }
            requireActive(cancelled);
            var bytes = array.array();
            if (array.arrayOffset() != 0 || bytes.length != array.size()) {
                bytes = new byte[array.size()];
                array.nio().get(bytes);
            }
            return YsmRuntime.models().restoreCpm(bytes, representation.modelId().bytes(),
                    view.getMetadata().originVersion(), cancelled);
        } catch (CancellationException cancelledLoad) {
            throw cancelledLoad;
        } catch (RuntimeException failure) {
            throw AssetLoadException.content("Invalid persisted CPM source", failure);
        }
    }

    public static LoadResult.Failed failure(Throwable cause) {
        final ResourceFailure.Kind kind;
        if (cause instanceof CancellationException) {
            kind = ResourceFailure.Kind.TRANSIENT;
        } else if (cause instanceof AssetLoadException asset) {
            kind = asset.reason() == AssetLoadException.Reason.CONTENT
                    ? ResourceFailure.Kind.DETERMINISTIC
                    : ResourceFailure.Kind.TRANSIENT;
        } else {
            throw new IllegalArgumentException("Unclassified asset failure", cause);
        }
        return new LoadResult.Failed(new ResourceFailure(
                kind, cause));
    }

    private static StringData readCommonStrings(
            BooleanSupplier cancelled, ModelFileView view, ChunkDataSource chunks)
            throws IOException {
        var common = view.getManifest().commonAssets();
        if (common.stringsBlobId() > 0) {
            return view.getCommon().readStringData(cancelled, chunks);
        }
        return null;
    }

    private static void requireActive(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) {
            throw new CancellationException("Model render target load was cancelled");
        }
    }

    static <T extends AutoCloseable> T publishCandidate(
            BooleanSupplier cancelled, ResourceTransaction resources, T candidate) {
        resources.commit();
        try {
            requireActive(cancelled);
            return candidate;
        } catch (RuntimeException | Error error) {
            try {
                candidate.close();
            } catch (Exception closeError) {
                error.addSuppressed(closeError);
            }
            throw error;
        }
    }

    @FunctionalInterface
    interface BuildStage {
        ModelCandidate build(BooleanSupplier cancelled, LoadedTarget input) throws IOException;
    }

    public sealed interface LoadResult {
        record Ready(ModelCandidate candidate) implements LoadResult {
            public Ready {
                Objects.requireNonNull(candidate, "candidate");
            }
        }

        record Failed(ResourceFailure failure) implements LoadResult {
            public Failed {
                Objects.requireNonNull(failure, "failure");
            }
        }
    }

    record LoadRequest(ModelRepresentation representation, ModelFileView view, RenderTargetView target,
                       PBRTextureSet textureProto, PBRImageSources textureSources,
                       String targetId, String selectedTexture, boolean defaultModel,
                       boolean cacheOnly,
                       ModelResourceFailures resourceFailures) {
    }

    record LoadedTarget(LoadRequest request, ModelData definition,
                        StringData commonStrings, CpmAsset cpm) {
    }

    private record DefaultBuildStage(BakedModelCache bakedModels, BakedAnimationCache bakedAnimations,
                                     Executor workers, DefaultAnimationRuntime defaultAnimations)
            implements BuildStage {
        @Override
        public ModelCandidate build(BooleanSupplier cancelled, LoadedTarget input) throws IOException {
            var request = input.request();
            var representation = request.representation();
            var view = request.view();
            var target = request.target();
            var textureProto = request.textureProto();
            var textureSources = request.textureSources();
            var targetId = request.targetId();
            var selectedTexture = request.selectedTexture();
            var definition = input.definition();
            requireActive(cancelled);
            return buildNow(cancelled, representation, view, target, textureProto,
                    textureSources, targetId, selectedTexture, definition,
                    input.commonStrings(), input.cpm(), request.defaultModel(), request.cacheOnly(),
                    request.resourceFailures());
        }

        private ModelCandidate buildNow(BooleanSupplier cancelled,
                                           ModelRepresentation representation, ModelFileView view,
                                           RenderTargetView target, PBRTextureSet textureProto,
                                           PBRImageSources textureSources, String targetId, String selectedTexture,
                                           ModelData definition,
                                           StringData commonStrings, CpmAsset cpm,
                                           boolean defaultModel,
                                           boolean cacheOnly,
                                           ModelResourceFailures resourceFailures) throws IOException {
            try (var resources = new ResourceTransaction()) {
                var textureResource = targetId + "/" + selectedTexture + "/";
                var textures = resources.own(new PreparedTextureSet(
                        textureSources, textureResource, resourceFailures));
                var textureHash = textureHash(view, textureProto.uv());
                var definitionHash = definitionHash(view, target.descriptor().blobId());
                var controllers = controllerFiles(definition);
                Iterable<? extends Map.Entry<String, AnimationFile>> animationFiles =
                        definition.animationFiles().object2ObjectEntrySet();
                final RenderTargetData targetData;
                switch (target.kind()) {
                case RENDER_TARGET_KIND_PLAYER -> {
                    requireActive(cancelled);
                    boolean directCpm = cpm != null && definition.geoModels().containsKey(RuntimeGeometryMapper.CPM_SKELETON);
                    var geometry = geoModel(definition, directCpm ? RuntimeGeometryMapper.CPM_SKELETON : "main");
                    BakedModelCache.GeometrySource meshSource = directCpm ? () -> {
                        requireActive(cancelled);
                        var model = RuntimeGeometryMapper.cpmGeometry(cpm, geometry);
                        requireActive(cancelled);
                        return model;
                    } : null;
                    var mainKey = targetId + "/" + selectedTexture + "/main";
                    var main = resources.own(bakeModel(meshSource, representation, mainKey,
                            textureHash, geometry, textures, target, textureProto, defaultModel, cacheOnly));
                    requireActive(cancelled);
                    // The two views have independent bones and lifetimes over one immutable bake.
                    var arm = resources.own(cpm != null && !definition.geoModels().containsKey("arm")
                            ? new GeoModel(main.identity(), geometry, main.locatorType(), main.bakedModel().share())
                            : bakeModel(null, representation, targetId + "/" + selectedTexture + "/arm",
                                    textureHash, geoModel(definition, "arm"), textures, target,
                                    textureProto, defaultModel, cacheOnly));
                    requireActive(cancelled);
                    var mainFiles = new ArrayList<Map.Entry<String, AnimationFile>>();
                    var firstPersonFiles = new ArrayList<Map.Entry<String, AnimationFile>>();
                    for (var file : animationFiles) {
                        (file.getKey().equals("fp_arm") ? firstPersonFiles : mainFiles).add(file);
                    }
                    var animations = resources.own(loadAnimations(representation, target.descriptor(), targetId,
                            "main", definitionHash, mainFiles, defaultModel,
                            resourceFailures));
                    requireActive(cancelled);
                    var firstPersonAnimations = resources.own(loadAnimations(representation, target.descriptor(),
                            targetId, "fp_arm", definitionHash, firstPersonFiles,
                            defaultModel, resourceFailures));
                    var variants = new FifoHashMap<>(new String[]{selectedTexture},
                            new PlayerModelVariant[]{new PlayerModelVariant(main, arm)});
                    targetData = new PlayerModelData(variants, animations, firstPersonAnimations,
                            List.copyOf(controllers.values()));
                }
                case RENDER_TARGET_KIND_PROJECTILE, RENDER_TARGET_KIND_VEHICLE -> {
                    requireActive(cancelled);
                    var baked = resources.own(bakeModel(null, representation, targetId + "/" + selectedTexture,
                            textureHash, geoModel(definition, "main"), textures, target, textureProto,
                            defaultModel, cacheOnly));
                    var animations = resources.own(loadAnimations(representation, target.descriptor(), targetId,
                            "main", definitionHash, animationFiles,
                            defaultModel, resourceFailures));
                    var controller = controllers.values().stream().findFirst().orElse(null);
                    targetData =
                            target.kind() == RenderTargetKind.RENDER_TARGET_KIND_PROJECTILE
                                    ? new ProjectileModelData(baked, animations, controller)
                                    : new VehicleModelData(baked, animations, controller);
                }
                default -> throw AssetLoadException.content(
                        "Unsupported render target kind: " + target.kind());
                }

                var common = commonAssets(representation, view, commonStrings);
                var data = new ModelRenderTargetBuildInput(targetId, targetData, common,
                        view.getMetadata());
                textures.prepare(cancelled);
                final ModelRenderTarget targetResult;
                try {
                    targetResult = ModelRenderTargetAssembler.build(representation.identity(), data, cpm);
                } catch (IllegalArgumentException error) {
                    throw AssetLoadException.content(
                            "Invalid assembled model render target: " + targetId, error);
                }
                return publishCandidate(cancelled, resources,
                        new ModelCandidate(targetResult, textures));
            }
        }

        private static CommonAssetData commonAssets(ModelRepresentation representation,
                                                    ModelFileView view,
                                                    StringData source)
                throws IOException {
            var sounds = new LinkedHashMap<String, SoundSource>();
            for (var entry : view.getCommon().sounds().entrySet()) {
                sounds.put(entry.getKey(), new SoundSource(
                        representation.identity(), entry.getValue()));
            }
            var functions = new Object2ReferenceOpenHashMap<String,
                    IValue>();
            if (source != null && !source.userFunctions().isEmpty()) {
                var parser = CustomMolangParser.rentInstance();
                try {
                    for (var function : source.userFunctions()) {
                        try {
                            functions.put(function.name(),
                                    parser.parseExpression(function.body().source(), false));
                        } catch (RuntimeException error) {
                            throw AssetLoadException.content(
                                    "Invalid model function: " + function.name(), error);
                        }
                    }
                } finally {
                    CustomMolangParser.returnInstance(parser);
                }
            }
            return new CommonAssetData(Map.copyOf(sounds), functions);
        }

        private static Map<String, AnimationControllerFile> controllerFiles(
                ModelData source) throws IOException {
            var result = new LinkedHashMap<String, AnimationControllerFile>();
            if (!source.animationControllers().isEmpty()) {
                for (var entry : source.animationControllers().object2ObjectEntrySet()) {
                    try {
                        result.put(entry.getKey(),
                                AnimationProtoMapper.controllerFile(entry.getValue()));
                    } catch (RuntimeException error) {
                        throw AssetLoadException.content(
                                "Invalid animation controller: " + entry.getKey(), error);
                    }
                }
            }
            return result;
        }

        private GeoModel bakeModel(BakedModelCache.GeometrySource meshSource, ModelRepresentation representation, String resourceName, byte[] textureHash,
                                   com.elfmcys.ysm.proto.mixel.asset.model.data.GeoModel geo,
                                   BakedModelCache.TexturePixelsSupplier texturePixels,
                                   RenderTargetView target,
                                   PBRTextureSet textureProto,
                                   boolean defaultModel, boolean cacheOnly) throws IOException {
            if (defaultModel && meshSource == null) {
                return BakedModelCache.bakeResident(geo, resourceName, texturePixels,
                        CURRENT_RAW_UV_VERSION,
                        target.descriptor().settings().forceCulling(),
                        false, hasPbr(textureProto), PlayerLocator.get());
            }
            if (cacheOnly) {
                return bakedModels.loadExisting(representation.containerId(),
                        resourceName, textureHash, PlayerLocator.get());
            }
            return bakedModels.loadOrBake(meshSource != null ? meshSource : () -> RuntimeGeometryMapper.map(geo),
                    representation.containerId(),
                    resourceName, textureHash, geo, texturePixels, CURRENT_RAW_UV_VERSION,
                    target.descriptor().settings().forceCulling(), false,
                    hasPbr(textureProto), PlayerLocator.get());
        }

        private AnimationStore loadAnimations(ModelRepresentation representation,
                                              RenderTarget target,
                                              String targetId, String animationSet,
                                              Hash256 definitionHash,
                                              Iterable<? extends Map.Entry<String,
                                                      AnimationFile>>
                                                      animationFiles,
                                              boolean defaultModel,
                                              ModelResourceFailures resourceFailures) throws IOException {
            if (defaultModel) {
                return BakedAnimationCache.bindResident(animationFiles,
                        (animation, bound) -> defaultAnimations.requireCurrent(
                                target, animationSet, animation));
            }
            var domain = DefaultAnimationKey.domain(target, animationSet);
            var fallback = defaultAnimations.fallback(domain);
            return bakedAnimations.loadOrBake(representation.containerId(),
                    targetId, animationSet, definitionHash, animationFiles, fallback,
                    name -> resourceFailures.animation(targetId + "/" + animationSet + "/" + name));
        }
    }

    static com.elfmcys.ysm.proto.mixel.asset.model.data.GeoModel geoModel(ModelData source, String name)
            throws IOException {
        for (var entry : source.geoModels().object2ObjectEntrySet()) {
            if (entry.getKey().equals(name)) {
                try {
                    return com.elfmcys.ysm.proto.mixel.asset.model.data.GeoModel.parseFrom(
                            ProtoSource.newInstance(entry.getValue()));
                } catch (IOException error) {
                    throw AssetLoadException.content(
                            "Invalid geo model named " + name, error);
                }
            }
        }
        throw AssetLoadException.content("Model data contains no geo model named " + name);
    }

    private static byte[] textureHash(ModelFileView view,
                                      Image image)
            throws IOException {
        var chunk = view.getFileView().getAssetView().getChunkInfo(AssetFileConstant.BLOB_CHUNK_PREFIX
                + image.blobId());
        if (chunk == null || chunk.hash() == null || chunk.hash().length != Hash256.SIZE) {
            throw AssetLoadException.content("Texture chunk contains no content hash");
        }
        return chunk.hash();
    }

    private static Hash256 definitionHash(ModelFileView view, int blobId) throws IOException {
        var chunk = view.getFileView().getAssetView().getChunkInfo(AssetFileConstant.BLOB_CHUNK_PREFIX + blobId);
        if (chunk == null || chunk.hash() == null || chunk.hash().length != Hash256.SIZE) {
            throw AssetLoadException.content(
                    "Render target definition contains no content hash");
        }
        return new Hash256(chunk.hash());
    }

    private static boolean hasPbr(PBRTextureSet texture) {
        return texture.hasNormal() || texture.hasSpecular();
    }

    public static final class ModelCandidate implements AutoCloseable {
        private final ModelRenderTarget target;
        private final PreparedTextureSet textures;
        private final AtomicBoolean closed = new AtomicBoolean();
        private boolean published;

        ModelCandidate(ModelRenderTarget target, PreparedTextureSet textures) {
            this.target = Objects.requireNonNull(target, "target");
            this.textures = textures;
        }

        static ModelCandidate testing(ModelRenderTarget target) {
            return new ModelCandidate(target, null);
        }

        public ModelRenderTarget publish() throws Exception {
            return publish(HostTexturePublisher.production());
        }

        ModelRenderTarget publish(HostTexturePublisher publisher) throws Exception {
            if (closed.get() || published) {
                throw new IllegalStateException("Model candidate is no longer publishable");
            }
            if (textures == null) {
                var spm = target.spmResources();
                if (spm != null) spm.publish(closed::get);
                var mesh = target.generalMeshResources();
                if (mesh != null) mesh.publish(closed::get);
                published = true;
                return target;
            }
            var binding = publisher.publish(textures);
            try {
                target.adoptTexture(binding.base(), binding);
            } catch (Throwable error) {
                binding.close();
                throw error;
            }
            published = true;
            return target;
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            if (textures != null) {
                textures.close();
            }
            target.close();
        }

        void reject(Consumer<ModelRenderTarget> rejectedTargetCloser) {
            if (textures == null) {
                if (closed.compareAndSet(false, true)) {
                    rejectedTargetCloser.accept(target);
                }
            } else {
                close();
            }
        }
    }
}
