package cc.sirrus.ysmlib.v2;

import java.util.Objects;

/** Stable identity shared by catalogue, cache and activation layers.
 *
 * The accessor keeps the historical {@code rawSha256} name for compatibility.
 * New identities may qualify the digest as {@code sha256:} or {@code blake3:}.
 */
public record CanonicalAssetIdentity(String modelId, String containerId, String assetId,
                                     long revision, String sourceFormat, String sourceRevision,
                                     String rawSha256) {
    public CanonicalAssetIdentity {
        modelId=required(modelId,"modelId");containerId=required(containerId,"containerId");
        assetId=required(assetId,"assetId");sourceFormat=required(sourceFormat,"sourceFormat");
        sourceRevision=required(sourceRevision,"sourceRevision");rawSha256=required(rawSha256,"rawSha256");
        if (revision<0) throw new IllegalArgumentException("Asset revision must be non-negative");
        String digest=rawSha256;
        String algorithm="sha256";
        int separator=digest.indexOf(':');
        if (separator >= 0) {
            algorithm=digest.substring(0, separator).toLowerCase(java.util.Locale.ROOT);
            if (!algorithm.equals("sha256") && !algorithm.equals("blake3"))
                throw new IllegalArgumentException("Unsupported raw digest algorithm: " + algorithm);
            digest=digest.substring(separator + 1);
        }
        if (!digest.matches("[0-9a-fA-F]{64}")) throw new IllegalArgumentException("raw digest must contain 64 hexadecimal characters");
        rawSha256=algorithm+":"+digest.toLowerCase(java.util.Locale.ROOT);
    }
    /** Return the same immutable asset under a publication revision fence. */
    public CanonicalAssetIdentity atRevision(long nextRevision) {
        return new CanonicalAssetIdentity(modelId, containerId, assetId, nextRevision, sourceFormat, sourceRevision, rawSha256);
    }
    /** Content identity deliberately excludes publication revision. */
    public boolean sameContent(CanonicalAssetIdentity other) {
        return other != null && modelId.equals(other.modelId) && containerId.equals(other.containerId)
                && assetId.equals(other.assetId) && sourceFormat.equals(other.sourceFormat)
                && sourceRevision.equals(other.sourceRevision) && rawSha256.equals(other.rawSha256);
    }
    public boolean isNewerThan(CanonicalAssetIdentity other) {
        return other != null && sameContent(other) && revision > other.revision;
    }
    private static String required(String value,String name) {
        Objects.requireNonNull(value,name);if(value.isBlank())throw new IllegalArgumentException("Blank "+name);return value;
    }
}
