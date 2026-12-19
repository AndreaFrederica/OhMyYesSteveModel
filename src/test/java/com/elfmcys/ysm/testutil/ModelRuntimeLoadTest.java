package com.elfmcys.ysm.testutil;

import com.elfmcys.ysm.natives.render.NativeBakedModel;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

class ModelRuntimeLoadTest {
    @Test
    void bakeCapabilityIsAvailableWithoutOfficialLibrary() {
        assertDoesNotThrow(() -> NativeBakedModel.capability());
    }
}
