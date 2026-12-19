package cc.sirrus.ysmlib.archive.java;

import cc.sirrus.ysmlib.archive.*;
import dev.spm.core.api.*;
import dev.spm.core.format.ysm.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.List;

/** Adapts SPM's owned V1/V2 resource domain to the host's directory interface. */
final class JavaLegacyArchive implements Archive {
    private final ArchiveIndex<ResourceKey> index = new ArchiveIndex<>();
    private final ModelArchive archive;
    private boolean closed;

    JavaLegacyArchive(Path path, ArchiveFormat format, ArchiveLimits limits) throws IOException {
        long size = Files.size(path);
        if (size <= 24) throw new IOException("Missing archive entries");
        if (size > limits.sourceBytes()) throw new IOException("Archive too large");
        byte[] bytes;
        try (var in = Files.newInputStream(path)) {
            bytes = in.readNBytes((int) size);
            if (bytes.length != size || in.read() != -1) throw new IOException("Archive changed while reading");
        }
        long expanded = limits.decoderMemoryKiB() * 1024L;
        var policy = new DecodePolicy(limits.sourceBytes(), expanded, limits.entries(), limits.nameBytes(), 32);
        archive = YsmArchiveCodec.decode(bytes, policy, new ResourceBudget(expanded), new CancellationToken());
        try {
            if (archive.outerVersion() != (format == ArchiveFormat.LEGACY_V1 ? 1 : 2))
                throw new IOException("Archive version mismatch");
            for (var key : archive.entries()) {
                try (var stream = archive.open(key)) {
                    if (stream.available() > limits.entryBytes()) throw new IOException("Entry too large");
                }
                index.add(key.path(), key, false);
            }
        } catch (Throwable t) { archive.close(); throw t; }
    }
    private void checkOpen() { if (closed) throw new IllegalStateException("Archive closed"); }
    public List<String> files(String path) { checkOpen(); return index.list(path, false); }
    public List<String> directories(String path) { checkOpen(); return index.list(path, true); }
    public boolean contains(String path) { checkOpen(); return index.get(path) != null; }
    public byte[] read(String path) throws IOException {
        checkOpen();
        var key = index.get(path);
        return key == null ? null : archive.read(key);
    }
    public void close() { closed = true; index.clear(); archive.close(); }
}
