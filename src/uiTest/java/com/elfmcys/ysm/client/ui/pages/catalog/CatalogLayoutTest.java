package com.elfmcys.ysm.client.ui.pages.catalog;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CatalogLayoutTest {
    @Test void logicalSizesKeepEveryCardInsideTheGrid() {
        for (int w : new int[]{320, 400, 480, 512, 559, 560, 615, 616, 800, 960, 1024, 1920}) {
            for (int h : new int[]{240, 270, 300, 320, 420, 540, 640, 1080}) {
                var layout = CatalogLayout.fit(w, h);
                var grid = layout.grid();
                assertTrue(layout.capacity() > 0 && layout.capacity() <= 27);
                for (int i = 0; i < layout.capacity(); i++) {
                    var box = layout.card(i);
                    assertTrue(box.w() >= 64 && box.h() >= 110, layout.toString());
                    assertTrue(grid.contains(box.x(), box.y()));
                    assertTrue(grid.contains(box.x() + box.w() - 1, box.y() + box.h() - 1));
                }
                if (layout.inline()) assertTrue(grid.x() + grid.w() < layout.detail().x());
                else assertEquals(grid, layout.detail());
            }
        }
        assertFalse(CatalogLayout.fit(480, 270).inline());
        assertTrue(CatalogLayout.fit(960, 540).inline());
    }
}
