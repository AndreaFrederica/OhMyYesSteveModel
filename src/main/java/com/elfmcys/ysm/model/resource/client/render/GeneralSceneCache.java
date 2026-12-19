package com.elfmcys.ysm.model.resource.client.render;

import cc.sirrus.ysmlib.SceneDiskCache;
import com.elfmcys.ysm.AssetPaths;

public final class GeneralSceneCache {
    private GeneralSceneCache() {}
    private static final class Holder {
        static final SceneDiskCache CACHE = new SceneDiskCache(AssetPaths.gameCacheRoot().resolve("scene"),
                "omysm/1.12/v2/surface-3", 2048L << 20, 1024L << 20);
    }
    public static SceneDiskCache get() { return Holder.CACHE; }
}
