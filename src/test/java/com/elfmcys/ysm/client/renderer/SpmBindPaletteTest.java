package com.elfmcys.ysm.client.renderer;

import java.io.IOException;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SpmBindPaletteTest {
    @Test void packsColumnMajorTranslationAndInverseTransposeWithoutTouchingUnusedJoints() throws Exception {
        var inverse = new float[32];
        // Rotate +90 degrees about Z after nonuniform scale, then translate.
        float[] matrix = {0,2,0,0, -4,0,0,0, 0,0,8,0, 3,-7,5,1};
        System.arraycopy(matrix, 0, inverse, 16, 16);
        var data = SpmRenderResources.packBind(inverse, new int[]{1,0,0,0}, new float[]{1,0,0,0}, () -> false);
        assertEquals(56, data.length);
        for (int i = 0; i < 28; i++) assertEquals(0f, data[i]);
        for (int i = 0; i < 16; i++) assertEquals(matrix[i], data[28+i]);
        assertArrayEquals(new float[]{0,.5f,0,0, -.25f,0,0,0, 0,0,.125f,0},
                java.util.Arrays.copyOfRange(data, 44, 56), 1e-6f);
    }

    @Test void rejectsSingularActiveJointAndHonoursCancellation() {
        var inverse = new float[16];
        var bones = new int[4];
        var weights = new float[]{1,0,0,0};
        assertThrows(IOException.class, () -> SpmRenderResources.packBind(inverse, bones, weights, () -> false));
        assertThrows(CancellationException.class, () -> SpmRenderResources.packBind(inverse, bones, weights, () -> true));
    }
}
