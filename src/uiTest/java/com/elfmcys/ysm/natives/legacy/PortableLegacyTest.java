package com.elfmcys.ysm.natives.legacy;

import com.elfmcys.ysm.util.ModelRuntimeBootstrap;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;

class PortableLegacyTest {
    @ParameterizedTest
    @ValueSource(ints = {1, 5, 18, 19, 26, 27, 32})
    void stageAndReopen(int version, @TempDir Path root) throws Exception {
        ModelRuntimeBootstrap.load();
        assertTrue(ModelRuntimeBootstrap.isAvailable());
        Path file = root.resolve("model.ysm");
        try (var archive = Objects.requireNonNull(getClass().getResourceAsStream("/historical/v" + version + ".ysm"))) {
            Files.copy(archive, file);
        }
        var importer = new LegacyModelImporter();
        var result = importer.stage(file, root.resolve("compiled"));
        assertTrue(Files.size(result.stagedContainer()) > 0);
        assertEquals("000102030405060708090a0b0c0d0e0f" + "0".repeat(32), result.modelHash().toString());
        Files.write(file, new byte[]{0, 1, 2});
        var failure = assertThrows(LegacyModelImportException.class, () -> importer.stage(file, root.resolve("invalid")));
        assertEquals(NativeLegacyStatus.INVALID_CONTENT.code(), failure.statusCode());
        assertFalse(Files.exists(root.resolve("invalid")));
    }
}
