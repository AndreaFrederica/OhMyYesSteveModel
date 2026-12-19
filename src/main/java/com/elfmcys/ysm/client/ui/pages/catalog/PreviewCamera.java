package com.elfmcys.ysm.client.ui.pages.catalog;

/** Model-panel gestures, expressed in logical pixels independently of the GUI scale. */
public final class PreviewCamera {
    private int button = -1, lastX, lastY;
    private float yaw = 165, pitch, zoom = 1;
    private int panX, panY;

    public float yaw() { return yaw; }
    public float pitch() { return pitch; }
    public float zoom() { return zoom; }
    public int panX() { return panX; }
    public int panY() { return panY; }

    public void reset() {
        button = -1;
        yaw = 165;
        pitch = panX = panY = 0;
        zoom = 1;
    }

    public boolean press(int button, int x, int y, CatalogLayout.Box viewport) {
        if (this.button != -1 || !viewport.contains(x, y)) return false;
        if (button == 2) {
            reset();
            this.button = button;
            return true;
        }
        if (button != 0 && button != 1) return false;
        this.button = button;
        lastX = x;
        lastY = y;
        return true;
    }

    public boolean drag(int button, int x, int y, CatalogLayout.Box viewport) {
        if (this.button == -1 || this.button != button) return false;
        if (button == 2) return true;
        int dx = x - lastX, dy = y - lastY;
        lastX = x;
        lastY = y;
        if (button == 0) {
            // The legacy texture renderer negates yaw before applying it to the entity.
            yaw = (yaw + dx * .8f) % 360;
            pitch = Math.clamp(pitch - dy * .6f, -35f, 35f);
        } else {
            panX = Math.clamp(panX + dx, -viewport.w() / 2, viewport.w() / 2);
            panY = Math.clamp(panY + dy, -viewport.h() / 2, viewport.h() / 2);
        }
        return true;
    }

    public boolean release(int button) {
        if (this.button == -1 || this.button != button) return false;
        this.button = -1;
        return true;
    }

    public void scroll(int direction) {
        zoom = Math.clamp(zoom + direction * .1f, .5f, 2f);
    }
}
