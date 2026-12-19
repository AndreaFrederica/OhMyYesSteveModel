package cc.sirrus.ysmlib.v2.storage;

import dev.spm.core.api.CacheWire;
import dev.spm.core.api.CancellationToken;
import dev.spm.core.api.DecodeLimitException;
import dev.spm.core.api.DecodePolicy;
import dev.spm.core.api.ResourceBudget;
import dev.spm.core.codec.CacheEnvelopeCodec;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;

/** Optional derived data only. Bind the input identity as well as the digest of the output. */
public final class DerivedCache {
    private final AtomicObjectStore store;
    private final String wire;
    private final int version;
    private final String profile;
    private final DecodePolicy limits;
    private final int maxEncoded;

    public DerivedCache(AtomicObjectStore store, String wire, int version, String profile, int maxPayload) {
        this.store = Objects.requireNonNull(store);
        if (wire.isBlank() || wire.length() > 128 || profile.isBlank() || version < 1
                || maxPayload <= 0 || maxPayload > CacheWire.MAX_PAYLOAD_BYTES) throw new IllegalArgumentException("Invalid cache policy");
        this.wire = wire;
        this.version = version;
        this.profile = profile;
        maxEncoded = maxPayload + maxPayload / 100 + 4096;
        limits = new DecodePolicy(maxEncoded, maxPayload, 1, 2048, 1);
    }

    private ResourceBudget budget() { return new ResourceBudget(maxEncoded + limits.maxExpandedBytes()); }

    private String fingerprint(String source) {
        if (source.isBlank()) throw new IllegalArgumentException("Missing source identity");
        return CacheEnvelopeCodec.sha256Hex((profile.length() + ":" + profile + source).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    public Optional<byte[]> load(Path path, String source) throws IOException {
        Path target = store.checkedTarget(path);
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) return Optional.empty();
        try (var input = Files.newInputStream(target, LinkOption.NOFOLLOW_LINKS)) {
            byte[] encoded = input.readNBytes(maxEncoded + 1);
            if (encoded.length > maxEncoded) return Optional.empty();
            var decoded = CacheEnvelopeCodec.decode(encoded, limits, budget(), new CancellationToken());
            var header = decoded.descriptor();
            byte[] payload = decoded.payload();
            String digest = CacheEnvelopeCodec.sha256Hex(payload);
            if (header.classify(wire, version, CacheWire.CURRENT_SCHEMA_VERSION, fingerprint(source),
                    digest) != CacheWire.Verdict.REUSE) return Optional.empty();
            return Optional.of(payload);
        } catch (IllegalArgumentException | DecodeLimitException invalid) {
            // A damaged or obsolete derived object is a cache miss, never a load failure.
            return Optional.empty();
        }
    }

    public void replace(Path path, String source, byte[] payload) throws IOException {
        if (payload.length > limits.maxExpandedBytes()) throw new IOException("Derived payload over budget");
        var descriptor = new CacheWire(wire, version, CacheWire.CURRENT_SCHEMA_VERSION, fingerprint(source),
                CacheEnvelopeCodec.sha256Hex(payload), payload.length);
        var encoded = CacheEnvelopeCodec.encode(descriptor, payload, limits, budget(), new CancellationToken()).encoded();
        store.materializeReplacing(wire, source, path, candidate -> {
            try { return Arrays.equals(load(candidate, source).orElse(null), payload); }
            catch (IOException | IllegalArgumentException invalid) { return false; }
        }, temporary -> Files.write(temporary, encoded));
    }
}



