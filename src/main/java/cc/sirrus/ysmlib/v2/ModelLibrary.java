package cc.sirrus.ysmlib.v2;

import cc.sirrus.ysmlib.YsmRuntime;
import cc.sirrus.ysmlib.cpm.CpmDocument;
import cc.sirrus.ysmlib.cpm.CpmCompiledModel;
import dev.spm.core.api.*;
import dev.spm.core.api.skeleton.BoneSemantic;
import dev.spm.core.api.ModelDocument.Locator;
import dev.spm.core.format.common.PackageClassifier;
import dev.spm.core.format.common.ImportTransaction;
import dev.spm.core.format.ysm.YsmEnvelopeCodec;
import dev.spm.core.format.ysm.YsmHistoricalCodec;
import dev.spm.core.format.ysm.YsmModelImporter;
import dev.spm.core.format.ysm.YsmModelAdapter;
import dev.spm.core.parser.SpmModelParser;
import dev.spm.core.render.cpu.BindMatrices;
import dev.spm.core.render.cpu.MorphApplicator;
import dev.spm.core.runtime.CpuFrame;
import dev.spm.core.runtime.ModelFrameRenderer;
import dev.spm.core.scene.MolangContext;
import dev.spm.core.scene.CodedControllerDefinition;
import dev.spm.core.scene.PoseAnimationLibrary;
import dev.spm.core.scene.ScriptBudget;
import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.CancellationException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Host-owned import limits and lifetime. No parser or adapter types cross this boundary. */
public final class ModelLibrary {
    /** The portable projection cannot represent this source under the peer import policy.
     * Only a local catalogue owner may elect to stage a separately bounded compatibility payload. */
    public static final class ProjectionUnavailable extends IOException {
        ProjectionUnavailable(String message) { super(message); }
        private ProjectionUnavailable(ModelImportException cause) { super(cause.getMessage(), cause); }
    }

    private final SpmModelParser parser = new SpmModelParser(List.of());
    private static final ResourceKey ENVELOPE_PROBE = new ResourceKey("probe.bin");
    private final YsmModelAdapter ysm = new YsmModelAdapter();

    /** Empty only when the local compatibility compiler must preserve additional targets or assets. */
    public java.util.Optional<byte[]> captureRawYsm(java.nio.file.Path path) throws IOException {
        return new RawYsmCapture(ysm).capture(path);
    }

    /** Resolve only material references declared by the Bedrock document. */
    public java.util.Optional<byte[]> captureBedrock(java.nio.file.Path file) throws IOException {
        var entry = new ResourceKey(file.getFileName().toString());
        var root = file.toAbsolutePath().getParent().toRealPath();
        return new ModelPackCapture<java.util.Optional<byte[]>>(DecodePolicy.conservative(), () -> false, true) {
            @Override java.util.Optional<byte[]> project() throws IOException {
                var model = include(root, entry);
                var budget = new ResourceBudget(policy.maxExpandedBytes());
                try (var asset = dev.spm.core.format.bedrock.BedrockJsonImporter.importAsset(
                        model, policy, budget, new CancellationToken())) {
                    var images = new java.util.LinkedHashSet<ResourceKey>();
                    for (var material : asset.document().materials()) images.addAll(material.resources());
                    if (images.isEmpty()) return java.util.Optional.empty();
                    for (var image : images) {
                        String path = image.path().toLowerCase(java.util.Locale.ROOT);
                        if (!path.matches(".*[.](png|jpg|jpeg|webp|bmp|tga|avif|dds|ztx)") ||
                                path.startsWith(".") || path.contains("/."))
                            throw new IOException("Invalid Bedrock texture reference " + image.path());
                        include(root, image);
                    }
                    return java.util.Optional.of(zip());
                }
            }
        }.project();
    }

    /** Capture an unpacked Figura or V3D package without publishing unrelated workspace files. */
    public byte[] captureDirectoryPack(java.nio.file.Path root) throws IOException {
        if (!java.nio.file.Files.isDirectory(root, java.nio.file.LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Expected an unpacked model directory");
        return new ModelPackCapture<byte[]>(DecodePolicy.conservative(), () -> false, true) {
            @Override byte[] project() throws IOException {
                boolean v3d = keys().contains(new ResourceKey("v3d.json"));
                boolean figura = keys().contains(new ResourceKey("avatar.json"))
                        || keys().contains(new ResourceKey("avatar.nbt"));
                if (v3d == figura) throw new IOException("Missing or ambiguous model package marker");
                for (var key : keys()) {
                    String path = key.path();
                    if (path.startsWith(".") || path.contains("/.")) continue;
                    if (v3d) {
                        if (!path.equals("v3d.json") && !path.equals("integrity.json")
                                && !path.equals("source/original.ysm") && !path.equals("source/wire.bin")
                                && !path.matches("(legacy|geometry|animations|controllers|textures|gui|avatars|sounds|functions|lang)/[A-Za-z0-9_.-]+")) continue;
                    } else {
                        String lower = path.toLowerCase(java.util.Locale.ROOT);
                        if (!path.equals("avatar.json") && !path.equals("avatar.nbt")
                                && !lower.matches(".*[.](bbmodel|png|lua|ogg|jpg|jpeg|webp|gif)")) continue;
                    }
                    read(key);
                }
                return zip();
            }
        }.capture(root);
    }

    /** Discovery hint, not proof that the source imports. Returns the SPM source kind name. */
    public String classify(String entryName, byte[] source, Session session) throws IOException {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(session, "session");
        var entry = new ResourceKey(entryName);
        session.token.check();
        try (var reservation = session.budget.reserve(source.length)) {
            var kind = isZip(source) ? SpmZipDiscovery.classify(source, DecodePolicy.conservative())
                    : PackageClassifier.classify(java.util.Set.of(entry));
            session.token.check();
            return kind.name();
        }
    }

    /** File-backed scan: use the same normalized directory as loadArchive without copying payloads. */
    public String classifyZip(java.nio.file.Path path) throws IOException {
        var policy = DecodePolicy.conservative();
        if (java.nio.file.Files.size(path) > policy.maxInputBytes()) throw new IOException("ZIP input limit exceeded");
        try (var zip = org.apache.commons.compress.archivers.zip.ZipFile.builder()
                .setPath(path).setUseUnicodeExtraFields(false).get()) {
            return PackageClassifier.classify(SpmZipDiscovery.entries(zip, policy).keySet()).name();
        }
    }

    private static boolean isZip(byte[] source) {
        return source.length >= 4 && source[0] == 'P' && source[1] == 'K'
                && ((source[2] == 3 && source[3] == 4) || (source[2] == 5 && source[3] == 6)
                || (source[2] == 7 && source[3] == 8));
    }

    private static FormatHint importHint(byte[] source, DecodePolicy policy) {
        if (!isZip(source)) return FormatHint.AUTO;
        try {
            return switch (SpmZipDiscovery.classify(source, policy)) {
                case FIGURA_AVATAR, FIGURA_NBT -> FormatHint.FIGURA;
                default -> FormatHint.AUTO;
            };
        } catch (IOException unclassified) {
            // Leave malformed-source reporting to the selected parser.
            return FormatHint.AUTO;
        }
    }

    public CpmAsset captureCpm(java.nio.file.Path path) throws IOException {
        var document = CpmSources.capture(path);
        return new CpmAsset(document, CpmSources.identity(document));
    }

    public CpmAsset restoreCpm(byte[] archive, byte[] identity, String origin,
                               BooleanSupplier cancelled) throws IOException {
        if (identity == null || identity.length != 32) throw new IOException("Missing CPM identity");
        var expected = identity.clone();
        var asset = new CpmAsset(CpmSources.restore(archive, expected, cancelled), expected);
        if (!asset.origin().equals(origin)) throw new IOException("CPM source format does not match manifest");
        return asset;
    }

    /** Immutable source closure shared by catalog conversion and runtime activation.
     * Baked pixels and mutable pose sessions are owned by the caller, never the source. */
    public static final class CpmAsset {
        private final CpmDocument document;
        private final byte[] identity;

        private CpmAsset(CpmDocument document, byte[] identity) {
            this.document = document;
            this.identity = identity;
        }

        public byte[] identity() { return identity.clone(); }
        /** Canonical identity for the CPM source; publication supplies the container and revision. */
        public CanonicalAssetIdentity canonicalIdentity(String containerId, long revision) {
            String hash = java.util.HexFormat.of().formatHex(identity);
            String asset = "cpm:" + hash;
            return new CanonicalAssetIdentity(asset, containerId, asset, revision, origin(), "cpm-v2", "blake3:" + hash);
        }
        public CpmDocument.Metadata metadata() { return document.metadata(); }
        public boolean legacy() { return document instanceof CpmDocument.Legacy; }
        public String origin() { return legacy() ? "cpm-legacy" : "cpm-remake"; }
        public byte[] archive() throws IOException { return CpmSources.archive(document); }
        public CpmBake.Layout layout() throws IOException {
            return CpmBake.layout(YsmRuntime.models().compileCpm(document));
        }

        public CpmBake bake() throws IOException { return YsmRuntime.models().bakeCpm(document); }

        /** Project directly into a standard spm-core ModelDocument without Mixel intermediate encoding. */
        public CpmSpmBridge.Projected projectSpm() throws IOException {
            return CpmSpmBridge.project(document, identity);
        }

        /** Open a per-entity CPM player emitting standard ModelPlayer.PaletteSink matrices. */
        public java.util.Optional<CpmSpmBridge.CpmPlayer> openPlayer() throws IOException {
            var session = openPoseSession();
            if (session.isEmpty()) return java.util.Optional.empty();
            return java.util.Optional.of(new CpmSpmBridge.CpmPlayer(projectSpm(), session.get()));
        }

        public java.util.Optional<cc.sirrus.ysmlib.cpm.CpmPoseSession> openPoseSession() {
            return YsmRuntime.cpm().createPoseSession(document);
        }
    }

    public CpmBake bakeCpm(CpmDocument source) throws java.io.IOException {
        return CpmBake.build(compileCpm(source));
    }

    public CpmCompiledModel compileCpm(CpmDocument source) {
        return YsmRuntime.cpm().compileCanonical(source);
    }

    public static final class Session {
        private final ResourceBudget budget;
        private final CancellationToken token = new CancellationToken();
        private final boolean publication;
        public Session(long maxBytes) { this(maxBytes, false); }
        private Session(long maxBytes, boolean publication) {
            budget = new ResourceBudget(maxBytes);
            this.publication = publication;
        }
        /** Used for both staging and restoring intact source packages, never for local-only parsing. */
        public static Session publication(long maxBytes) { return new Session(maxBytes, true); }
        public void cancel() { token.cancel(); }
        public long usedBytes() { return budget.used(); }
    }

    /** A resolver may outlive import, so it must not retain the host task or its cancellation state. */
    private static final class ImportCancellation implements AutoCloseable {
        private final Session session;
        private volatile BooleanSupplier cancelled;

        ImportCancellation(Session session, BooleanSupplier cancelled) {
            this.session = Objects.requireNonNull(session);
            this.cancelled = Objects.requireNonNull(cancelled);
        }

        void check() {
            session.token.check();
            var pending = cancelled;
            if (pending != null && pending.getAsBoolean()) throw new CancellationException();
        }

        @Override public void close() { cancelled = null; }
    }

    /** Transient triangle batches for a static preview. No SPM types cross into the host. */
    @FunctionalInterface
    public interface PreviewSink {
        /** Open resources synchronously through the reader for this material. */
        void triangles(int material, List<String> resourceKeys, PreviewResources reader,
                       float[] positions, float[] normals, float[] uvs, int[] indices) throws IOException;
    }

    public interface PreviewResources {
        int textureWidth();
        int textureHeight();
        InputStream open(String key) throws IOException;
    }

    public static final class Imported implements AutoCloseable {
        private final ImportResult result;
        private YsmManifest historical;
        private final ResourceBudget.Reservation ownership;
        private final Session session;
        private final String containerId;
        private final String rawSha256;
        private boolean retired;
        private int borrowers;
        private final Map<String, Map<BoneSemantic, Locator>> hands = new LinkedHashMap<>();
        private final Map<String, List<CodedControllerDefinition>> controllers = new LinkedHashMap<>();
        private final Map<String, HumanoidMotion> motions = new LinkedHashMap<>();
        private final Map<String, PoseAnimationLibrary> animations = new LinkedHashMap<>();
        private Imported(ImportResult result, ResourceBudget.Reservation ownership, Session session, YsmManifest historical,
                         String containerId, String rawSha256) {
            this.historical = historical;
            this.result = result;
            this.ownership = ownership;
            this.session = session;
            this.containerId = Objects.requireNonNull(containerId);
            this.rawSha256 = Objects.requireNonNull(rawSha256);
        }
        /** Canonical identity for one imported variant; publication owns revision advancement. */
        public synchronized CanonicalAssetIdentity canonicalIdentity(String variantKey) {
            var document = requireAsset(variantKey).document();
            return new CanonicalAssetIdentity(document.identity(), containerId, document.identity(), 0,
                    document.sourceFormat(), metadataString(document, "source_revision", "unknown"), rawSha256);
        }
        public synchronized List<String> variantKeys() {
            requireActive();
            return result.models().stream().map(ImportResult.Model::key).toList();
        }

        private Map<String, String> selections;

        /** YSM materials are alternate skins on one player document. Other formats keep their
         * document keys and per-mesh materials. The first entry is the authored default. */
        public synchronized List<String> playerSelections() {
            return List.copyOf(selectionIndex().keySet());
        }

        /** Resolve a validated catalogue choice without creating an asset per skin. */
        public synchronized String playerDocumentKey(String selection) {
            String key = selectionIndex().get(selection);
            if (key == null) throw new IllegalArgumentException("Unknown player selection: " + selection);
            return key;
        }

        private Map<String, String> selectionIndex() {
            requireActive();
            session.token.check();
            if (selections != null) return selections;
            var preferred = preferredVariantKey();
            var document = requireAsset(preferred).document();
            var sorted = new java.util.TreeMap<String, String>();
            String first = preferred;
            if (document.sourceFormat().startsWith("ysm-") && !document.materials().isEmpty()) {
                int index = document.meshes().isEmpty() ? 0 : document.meshes().get(0).materialIndex();
                first = document.materials().get(index).name();
                if (historical != null) {
                    String authored = historical.setting("default_texture");
                    if (!authored.isBlank() && document.materials().stream().anyMatch(m -> authored.equals(m.name())))
                        first = authored;
                }
                for (var material : document.materials()) {
                    if (sorted.putIfAbsent(material.name(), preferred) != null)
                        throw new IllegalArgumentException("Duplicate YSM skin: " + material.name());
                }
            } else {
                for (var part : result.models()) if (isPlayer(part)) sorted.put(part.key(), part.key());
            }
            var ordered = new LinkedHashMap<String, String>();
            ordered.put(first, sorted.remove(first));
            ordered.putAll(sorted);
            return selections = ordered;
        }

        /** A raw YSM pack without an arm file projects its main geometry twice. Never draw that
         * fallback in camera space. Historical archives only emit an arm key for an authored part. */
        public synchronized java.util.Optional<String> firstPersonKey(String selected) {
            requireActive();
            if (!"player/main".equals(selected)) return java.util.Optional.empty();
            var main = requireAsset(selected).document();
            if (!main.sourceFormat().startsWith("ysm-")) return java.util.Optional.empty();
            return result.models().stream().filter(part -> part.key().equals("player/arm"))
                    .filter(part -> {
                        var arm = part.asset().document();
                        if (!arm.sourceFormat().equals(main.sourceFormat()) || arm.meshes().isEmpty()) return false;
                        if (!main.sourceFormat().startsWith("ysm-raw-")) return true;
                        var path = geometryPath(arm);
                        return path != null && !path.equals(geometryPath(main));
                    }).map(ImportResult.Model::key).findFirst();
        }

        private static String geometryPath(dev.spm.core.api.ModelDocument document) {
            return document.metadata().get("ysm") instanceof dev.spm.core.api.ModelDocument.JsonObject ysm
                    && ysm.get("geometry_path") instanceof dev.spm.core.api.ModelDocument.JsonString path
                    ? path.value() : null;
        }

        private static boolean isPlayer(ImportResult.Model variant) {
            return !variant.asset().document().sourceFormat().startsWith("ysm-")
                    || variant.key().equals("player/main");
        }

        /** Sparkle-Morpher selection policy: Figura's avatar first, then lexical variant key. */
        public synchronized String preferredVariantKey() {
            requireActive();
            return result.models().stream().filter(Imported::isPlayer)
                    .min(java.util.Comparator.comparing((ImportResult.Model model) -> !isAvatar(model))
                            .thenComparing(ImportResult.Model::key))
                    .orElseThrow(() -> new IllegalStateException("Import produced no model variants"))
                    .key();
        }

        private static boolean isAvatar(ImportResult.Model model) {
            String path = model.key().toLowerCase(java.util.Locale.ROOT);
            String name = path.substring(path.lastIndexOf('/') + 1);
            String identity = model.asset().document().identity().toLowerCase(java.util.Locale.ROOT);
            return name.equals("avatar.bbmodel")
                    || (identity.contains("avatar") && !identity.contains("avatar.nbt"));
        }
        /** Read the original SPM manifest without serializing it or building a second model tree. */
        public synchronized java.util.Optional<YsmManifest> ysmManifest() {
            requireActive();
            if (historical != null) return java.util.Optional.of(historical);
            var document = requireAsset(preferredVariantKey()).document();
            if (document.sourceFormat().startsWith("ysm-raw-")
                    && document.metadata().get("ysm") instanceof dev.spm.core.api.ModelDocument.JsonObject ysm
                    && ysm.get("manifest") instanceof dev.spm.core.api.ModelDocument.JsonObject manifest)
                return java.util.Optional.of(new YsmManifest(manifest));
            return java.util.Optional.empty();
        }

        public synchronized List<String> diagnostics() {
            requireActive();
            return result.diagnostics().stream().map(ImportDiagnostic::message).toList();
        }
        public synchronized InputStream open(String key) throws IOException {
            requireActive();
            return result.resources().open(new ResourceKey(key));
        }

        /** One retained player per entity or GUI instance, sharing this import's immutable asset. */
        public synchronized ModelPlayer player(String variantKey) {
            var asset = requireAsset(variantKey);
            var lease = asset.acquire();
            try {
                var locators = hands.computeIfAbsent(variantKey, ignored -> ModelPlayer.handLocators(lease.document()));
                var library = animationLibrary(variantKey);
                var layers = controllers.computeIfAbsent(variantKey, ignored -> ModelPlayer.layers(lease.document(),
                        library, new ScriptBudget(8_000_000, 128, session.token)));
                var motion = motions.computeIfAbsent(variantKey, ignored ->
                        new HumanoidMotion(lease.document(), library, layers.size() > 2));
                var figura = lease.document().sourceFormat().toLowerCase(java.util.Locale.ROOT).startsWith("figura")
                        ? result : null;
                var player = new ModelPlayer(lease, variantKey, figura, library, locators, layers, motion,
                        session.budget, session.token, this::releaseBorrower);
                borrowers++;
                return player;
            } catch (RuntimeException | Error failure) {
                lease.close();
                throw failure;
            }
        }

        /** Upload static geometry once. The frame path emits bone palettes only. */
        public void upload(String variantKey, ModelPlayer.MeshSink sink) throws IOException {
            upload(variantKey, null, sink);
        }

        /** Match a YSM skin by name independently on each document, never by shared slot number. */
        public void upload(String variantKey, String selection, ModelPlayer.MeshSink sink) throws IOException {
            Objects.requireNonNull(sink);
            final ModelAsset.Lease lease;
            final ModelAsset asset;
            synchronized (this) {
                asset = requireAsset(variantKey);
                lease = asset.acquire();
                borrowers++;
            }
            try (lease) {
                var document = lease.document();
                var rig = asset.skinningRig().orElse(null);
                int selected = -1;
                if (selection != null && document.sourceFormat().startsWith("ysm-") && !document.materials().isEmpty()) {
                    for (int i = 0; i < document.materials().size(); i++) {
                        if (document.materials().get(i).name().equals(selection)) { selected = i; break; }
                    }
                    if (selected < 0) throw new IOException("Missing skin " + selection + " on " + variantKey);
                }
                for (var mesh : document.meshes()) {
                    session.token.check();
                    int slotIndex = selected < 0 ? mesh.materialIndex() : selected;
                    var material = document.materials().get(slotIndex);
                    var keys = material.resources().stream().map(ResourceKey::path).toList();
                    var vertices = mesh.vertices();
                    try (var reader = new MaterialReader(keys, material)) {
                        var positions = vertices.positions();
                        var normals = vertices.normals();
                        if (rig != null && rig.skin(mesh.name()) instanceof MeshSkin.Weighted skin) {
                            if (skin.method() != SkinningMethod.BDEF)
                                throw new IOException("Unsupported SPM skinning method: " + skin.method());
                            if (skin.targetCount() > 0) {
                                var morph = asset.defaultSkinState().morph(mesh.name(), skin.targetCount());
                                addDeltas(positions, MorphApplicator.positions(skin.morphTargets(), morph, skin.vertexCount()));
                                addDeltas(normals, MorphApplicator.normals(skin.morphTargets(), morph, skin.vertexCount()));
                            }
                            var weights = skin.weights();
                            float[] inverse;
                            if (skin.hasInverseBindMatrices()) inverse = skin.inverseBindMatrices();
                            else {
                                var bind = BindMatrices.evaluateCached(document.skeleton(), document.bindPose());
                                inverse = new float[Math.multiplyExact(16, weights.boneCount())];
                                var used = new boolean[weights.boneCount()];
                                for (int v = 0; v < weights.vertexCount(); v++) {
                                    for (int slot = 0; slot < weights.influenceCount(v); slot++) {
                                        int bone = weights.boneIndex(v, slot);
                                        if (used[bone]) continue;
                                        var matrix = BindMatrices.inverse(bind, bone);
                                        if (matrix == null) throw new IOException("Singular SPM bind transform: " + bone);
                                        System.arraycopy(matrix, 0, inverse, bone * 16, 16);
                                        used[bone] = true;
                                    }
                                }
                            }
                            sink.upload(slotIndex, keys, reader, positions, normals, mesh.uvs(),
                                    weights.boneIndices(), vertices.colorsRgba(), vertices.glow(), mesh.indices(),
                                    weights.weights(), inverse);
                        } else {
                            sink.upload(slotIndex, keys, reader, positions, normals, mesh.uvs(),
                                    vertices.boneIndices(), vertices.colorsRgba(), vertices.glow(), mesh.indices(), null, null);
                        }
                    }
                }
            } finally {
                releaseBorrower();
            }
        }

        private static void addDeltas(float[] values, float[] delta) throws IOException {
            if (delta == null) return;
            for (int i = 0; i < values.length; i++) {
                values[i] += delta[i];
                if (!Float.isFinite(values[i])) throw new IOException("Invalid morphed vertex");
            }
        }

        /** Evaluates the authored bind pose, including the authored initial morph weights. */
        public void preview(String variantKey, PreviewSink sink) throws IOException {
            renderPreview(variantKey, null, 0, sink);
        }

        /** Lists authored pose clips available to the SPM sampler for this variant. */
        public synchronized List<String> previewClips(String variantKey) {
            return animationLibrary(variantKey).names().stream().sorted().toList();
        }

        public synchronized double clipDurationSeconds(String variantKey, String clip) {
            var library = animationLibrary(variantKey);
            if (!library.hasClip(clip)) return 0;
            double duration = library.clipSummary(clip).durationSeconds();
            return Double.isFinite(duration) && duration > 0 ? duration : 0;
        }

        private PoseAnimationLibrary animationLibrary(String variantKey) {
            var asset = requireAsset(variantKey);
            return animations.computeIfAbsent(variantKey, ignored -> PoseAnimationLibrary.fromModel(
                    asset.document(), new ScriptBudget(8_000_000, 128, session.token)));
        }

        /** Samples a single authored clip for a thumbnail without player state or effects. */
        public void previewAnimation(String variantKey, String clip, double seconds, PreviewSink sink)
                throws IOException {
            Objects.requireNonNull(clip, "clip");
            if (!Double.isFinite(seconds) || seconds < 0) throw new IllegalArgumentException("Invalid preview time");
            renderPreview(variantKey, clip, seconds, sink);
        }

        private void renderPreview(String variantKey, String clip, double seconds, PreviewSink sink) throws IOException {
            Objects.requireNonNull(sink, "sink");
            try (var preview = previewFrame(variantKey, clip, seconds)) {
                int skin = -1;
                if (historical != null) {
                    var authored = historical.setting("default_texture");
                    for (int i = 0; !authored.isBlank() && i < preview.materials().size(); i++) {
                        if (authored.equals(preview.materials().get(i).name())) { skin = i; break; }
                    }
                }
                for (var mesh : preview.frame().meshes()) {
                    session.token.check();
                    int[] indices = mesh.indices();
                    if (indices.length == 0) continue;
                    var vertices = mesh.vertices();
                    int material = skin < 0 ? mesh.materialIndex() : skin;
                    var resources = preview.materials().get(material).resources().stream()
                            .map(ResourceKey::path).toList();
                    try (var reader = new MaterialReader(resources, preview.materials().get(material))) {
                        sink.triangles(material, resources, reader, vertices.positions(), vertices.normals(),
                                mesh.uvs(), indices);
                    }
                }
            }
        }

        private final class MaterialReader implements PreviewResources, AutoCloseable {
            private final List<String> keys;
            private boolean closed;

            private final int width, height;
            MaterialReader(List<String> keys, dev.spm.core.api.ModelDocument.Material material) {
                this.keys = keys;
                width = material.textureWidth();
                height = material.textureHeight();
            }
            @Override public int textureWidth() { return width; }
            @Override public int textureHeight() { return height; }

            @Override public synchronized InputStream open(String key) throws IOException {
                if (closed) throw new IllegalStateException("Preview material callback ended");
                if (!keys.contains(key)) throw new FileNotFoundException(key);
                session.token.check();
                return result.resources().open(new ResourceKey(key));
            }

            @Override public synchronized void close() { closed = true; }
        }

        private static final class PreviewFrame implements AutoCloseable {
            private final Imported owner;
            private final CpuFrame frame;
            private final List<dev.spm.core.api.ModelDocument.Material> materials;
            private boolean closed;

            private PreviewFrame(Imported owner, CpuFrame frame,
                                 List<dev.spm.core.api.ModelDocument.Material> materials) {
                this.owner = owner;
                this.frame = frame;
                this.materials = materials;
            }

            CpuFrame frame() { return frame; }
            List<dev.spm.core.api.ModelDocument.Material> materials() { return materials; }

            @Override public synchronized void close() {
                if (closed) return;
                closed = true;
                try { frame.close(); } finally { owner.releaseBorrower(); }
            }
        }

        private ModelAsset requireAsset(String variantKey) {
            Objects.requireNonNull(variantKey, "variantKey");
            requireActive();
            session.token.check();
            for (var variant : result.models()) {
                if (variant.key().equals(variantKey)) return variant.asset();
            }
            throw new IllegalArgumentException("Unknown model variant: " + variantKey);
        }

        private ScriptBudget previewScriptBudget() {
            return new ScriptBudget(1_000_000, 64, session.token);
        }

        private synchronized PreviewFrame previewFrame(String variantKey, String clip, double seconds) {
            var asset = requireAsset(variantKey);
            var document = asset.document();
            var pose = document.bindPose();
            if (clip != null) {
                var budget = previewScriptBudget();
                var library = animationLibrary(variantKey);
                if (!library.hasClip(clip)) throw new IllegalArgumentException("Unknown preview clip: " + clip);
                var context = new MolangContext(Map.of(), Map.of(), Map.of(), budget);
                pose = library.sample(clip, seconds, context, pose);
            }
            var rig = asset.skinningRig().orElse(null);
            var frame = rig == null || !rig.hasWeights()
                    ? ModelFrameRenderer.render(asset, pose, session.budget, session.token)
                    : ModelFrameRenderer.render(asset, pose, rig, asset.defaultSkinState(),
                            session.budget, session.token);
            borrowers++;
            return new PreviewFrame(this, frame, document.materials());
        }

        @Override public synchronized void close() {
            if (retired) return;
            retired = true;
            if (borrowers == 0) releaseImport();
        }

        private synchronized void releaseBorrower() {
            if (borrowers <= 0) {
                throw new IllegalStateException("Import borrower released more than once");
            }
            if (--borrowers == 0 && retired) releaseImport();
        }

        private void requireActive() {
            if (retired) throw new IllegalStateException("Import result closed");
        }

        private void releaseImport() {
            historical = null;
            selections = null;
            controllers.clear();
            motions.clear();
            hands.clear();
            animations.clear();
            try { result.close(); } finally { ownership.close(); }
        }
    }

    /**
     * Loads a source together with an explicitly authorized sibling-resource map.
     * This is required by package formats; no filesystem or network lookup is implicit.
     */
    public Imported load(String identity, String entryName, Map<String, byte[]> resources,
                         Session session) throws IOException {
        try (var cancellation = new ImportCancellation(session, () -> false)) {
            return load(identity, entryName, resources, cancellation);
        }
    }

    private Imported load(String identity, String entryName, Map<String, byte[]> resources,
                          ImportCancellation cancellation) throws IOException {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(entryName, "entryName");
        Objects.requireNonNull(resources, "resources");
        var session = cancellation.session;
        cancellation.check();
        var entry = new ResourceKey(entryName);
        var inputs = new LinkedHashMap<ResourceKey, byte[]>();
        long size = 0;
        for (var file : resources.entrySet()) {
            cancellation.check();
            var key = new ResourceKey(file.getKey());
            var bytes = Objects.requireNonNull(file.getValue());
            if (inputs.putIfAbsent(key, bytes) != null) throw new IOException("Duplicate " + key);
            size = Math.addExact(size, bytes.length);
        }
        if (!inputs.containsKey(entry)) throw new FileNotFoundException(entry.path());
        var ownership = session.budget.reserve(size);
        boolean transferred = false;
        try {
            inputs.replaceAll((key, bytes) -> {
                cancellation.check();
                return bytes.clone();
            });
            var imported = loadOwned(identity, entry, inputs, cancellation, FormatHint.AUTO, ownership);
            transferred = true;
            return imported;
        } finally {
            if (!transferred) ownership.close();
        }
    }

    /** On success the returned import takes over the caller's reservation for the owned arrays. */
    private Imported loadOwned(String identity, ResourceKey entry, Map<ResourceKey, byte[]> inputs,
                               ImportCancellation cancellation, FormatHint requestedHint,
                               ResourceBudget.Reservation ownership) throws IOException {
        var session = cancellation.session;
        try {
            ResourceResolver resolver = key -> {
                cancellation.check();
                var value = inputs.get(key);
                if (value == null) throw new FileNotFoundException(key.path());
                return new ByteArrayInputStream(value);
            };
            var policy = DecodePolicy.conservative();
            var data = inputs.get(entry);
            // AUTO also accepts catalogue filenames. Probe a neutral key to distinguish
            // real envelopes from e.g. a UTF-8 BOM on ysm.json, regardless of the actual name.
            boolean envelope = ysm.accepts(FormatHint.AUTO, ENVELOPE_PROBE,
                    java.nio.ByteBuffer.wrap(data, 0, Math.min(8, data.length)));
            if (envelope && requestedHint != FormatHint.AUTO)
                throw new IOException("Expected a project descriptor, not a YSM envelope");
            boolean catalogue = !envelope && (requestedHint == FormatHint.YSM
                    || (requestedHint == FormatHint.AUTO && entry.equals(ysmEntry(PackageClassifier.classify(inputs.keySet())))));
            var hint = catalogue ? FormatHint.YSM
                    : requestedHint == FormatHint.AUTO ? importHint(data, policy) : requestedHint;
            // The pinned unified parser replays the entry through a plain resolver, which loses
            // the ResourceCatalog entry set required by the raw YSM adapter.
            var source = new ModelSource(identity, entry,
                    catalogue ? ResourceCatalog.of(inputs.keySet(), resolver) : resolver);
            cancellation.check();
            var request = new ImportRequest(source, hint, policy, session.budget, session.token);
            // Only V3 uses the BOM-prefixed envelope. V1/V2 remain on the raw archive adapter.
            if (envelope && (data[0] & 255) == 0xef) {
                return loadHistorical(data, request, cancellation, ownership);
            }
            var result = catalogue || envelope ? ysm.importModel(request) : parser.importModel(request);
            try {
                cancellation.check();
                return new Imported(result, ownership, session, null, digestInputs(inputs), digest(data));
            } catch (RuntimeException | Error failure) {
                try { result.close(); } catch (RuntimeException | Error cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
        } catch (ModelImportException failure) {
            if (failure.getCause() instanceof CancellationException cancelled) throw cancelled;
            cancellation.check();
            switch (failure.diagnostic().code()) {
                case UNSUPPORTED_FEATURE, INPUT_LIMIT, EXPANDED_LIMIT, OBJECT_LIMIT, COLLECTION_LIMIT,
                     STRING_LIMIT, DEPTH_LIMIT -> throw new ProjectionUnavailable(failure);
                default -> throw new IOException(failure.getMessage(), failure);
            }
        }
    }

    /** Use the core adapter's streaming codec and ownership transaction. The high-level adapter
     * does not expose info after lowering, so capture the catalogue before ownership transfers. */
    private Imported loadHistorical(byte[] data, ImportRequest request, ImportCancellation cancellation,
                                    ResourceBudget.Reservation ownership) throws IOException {
        var policy = request.policy();
        var budget = request.budget();
        var token = request.cancellation();
        try (var transaction = new ImportTransaction();
             var payload = YsmEnvelopeCodec.decode(data, policy, budget, token);
             var tree = YsmHistoricalCodec.decodeForImport(payload.bytes(), policy, budget, token)) {
            cancellation.check();
            if (cancellation.session.publication) HistoricalCatalogue.requirePublicSource(tree.root());
            var manifest = HistoricalCatalogue.read(tree.root(), budget, transaction);
            var imported = YsmModelImporter.importPayload(tree, policy, budget, token);
            transaction.retain(imported);
            transaction.resources(ResourceCatalog.of(imported.resources(), imported::open));
            for (var variant : imported.variants()) {
                cancellation.check();
                if (variant.document().isEmpty()) throw new ProjectionUnavailable(variant.limitation());
                transaction.add(variant.sourceType() + "/" + variant.sourceKey(), variant.document().orElseThrow());
            }
            cancellation.check();
            return new Imported(transaction.finish(), ownership, cancellation.session, manifest,
                    "sha256:" + digest(data), digest(data));
        } catch (DecodeLimitException limit) {
            throw new ProjectionUnavailable(limit.getMessage());
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid historical model", invalid);
        }
    }

    private static String metadataString(dev.spm.core.api.ModelDocument document, String key, String fallback) {
        var value = document.metadata().get(key);
        return value instanceof dev.spm.core.api.ModelDocument.JsonString string && !string.value().isBlank()
                ? string.value() : fallback;
    }
    private static String digestInputs(Map<ResourceKey,byte[]> inputs) {
        try {
            var digest=MessageDigest.getInstance("SHA-256");
            inputs.entrySet().stream().sorted(Map.Entry.comparingByKey(java.util.Comparator.comparing(ResourceKey::path)))
                    .forEach(entry->{digest.update(entry.getKey().path().getBytes(java.nio.charset.StandardCharsets.UTF_8));digest.update((byte)0);digest.update(entry.getValue());});
            return "sha256:"+java.util.HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
    private static String digest(byte[] bytes) {
        try { var digest=MessageDigest.getInstance("SHA-256");return java.util.HexFormat.of().formatHex(digest.digest(bytes)); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    /** Source file or closed model pack; never resolves resources from disk or the network. */
    public Imported loadArchive(String name, byte[] bytes, Session session) throws IOException {
        return loadArchive(name, bytes, session, () -> false);
    }

    /** The host task can cancel this import without cancelling the lifetime of a returned asset. */
    public Imported loadArchive(String name, byte[] bytes, Session session, BooleanSupplier cancelled) throws IOException {
        try (var cancellation = new ImportCancellation(session, cancelled)) {
            return loadArchive(name, bytes, cancellation);
        }
    }

    private Imported loadArchive(String name, byte[] bytes, ImportCancellation cancellation) throws IOException {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(bytes, "bytes");
        var session = cancellation.session;
        cancellation.check();
        if (isZip(bytes)) {
            var policy = DecodePolicy.conservative();
            try (var compressed = session.budget.reserve(bytes.length);
                 var zip = SpmZipDiscovery.open(bytes, policy)) {
                var entries = SpmZipDiscovery.entries(zip, policy);
                var kind = PackageClassifier.classify(entries.keySet());
                var hint = switch (kind) {
                    case BBMODEL_PROJECT, BBMODEL_PACK -> FormatHint.BBMODEL;
                    case BEDROCK_PACK -> FormatHint.BEDROCK;
                    case GLTF_GLB -> FormatHint.GLTF;
                    case V3D_PACKAGE -> FormatHint.V3D;
                    case YSM_MANIFEST, YSM_LEGACY_ARCHIVE -> FormatHint.YSM;
                    default -> FormatHint.AUTO;
                };
                if (hint != FormatHint.AUTO) {
                    var entry = hint == FormatHint.YSM ? ysmEntry(kind)
                            : entries.keySet().stream().filter(key -> isPackageProject(key.path(), hint))
                                    .min(java.util.Comparator.comparing(ResourceKey::path)).orElse(null);
                    if (!entries.containsKey(entry)) throw new IOException("Model pack has no root project entry");
                    long total = 0;
                    for (var item : entries.values()) {
                        cancellation.check();
                        long size = item.getSize();
                        if (!zip.canReadEntryData(item) || size < 0 || size >= Integer.MAX_VALUE
                                || size > policy.maxExpandedBytes() - total)
                            throw new IOException("Unsupported entry or ZIP expanded size limit");
                        total += size;
                    }
                    var expanded = session.budget.reserve(total);
                    boolean transferred = false;
                    try {
                        var files = new LinkedHashMap<ResourceKey, byte[]>();
                        for (var item : entries.entrySet()) {
                            cancellation.check();
                            var physical = item.getValue();
                            var data = SpmZipDiscovery.read(zip, physical, cancellation::check);
                            files.put(item.getKey(), data);
                        }
                        var selectedHint = hint == FormatHint.GLTF && entry.path()
                                .toLowerCase(java.util.Locale.ROOT).endsWith(".glb") ? FormatHint.GLB : hint;
                        var imported = loadOwned(name, entry, files, cancellation, selectedHint, expanded);
                        transferred = true;
                        return imported;
                    } finally {
                        if (!transferred) expanded.close();
                    }
                }
            }
        }
        return load(name, name, Map.of(name, bytes), cancellation);
    }

    private static ResourceKey ysmEntry(ModelSourceKind kind) {
        return switch (kind) {
            case YSM_MANIFEST -> new ResourceKey("ysm.json");
            case YSM_LEGACY_ARCHIVE -> new ResourceKey("main.json");
            default -> null;
        };
    }

    private static boolean isPackageProject(String path, FormatHint hint) {
        // V3D resolves its manifest and companion files from the package root.
        if (hint == FormatHint.V3D) return path.equals("v3d.json");
        String lower = path.toLowerCase(java.util.Locale.ROOT);
        if (hint == FormatHint.BBMODEL) return lower.endsWith(".bbmodel");
        if (hint == FormatHint.GLTF) return lower.endsWith(".gltf") || lower.endsWith(".glb");
        return lower.endsWith(".geo.json") || lower.equals("geometry.json") || lower.endsWith("/geometry.json");
    }
}
