package cc.sirrus.ysmlib.v2;

import cc.sirrus.ysmlib.YsmRuntime;
import cc.sirrus.ysmlib.cpm.CpmDocument;
import cc.sirrus.ysmlib.scene.ByteData;
import cc.sirrus.ysmlib.scene.io.ReadLimits;
import dev.spm.core.api.DecodePolicy;
import dev.spm.core.api.ResourceKey;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;

/** CPM scripts can address package files dynamically. Bind the entire closure, not just geometry. */
public final class CpmSources {
    private CpmSources() {}
    public static final int MAX_BYTES = ReadLimits.DEFAULT.maxBytes();
    private static final DecodePolicy POLICY = new DecodePolicy(MAX_BYTES, MAX_BYTES, 16384,
            ReadLimits.DEFAULT.maxStringBytes(), 64);

    public static CpmDocument capture(Path source) throws IOException {
        return new Capture(null, () -> false).capture(source);
    }

    public static CpmDocument restore(byte[] archive, byte[] expected, BooleanSupplier cancelled) throws IOException {
        if (expected == null || expected.length != 32) throw new IOException("Missing CPM identity");
        var capture = new Capture(expected, cancelled);
        capture.check();
        try (var zip = SpmZipDiscovery.open(archive, POLICY)) {
            return capture.capture(zip);
        }
    }

    public static byte[] archive(CpmDocument document) throws IOException {
        return ModelPackCapture.zip(document.files(), MAX_BYTES);
    }

    public static byte[] identity(CpmDocument document) throws IOException {
        return identity(document.files());
    }

    // Preserve the host's original sorted writeUTF + big-endian length + bytes identity.
    static byte[] identity(Map<String, ByteData> files) throws IOException {
        var parts = new ArrayList<ByteBuffer>();
        for (var file : new TreeMap<>(files).entrySet()) {
            var header = new ByteArrayOutputStream();
            try (var out = new DataOutputStream(header)) {
                out.writeUTF(file.getKey());
                out.writeInt(file.getValue().size());
            }
            parts.add(ByteBuffer.wrap(header.toByteArray()));
            parts.add(file.getValue().view());
        }
        return YsmRuntime.hashes().blake3Parts(parts);
    }

    private static final class Capture extends ModelPackCapture<CpmDocument> {
        private final byte[] expected;
        Capture(byte[] expected, BooleanSupplier cancelled) {
            super(POLICY, cancelled, true);
            this.expected = expected;
        }

        @Override CpmDocument project() throws IOException {
            String prefix = "";
            if (!keys().contains(new ResourceKey("model.json"))) {
                var roots = keys().stream().map(ResourceKey::path).filter(path -> path.endsWith("/model.json")).toList();
                if (roots.size() != 1) throw new IOException("Expected one CPM package root");
                prefix = roots.get(0).substring(0, roots.get(0).length() - "model.json".length());
            }
            var files = new TreeMap<String, ByteData>();
            for (var key : keys()) {
                String path = key.path();
                if (!path.startsWith(prefix)) continue;
                String name = path.substring(prefix.length());
                if (files.putIfAbsent(name, ByteData.owned(read(key))) != null)
                    throw new IOException("Duplicate CPM resource: " + name);
            }
            check();
            if (expected != null && !Arrays.equals(expected, identity(files)))
                throw new IOException("Persisted CPM source hash does not match model identity");
            check();
            var document = YsmRuntime.cpm().read(files, ReadLimits.DEFAULT);
            check();
            return document;
        }
    }
}
