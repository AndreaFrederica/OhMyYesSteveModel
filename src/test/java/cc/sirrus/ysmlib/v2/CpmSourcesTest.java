package cc.sirrus.ysmlib.v2;

import cc.sirrus.ysmlib.YsmRuntime;
import cc.sirrus.ysmlib.scene.ByteData;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class CpmSourcesTest {
    private static final String MODEL = """
            {"modelId":"probe","modelName":"Probe","bones":[]}
            """;

    @Test void directoryArchiveAndPeerShareOneClosure(@TempDir Path root) throws Exception {
        var pack = Files.createDirectories(root.resolve("local/wrapper"));
        Files.writeString(pack.resolve("model.json"), MODEL);
        Files.writeString(pack.resolve("payload.txt"), "asset");
        Files.writeString(pack.getParent().resolve("readme.txt"), "outside");
        var document = CpmSources.capture(pack.getParent());
        assertFalse(document.files().containsKey("readme.txt"));
        var expected = CpmSources.identity(document);
        var previous = new ByteArrayOutputStream();
        try (var data = new DataOutputStream(previous)) {
            for (var entry : new TreeMap<>(document.files()).entrySet()) {
                data.writeUTF(entry.getKey());
                data.writeInt(entry.getValue().size());
                data.write(entry.getValue().copy());
            }
        }
        assertArrayEquals(YsmRuntime.hashes().blake3(ByteBuffer.wrap(previous.toByteArray())), expected);
        var bytes = CpmSources.archive(document);
        var archive = Files.write(root.resolve("pack.zip"), bytes);
        assertArrayEquals(expected, CpmSources.identity(CpmSources.capture(archive)));
        var restored = CpmSources.restore(bytes, expected, () -> false);
        assertEquals(document.files(), restored.files());
        assertArrayEquals(bytes, CpmSources.archive(restored));
        assertThrows(CancellationException.class, () -> CpmSources.restore(bytes, expected, () -> true));
        Files.writeString(pack.resolve("payload.txt"), "other");
        var changed = CpmSources.archive(CpmSources.capture(pack));
        assertThrows(IOException.class, () -> CpmSources.restore(changed, expected, () -> false));
    }

    @Test void duplicateNormalizedEntriesAndAmbiguousRootsAreRejected(@TempDir Path root) throws Exception {
        var json = new ByteData(MODEL.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        for (var entries : java.util.List.of(Map.of("model.json", json, "./model.json", json),
                Map.of("a/model.json", json, "b/model.json", json), Map.of("model.json", json, "../extra", json))) {
            var path = Files.write(root.resolve("invalid.zip"), ModelPackCapture.zip(entries, 8192));
            assertThrows(IOException.class, () -> CpmSources.capture(path));
        }
    }
}
