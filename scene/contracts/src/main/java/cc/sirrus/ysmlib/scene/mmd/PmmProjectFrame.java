package cc.sirrus.ysmlib.scene.mmd;

import java.util.*;

/**
 * Project-level PMM channels evaluated at one timeline position. Geometry is
 * still returned through the normal ScenePackagePlayback.Frame; this value
 * carries the camera/light/accessory/project state that cannot be represented
 * by a single PMX pose.
 */
public record PmmProjectFrame(double seconds,
                              Map<Integer,ModelState> models,
                              Map<Integer,PmmDocument.AccessoryState> accessories,
                              PmmDocument.CameraKey camera,
                              PmmDocument.LightKey light,
                              PmmDocument.GravityKey gravity,
                              PmmDocument.ShadowKey shadow) {
  public record ModelState(int index,boolean visible,List<PmmDocument.Parent> outsideParents) {
    public ModelState { outsideParents=List.copyOf(outsideParents); }
  }
  public PmmProjectFrame {
    if (!Double.isFinite(seconds) || seconds < 0) throw new IllegalArgumentException("Invalid PMM project time");
    models=Map.copyOf(models);accessories=Map.copyOf(accessories);
  }
}
