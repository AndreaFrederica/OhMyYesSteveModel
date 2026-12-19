package com.elfmcys.ysm.format.vfs;

import java.nio.ByteBuffer;
import com.elfmcys.ysm.buffer.NativeBuffer;
import com.elfmcys.ysm.format.legacy.LegacyYsmHeader;
import cc.sirrus.ysmlib.archive.*;
import cc.sirrus.ysmlib.YsmRuntime;
import com.elfmcys.ysm.util.Closeable;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.Locale;

/** Mod adapter only; archive codecs live in the independent portable runtime. */
public final class ArchiveFileSystem implements VirtualFileSystem, Closeable {
    private final Archive archive;
    private boolean closed;

    private ArchiveFileSystem(Archive archive) { this.archive = archive; }

    public static ArchiveFileSystem open(Path path) {
        return open(path, YsmRuntime.archives());
    }

    public static ArchiveFileSystem open(Path path, ArchiveService service) {
        try {
            String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
            ArchiveFormat format;
            if (name.endsWith(".zip")) format = ArchiveFormat.ZIP;
            else if (name.endsWith(".7z")) format = ArchiveFormat.SEVEN_ZIP;
            else if (name.endsWith(".ysm")) {
                format = switch (LegacyYsmHeader.probe(path)) {
                    case V1_RAW -> ArchiveFormat.LEGACY_V1;
                    case V2_RAW -> ArchiveFormat.LEGACY_V2;
                    default -> throw new IOException("V3/unsupported YSM is not a raw archive");
                };
            } else throw new IOException("Unsupported archive: " + name);
            return new ArchiveFileSystem(service.open(path, format, ArchiveLimits.DEFAULT));
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    @Override public String[] listFiles(String path) { checkOpen(); return archive.files(path).toArray(String[]::new); }
    @Override public String[] listDirectories(String path) { checkOpen(); return archive.directories(path).toArray(String[]::new); }
    @Override public boolean hasFile(String path) { checkOpen(); return archive.contains(path); }

    @Override public NativeBuffer getFile(String path) {
        checkOpen();
        try {
            byte[] bytes = archive.read(path);
            if (bytes == null) return null;
            // Keep every result independent.  Reusing and closing the prior
            // owner invalidated borrowed views while parsers were still
            // reading them, which can surface as a JVM native access violation.
            return NativeBuffer.copyOf(ByteBuffer.wrap(bytes));
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        try { archive.close(); }
        catch (IOException failure) { throw new UncheckedIOException(failure); }
    }
    private void checkOpen() { if (closed) throw new IllegalStateException("Archive is closed"); }
}
