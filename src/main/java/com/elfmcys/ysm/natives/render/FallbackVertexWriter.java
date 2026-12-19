package com.elfmcys.ysm.natives.render;

import com.elfmcys.ysm.accessor.VertexBufferAccessor;
import com.elfmcys.ysm.natives.NativeProfiler;
import net.minecraft.client.renderer.BufferBuilder;

class FallbackVertexWriter {
    static void write(BufferBuilder vertexBuffer, java.util.List<cc.sirrus.ysmlib.render.Renderer.Vertex> vertices) {
        Object bufferObject = vertexBuffer;
        if (!(bufferObject instanceof VertexBufferAccessor accessor)) {
            throw new IllegalStateException("BufferBuilder accessor is unavailable");
        }

        try (var ignored = NativeProfiler.beginFallbackVertexWrite()) {
            for (var vertex : vertices) {
                var color = vertex.rgba();
                var normal = vertex.normal();
                vertexBuffer.pos(vertex.x(), vertex.y(), vertex.z())
                        .color(color & 255, (color >>> 8) & 255, (color >>> 16) & 255, color >>> 24)
                        .tex(vertex.u(), vertex.v());
                accessor.ysm$overlay(vertex.overlay() & 0xFFFF, vertex.overlay() >>> 16);
                vertexBuffer.lightmap(vertex.light() >>> 16, vertex.light() & 0xFFFF)
                        .normal((byte) normal / 127f, (byte) (normal >>> 8) / 127f,
                                (byte) (normal >>> 16) / 127f)
                        .endVertex();
            }
        }
    }
}
