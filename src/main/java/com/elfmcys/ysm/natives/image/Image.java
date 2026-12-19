package com.elfmcys.ysm.natives.image;

import com.elfmcys.ysm.buffer.NativeBuffer;
import com.elfmcys.ysm.buffer.UniBuffer;
import cc.sirrus.ysmlib.YsmRuntime;
import cc.sirrus.ysmlib.image.ImageProvider;
import java.awt.image.BufferedImage;
import com.elfmcys.ysm.util.ScopeGuard;

import it.unimi.dsi.fastutil.objects.ReferenceArrayList;
import it.unimi.dsi.fastutil.objects.ReferenceLists;

import java.io.UnsupportedEncodingException;
import java.io.IOException;
import org.lwjgl.system.MemoryUtil;
import java.lang.ref.Reference;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

public record Image(Format format, int width, int height, UniBuffer data) implements AutoCloseable {
    public Image share() {
        return new Image(format, width, height, data.acquire());
    }

    // 1.12.2 没有 NativeImage，解码到原生 RGBA 缓冲后转成 TYPE_INT_ARGB 的 BufferedImage
    public BufferedImage decode() throws UnsupportedEncodingException {
        try (var pixels = decodeToBuffer()) {
            var src = pixels.nio();
            var argb = new int[width * height];
            for (var i = 0; i < argb.length; ++i) {
                var offset = i * 4;
                argb[i] = (src.get(offset + 3) & 0xFF) << 24
                        | (src.get(offset) & 0xFF) << 16
                        | (src.get(offset + 1) & 0xFF) << 8
                        | (src.get(offset + 2) & 0xFF);
            }
            var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            image.setRGB(0, 0, width, height, argb, 0, width);
            return image;
        }
    }

    public NativeBuffer decodeToBuffer() throws UnsupportedEncodingException {
        byte[] pixels = decodedPixels();
        try (var dstScope = NativeBuffer.allocateWithScope(pixels.length)) {
            var dst = dstScope.get();
            try {
                dst.nio().put(pixels);
            } finally {
                Reference.reachabilityFence(dst);
            }
            return dstScope.release();
        }
    }

    /** Historical SPM image keys may refer to headerless RGBA bytes. */
    public static Image material(String key, UniBuffer data, cc.sirrus.ysmlib.v2.ModelLibrary.PreviewResources resources)
            throws IOException {
        if (!key.endsWith(".rgba")) return probe(data);
        int width = resources.textureWidth(), height = resources.textureHeight();
        if (width <= 0 || height <= 0 || (long) width * height != data.size() / 4L || data.size() % 4 != 0)
            throw new IOException("Invalid raw RGBA material length");
        return new Image(Format.RGBA, width, height, data.acquire());
    }

    public static Image probe(UniBuffer buffer) throws UnsupportedEncodingException {
        try {
            var info = YsmRuntime.images().probe(buffer.nio());
            return new Image(Format.valueOf(info.format().name()), info.width(), info.height(), buffer.acquire());
        } catch (IOException invalid) {
            throw decodeFailure(invalid);
        } finally {
            Reference.reachabilityFence(buffer);
        }
    }

    private byte[] decodedPixels() throws UnsupportedEncodingException {
        try {
            return YsmRuntime.images().decode(data.nio(), new ImageProvider.Info(
                    ImageProvider.Format.valueOf(format.name()), width, height));
        } catch (IOException | IllegalArgumentException invalid) {
            throw decodeFailure(invalid);
        } finally { Reference.reachabilityFence(data); }
    }

    private static UnsupportedEncodingException decodeFailure(Exception cause) {
        return (UnsupportedEncodingException) new UnsupportedEncodingException("Failed to decode image: "
                + cause.getMessage()).initCause(cause);
    }

    @Override
    public void close() {
        data.close();
    }

    public enum Format {
        RGBA(0),
        PNG(1),
        JPEG(2),
        WEBP(3),
        AVIF(4),
        ZTX(5);

        private final int id;

        Format(int value) {
            id = value;
        }

        public int id() {
            return id;
        }

        public static final List<Format> VALUES = ReferenceLists.unmodifiable(ReferenceArrayList.wrap(
                Arrays.stream(Format.values()).sorted(Comparator.comparingInt(f -> f.id)).toArray(Format[]::new)));
    }
}
