package com.elfmcys.ysm.natives.render;

import cc.sirrus.ysmlib.YsmRuntime;
import cc.sirrus.ysmlib.render.Geometry;
import cc.sirrus.ysmlib.render.Geometry.*;
import cc.sirrus.ysmlib.render.Renderer;
import com.elfmcys.ysm.buffer.ArrayBuffer;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PortableRenderTest {
    @Test void cacheToEntityBufferAndPoseExpiry() throws Exception {
        var origin = new V3(0, 0, 0);
        var quad = new Face(List.of(0, 1, 2, 3),
                List.of(new V2(0, 0), new V2(1, 0), new V2(1, 1), new V2(0, 1)), new V3(0, 0, 1));
        var cube = new Geometry.Cube(List.of(origin, new V3(1, 0, 0), new V3(1, 1, 0), new V3(0, 1, 0)), List.of(quad));
        var geometry = new Model(List.of(new Bone("root", null, origin, origin, List.of(cube))));
        var baked = YsmRuntime.bake().bake(geometry, ByteBuffer.wrap(new byte[]{-1, -1, -1, -1}),
                1, 1, new Options(29, false, false, false));
        try (var data = ArrayBuffer.move(YsmRuntime.bake().encode(baked));
             var model = NativeBakedModel.read(data, 1).bakedModel();
             var state = NativeModelState.create()) {
            float[] attributes = {0, 0, 0, 0, 0, 0, 1, 1, 1, 0, 0, 1, 0xffffff, 0x07ff};
            assertTrue(state.extract(model, attributes));
            assertEquals(4, state.getTotalVertexCount());
            var poses = state.getBonePoses();
            assertEquals(0x700070, poses.getLightmapUv(0));
            var parameters = new Renderer.Parameters(new Matrix4f(), new Matrix3f(), new Matrix4f(),
                    new Matrix4f(), NativeRenderer.packColor(0xff123456), 0, 0x000a0003, 0, false);
            var output = ByteBuffer.allocateDirect(4 * 36).order(ByteOrder.LITTLE_ENDIAN);
            YsmRuntime.render().renderer().renderInto(state.runtimeState(), parameters, Renderer.Layout.VANILLA, output);
            assertEquals(1f, output.getFloat(36));
            assertEquals(0xff563412, output.getInt(12));
            assertEquals(0x000a0003, output.getInt(24));
            assertEquals(0x700070, output.getInt(28));
            assertEquals(0x7f0000, output.getInt(32));
            state.invalidate();
            assertThrows(IllegalStateException.class, () -> poses.getPose(0, new Matrix4f()));
        }
    }
}
