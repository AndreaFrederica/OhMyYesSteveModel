package com.elfmcys.ysm.api.rendering.v0;

import java.util.Objects;

/** Composition controls for one isolated scene color layer. */
public record SceneComposition(ColorLayer layer, float opacity, Filter filter) {
    public enum ColorLayer { BASE, OVERLAY, EMISSIVE, UI }
    public enum Filter { NONE, GRAYSCALE, SEPIA, INVERT, CONTRAST, GLOW, VIGNETTE, CHROMATIC }
    public static final SceneComposition BASE = new SceneComposition(ColorLayer.BASE, 1f, Filter.NONE);
    public SceneComposition {
        Objects.requireNonNull(layer, "layer"); Objects.requireNonNull(filter, "filter");
        if (!Float.isFinite(opacity) || opacity < 0f || opacity > 1f)
            throw new IllegalArgumentException("Scene opacity must be within [0, 1]");
    }
}
