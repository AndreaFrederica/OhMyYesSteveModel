package com.elfmcys.ysm.client.renderer;

import com.elfmcys.ysm.client.animation.AnimationRegister;
import cc.sirrus.ysmlib.scene.FloatData;
import cc.sirrus.ysmlib.scene.IntData;
import cc.sirrus.ysmlib.scene.MeshAsset;
import cc.sirrus.ysmlib.v2.ModelLibrary;
import cc.sirrus.ysmlib.v2.ModelPlayer;
import com.elfmcys.ysm.api.rendering.v0.SceneLightmap;
import com.elfmcys.ysm.buffer.ArrayBuffer;
import com.elfmcys.ysm.model.resource.client.GeneralMeshModelResources;
import com.elfmcys.ysm.model.resource.client.RenderTargetResources;
import com.elfmcys.ysm.model.resource.client.render.MinecraftSceneTextureHost;
import com.elfmcys.ysm.model.resource.client.render.PreparedSceneTextures;
import com.elfmcys.ysm.model.resource.client.render.SceneTexturePublication;
import com.elfmcys.ysm.natives.image.Image;
import org.joml.Matrix4f;
import org.joml.Matrix3f;
import java.nio.FloatBuffer;
import org.lwjgl.opengl.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** One shared static draw set per selected SPM asset. Only publication, draw and disposal touch GL. */
public final class SpmRenderResources implements RenderTargetResources, AutoCloseable {
    private record PreparedMesh(MeshAsset.Primitive primitive, float[] inverseBind) {}
    private record DrawMesh(SceneMeshBuffer buffer, int texture, int inverseBind) {}

    private static final Map<String,Integer> LAYOUT = Map.of("POSITION",0,"NORMAL",1,"TEXCOORD_0",2,
            "BONE",3,"COLOR_0",4,"GLOW",5);
    private static final Map<String,Integer> WEIGHTED_LAYOUT;
    static {
        var layout = new HashMap<>(LAYOUT);
        layout.put("WEIGHTS", 6);
        WEIGHTED_LAYOUT = Map.copyOf(layout);
    }
    private static final PreparedSceneTextures.Sampler SAMPLER = new PreparedSceneTextures.Sampler(9728,9728,33071,33071);
    private final ModelLibrary.Imported model;
    private record MaterialKey(boolean arm, int index) {}
    private final String variant;
    private final String bodyKey, armKey;
    private final int bodyMeshes;
    private final List<String> clips;
    private final double hoverFadeoutMillis;
    private final List<PreparedMesh> prepared = new ArrayList<>();
    private final Map<MaterialKey, PreparedSceneTextures.Pixels> images = new HashMap<>();
    private final List<DrawMesh> meshes = new ArrayList<>();
    private SceneTexturePublication.Binding<MaterialKey, Integer> textures;
    private long remaining = 512L << 20;
    private SpmSurfaceProgram shader;
    private boolean closed;

    public SpmRenderResources(ModelLibrary.Imported model, String variant, BooleanSupplier cancelled) throws IOException {
        this.model = model;
        this.variant = variant;
        try {
            bodyKey = model.playerDocumentKey(variant);
            clips = model.previewClips(bodyKey).stream()
                    .filter(com.elfmcys.ysm.model.catalog.SpmModelImporter::allowedClip).toList();
            hoverFadeoutMillis = model.clipDurationSeconds(bodyKey, AnimationRegister.HOVER_FADEOUT) * 1000;
            prepare(bodyKey, false, cancelled);
            if (prepared.isEmpty()) throw new IOException("No drawable SPM geometry");
            bodyMeshes = prepared.size();
            var arm = model.firstPersonKey(bodyKey).orElse(null);
            if (arm != null) {
                long bodyRemaining = remaining;
                try {
                    prepare(arm, true, cancelled);
                } catch (IOException unavailable) {
                    remaining = bodyRemaining;
                    prepared.subList(bodyMeshes, prepared.size()).clear();
                    images.keySet().removeIf(MaterialKey::arm);
                    System.getLogger(SpmRenderResources.class.getName()).log(System.Logger.Level.WARNING,
                            "Cannot prepare optional SPM arms; retaining vanilla hands", unavailable);
                }
            }
            armKey = prepared.size() > bodyMeshes ? arm : null;
        } catch (IOException | RuntimeException | Error failure) {
            model.close();
            throw failure;
        }
    }

    private void prepare(String key, boolean arm, BooleanSupplier cancelled) throws IOException {
        model.upload(key, variant, (material, keys, reader, positions, normals, uv, bones, colors, glow, indices, weights, inverseBind) -> {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            if (indices.length == 0) return;
            int count = colors.length;
            charge(3L * ((weights == null ? 56L : 84L) * count + 4L * indices.length));
            var id = new MaterialKey(arm, material);
            if (!images.containsKey(id)) images.put(id, decode(keys, reader));
            var joints = new float[bones.length];
            for (int i = 0; i < bones.length; i++) joints[i] = bones[i];
            var emission = new float[count];
            var tint = new byte[count * 4];
            for (int i = 0; i < count; i++) {
                emission[i] = glow[i];
                for (int c = 0; c < 4; c++) tint[i * 4 + c] = (byte) (colors[i] >>> (8 * c));
            }
            var attributes = new HashMap<String, MeshAsset.Attribute>();
            float[] bind = null;
            if (weights != null) {
                charge(3L * 28 * Float.BYTES * (inverseBind.length / 16));
                bind = packBind(inverseBind, bones, weights, cancelled);
                attributes.put("WEIGHTS", new MeshAsset.Attribute(4, FloatData.owned(weights)));
            }
            attributes.put("POSITION", new MeshAsset.Attribute(3, FloatData.owned(positions)));
            attributes.put("NORMAL", new MeshAsset.Attribute(3, FloatData.owned(normals)));
            attributes.put("TEXCOORD_0", new MeshAsset.Attribute(2, FloatData.owned(uv)));
            attributes.put("BONE", new MeshAsset.Attribute(weights == null ? 1 : 4, FloatData.owned(joints)));
            attributes.put("COLOR_0", new MeshAsset.Attribute(4, FloatData.ownedNormalized8(tint)));
            attributes.put("GLOW", new MeshAsset.Attribute(1, FloatData.owned(emission)));
            prepared.add(new PreparedMesh(new MeshAsset.Primitive(MeshAsset.Topology.TRIANGLES, attributes,
                    new IntData(indices), material, null, List.of()), bind));
        });
    }

    /** Seven RGBA texels per skeleton joint. Unused slots may have singular placeholder matrices. */
    static float[] packBind(float[] inverse, int[] bones, float[] weights, BooleanSupplier cancelled) throws IOException {
        int count = inverse.length / 16;
        var packed = new float[Math.multiplyExact(count, 28)];
        var used = new boolean[count];
        var transform = new Matrix4f();
        var normal = new Matrix3f();
        for (int i = 0; i < weights.length; i++) {
            if ((i & 16383) == 0 && cancelled.getAsBoolean()) throw new CancellationException();
            if (weights[i] == 0) continue;
            int joint = bones[i];
            if (joint < 0 || joint >= count) throw new IOException("Invalid SPM joint");
            if (used[joint]) continue;
            used[joint] = true;
            transform.set(inverse, 16 * joint);
            transform.normal(normal);
            if (!transform.isFinite() || !normal.isFinite()) throw new IOException("Invalid SPM inverse bind matrix");
            int offset = 28 * joint;
            System.arraycopy(inverse, 16 * joint, packed, offset, 16);
            for (int c = 0; c < 3; c++) for (int row = 0; row < 3; row++)
                packed[offset + 16 + c * 4 + row] = normal.get(c, row);
        }
        return packed;
    }

    private void charge(long bytes) throws IOException {
        if (bytes < 0 || bytes > remaining) throw new IOException("SPM graphics budget exceeded");
        remaining -= bytes;
    }

    private PreparedSceneTextures.Pixels decode(List<String> keys, ModelLibrary.PreviewResources reader) throws IOException {
        for (var key : keys) {
            try (var input = reader.open(key)) {
                byte[] data = input.readNBytes(32 << 20);
                if (input.read() != -1) throw new IOException("SPM texture input exceeds 32 MiB");
                try (var raw = ArrayBuffer.borrow(data); var image = Image.material(key, raw, reader)) {
                    charge((long) image.width() * image.height() * 8);
                    try (var rgba = image.decodeToBuffer()) {
                        byte[] pixels = new byte[rgba.size()];
                        rgba.nio().get(pixels);
                        return new PreparedSceneTextures.Pixels(image.width(), image.height(),
                                FloatData.ownedNormalized8(pixels), SAMPLER);
                    }
                }
            } catch (java.io.UnsupportedEncodingException | java.io.FileNotFoundException ignored) {
                // A material may reference other resource types before its base image.
            }
        }
        return new PreparedSceneTextures.Pixels(1, 1, FloatData.ownedNormalized8(new byte[]{-1,-1,-1,-1}), SAMPLER);
    }

    public String variant() { return variant; }
    public double hoverFadeoutMillis() { return hoverFadeoutMillis; }
    public List<String> clips() { return clips; }
    public ModelPlayer player() { return model.player(bodyKey); }
    public ModelPlayer armPlayer() { return armKey == null ? null : model.player(armKey); }

    public void publish(BooleanSupplier cancelled) throws Exception {
        if (closed || shader != null) throw new IllegalStateException("SPM target cannot be published");
        try {
            shader = new SpmSurfaceProgram();
            textures = SceneTexturePublication.publish(images, MinecraftSceneTextureHost.INSTANCE, cancelled);
            images.clear();
            var bindings = new HashMap<FloatBuffer, Integer>();
            for (var item : prepared) {
                var primitive = item.primitive();
                if (cancelled.getAsBoolean()) throw new CancellationException();
                int texture = textures.mappings().get(new MaterialKey(meshes.size() >= bodyMeshes, primitive.material()));
                boolean weighted = item.inverseBind() != null;
                int bind = 0;
                if (weighted) {
                    var key = FloatBuffer.wrap(item.inverseBind());
                    var existing = bindings.get(key);
                    bind = existing != null ? existing : shader.createBindPalette(item.inverseBind());
                    if (existing == null) bindings.put(key, bind);
                }
                var mesh = new SceneMeshBuffer();
                meshes.add(new DrawMesh(mesh, texture, bind));
                mesh.upload(primitive, weighted ? WEIGHTED_LAYOUT : LAYOUT, GeneralMeshModelResources.DEFAULT_LIMITS);
                mesh.sealStatic();
            }
            if (cancelled.getAsBoolean()) throw new CancellationException();
            prepared.clear();
        } catch (Exception | Error failure) {
            try { close(); } catch (RuntimeException | Error cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    void draw(ModelPlayer player, long frame, long time, Map<String,Double> queries, String motion,
              Matrix4f view, Matrix4f projection, SceneLightmap lightmap, boolean ghost, boolean arm) {
        if (closed || shader == null) throw new IllegalStateException("SPM target is not published");
        try (var state = shader.bind(view, projection, lightmap, ghost)) {
            player.draw(frame, time, queries, motion, shader);
            int end = arm ? meshes.size() : bodyMeshes;
            for (int i = arm ? bodyMeshes : 0; i < end; i++) {
                var mesh = meshes.get(i);
                GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, mesh.texture());
                shader.inverseBind(mesh.inverseBind());
                mesh.buffer().draw();
            }
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        try (var asset = model; var program = shader; var binding = textures) {
            meshes.forEach(mesh -> mesh.buffer().close());
        } catch (RuntimeException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new IllegalStateException("Failed to release SPM textures", failure);
        } finally {
            images.clear(); prepared.clear(); meshes.clear(); textures = null; shader = null;
        }
    }
}
