package cc.sirrus.ysmlib.render.java;

import static org.junit.jupiter.api.Assertions.*;

import cc.sirrus.ysmlib.render.*;
import cc.sirrus.ysmlib.render.Geometry.*;
import java.nio.*;
import java.util.*;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

class JavaRenderTest {
  @Test
  void mirroredNonUniformScalePreservesNormalAndTangentHandedness() throws Exception {
    try (var state = new JavaModelState()) {
      var attributes = attrs();
      attributes[6] = -2;
      attributes[7] = 3;
      attributes[8] = 4;
      assertTrue(state.extract(model(false), attributes));
      assertFalse(state.uniform(0));
      assertEquals(-1, state.orientation(0));
      var vertices = new JavaRenderer().render(state, params(false));
      assertEquals(0x810000, vertices.get(0).normal());
      assertEquals(0x81000081, vertices.get(0).tangent());
      assertEquals(-2, vertices.get(1).x());
      assertEquals(3, vertices.get(2).y());
      assertEquals(4, vertices.get(4).z());
      var shadow = new JavaRenderer().render(state, params(true));
      assertEquals(0, shadow.get(0).tangent());
    }
  }

  @Test
  void rotatedPbrTangentUsesPoseAndKeepsUnitLength() throws Exception {
    try (var state = new JavaModelState()) {
      var attributes = attrs();
      attributes[2] = (float) (Math.PI / 2);
      assertTrue(state.extract(model(false), attributes));
      var vertex = new JavaRenderer().render(state, params(false)).get(0);
      assertEquals(0x7f0000, vertex.normal());
      assertEquals(0x81007f00, vertex.tangent());
    }
  }

  private static Geometry.Bone bone(String name, String parent, float z) {
    return new Geometry.Bone(
        name,
        parent,
        new V3(0, 0, 0),
        new V3(0, 0, 0),
        List.of(
            new Geometry.Cube(
                List.of(new V3(0, 0, z), new V3(1, 0, z), new V3(1, 1, z), new V3(0, 1, z)),
                List.of(
                    new Face(
                        List.of(0, 1, 2, 3),
                        List.of(new V2(0, 0), new V2(1, 0), new V2(1, 1), new V2(0, 1)),
                        new V3(0, 0, 1))))));
  }

  private static BakedModel model(boolean transparent) throws Exception {
    return new JavaBakeProvider()
        .bake(
            new Model(List.of(bone("root", null, 0), bone("child", "root", 1))),
            ByteBuffer.wrap(new byte[] {-1, -1, -1, (byte) (transparent ? 128 : 255)}),
            1,
            1,
            new Options(29, false, false, true));
  }

  private static float[] attrs() {
    float[] a = new float[28];
    for (int b = 0; b < 2; b++) {
      int o = b * 14;
      a[o + 6] = a[o + 7] = a[o + 8] = 1;
      a[o + 11] = 1;
      a[o + 12] = 0xffffff;
      a[o + 13] = 0xffff;
    }
    return a;
  }

  private static JavaRenderer.Parameters params(boolean shadow) {
    return new JavaRenderer.Parameters(
        new Matrix4f(),
        new Matrix3f(),
        new Matrix4f(),
        new Matrix4f(),
        0xffffffff,
        0x12345678,
        0x23456789,
        0x112233445566L,
        shadow);
  }

  @Test
  void parentTransformVisibilityAndLocatorSemantics() throws Exception {
    try (var state = new JavaModelState()) {
      var a = attrs();
      a[3] = 16;
      a[9] = 1;
      assertTrue(state.extract(model(false), a));
      assertEquals(List.of(1), state.renderBones());
      assertEquals(List.of(1), state.locators());
      assertEquals(-1, state.pose(1, new Matrix4f()).m30());
      a[9] = 0;
      a[10] = 1;
      assertTrue(state.extract(model(false), a));
      assertEquals(List.of(0), state.renderBones());
      a[6] = 0;
      assertTrue(state.extract(model(false), a));
      assertEquals(0, state.vertices());
    }
  }

  @Test
  void legacyHostUsesPivotConjugationAndZeroPivotCustomBoneUsesSrtOrder() throws Exception {
    var host = new Geometry.Bone("LeftArm", null, new V3(5, 22, 0), new V3(0, 0, 0),
        bone("LeftArm", null, 0).cubes());
    var child = bone("piece", "LeftArm", 0);
    var model = new JavaBakeProvider().bake(
        new Model(List.of(host, child), 1),
        ByteBuffer.wrap(new byte[] {-1, -1, -1, (byte) 255}), 1, 1,
        new Options(29, false, false, true));
    try (var state = new JavaModelState()) {
      var attributes = new float[28];
      for (int i = 0; i < 2; i++) {
        int o = i * 14;
        attributes[o + 6] = attributes[o + 7] = attributes[o + 8] = 1;
        attributes[o + 11] = 1; attributes[o + 12] = 0xffffff; attributes[o + 13] = 0xffff;
      }
      // Host bone has non-zero pivot (5, 22, 0) and delta (-2, -2, 0) via attrs (2, -2, 0).
      attributes[3] = 2;
      attributes[4] = -2;
      // Legacy custom child has zero pivot: transformMode == 1 applies S * R * T(-tx, ty, tz).
      attributes[14 + 3] = -4; // -tx = +4
      attributes[14 + 6] = 2;  // sx = 2 scales the translation (+4 -> +8) in S * R * T order
      assertTrue(state.extract(model, attributes));
      var hostPose = state.pose(0, new Matrix4f());
      assertEquals(-2f / 16f, hostPose.m30(), 1e-6f);
      assertEquals(-2f / 16f, hostPose.m31(), 1e-6f);
      var childPose = state.pose(1, new Matrix4f());
      assertEquals((-2f + 8f) / 16f, childPose.m30(), 1e-6f);
      assertEquals(-2f / 16f, childPose.m31(), 1e-6f);
    }
  }

  @Test
  void legacyHostRotationConjugatesAroundNonZeroPivot() throws Exception {
    var host = new Geometry.Bone("LeftArm", null, new V3(5, 22, 0), new V3(0, 0, 0),
        bone("LeftArm", null, 0).cubes());
    var child = bone("piece", "LeftArm", 0);
    var model = new JavaBakeProvider().bake(
        new Model(List.of(host, child), 1),
        ByteBuffer.wrap(new byte[] {-1, -1, -1, (byte) 255}), 1, 1,
        new Options(29, false, false, true));
    try (var state = new JavaModelState()) {
      var attributes = new float[28];
      for (int i = 0; i < 2; i++) {
        int o = i * 14;
        attributes[o + 6] = attributes[o + 7] = attributes[o + 8] = 1;
        attributes[o + 11] = 1; attributes[o + 12] = 0xffffff; attributes[o + 13] = 0xffff;
      }
      attributes[2] = (float) (Math.PI / 2);
      assertTrue(state.extract(model, attributes));
      var pose = state.pose(0, new Matrix4f());
      var pivotPoint = pose.transformPosition(new org.joml.Vector3f(5f / 16f, 22f / 16f, 0f));
      assertEquals(5f / 16f, pivotPoint.x, 1e-5f);
      assertEquals(22f / 16f, pivotPoint.y, 1e-5f);
      assertEquals(0f, pivotPoint.z, 1e-5f);
    }
  }

  @Test
  void failedExtractInvalidatesPreviousFrameAndCloseIsFinal() throws Exception {
    var state = new JavaModelState();
    var a = attrs();
    assertTrue(state.extract(model(false), a));
    a[12] = -.5f;
    assertFalse(state.extract(model(false), a));
    assertFalse(state.valid());
    assertThrows(IllegalStateException.class, state::renderBones);
    state.close();
    assertThrows(IllegalStateException.class, () -> state.extract(model(false), attrs()));
  }

  @Test
  void sortsTransparentDepthButNotShadow() throws Exception {
    var state = new JavaModelState();
    assertTrue(state.extract(model(true), attrs()));
    var renderer = new JavaRenderer();
    assertEquals(1, renderer.render(state, params(false)).get(0).z());
    assertEquals(0, renderer.render(state, params(true)).get(0).z());
  }

  @Test
  void everyLayoutEncodesSameVerticesAndHonorsBufferBounds() throws Exception {
    var state = new JavaModelState();
    assertTrue(state.extract(model(false), attrs()));
    var renderer = new JavaRenderer();
    var vertices = renderer.render(state, params(false));
    assertEquals(8, vertices.size());
    assertEquals(0x7f0000, vertices.get(0).normal());
    for (var layout : JavaRenderer.Layout.values()) {
      var bytes =
          ByteBuffer.allocate(vertices.size() * layout.stride + 4).order(ByteOrder.LITTLE_ENDIAN);
      bytes.putInt(0xdeadbeef);
      renderer.write(vertices, layout, bytes);
      assertEquals(0xdeadbeef, bytes.getInt(0));
      assertEquals(0xffffffff, bytes.getInt(4 + 12));
      assertEquals(0x7f0000, bytes.getInt(4 + 32));
      assertEquals(0x12345678, bytes.getInt(4 + 28));
      if (layout != JavaRenderer.Layout.VANILLA) {
        assertEquals(0x5566, bytes.getShort(4 + 36) & 65535);
        assertEquals(.5f, bytes.getFloat(4 + layout.midOffset));
      }
      assertThrows(
          IllegalArgumentException.class,
          () -> renderer.write(vertices, layout, ByteBuffer.allocate(1)));
    }
  }

  @Test
  void rejectsNonFiniteDrawBeforeProducingVertices() throws Exception {
    var state = new JavaModelState();
    state.extract(model(false), attrs());
    var p = params(false);
    var invalid =
        new JavaRenderer.Parameters(
            new Matrix4f().m00(Float.NaN),
            p.normal(),
            p.view(),
            p.projection(),
            p.rgba(),
            p.light(),
            p.overlay(),
            p.entity(),
            false);
    assertThrows(IllegalArgumentException.class, () -> new JavaRenderer().render(state, invalid));
  }
}
