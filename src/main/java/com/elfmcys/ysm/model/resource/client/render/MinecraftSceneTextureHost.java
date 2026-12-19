package com.elfmcys.ysm.model.resource.client.render;

import com.elfmcys.ysm.util.RenderUtil;
import org.lwjgl.opengl.*;
import org.lwjgl.system.MemoryUtil;
import java.io.IOException;

/** SceneTexturePublication owns these GL names. They never enter the vanilla resource reload map. */
public final class MinecraftSceneTextureHost implements SceneTexturePublication.Host<Integer> {
    public static final MinecraftSceneTextureHost INSTANCE = new MinecraftSceneTextureHost();
    private MinecraftSceneTextureHost() {}

    @Override public Integer register(PreparedSceneTextures.Pixels pixels) throws IOException {
        RenderUtil.assertOnMinecraftThread();
        int id = GL11C.glGenTextures();
        if (id == 0) throw new IOException("Cannot allocate scene texture");
        try {
            upload(id, pixels);
            return id;
        } catch (IOException | RuntimeException | Error failure) {
            GL11C.glDeleteTextures(id);
            throw failure;
        }
    }

    @Override public void release(Integer mapping) {
        RenderUtil.assertOnMinecraftThread();
        GL11C.glDeleteTextures(mapping);
    }

    private static void upload(int id, PreparedSceneTextures.Pixels pixels) throws IOException {
        var upload = pixels;
        int max = GL11C.glGetInteger(GL11C.GL_MAX_TEXTURE_SIZE);
        if (upload.width() > max || upload.height() > max) throw new IOException("Scene image exceeds host texture dimensions");
        int previousError = GL11C.glGetError();
        if (previousError != GL11C.GL_NO_ERROR) throw new IOException("Host GL error before scene upload: " + previousError);
        int binding = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        int buffer = GL11C.glGetInteger(GL21C.GL_PIXEL_UNPACK_BUFFER_BINDING);
        int alignment = GL11C.glGetInteger(GL11C.GL_UNPACK_ALIGNMENT);
        int rowLength = GL11C.glGetInteger(GL11C.GL_UNPACK_ROW_LENGTH);
        int skipRows = GL11C.glGetInteger(GL11C.GL_UNPACK_SKIP_ROWS);
        int skipPixels = GL11C.glGetInteger(GL11C.GL_UNPACK_SKIP_PIXELS);
        int swapBytes = GL11C.glGetInteger(GL11C.GL_UNPACK_SWAP_BYTES);
        boolean compact = upload.rgba().isNormalized8();
        var data = MemoryUtil.memAlloc(Math.multiplyExact(upload.rgba().size(), compact ? 1 : Float.BYTES));
        try {
            if (compact) {
                data.put(upload.rgba().copyNormalized8()).flip();
            } else {
                data.asFloatBuffer().put(upload.rgba().view());
                data.position(0).limit(upload.rgba().size() * Float.BYTES);
            }
            GL15C.glBindBuffer(GL21C.GL_PIXEL_UNPACK_BUFFER, 0);
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, id);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, 1);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ROW_LENGTH, 0);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_ROWS, 0);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_PIXELS, 0);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SWAP_BYTES, 0);
            GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, compact ? GL11C.GL_RGBA8 : GL30C.GL_RGBA16F,
                    upload.width(), upload.height(), 0, GL11C.GL_RGBA,
                    compact ? GL11C.GL_UNSIGNED_BYTE : GL11C.GL_FLOAT, data);
            var sampler = upload.sampler();
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, sampler.magFilter());
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, sampler.minFilter());
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, sampler.wrapS());
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, sampler.wrapT());
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL12C.GL_TEXTURE_BASE_LEVEL, 0);
            int lastLevel = sampler.mipmaps() ? 31 - Integer.numberOfLeadingZeros(Math.max(pixels.width(), pixels.height())) : 0;
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL12C.GL_TEXTURE_MAX_LEVEL, lastLevel);
            if (sampler.mipmaps()) GL30C.glGenerateMipmap(GL11C.GL_TEXTURE_2D);
            int error = GL11C.glGetError();
            if (error != GL11C.GL_NO_ERROR) throw new IOException("Scene texture upload failed: GL " + error);

        } finally {
            MemoryUtil.memFree(data);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, alignment);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ROW_LENGTH, rowLength);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_ROWS, skipRows);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_PIXELS, skipPixels);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SWAP_BYTES, swapBytes);
            GL15C.glBindBuffer(GL21C.GL_PIXEL_UNPACK_BUFFER, buffer);
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, binding);
        }
    }
}
