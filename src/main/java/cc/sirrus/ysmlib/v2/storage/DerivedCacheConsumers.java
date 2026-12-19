package cc.sirrus.ysmlib.v2.storage;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Comparator;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** Process-lifetime converted consumer registration and one-shot prune admission. */
public final class DerivedCacheConsumers implements AutoCloseable {
    private static final String GATE_FILE = "admission.lck";
    private static final String CONSUMER_SUFFIX = ".consumer";

    /** Cross-process registration directory for live converted consumers. */
    private static final String CONSUMER_DIRECTORY = "converted-consumers";

    private final Path objects;
    private final String suffix;
    private final String staging;
    private final Path coordinationRoot;
    private final Path gateFile;
    private FileChannel registrationChannel;
    private FileLock registrationLock;
    private Path registrationFile;
    private boolean pruneAttempted;

    public DerivedCacheConsumers(Path gameCacheRoot, Path objects, String suffix, String staging) {
        var store = new AtomicObjectStore(gameCacheRoot);
        this.objects = store.checkedTarget(objects);
        if (this.objects.equals(gameCacheRoot.toAbsolutePath().normalize()) || suffix.isBlank() || staging.isBlank()) {
            throw new IllegalArgumentException("Expected a dedicated object directory and file policy");
        }
        this.suffix = suffix;
        this.staging = staging;
        coordinationRoot = store.checkedTarget(AtomicObjectStore.locksRoot(gameCacheRoot).resolve(CONSUMER_DIRECTORY));
        gateFile = coordinationRoot.resolve(GATE_FILE);
    }

    /** Waits only for a finite prune window, then registers until process shutdown. */
    public synchronized void register() throws IOException {
        if (registrationLock != null) {
            return;
        }
        Files.createDirectories(coordinationRoot);
        try (var gate = FileChannel.open(gateFile,
                StandardOpenOption.CREATE, StandardOpenOption.READ,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
             var ignored = gate.lock(0, Long.MAX_VALUE, true)) {
            var file = coordinationRoot.resolve(UUID.randomUUID() + CONSUMER_SUFFIX);
            var channel = FileChannel.open(file, StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.READ, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            try {
                var lock = channel.lock();
                registrationFile = file;
                registrationChannel = channel;
                registrationLock = lock;
            } catch (IOException | RuntimeException | Error failure) {
                channel.close();
                Files.deleteIfExists(file);
                throw failure;
            }
        }
    }

    public synchronized boolean registered() {
        return registrationLock != null && registrationLock.isValid();
    }

    /**
     * Tries the only legal prune opportunity. Active peer consumers make the attempt a
     * permanent skip; stale registrations are removed while admission is closed.
     */
    public synchronized PruneResult pruneOnce(Set<Path> retainedObjects) {
        Objects.requireNonNull(retainedObjects, "retainedObjects");
        if (!registered()) {
            throw new IllegalStateException("Converted consumer is not registered");
        }
        if (pruneAttempted) {
            throw new IllegalStateException("Converted prune opportunity was already consumed");
        }
        pruneAttempted = true;
        var retained = retainedObjects.stream()
                .map(path -> path.toAbsolutePath().normalize())
                .collect(Collectors.toUnmodifiableSet());
        try {
            Files.createDirectories(coordinationRoot);
            try (var gate = FileChannel.open(gateFile,
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                 var ignored = gate.lock()) {
                if (hasActivePeer()) {
                    return PruneResult.SKIPPED_ACTIVE_CONSUMER;
                }
                pruneObjects(retained);
                return PruneResult.COMPLETED;
            }
        } catch (IOException | RuntimeException failure) {
            return PruneResult.FAILED;
        }
    }

    private boolean hasActivePeer() throws IOException {
        try (var registrations = Files.list(coordinationRoot)) {
            for (var file : registrations
                    .filter(path -> path.getFileName().toString()
                            .endsWith(CONSUMER_SUFFIX))
                    .sorted().toList()) {
                if (file.equals(registrationFile)) {
                    continue;
                }
                try (var channel = FileChannel.open(file,
                        StandardOpenOption.READ, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                    FileLock lock = null;
                    try {
                        lock = channel.tryLock();
                    } catch (OverlappingFileLockException activeInThisJvm) {
                        return true;
                    }
                    if (lock == null) {
                        return true;
                    }
                    lock.close();
                }
                Files.deleteIfExists(file);
            }
        }
        return false;
    }

    private void pruneObjects(Set<Path> retained) throws IOException {
        var root = this.objects;
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        var convertedTemporary = root.resolve(staging);
        try (var modelDirectories = Files.list(root)) {
            for (var directory : modelDirectories
                    .filter(path -> Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
                    .sorted(Comparator.comparing(Path::toString)).toList()) {
                if (directory.equals(convertedTemporary)) {
                    continue;
                }
                try (var objects = Files.list(directory)) {
                    for (var object : objects
                            .filter(path -> Files.isRegularFile(
                                    path, LinkOption.NOFOLLOW_LINKS))
                            .filter(path -> path.getFileName().toString()
                                    .endsWith(suffix))
                            .sorted(Comparator.comparing(Path::toString)).toList()) {
                        var checked = object.toAbsolutePath().normalize();
                        if (checked.getParent().getParent().equals(root)
                                && !retained.contains(checked)) {
                            Files.deleteIfExists(checked);
                        }
                    }
                }
                try (var remaining = Files.list(directory)) {
                    if (remaining.findAny().isEmpty()) {
                        Files.deleteIfExists(directory);
                    }
                }
            }
        }
    }

    @Override
    public synchronized void close() {
        var lock = registrationLock;
        var channel = registrationChannel;
        var file = registrationFile;
        registrationLock = null;
        registrationChannel = null;
        registrationFile = null;
        try {
            if (lock != null && lock.isValid()) {
                lock.release();
            }
        } catch (IOException ignored) {
        }
        try {
            if (channel != null) {
                channel.close();
            }
        } catch (IOException ignored) {
        }
        try {
            if (file != null) {
                Files.deleteIfExists(file);
            }
        } catch (IOException ignored) {
        }
    }

    public enum PruneResult {
        COMPLETED,
        SKIPPED_ACTIVE_CONSUMER,
        FAILED
    }
}
