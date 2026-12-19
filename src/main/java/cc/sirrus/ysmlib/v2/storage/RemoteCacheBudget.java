package cc.sirrus.ysmlib.v2.storage;

import cc.sirrus.ysmlib.v2.CanonicalAssetIdentity;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Evicts only recognized remote objects, oldest access first. Group pins cover
 * probe, transfer and consumption, including cache hits in a partially missing batch.
 * A pinned group may temporarily exceed the soft limit.
 */
public final class RemoteCacheBudget {
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern OBJECT = Pattern.compile(
            "(?:[0-9a-f]{64}(?:-zst)?\\.bin|metadata/[0-9a-f]{64}/metadata\\.bin)"
            + "(\\.tmp-[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12})?");
    private static final Map<Path, Held> HELD = new HashMap<>();
    private final Path root;
    private final AtomicObjectStore paths;
    private final long limit;
    private final Map<Path,Long> recent = new LinkedHashMap<>(128, .75f, true);
    private long pending;
    private boolean scanned;
    private volatile boolean deferred;
    private final AtomicBoolean maintenanceQueued = new AtomicBoolean();

    public RemoteCacheBudget(Path root, long limit) throws IOException {
        if (limit < 1) throw new IllegalArgumentException("Invalid remote cache budget");
        this.root = root.toRealPath();
        paths = new AtomicObjectStore(this.root);
        this.limit = limit;
    }

    public interface Pin extends AutoCloseable {
        @Override void close();
    }

    private static final class Held {
        final FileChannel channel;
        final FileLock lock;
        int references = 1;
        Held(FileChannel channel, FileLock lock) { this.channel = channel; this.lock = lock; }
    }

    private static String objectKey(String key) {
        if (!HASH.matcher(key).matches()) throw new IllegalArgumentException("Invalid remote object key");
        return key;
    }

    Pin pinObject(Path storeRoot, Path target) throws IOException {
        if (!root.equals(storeRoot)) throw new IOException("Remote object and budget roots differ");
        var relative = root.relativize(target);
        if (relative.getNameCount() < 2) throw new IOException("Expected a remote cache object");
        var file = relative.subpath(1, relative.getNameCount()).toString().replace('\\', '/');
        var match = OBJECT.matcher(file);
        if (!match.matches() || match.group(1) != null) throw new IOException("Unexpected remote object path");
        return pin(relative.getName(0).toString());
    }

    public Path metadataPath(String model, String container) {
        return root.resolve(objectKey(model)).resolve("metadata").resolve(objectKey(container)).resolve("metadata.bin");
    }

    /**
     * Content-addressed metadata path derived from the canonical V2 identity.
     * Metadata is the discovery object, so its physical key intentionally uses
     * only the stable model/container pair.  Format/source revision are read
     * from the verified metadata itself and must not make discovery require a
     * second guessed path.
     */
    public Path metadataPath(CanonicalAssetIdentity identity) {
        Objects.requireNonNull(identity);
        return canonicalMetadataPath(identity.modelId(), identity.containerId());
    }

    /** Stable discovery path that can be reconstructed before metadata is read. */
    public Path canonicalMetadataPath(String model, String container) {
        return root.resolve(digest(model + "\0" + container))
                .resolve("metadata").resolve(digest(container)).resolve("metadata.bin");
    }

    public Path chunkPath(String model, String hash, boolean zstd) {
        return root.resolve(objectKey(model)).resolve(objectKey(hash) + (zstd ? "-zst.bin" : ".bin"));
    }

    /** Content-addressed chunk path; publication revision is intentionally not part of the key. */
    public Path chunkPath(CanonicalAssetIdentity identity, String hash, boolean zstd) {
        Objects.requireNonNull(identity);
        return chunkPath(identityKey(identity), hash, zstd);
    }

    /** Cache group used by canonical chunk paths; callers must use the same
     * group when pinning a load so eviction cannot remove its objects. */
    public String objectGroup(CanonicalAssetIdentity identity) {
        Objects.requireNonNull(identity);
        return identityKey(identity);
    }

    private static String identityKey(CanonicalAssetIdentity identity) {
        return digest(identity.modelId() + "\0" + identity.assetId() + "\0" + identity.sourceFormat());
    }
    private static String containerKey(CanonicalAssetIdentity identity) {
        return digest(identity.containerId() + "\0" + identity.rawSha256() + "\0" + identity.sourceRevision());
    }
    private static String digest(String value) {
        try {
            var digest=MessageDigest.getInstance("SHA-256");
            return java.util.HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    public Pin pin(String model) throws IOException {
        if (!HASH.matcher(model).matches()) throw new IOException("Invalid remote model key");
        Path key = paths.checkedTarget(root.resolve("locks/remote-pins").resolve(model + ".lck"));
        synchronized (HELD) {
            var current = HELD.get(key);
            if (current != null) current.references++;
            else {
                Files.createDirectories(key.getParent());
                var channel = FileChannel.open(key, StandardOpenOption.CREATE, StandardOpenOption.READ,
                        StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                try {
                    HELD.put(key, new Held(channel, channel.lock(0, Long.MAX_VALUE, true)));
                } catch (IOException | RuntimeException | Error failure) {
                    channel.close();
                    throw failure;
                }
            }
        }
        var released = new AtomicBoolean();
        return () -> {
            if (!released.compareAndSet(false, true)) return;
            synchronized (HELD) {
                var held = HELD.get(key);
                if (--held.references != 0) return;
                HELD.remove(key);
                try { held.channel.close(); }
                catch (IOException error) { log(error); }
            }
        };
    }

    public synchronized void accessed(Path file) {
        long now = System.currentTimeMillis();
        var last = recent.get(file);
        if (last != null && now - last < 60_000) return;
        try {
            Files.getFileAttributeView(paths.checkedTarget(file), BasicFileAttributeView.class,
                    LinkOption.NOFOLLOW_LINKS).setTimes(FileTime.fromMillis(now), null, null);
            recent.put(file, now);
            if (recent.size() > 4096) recent.remove(recent.keySet().iterator().next());
        } catch (IOException | SecurityException | IllegalArgumentException ignored) {
            // A verified hit stays usable on a read-only cache.
        }
    }

    /** Run on a storage worker after publication. Never run a directory scan on a render tick. */
    public synchronized void published(long bytes) {
        pending += bytes;
        if (scanned && pending < Math.min(limit / 16, 64L << 20)) return;
        runTrim();
    }

    /** Retry a trim that could not reach the limit while consumers held pins. */
    public void afterConsumption(java.util.concurrent.Executor worker) {
        if (!deferred || !maintenanceQueued.compareAndSet(false, true)) return;
        try {
            worker.execute(() -> {
                // Clear before scanning so a pin released during the scan can queue a follow-up.
                maintenanceQueued.set(false);
                synchronized (this) {
                    if (deferred) runTrim();
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException stopped) {
            maintenanceQueued.set(false);
        }
    }

    private void runTrim() {
        deferred = true;
        try {
            deferred = paths.withKeyLock("remote", "evict", this::trim);
            pending = 0;
            scanned = true;
        } catch (IOException | RuntimeException error) { log(error); }
    }

    private record ObjectFile(Path path, String model, long bytes, long modified, Object key, boolean staging) {}

    private boolean trim() throws IOException {
        var candidates = new ArrayList<ObjectFile>();
        long total = 0;
        try (var groups = Files.newDirectoryStream(root)) {
            for (var dir : groups) {
                String model = dir.getFileName().toString();
                if (!HASH.matcher(model).matches() || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) continue;
                try (var files = Files.walk(dir, 3)) {
                    for (var iterator = files.iterator(); iterator.hasNext();) {
                        Path file = iterator.next();
                        var match = OBJECT.matcher(dir.relativize(file).toString().replace('\\','/'));
                        if (!match.matches()) continue;
                        BasicFileAttributes attrs;
                        try { attrs = attributes(file); } catch (IOException inaccessible) { continue; }
                        if (attrs == null || attrs.fileKey() == null) continue;
                        boolean staged = match.group(1) != null;
                        if (!staged) total = Math.addExact(total, attrs.size());
                        candidates.add(new ObjectFile(file, model, attrs.size(),
                                attrs.lastModifiedTime().toMillis(), attrs.fileKey(), staged));
                    }
                } catch (IOException | UncheckedIOException inaccessible) {
                    // A vanished or unreadable group must not strand candidates in other groups.
                }
            }
        }
        candidates.sort(Comparator.comparingLong(ObjectFile::modified));
        for (var file : candidates) {
            if (!file.staging && total <= limit) continue;
            if (file.staging && System.currentTimeMillis() - file.modified < 86400000L) continue;
            try {
                if (evict(file) && !file.staging) total -= file.bytes;
            } catch (IOException ignored) {
                // A racing replacement or an inaccessible object must not stop eviction of its peers.
            }
        }
        return total > limit;
    }

    private BasicFileAttributes attributes(Path file) throws IOException {
        var attrs = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attrs.isRegularFile() || !file.toRealPath().equals(file)) return null;
        return attrs;
    }

    private boolean evict(ObjectFile file) throws IOException {
        Path key = paths.checkedTarget(root.resolve("locks/remote-pins").resolve(file.model + ".lck"));
        synchronized (HELD) {
            if (HELD.containsKey(key)) return false;
            Files.createDirectories(key.getParent());
            try (var channel = FileChannel.open(key, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                 var lock = channel.tryLock()) {
                if (lock == null) return false;
                var now = attributes(file.path);
                if (now == null || !file.key.equals(now.fileKey()) || now.size() != file.bytes
                        || now.lastModifiedTime().toMillis() != file.modified) return false;
                return Files.deleteIfExists(file.path);
            } catch (OverlappingFileLockException busy) { return false; }
        }
    }

    private static void log(Exception error) {
        System.getLogger(RemoteCacheBudget.class.getName()).log(System.Logger.Level.WARNING,
                "Remote cache maintenance failed", error);
    }
}
