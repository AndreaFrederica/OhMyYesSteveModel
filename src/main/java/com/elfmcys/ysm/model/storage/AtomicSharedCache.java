package com.elfmcys.ysm.model.storage;

import cc.sirrus.ysmlib.v2.storage.AtomicObjectStore;
import com.elfmcys.ysm.format.AssetLoadException;
import java.io.IOException;
import java.nio.file.Path;

/** Host error mapping; all writers, including exported files, share V2's commit primitives. */
public final class AtomicSharedCache {
    private final AtomicObjectStore store;

    public AtomicSharedCache(Path root) { store = new AtomicObjectStore(root); }
    AtomicSharedCache(Path root, AtomicObjectStore.AtomicMove move) { store = new AtomicObjectStore(root, move); }
    AtomicObjectStore objects() { return store; }
    static Path locksRoot(Path root) { return AtomicObjectStore.locksRoot(root); }
    Path checkedTarget(Path target) { return store.checkedTarget(target); }
    public static void moveCommitted(Path temporary, Path target) throws IOException {
        AtomicObjectStore.moveCommitted(temporary, target);
    }

    @FunctionalInterface public interface CacheValidator extends AtomicObjectStore.CacheValidator {}

    public void materialize(String namespace, String key, Path target, CacheValidator validator,
                            AtomicObjectStore.CacheWriter writer) throws IOException {
        try { store.materialize(namespace, key, target, validator, writer); }
        catch (AtomicObjectStore.InvalidObjectException invalid) {
            throw AssetLoadException.content(invalid.getMessage(), invalid);
        }
    }

    public void materializeReplacing(String namespace, String key, Path target, CacheValidator validator,
                                     AtomicObjectStore.CacheWriter writer) throws IOException {
        try { store.materializeReplacing(namespace, key, target, validator, writer); }
        catch (AtomicObjectStore.InvalidObjectException invalid) {
            throw AssetLoadException.content(invalid.getMessage(), invalid);
        }
    }

    public <T> T withKeyLock(String namespace, String key, AtomicObjectStore.LockedOperation<T> operation) throws IOException {
        return store.withKeyLock(namespace, key, operation);
    }
}
