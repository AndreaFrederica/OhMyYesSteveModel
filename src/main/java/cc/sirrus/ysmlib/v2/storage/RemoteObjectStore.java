package cc.sirrus.ysmlib.v2.storage;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;
import java.util.UUID;
import java.util.function.IntFunction;
import java.util.function.Function;
import java.util.function.Consumer;

/** Raw, random-access compatible objects. The caller defines the wire validator and owns
 * successful reads. Physical paths are checked independently from logical cache keys. */
public final class RemoteObjectStore {
    private final Path root;
    private final AtomicObjectStore.AtomicMove atomicMove;
    private final OwnedDirectory rootIdentity;

    public RemoteObjectStore(Path configured, AtomicObjectStore.AtomicMove move) throws IOException {
        root = Files.createDirectories(configured.toAbsolutePath().normalize()).toRealPath();
        atomicMove = Objects.requireNonNull(move);
        rootIdentity = inspectOwnedDirectory(root);
        if (!Files.isWritable(root)) throw new IOException("Remote store is not writable: " + root);
    }

    public Path root() { return root; }

    @FunctionalInterface public interface Observer {
        void observe(Path path) throws IOException;
    }

    public <T> T read(Path path, long maxBytes, IntFunction<T> allocate, Function<T, ByteBuffer> view,
                      Consumer<T> release, Observer observer) throws IOException {
        verifyOwnedDirectory(rootIdentity);
        var file = inspectOwnedFile(path);
        T result = null;
        boolean transferred = false;
        try {
            try (var channel = FileChannel.open(file.path(), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
                verifyOwnedFile(file);
                long size = channel.size();
                if (size > maxBytes || size > Integer.MAX_VALUE)
                    throw new AtomicObjectStore.InvalidObjectException("Cached data is too large: " + size);
                result = Objects.requireNonNull(allocate.apply((int) size));
                var target = view.apply(result);
                if (target.remaining() != size) throw new IllegalArgumentException("Incorrect read buffer size");
                while (target.hasRemaining()) {
                    if (channel.read(target) < 0)
                        throw new AtomicObjectStore.InvalidObjectException("Cached chunk truncated during read");
                }
                if (channel.size() != size)
                    throw new AtomicObjectStore.InvalidObjectException("Cached chunk resized during read");
            }
            observer.observe(file.path());
            transferred = true;
            return result;
        } finally {
            if (!transferred && result != null) release.accept(result);
        }
    }

    public void publish(RemoteCacheBudget budget, Path target, ByteBuffer bytes,
                        AtomicObjectStore.CacheValidator validator) throws IOException {
        target = ownedPath(target);
        int size = bytes.remaining();
        try (var pin = budget.pinObject(root, target)) {
            publishAtomic(target, bytes, validator);
        }
        budget.published(size);
    }

    public void publishAtomic(Path target, ByteBuffer bytes,
                               AtomicObjectStore.CacheValidator validator) throws IOException {
        verifyOwnedDirectory(rootIdentity);
        target = ownedPath(target);
        if (target.equals(root)) throw new IllegalArgumentException("Expected an object path");
        var directory = prepareOwnedDirectory(target.getParent());
        var fileName = target.getFileName();
        var physicalTarget = directory.path().resolve(fileName);
        rejectEscapingExistingTarget(physicalTarget);
        var temporary = directory.path().resolve(fileName + ".tmp-" + UUID.randomUUID());
        try {
            try (var channel = FileChannel.open(temporary, StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                var source = bytes.duplicate();
                while (source.hasRemaining()) {
                    channel.write(source);
                }
                channel.force(true);
            }
            var staged = inspectOwnedFile(temporary);
            if (!validator.validate(temporary)) {
                throw new AtomicObjectStore.InvalidObjectException(
                        "Remote cache writer produced an invalid object: " + target);
            }
            verifyOwnedDirectory(directory);
            rejectEscapingExistingTarget(physicalTarget);
            verifyOwnedFile(staged);
            atomicMove.move(temporary, physicalTarget);
        } finally {
            verifyOwnedDirectory(directory);
            Files.deleteIfExists(temporary);
        }
    }

    public Path ownedPath(Path candidate) {
        var normalized = candidate.toAbsolutePath().normalize();
        if (!normalized.startsWith(root)) {
            throw new IllegalArgumentException("Remote cache path escapes its owner root");
        }
        return normalized;
    }

    private OwnedDirectory prepareOwnedDirectory(Path candidate) throws IOException {
        var lexical = ownedPath(candidate);
        var current = inspectOwnedDirectory(root);
        for (var segment : root.relativize(lexical)) {
            var child = current.path().resolve(segment.toString());
            try {
                Files.createDirectory(child);
            } catch (FileAlreadyExistsException ignored) {
                // Existing components are accepted only after resolving their physical identity.
            } catch (SecurityException access) {
                throw new IOException(
                        "Failed to create a remote cache directory", access);
            }
            current = inspectOwnedDirectory(child);
        }
        return current;
    }

    private OwnedDirectory inspectOwnedDirectory(Path candidate) throws IOException {
        final Path physical;
        final BasicFileAttributes attributes;
        try {
            physical = candidate.toRealPath();
            attributes = Files.readAttributes(physical, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
        } catch (IOException | SecurityException access) {
            throw new IOException(
                    "Failed to resolve a remote cache directory", access);
        }
        if (!physical.startsWith(root) || !attributes.isDirectory()) {
            throw new IOException(
                    "Remote cache directory escapes its physical owner root");
        }
        return new OwnedDirectory(physical, attributes.fileKey());
    }

    private void verifyOwnedDirectory(OwnedDirectory expected) throws IOException {
        var current = inspectOwnedDirectory(expected.path());
        if (!sameIdentity(expected.path(), expected.fileKey(),
                current.path(), current.fileKey())) {
            throw new IOException(
                    "Remote cache directory changed during an active operation");
        }
    }

    private OwnedFile inspectOwnedFile(Path candidate) throws IOException {
        var lexical = ownedPath(candidate);
        final Path physical;
        final BasicFileAttributes attributes;
        try {
            physical = lexical.toRealPath();
            attributes = Files.readAttributes(physical, BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException missing) {
            throw missing;
        } catch (IOException | SecurityException access) {
            throw new IOException("Failed to resolve cached remote data", access);
        }
        if (!physical.startsWith(root) || !attributes.isRegularFile()) {
            throw new IOException(
                    "Cached remote data escapes its physical owner root");
        }
        return new OwnedFile(physical, attributes.fileKey());
    }

    private void verifyOwnedFile(OwnedFile expected) throws IOException {
        var current = inspectOwnedFile(expected.path());
        if (!sameIdentity(expected.path(), expected.fileKey(),
                current.path(), current.fileKey())) {
            throw new IOException(
                    "Cached remote data changed while it was being opened");
        }
    }

    private void rejectEscapingExistingTarget(Path target) throws IOException {
        try {
            inspectOwnedFile(target);
        } catch (NoSuchFileException missing) {
            return;
        }
    }

    private record OwnedDirectory(Path path, Object fileKey) {
    }

    private record OwnedFile(Path path, Object fileKey) {
    }

    private static boolean sameIdentity(Path expectedPath, Object expectedKey,
                                        Path currentPath, Object currentKey)
            throws IOException {
        if (expectedKey != null && currentKey != null) {
            return expectedKey.equals(currentKey);
        }
        return Files.isSameFile(expectedPath, currentPath);
    }

}
