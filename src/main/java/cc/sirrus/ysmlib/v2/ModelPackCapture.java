package cc.sirrus.ysmlib.v2;

import cc.sirrus.ysmlib.YsmRuntime;
import cc.sirrus.ysmlib.archive.Archive;
import cc.sirrus.ysmlib.archive.ArchiveFormat;
import cc.sirrus.ysmlib.archive.ArchiveLimits;
import dev.spm.core.api.*;
import cc.sirrus.ysmlib.scene.ByteData;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.LocalDateTime;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import org.apache.commons.compress.archivers.zip.ZipFile;

/** One bounded read scope. The consumer must finish before the directory/archive closes. */
abstract class ModelPackCapture<T> {
    final DecodePolicy policy;
    private final BooleanSupplier cancelled;
    private final boolean strict;

    ModelPackCapture(DecodePolicy policy, BooleanSupplier cancelled, boolean strict) {
        this.policy = policy;
        this.cancelled = cancelled;
        this.strict = strict;
        remaining = policy.maxExpandedBytes();
    }

    abstract T project() throws IOException;
    final void check() {
        if (cancelled.getAsBoolean()) throw new CancellationException("Model capture cancelled");
    }
    final Set<ResourceKey> keys() { return available.keySet(); }
    private final Map<ResourceKey, Reader> available = new LinkedHashMap<>();
    private final Map<String, byte[]> snapshot = new TreeMap<>();
    private long remaining;
    private int entries;

    @FunctionalInterface private interface Reader { byte[] read() throws IOException; }

    /** Read only declared files for loose models that share a directory with other projects. */
    final byte[] include(Path root, ResourceKey key) throws IOException {
        if (!available.containsKey(key)) {
            Path relative = Path.of(key.path());
            if (relative.isAbsolute() || !relative.equals(relative.normalize()) || relative.startsWith(".."))
                throw new IOException("Invalid model dependency " + key.path());
            checkEntry(relative.getNameCount());
            Path file = root;
            for (Path part : relative) {
                file = file.resolve(part);
                if (!file.startsWith(root)) throw new IOException("External model dependency");
                attributes(file);
            }
            var before = attributes(file);
            if (!before.isRegularFile()) throw new IOException("Expected a regular model dependency " + file);
            register(root, relative, file, before);
        }
        return read(key);
    }

    private void register(Path root, Path relative, Path file, BasicFileAttributes before) throws IOException {
        add(relative.toString().replace(File.separatorChar, '/'), () -> {
            if (before.size() > remaining || before.size() > policy.maxInputBytes())
                throw new IOException("Raw resource size limit exceeded");
            checkFile(root, file, before);
            try (var stream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                byte[] data = stream.readNBytes((int) before.size());
                if (data.length != before.size() || stream.read() != -1)
                    throw new IOException("Raw resource changed during read");
                checkFile(root, file, before);
                return data;
            }
        });
    }

    final T capture(Path source) throws IOException {
        var attrs = attributes(source);
        if (attrs.isDirectory()) {
            var root = source.toRealPath();
            try (var walk = Files.walk(root, policy.maxDepth() + 1)) {
                var paths = walk.iterator();
                while (paths.hasNext()) {
                    var file = paths.next();
                    if (file.equals(root)) continue;
                    var relative = root.relativize(file);
                    checkEntry(relative.getNameCount());
                    var before = attributes(file);
                    if (before.isDirectory()) continue;
                    register(root, relative, file, before);
                }
            } catch (UncheckedIOException failure) {
                throw failure.getCause();
            }
            return project();
        }
        var limits = new ArchiveLimits((int) policy.maxInputBytes(), (int) policy.maxInputBytes(),
                policy.maxEntries(), 65535, 262144);
        if (!source.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".7z")) {
            if (attrs.size() > policy.maxInputBytes()) throw new IOException("ZIP input limit exceeded");
            try (var zip = org.apache.commons.compress.archivers.zip.ZipFile.builder()
                    .setPath(source).setUseUnicodeExtraFields(false).get()) {
                return capture(zip);
            }
        }
        try (var archive = YsmRuntime.archives().open(source, ArchiveFormat.SEVEN_ZIP, limits)) {
            var dirs = archive.directories("");
            String prefix = archive.files("").isEmpty() && dirs.size() == 1 ? dirs.get(0) + "/" : "";
            index(archive, prefix, "", 1);
            return project();
        }
    }

    private static BasicFileAttributes attributes(Path path) throws IOException {
        var attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (attrs.isOther() || attrs.isSymbolicLink() || !(attrs.isDirectory() || attrs.isRegularFile()))
            throw new IOException("Not a regular model resource: " + path);
        return attrs;
    }

    private static void checkFile(Path root, Path file, BasicFileAttributes before) throws IOException {
        var now = attributes(file);
        if (!file.toRealPath().startsWith(root) || !now.isRegularFile() || now.size() != before.size()
                || !Objects.equals(before.fileKey(), now.fileKey()) || !before.lastModifiedTime().equals(now.lastModifiedTime()))
            throw new IOException("Raw resource changed during capture: " + file);
    }

    private void index(Archive archive, String prefix, String directory, int depth) throws IOException {
        String parent = prefix + directory;
        String path = parent.isEmpty() ? "" : parent.substring(0, parent.length() - 1);
        for (String file : archive.files(path)) {
            checkEntry(depth);
            add(directory + file, () -> archive.read(parent + file));
        }
        for (String child : archive.directories(path)) {
            checkEntry(depth);
            index(archive, prefix, directory + child + "/", depth + 1);
        }
    }

    private void checkEntry(int depth) throws IOException {
        check();
        if (++entries > policy.maxEntries() || depth > policy.maxDepth()) throw new IOException("Raw catalogue limit exceeded");
    }

    private void add(String name, Reader reader) throws IOException {
        try {
            if (available.putIfAbsent(new ResourceKey(name), reader) != null) throw new IOException("Duplicate raw resource");
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Unsafe raw resource", invalid);
        }
    }

    final byte[] read(ResourceKey key) throws IOException {
        check();
        var data = snapshot.get(key.path());
        if (data != null) return data;
        var reader = available.get(key);
        if (reader == null) throw new FileNotFoundException(key.path());
        data = reader.read();
        if (data == null || data.length > remaining) throw new IOException("Missing or oversized raw resource");
        remaining -= data.length;
        snapshot.put(key.path(), data);
        return data;
    }

    final T capture(ZipFile zip) throws IOException {
        check();
        for (var item : SpmZipDiscovery.entries(zip, policy, strict).entrySet()) {
            var file = item.getValue();
            if (strict) checkEntry(item.getKey().path().split("/").length);
            available.put(item.getKey(), () -> {
                if (file.getSize() > Math.min(remaining, policy.maxInputBytes())) throw new IOException("Oversized ZIP resource");
                return SpmZipDiscovery.read(zip, file, this::check);
            });
        }
        return project();
    }

    final byte[] zip() throws IOException {
        var files = new TreeMap<String, ByteData>();
        snapshot.forEach((key, value) -> files.put(key, ByteData.owned(value)));
        return zip(files, policy.maxInputBytes());
    }

    static byte[] zip(Map<String, ByteData> files, long maximum) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(new OutputStream() {
            @Override public void write(int b) throws IOException {
                if (bytes.size() >= maximum) throw new IOException("Generated ZIP exceeds import limit");
                bytes.write(b);
            }
            @Override public void write(byte[] b, int off, int len) throws IOException {
                if (len > maximum - bytes.size()) throw new IOException("Generated ZIP exceeds import limit");
                bytes.write(b, off, len);
            }
        })) {
            zip.setLevel(6);
            var channel = java.nio.channels.Channels.newChannel(zip);
            for (var file : new TreeMap<>(files).entrySet()) {
                var item = new ZipEntry(file.getKey());
                item.setTimeLocal(LocalDateTime.of(1980, 1, 2, 0, 0));
                zip.putNextEntry(item);
                var data = file.getValue().view();
                while (data.hasRemaining()) channel.write(data);
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
}
