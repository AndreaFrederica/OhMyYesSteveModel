package com.elfmcys.ysm.natives.render;

import cc.sirrus.ysmlib.YsmRuntime;
import cc.sirrus.ysmlib.render.Renderer;
import com.elfmcys.ysm.natives.NativeProfiler;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import com.elfmcys.ysm.accessor.VertexBufferAccessor;
import com.elfmcys.ysm.config.ClientConfig;
import com.elfmcys.ysm.geckolib3.geo.GeoVertexFormat;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import org.lwjgl.opengl.GL11;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;


public class NativeRenderer {
    // TODO：是否该废弃 light overlay 管线？
    public static void render(BufferBuilder buffer, NativeModelState modelState,
                              int vertexCount, int packedLight, int packedOverlay,
                              int argbColor, RenderContextType contextType) {
        if (vertexCount < 0) {
            throw new IllegalArgumentException("Negative vertex count");
        }
        if (vertexCount == 0) {
            return;
        }

        var state = modelState.runtimeState();
        if (!state.valid() || state.vertices() != vertexCount) {
            throw new IllegalArgumentException("Vertex count does not match extracted state");
        }
        // 1.12 applies the model-view transform in GL. Use it for clipping only;
        // emitting model-view transformed positions here would apply it twice.
        var parameters = new Renderer.Parameters(new Matrix4f(), new Matrix3f(),
                glMatrix(GL11.GL_MODELVIEW_MATRIX), glMatrix(GL11.GL_PROJECTION_MATRIX),
                packColor(argbColor), packedLight, packedOverlay, 0L,
                contextType == RenderContextType.IRIS_SHADOW);
        var renderer = YsmRuntime.render().renderer();
        try (var ignored = NativeProfiler.beginRenderer()) {
            if ((Object) buffer instanceof VertexBufferAccessor accessor && accessor.ysm$ok()
                    && !ClientConfig.USE_COMPATIBILITY_RENDERER
                    && buffer.getVertexFormat() == GeoVertexFormat.NEW_ENTITY) {
                Math.multiplyExact(vertexCount, Renderer.Layout.VANILLA.stride);
                var region = accessor.ysm$reserve(vertexCount);
                renderer.renderInto(state, parameters, Renderer.Layout.VANILLA, region.nio());
                accessor.ysm$advance(vertexCount);
            } else {
                FallbackVertexWriter.write(buffer, renderer.render(state, parameters));
            }
        }
    }

    private static Matrix4f glMatrix(int name) {
        var scratch = SCRATCH.get();
        scratch.clear();
        GlStateManager.getFloat(name, scratch);
        return new Matrix4f(scratch.rewind());
    }

    static int packColor(int argb) {
        return ((argb >>> 16) & 0xFF) |
                (argb & 0xFF00) |
                ((argb & 0xFF) << 16) |
                (argb & 0xFF000000);
    }

    private static final ThreadLocal<FloatBuffer> SCRATCH = ThreadLocal.withInitial(
            () -> ByteBuffer.allocateDirect(16 * Float.BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer());
}
