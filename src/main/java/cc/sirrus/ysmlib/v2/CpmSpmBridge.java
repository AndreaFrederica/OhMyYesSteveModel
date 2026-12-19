package cc.sirrus.ysmlib.v2;

import cc.sirrus.ysmlib.YsmRuntime;
import cc.sirrus.ysmlib.cpm.CpmCompiledModel;
import cc.sirrus.ysmlib.cpm.CpmDocument;
import cc.sirrus.ysmlib.cpm.CpmFeatures;
import cc.sirrus.ysmlib.cpm.CpmPoseSession;
import cc.sirrus.ysmlib.render.Geometry;
import cc.sirrus.ysmlib.scene.ByteData;
import dev.spm.core.api.BoneMatrices;
import dev.spm.core.api.BonePose;
import dev.spm.core.api.ModelDocument;
import dev.spm.core.api.ResourceKey;
import dev.spm.core.api.Skeleton;
import dev.spm.core.api.VertexBatch;
import dev.spm.core.render.cpu.BoneEvaluator;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.*;
import org.joml.Matrix3f;
import org.joml.Matrix4f;

/**
 * Unified CPM -> SPM ModelDocument projection and per-entity palette player.
 * Eliminates the Mixel GeoModel/ModelData intermediate encoding while preserving
 * exact Legacy and Remake CPM geometry and bone-transform semantics.
 */
public final class CpmSpmBridge {
    private static final ResourceKey ATLAS_KEY = new ResourceKey("cpm_atlas.png");
    private static final int DEFAULT_GLOW = 255;
    private static final int FULLBRIGHT_GLOW = 15;
    private static final int WHITE_ABGR = 0xFFFFFFFF;
    private static final float[] ROOT_IDENTITY = {1,0,0,0, 0,1,0,0, 0,0,1,0, 0,0,0,1};

    private CpmSpmBridge() {}

    /** Projected SPM document plus atlas PNG bytes and authoring metadata. */
    public record Projected(ModelDocument document, CpmBake bake, boolean legacy,
                            Map<String, Integer> boneIndexByName) {
        public Projected {
            Objects.requireNonNull(document, "document");
            Objects.requireNonNull(bake, "bake");
            boneIndexByName = Map.copyOf(boneIndexByName);
        }

        public void upload(ModelPlayer.MeshSink sink) throws IOException {
            Objects.requireNonNull(sink, "sink");
            var mesh = document.meshes().get(0);
            var batch = mesh.vertices();
            var png = bake.png().copy();
            ModelLibrary.PreviewResources resources = new ModelLibrary.PreviewResources() {
                @Override public int textureWidth() { return bake.width(); }
                @Override public int textureHeight() { return bake.height(); }
                @Override public InputStream open(String key) throws IOException {
                    if (!ATLAS_KEY.path().equals(key)) throw new IOException("Unknown CPM resource: " + key);
                    return new ByteArrayInputStream(png);
                }
            };
            sink.upload(0, List.of(ATLAS_KEY.path()), resources,
                    batch.positions(), batch.normals(), mesh.uvs(), batch.boneIndices(),
                    batch.colorsRgba(), batch.glow(), mesh.indices(), null, null);
        }
    }

    /** Project a CPM document directly into a standard spm-core ModelDocument. */
    public static Projected project(CpmDocument source, byte[] identity) throws IOException {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(identity, "identity");
        var compiled = YsmRuntime.cpm().compileCanonical(source);
        var bake = CpmBake.build(compiled);
        return project(source, bake, identity);
    }

    static Projected project(CpmDocument source, CpmBake bake, byte[] identity) throws IOException {
        boolean legacy = source instanceof CpmDocument.Legacy;
        var model = bake.model();
        var bones = model.bones();
        int boneCount = bones.size();
        var names = new ArrayList<String>(boneCount);
        var indexByName = new LinkedHashMap<String, Integer>(boneCount);
        for (int i = 0; i < boneCount; i++) {
            var name = bones.get(i).name();
            names.add(name);
            indexByName.put(name, i);
        }
        var parents = new int[boneCount];
        var pivots = new float[boneCount * 3];
        for (int i = 0; i < boneCount; i++) {
            var b = bones.get(i);
            parents[i] = b.parent() == null ? -1 : indexByName.getOrDefault(b.parent(), -1);
            // Store pivots in block units (pixels / 16) matching spm-core Skeleton convention.
            pivots[i * 3] = b.pivot().x() / 16f;
            pivots[i * 3 + 1] = b.pivot().y() / 16f;
            pivots[i * 3 + 2] = b.pivot().z() / 16f;
        }
        var skeleton = new Skeleton(names, parents, pivots);

        int quadCount = 0;
        for (var b : bones) for (var c : b.cubes()) quadCount += c.faces().size();
        int vertexCount = quadCount * 4;
        int indexCount = quadCount * 6;
        var positions = new float[vertexCount * 3];
        var normals = new float[vertexCount * 3];
        var uvs = new float[vertexCount * 2];
        var boneIndices = new int[vertexCount];
        var glow = new int[vertexCount];
        var colorsRgba = new int[vertexCount];
        var indices = new int[indexCount];
        var faces = new ArrayList<ModelDocument.Face>(quadCount);
        Arrays.fill(glow, DEFAULT_GLOW);
        Arrays.fill(colorsRgba, WHITE_ABGR);

        float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY, minZ = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
        int v = 0, idx = 0;
        for (int bi = 0; bi < boneCount; bi++) {
            var b = bones.get(bi);
            var cubes = b.cubes();
            for (int ci = 0; ci < cubes.size(); ci++) {
                var cube = cubes.get(ci);
                var verts = cube.positions();
                for (var face : cube.faces()) {
                    int firstVertex = v;
                    var corners = face.indices();
                    var faceUvs = face.uv();
                    var n = face.normal();
                    for (int k = 0; k < 4; k++) {
                        var pt = verts.get(corners.get(k));
                        var uv = faceUvs.get(k);
                        positions[v * 3] = pt.x();
                        positions[v * 3 + 1] = pt.y();
                        positions[v * 3 + 2] = pt.z();
                        normals[v * 3] = n.x();
                        normals[v * 3 + 1] = n.y();
                        normals[v * 3 + 2] = n.z();
                        uvs[v * 2] = uv.x();
                        uvs[v * 2 + 1] = uv.y();
                        boneIndices[v] = bi;
                        if (pt.x() < minX) minX = pt.x();
                        if (pt.y() < minY) minY = pt.y();
                        if (pt.z() < minZ) minZ = pt.z();
                        if (pt.x() > maxX) maxX = pt.x();
                        if (pt.y() > maxY) maxY = pt.y();
                        if (pt.z() > maxZ) maxZ = pt.z();
                        v++;
                    }
                    indices[idx++] = firstVertex;
                    indices[idx++] = firstVertex + 1;
                    indices[idx++] = firstVertex + 2;
                    indices[idx++] = firstVertex;
                    indices[idx++] = firstVertex + 2;
                    indices[idx++] = firstVertex + 3;
                    faces.add(new ModelDocument.Face(bi, ci, firstVertex, "face", false));
                }
            }
        }
        var bounds = vertexCount == 0
                ? new ModelDocument.Bounds(0, 0, 0, 0, 0, 0)
                : new ModelDocument.Bounds(minX, minY, minZ, maxX, maxY, maxZ);
        var batch = new VertexBatch(positions, normals, boneIndices, glow, colorsRgba);
        var mesh = new ModelDocument.Mesh("cpm_main", batch, uvs, indices, faces, bounds, 0);
        var material = new ModelDocument.Material("cpm_atlas", bake.width(), bake.height(), List.of(ATLAS_KEY));

        var locators = new ArrayList<ModelDocument.Locator>();
        for (var entry : bake.locators().entrySet()) {
            var bi = indexByName.get(entry.getKey());
            if (bi != null) {
                locators.add(new ModelDocument.Locator(entry.getValue(), bi, new float[3], new float[3], false));
            }
        }
        var metaMap = new LinkedHashMap<String, ModelDocument.JsonValue>();
        metaMap.put("source_revision", new ModelDocument.JsonString("cpm-v2"));
        metaMap.put("cpm_scale", new ModelDocument.JsonNumber(bake.scale()));
        String hex = HexFormat.of().formatHex(identity);
        var document = new ModelDocument(
                "cpm:" + hex,
                legacy ? "cpm-legacy" : "cpm-remake",
                skeleton,
                List.of(mesh),
                BonePose.identity(boneCount),
                List.of(material),
                List.copyOf(locators),
                new ModelDocument.JsonObject(metaMap));
        return new Projected(document, bake, legacy, indexByName);
    }

    /** Per-entity CPM player emitting standard ModelPlayer.PaletteSink buffers. */
    public static final class CpmPlayer implements AutoCloseable {
        private final Projected projected;
        private final CpmPoseSession session;
        private boolean initialized;
        private boolean closed;
        private BoneMatrices lastMatrices;

        CpmPlayer(Projected projected, CpmPoseSession session) {
            this.projected = Objects.requireNonNull(projected, "projected");
            this.session = Objects.requireNonNull(session, "session");
        }

        public ModelDocument document() { return projected.document(); }
        public float scale() { return projected.bake().scale(); }
        public Map<String, String> hostBones() { return session.hostBones(); }

        public synchronized void setHostPose(Map<String, CpmPoseSession.BonePose> hostPose) {
            requireOpen();
            session.setHostPose(hostPose);
        }

        public synchronized void evaluate(double age, Map<String, Double> inputs, ModelPlayer.PaletteSink sink) {
            requireOpen();
            Objects.requireNonNull(sink, "sink");
            if (!initialized) {
                session.init(age);
                initialized = true;
            }
            var poses = session.tick(age, inputs);
            var matrices = evaluateMatrices(projected, session, poses);
            lastMatrices = matrices;
            sink.upload(matrices.transforms(), matrices.normals(), matrices.visible(),
                    matrices.colorsRgba(), matrices.glow());
        }

        public synchronized List<CpmFeatures.Spawn> drainParticles() {
            requireOpen();
            return session.drainParticles();
        }

        public synchronized Optional<float[]> locatorTransform(String locatorName) {
            requireOpen();
            if (lastMatrices == null) return Optional.empty();
            for (var locator : projected.document().locators()) {
                if (!locator.name().equals(locatorName)) continue;
                var evaluated = BoneEvaluator.evaluateLocators(List.of(locator), lastMatrices).get(0);
                return evaluated.visible() ? Optional.of(evaluated.transform()) : Optional.empty();
            }
            return Optional.empty();
        }

        private void requireOpen() {
            if (closed) throw new IllegalStateException("CPM player closed");
        }

        @Override
        public synchronized void close() {
            if (closed) return;
            closed = true;
            lastMatrices = null;
            session.close();
        }
    }

    /** Evaluate CPM poses into spm-core BoneMatrices using exact Legacy or Modern math. */
    static BoneMatrices evaluateMatrices(Projected projected, CpmPoseSession session,
                                         Map<String, CpmPoseSession.BonePose> rawPoses) {
        var skeleton = projected.document().skeleton();
        int n = skeleton.boneCount();
        var mapped = new CpmPoseSession.BonePose[n];
        if (rawPoses != null) {
            for (var entry : rawPoses.entrySet()) {
                var target = session != null ? session.renderBoneName(entry.getKey()) : entry.getKey();
                var idx = projected.boneIndexByName().get(target);
                if (idx != null) mapped[idx] = entry.getValue();
            }
        }
        if (!projected.legacy()) {
            return evaluateModern(skeleton, mapped);
        }
        return evaluateLegacy(skeleton, mapped);
    }

    private static BoneMatrices evaluateModern(Skeleton skeleton, CpmPoseSession.BonePose[] poses) {
        int n = skeleton.boneCount();
        var rotations = new float[n * 3];
        var translations = new float[n * 3];
        var scales = new float[n * 3];
        var ownHidden = new boolean[n];
        var childrenHidden = new boolean[n];
        var glow = new int[n];
        var colorsRgba = new int[n];
        Arrays.fill(scales, 1f);
        Arrays.fill(glow, DEFAULT_GLOW);
        Arrays.fill(colorsRgba, WHITE_ABGR);
        for (int i = 0; i < n; i++) {
            var p = poses[i];
            if (p == null) continue;
            var pos = p.position();
            var rot = p.rotation();
            var scl = p.scale();
            // Matches CpmModernRenderPoseAdapter + JavaModelState mode 2 (X-reflected Bedrock +Y up):
            // attr = [pos[0], pos[1], pos[2]] -> T(-pos[0]/16, +pos[1]/16, +pos[2]/16)
            translations[i * 3] = (float) (-pos[0] / 16.0);
            translations[i * 3 + 1] = (float) (pos[1] / 16.0);
            translations[i * 3 + 2] = (float) (pos[2] / 16.0);
            rotations[i * 3] = (float) -Math.toRadians(rot[0]);
            rotations[i * 3 + 1] = (float) -Math.toRadians(rot[1]);
            rotations[i * 3 + 2] = (float) Math.toRadians(rot[2]);
            scales[i * 3] = (float) scl[0];
            scales[i * 3 + 1] = (float) scl[1];
            scales[i * 3 + 2] = (float) scl[2];
            ownHidden[i] = !p.visible();
            childrenHidden[i] = !p.visible();
            glow[i] = p.emissive() ? FULLBRIGHT_GLOW : DEFAULT_GLOW;
            colorsRgba[i] = packAbgr(p.color(), p.alpha());
        }
        var bonePose = new BonePose(rotations, translations, scales, ownHidden, childrenHidden, glow, colorsRgba);
        return BoneEvaluator.evaluate(skeleton, bonePose, ROOT_IDENTITY);
    }

    private static BoneMatrices evaluateLegacy(Skeleton skeleton, CpmPoseSession.BonePose[] poses) {
        int n = skeleton.boneCount();
        var matrices = new float[n * 16];
        var normals = new float[n * 9];
        var locators = new float[n * 3];
        var visible = new boolean[n];
        var descendants = new boolean[n];
        var glow = new int[n];
        var colorsRgba = new int[n];
        Arrays.fill(glow, DEFAULT_GLOW);
        Arrays.fill(colorsRgba, WHITE_ABGR);

        var worldMatrices = new Matrix4f[n];
        var worldNormals = new Matrix3f[n];
        for (int i : skeleton.evaluationOrder()) {
            int parent = skeleton.parent(i);
            if (parent >= 0 && !descendants[parent]) continue;
            var p = poses[i];
            float rx = 0, ry = 0, rz = 0, tx = 0, ty = 0, tz = 0, sx = 1, sy = 1, sz = 1;
            boolean vis = true;
            if (p != null) {
                var pos = p.position();
                var rot = p.rotation();
                var scl = p.scale();
                // Matches CpmLegacyRenderPoseAdapter:
                // attr pos = [-pos[0], +pos[1], pos[2]], rot = [-toRadians(rot[1]), -toRadians(rot[0]), +toRadians(rot[2])]
                tx = (float) -pos[0];
                ty = (float) pos[1];
                tz = (float) pos[2];
                rx = (float) -Math.toRadians(rot[1]);
                ry = (float) -Math.toRadians(rot[0]);
                rz = (float) Math.toRadians(rot[2]);
                sx = (float) scl[0];
                sy = (float) scl[1];
                sz = (float) scl[2];
                vis = p.visible();
                glow[i] = p.emissive() ? FULLBRIGHT_GLOW : DEFAULT_GLOW;
                colorsRgba[i] = packAbgr(p.color(), p.alpha());
            }
            if (!Float.isFinite(sx) || !Float.isFinite(sy) || !Float.isFinite(sz) || sx == 0 || sy == 0 || sz == 0) {
                continue;
            }
            var mat = parent >= 0 ? new Matrix4f(worldMatrices[parent]) : new Matrix4f();
            var norm = parent >= 0 ? new Matrix3f(worldNormals[parent]) : new Matrix3f();
            float px = skeleton.pivot(i, 0);
            float py = skeleton.pivot(i, 1);
            float pz = skeleton.pivot(i, 2);
            if (px == 0f && py == 0f && pz == 0f) {
                // Legacy custom bone: S * R * T(-attrX/16, +attrY/16, +attrZ/16)
                mat.scale(sx, sy, sz)
                        .rotateZYX(rz, ry, rx)
                        .translate(-tx / 16f, ty / 16f, tz / 16f);
            } else {
                // Legacy host bone: standard YSM pivot conjugation T(pivot + delta) * R * S * T(-pivot)
                mat.translate(px - tx / 16f, py + ty / 16f, pz + tz / 16f)
                        .rotateZYX(rz, ry, rx)
                        .scale(sx, sy, sz)
                        .translate(-px, -py, -pz);
            }
            norm.rotateZYX(rz, ry, rx);
            boolean uniform = Math.abs(sx) == Math.abs(sy) && Math.abs(sy) == Math.abs(sz);
            norm.scale(uniform ? Math.signum(sx) : 1f / sx,
                    uniform ? Math.signum(sy) : 1f / sy,
                    uniform ? Math.signum(sz) : 1f / sz);
            if (!mat.isFinite() || !norm.isFinite()) continue;
            worldMatrices[i] = mat;
            worldNormals[i] = norm;
            mat.get(matrices, i * 16);
            norm.get(normals, i * 9);
            visible[i] = vis;
            descendants[i] = vis;
            if (parent >= 0) {
                var pm = worldMatrices[parent];
                locators[i * 3] = pm.m30() + pm.m00() * px + pm.m10() * py + pm.m20() * pz;
                locators[i * 3 + 1] = pm.m31() + pm.m01() * px + pm.m11() * py + pm.m21() * pz;
                locators[i * 3 + 2] = pm.m32() + pm.m02() * px + pm.m12() * py + pm.m22() * pz;
            } else {
                locators[i * 3] = px;
                locators[i * 3 + 1] = py;
                locators[i * 3 + 2] = pz;
            }
        }
        return new BoneMatrices(matrices, normals, visible, descendants, locators, glow, colorsRgba);
    }

    static int packAbgr(double[] color, double alpha) {
        int r = clampByte(color[0]);
        int g = clampByte(color[1]);
        int b = clampByte(color[2]);
        int a = clampByte(alpha);
        return (a << 24) | (b << 16) | (g << 8) | r;
    }

    private static int clampByte(double value) {
        if (!Double.isFinite(value)) return 255;
        return (int) Math.round(Math.max(0.0, Math.min(1.0, value)) * 255.0);
    }
}
