package com.elfmcys.ysm.model.catalog;

import cc.sirrus.ysmlib.v2.ModelLibrary;
import com.elfmcys.ysm.buffer.ArrayBuffer;
import com.elfmcys.ysm.buffer.NativeBuffer;
import com.elfmcys.ysm.natives.image.Image;
import com.elfmcys.ysm.natives.image.ImageEncoder;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Bounded offscreen catalogue thumbnail. Only the core evaluates the bind pose. */
final class SpmThumbnail implements ModelLibrary.PreviewSink {
    private static final int SIZE = 256;
    private final List<Face> faces = new ArrayList<>();
    private final Map<String, BufferedImage> textures = new HashMap<>();
    private final int[] pixels = new int[SIZE * SIZE];
    private final float[] depth = new float[pixels.length];
    private long remainingPixels = 24_000_000;
    private long remainingTexels = 8_388_608;
    private long remainingBytes = 32L << 20;
    private float minX = Float.POSITIVE_INFINITY, minY = minX, maxX = -minX, maxY = -minX;
    private record Vertex(float x, float y, float z, float u, float v) {}
    private record Face(Vertex a, Vertex b, Vertex c, BufferedImage texture) {}

    static Image render(ModelLibrary.Imported model, String variant) throws IOException {
        var frame = new SpmThumbnail();
        try {
            model.preview(variant, frame);
            return frame.finish();
        } finally {
            frame.textures.values().forEach(BufferedImage::flush);
        }
    }

    private BufferedImage texture(List<String> keys, ModelLibrary.PreviewResources reader) throws IOException {
        for (String key : keys) {
            if (textures.containsKey(key)) return textures.get(key);
            if (remainingBytes <= 0 || textures.size() >= 128) return null;
            try (var stream = reader.open(key)) {
                byte[] bytes = stream.readNBytes((int) Math.min(remainingBytes, 16L << 20));
                remainingBytes -= bytes.length;
                if (stream.read() != -1) continue;
                try (var data = ArrayBuffer.borrow(bytes); var image = Image.material(key, data, reader)) {
                    long size = (long) image.width() * image.height();
                    if (size <= 0 || size > remainingTexels) continue;
                    remainingTexels -= size;
                    var decoded = image.decode();
                    textures.put(key, decoded);
                    return decoded;
                }
            } catch (java.io.UnsupportedEncodingException | java.io.FileNotFoundException unavailable) {
                // Material resources may include non-image data.
            }
        }
        return null;
    }

    @Override public void triangles(int material, List<String> keys, ModelLibrary.PreviewResources reader,
                                    float[] xyz, float[] normals, float[] uv, int[] indices) throws IOException {
        if (indices.length % 3 != 0 || indices.length / 3 > 60_000 - faces.size())
            throw new IOException("SPM thumbnail triangle budget exceeded");
        var texture = texture(keys, reader);
        for (int i = 0; i < indices.length; i += 3) {
            faces.add(new Face(vertex(xyz, uv, indices[i]), vertex(xyz, uv, indices[i + 1]),
                    vertex(xyz, uv, indices[i + 2]), texture));
        }
    }

    private Vertex vertex(float[] xyz, float[] uv, int index) throws IOException {
        if (index < 0 || index >= xyz.length / 3) throw new IOException("Invalid SPM thumbnail index");
        float x = xyz[index * 3], y = xyz[index * 3 + 1], z = xyz[index * 3 + 2];
        float u = index < uv.length / 2 ? uv[index * 2] : 0;
        float v = index < uv.length / 2 ? uv[index * 2 + 1] : 0;
        float horizontal = -.976f * x - .218f * z;
        float distance = .218f * x - .976f * z;
        float vertical = -.998f * y - .06f * distance;
        if (!Float.isFinite(horizontal) || !Float.isFinite(vertical) || !Float.isFinite(distance)
                || !Float.isFinite(u) || !Float.isFinite(v)) throw new IOException("Non-finite SPM vertex");
        minX = Math.min(minX, horizontal); maxX = Math.max(maxX, horizontal);
        minY = Math.min(minY, vertical); maxY = Math.max(maxY, vertical);
        return new Vertex(horizontal, vertical, distance - .06f * y, u, v);
    }

    private Vertex project(Vertex p, float scale) {
        return new Vertex((p.x - minX - (maxX - minX) / 2) * scale + SIZE / 2f,
                (p.y - minY - (maxY - minY) / 2) * scale + SIZE / 2f, p.z, p.u, p.v);
    }

    private Image finish() throws IOException {
        float span = Math.max(maxX - minX, maxY - minY);
        if (!Float.isFinite(span) || span <= 0) throw new IOException("Empty SPM thumbnail geometry");
        float scale = (SIZE - 24) / span;
        Arrays.fill(depth, Float.NEGATIVE_INFINITY);
        for (Face face : faces) draw(project(face.a, scale), project(face.b, scale), project(face.c, scale), face.texture);
        if (Arrays.stream(pixels).noneMatch(pixel -> pixel != 0)) throw new IOException("Empty SPM thumbnail");
        try (var raw = NativeBuffer.allocate(pixels.length * 4)) {
            var buffer = raw.nio();
            for (int argb : pixels) buffer.put((byte) (argb >> 16)).put((byte) (argb >> 8))
                    .put((byte) argb).put((byte) (argb >>> 24));
            return ImageEncoder.encodeLossy(raw, SIZE, SIZE, SIZE, SIZE);
        }
    }

    private static float edge(Vertex a, Vertex b, float x, float y) {
        return (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x);
    }

    private void draw(Vertex a, Vertex b, Vertex c, BufferedImage texture) throws IOException {
        float area = edge(a, b, c.x, c.y);
        if (Math.abs(area) < 1e-6f) return;
        int left = Math.max(0, (int) Math.min(a.x, Math.min(b.x, c.x)));
        int top = Math.max(0, (int) Math.min(a.y, Math.min(b.y, c.y)));
        int right = Math.min(SIZE - 1, (int) Math.max(a.x, Math.max(b.x, c.x)));
        int bottom = Math.min(SIZE - 1, (int) Math.max(a.y, Math.max(b.y, c.y)));
        remainingPixels -= (long) (right - left + 1) * (bottom - top + 1);
        if (remainingPixels < 0) throw new IOException("SPM thumbnail pixel budget exceeded");
        for (int y = top; y <= bottom; y++) for (int x = left; x <= right; x++) {
            float wa = edge(b, c, x + .5f, y + .5f) / area;
            float wb = edge(c, a, x + .5f, y + .5f) / area;
            float wc = 1 - wa - wb;
            if (Math.min(wa, Math.min(wb, wc)) < -1e-5f) continue;
            int offset = y * SIZE + x;
            float z = a.z * wa + b.z * wb + c.z * wc;
            if (z < depth[offset]) continue;
            int color = 0xffceced4;
            if (texture != null) {
                int u = (int) ((a.u * wa + b.u * wb + c.u * wc) * texture.getWidth());
                int v = (int) ((a.v * wa + b.v * wb + c.v * wc) * texture.getHeight());
                color = texture.getRGB(Math.clamp(u, 0, texture.getWidth() - 1), Math.clamp(v, 0, texture.getHeight() - 1));
            }
            if ((color >>> 24) < 32) continue;
            pixels[offset] = color;
            depth[offset] = z;
        }
    }
}
