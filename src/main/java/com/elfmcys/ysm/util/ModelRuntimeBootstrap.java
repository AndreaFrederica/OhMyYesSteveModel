package com.elfmcys.ysm.util;

import cc.sirrus.ysmlib.YsmRuntime;
import net.minecraft.util.text.ITextComponent;
import net.minecraft.util.text.TextComponentTranslation;

/** Retains the host availability API without loading the original platform-specific DLL. */
public final class ModelRuntimeBootstrap {
    private static volatile boolean available;
    private static volatile String failure = "OhMyYSMLib V2 has not been initialized";

    private ModelRuntimeBootstrap() {}

    public static synchronized void load() {
        if (available) return;
        try {
            YsmRuntime.models();
            YsmRuntime.legacy();
            YsmRuntime.archives();
            YsmRuntime.audio();
            YsmRuntime.images();
            YsmRuntime.hashes();
            YsmRuntime.compression();
            YsmRuntime.bake();
            try (var state = YsmRuntime.render().createState()) {
                state.invalidate();
            }
            available = true;
        } catch (RuntimeException | LinkageError error) {
            // A partially initialized V2 runtime must not leave providers or
            // native-side state alive after Forge marks the mod unavailable.
            try {
                close();
            } catch (RuntimeException closeFailure) {
                error.addSuppressed(closeFailure);
            }
            failure = "OhMyYSMLib V2 initialization failed: " + error;
            throw new IllegalStateException(failure, error);
        }
    }

    public static boolean isAvailable() { return available; }

    /** Close the process-wide V2 services and invalidate the host availability
     * flag.  Forge may call this during a terminal failure as well as normal
     * JVM shutdown, so the operation is intentionally idempotent. */
    public static synchronized void close() {
        available = false;
        YsmRuntime.close();
    }

    public static boolean isMobilePlatform() { return System.getenv("MOD_ANDROID_RUNTIME") != null; }
    public static String getUnsupportedMsgStr() { return available ? null : failure; }
    public static ITextComponent getUnsupportedMsg() {
        return available ? null : new TextComponentTranslation("error.yes_steve_model.unsatisfied_runtime_env", failure);
    }
}
