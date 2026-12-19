package cc.sirrus.ysmlib.scene;

import java.util.List;
import java.util.Map;

/** Immutable model input, caller-owned scratch storage, immutable published output. */
public interface DeformationProvider {
  String id();
  default boolean deferred() { return false; }
  Session compile(MeshAsset.Primitive mesh);
  /**
   * Stops provider-owned workers and releases provider-wide native state.
   * Individual compiled sessions remain caller-owned and should still be
   * closed by the caller; this hook is the runtime shutdown fence.
   */
  default void close() {}
  interface Session extends AutoCloseable {
    Map<String,MeshAsset.Attribute> deform(List<Matrix4> palette, FloatData weights, SceneProvider.NormalPolicy policy);
    @Override default void close() {}
  }
}
