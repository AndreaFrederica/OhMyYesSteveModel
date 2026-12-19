package com.elfmcys.ysm.client.ui.pages.appearance;

import com.elfmcys.ysm.client.ui.pages.catalog.CatalogLayout.Box;

/** Logical coordinates shared by XML placement, pointer routing and model clipping. */
public record AppearanceLayout(Box motions, Box scene, Box textures, int rows) {
    public static final int MAX_ROWS = 16;

    public static AppearanceLayout fit(int width, int height) {
        int left = Math.clamp(width / 4, 86, 164);
        int right = Math.clamp(width / 4, 100, 190);
        int h = height - 12;
        return new AppearanceLayout(new Box(6, 6, left, h),
                new Box(left + 11, 32, width - left - right - 22, h - 26),
                new Box(width - right - 6, 6, right, h), Math.clamp((h - 52) / 19, 1, MAX_ROWS));
    }

    public Box texture(int slot) {
        int w = (textures.w() - 12) / 2;
        int h = Math.min((textures.h() - 56) / 2, w * 7 / 4);
        return new Box(textures.x() + 4 + slot % 2 * (w + 4), textures.y() + 26 + slot / 2 * (h + 4), w, h);
    }
}
