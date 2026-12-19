package com.elfmcys.ysm.natives;

import com.elfmcys.ysm.util.ModelRuntimeBootstrap;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

class ModelRuntimeBootstrapIntegrationTest {
    @Test
    void initializesV2Idempotently() {
        assertDoesNotThrow(ModelRuntimeBootstrap::load);
        assertDoesNotThrow(ModelRuntimeBootstrap::load);
    }

    @Test
    void opensProfilerZones() {
        assertDoesNotThrow(() -> {
            try (var ignored = NativeProfiler.beginAnimatableUpdate()) {
            }
            try (var ignored = NativeProfiler.beginFallbackVertexWrite()) {
            }
            try (var ignored = NativeProfiler.beginAnimatableUpdate()) {
            }
        });
    }
}
