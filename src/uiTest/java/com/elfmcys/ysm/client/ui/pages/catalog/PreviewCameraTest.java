package com.elfmcys.ysm.client.ui.pages.catalog;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PreviewCameraTest {
    private final PreviewCamera camera = new PreviewCamera();
    private final CatalogLayout.Box view = new CatalogLayout.Box(10, 20, 180, 100);

    @Test void captureIsExclusiveAndEndsOnMatchingRelease() {
        assertFalse(camera.press(0, 190, 20, view));
        assertTrue(camera.press(0, 10, 20, view));
        assertFalse(camera.press(1, 12, 30, view));
        assertFalse(camera.release(1));
        assertTrue(camera.drag(0, 110, 150, view));
        assertEquals(245f, camera.yaw());
        assertEquals(-35f, camera.pitch());
        assertTrue(camera.release(0));
        assertFalse(camera.drag(0, 110, 40, view));
    }

    @Test void boundedPanZoomAndMiddleReset() {
        assertTrue(camera.press(1, 40, 40, view));
        assertTrue(camera.drag(1, -300, 400, view));
        assertTrue(camera.release(1));
        assertEquals(-90, camera.panX());
        assertEquals(50, camera.panY());
        for (int i = 0; i < 30; i++) camera.scroll(1);
        assertEquals(2f, camera.zoom());
        for (int i = 0; i < 30; i++) camera.scroll(-1);
        assertEquals(.5f, camera.zoom());
        assertTrue(camera.press(2, 50, 50, view));
        assertTrue(camera.drag(2, 110, 90, view));
        assertTrue(camera.release(2));
        assertEquals(1f, camera.zoom());
        assertEquals(0, camera.panX());
        assertEquals(0, camera.panY());
    }
}
