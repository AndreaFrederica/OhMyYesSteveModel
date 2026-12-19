package cc.sirrus.ysmlib.v2;

import dev.spm.core.api.ResourceBudget;
import dev.spm.core.format.common.ImportTransaction;
import dev.spm.core.format.ysm.HistoricalValue.*;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HistoricalCatalogueTest {
    @Test void historicalMetadataUsesRawCatalogueSemantics() throws Exception {
        var properties = new Struct(Map.of("height_scale", new Float32(Float.floatToRawIntBits(.8f)),
                "default_texture", new Text("winter"), "preview", new Text("salute"),
                "no_rotation", new Bool(true), "free", new Bool(true)));
        var author = new Struct(Map.of("name", new Text("artist"), "role", new Text("model")));
        var metadata = new Struct(Map.of("authors", new Sequence(List.of(author)),
                "license", new Text("custom"), "description", new Text("terms")));
        var info = new Struct(Map.of("properties", properties, "metadata", new Presence(true, metadata)));
        try (var owner = new ImportTransaction()) {
            var manifest = HistoricalCatalogue.read(new Struct(Map.of("info", new Presence(true, info))),
                    new ResourceBudget(1 << 20), owner);
            assertEquals("winter", manifest.setting("default_texture"));
            assertEquals("salute", manifest.setting("preview_animation"));
            assertTrue(manifest.flag("disable_preview_rotation"));
            assertFalse(manifest.flag("free"));
            assertEquals(.8f, manifest.scale("height_scale"));
            assertEquals("artist", manifest.author(0, "name"));
            assertEquals("custom", manifest.license("type"));
            assertEquals("terms", manifest.license("desc"));
        }
    }

    @Test void intactPublicationRequiresFreeSourceWithoutOrderOrExportRecords() {
        var properties = new Struct(Map.of("free", new Bool(true)));
        var info = new Struct(Map.of("properties", properties));
        var empty = new Struct(Map.of());
        assertDoesNotThrow(() -> HistoricalCatalogue.requirePublicSource(new Struct(Map.of(
                "info", new Presence(true, info), "order_info", new Text("")))));
        for (var root : List.of(empty, new Struct(Map.of("info", empty)),
                new Struct(Map.of("info", new Struct(Map.of("properties", new Struct(Map.of("free", new Bool(false))))))),
                new Struct(Map.of("info", info, "order_info", new Text(" "))),
                new Struct(Map.of("info", info, "export", new Presence(true, empty))))) {
            assertThrows(ModelLibrary.ProjectionUnavailable.class, () -> HistoricalCatalogue.requirePublicSource(root));
        }
    }

    @Test void commonSoundsRequireLocalCompatibilityProjection() {
        var sounds = new Mapping(List.of(new Entry(new Text("wave"), new Text("payload"))));
        var root = new Struct(Map.of("common", new Struct(Map.of("sounds", sounds))));
        try (var owner = new ImportTransaction()) {
            assertThrows(ModelLibrary.ProjectionUnavailable.class,
                    () -> HistoricalCatalogue.read(root, new ResourceBudget(1 << 20), owner));
        }
    }
}
