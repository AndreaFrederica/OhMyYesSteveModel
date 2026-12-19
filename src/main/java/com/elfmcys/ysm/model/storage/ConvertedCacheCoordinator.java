package com.elfmcys.ysm.model.storage;

import cc.sirrus.ysmlib.v2.storage.DerivedCacheConsumers;
import com.elfmcys.ysm.AssetPaths;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;

/** Supplies the host's converted-object layout to V2's cross-process admission gate. */
public final class ConvertedCacheCoordinator implements AutoCloseable {
    private final DerivedCacheConsumers consumers;

    public ConvertedCacheCoordinator(Path root) {
        consumers = new DerivedCacheConsumers(root, AssetPaths.convertedRoot(root),
                ConvertedObjectStore.CONTAINER_SUFFIX, ConvertedObjectStore.TEMPORARY_DIRECTORY);
    }

    public void register() throws IOException { consumers.register(); }
    public boolean registered() { return consumers.registered(); }
    public PruneResult pruneOnce(Set<Path> retained) {
        return PruneResult.valueOf(consumers.pruneOnce(retained).name());
    }
    @Override public void close() { consumers.close(); }

    public enum PruneResult {
        COMPLETED,
        SKIPPED_ACTIVE_CONSUMER,
        FAILED
    }
}
