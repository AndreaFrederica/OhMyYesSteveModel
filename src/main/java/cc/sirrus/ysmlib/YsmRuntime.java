package cc.sirrus.ysmlib;

import cc.sirrus.ysmlib.archive.ArchiveService;
import cc.sirrus.ysmlib.archive.java.JavaArchiveProvider;
import cc.sirrus.ysmlib.audio.AudioProvider;
import cc.sirrus.ysmlib.audio.java.JavaAudioProvider;
import cc.sirrus.ysmlib.codec.*;
import cc.sirrus.ysmlib.codec.java.*;
import cc.sirrus.ysmlib.image.ImageProvider;
import cc.sirrus.ysmlib.image.java.JavaImageProvider;
import cc.sirrus.ysmlib.v2.ModelLibrary;
import cc.sirrus.ysmlib.render.BakeProvider;
import cc.sirrus.ysmlib.render.java.JavaBakeProvider;
import cc.sirrus.ysmlib.render.RenderProvider;
import cc.sirrus.ysmlib.render.java.JavaRenderProvider;
import java.util.List;

/** Host-facing services; expensive decoders initialize only when requested. */
public final class YsmRuntime {
    private YsmRuntime() {}
    private static volatile boolean closed;
    private static final class Scenes {
        static final SceneServices INSTANCE = new SceneServices();
        private static volatile cc.sirrus.ysmlib.scene.DeformationProvider deformation;
        static synchronized cc.sirrus.ysmlib.scene.DeformationProvider deformation() {
            if (closed) throw new IllegalStateException("OhMyYSMLib runtime is closed");
            if (deformation == null) deformation = DeformationServices.configured().provider;
            return deformation;
        }
        static synchronized void closeDeformation() {
            var value = deformation;
            deformation = null;
            if (value != null) value.close();
        }
    }
    private static final class Physics {
        private static volatile cc.sirrus.ysmlib.scene.physics.PhysicsProvider provider;
        static synchronized cc.sirrus.ysmlib.scene.physics.PhysicsProvider get() {
            if (closed) throw new IllegalStateException("OhMyYSMLib runtime is closed");
            if (provider == null) {
                var path = NativeLibraries.find("physics");
                if (path == null) throw new IllegalStateException("Missing OhMyYSMLib Bullet accelerator: ysmlib_physics");
                provider = new cc.sirrus.ysmlib.scene.physics.natives.NativePhysicsProvider(path);
            }
            return provider;
        }
    }
    public static cc.sirrus.ysmlib.scene.SceneProvider scenes() { requireOpen(); return Scenes.INSTANCE; }
    public static cc.sirrus.ysmlib.scene.DeformationProvider deformation() { requireOpen(); return Scenes.deformation(); }
    public static cc.sirrus.ysmlib.scene.physics.PhysicsProvider physics() { requireOpen(); return Physics.get(); }
    public static cc.sirrus.ysmlib.scene.physics.PhysicsProvider hostPhysics() { return physics(); }
    public static cc.sirrus.ysmlib.cpm.CpmProvider cpm() { requireOpen(); return legacyFormats().cpmProvider(); }
    private static final class Legacy {
        static final cc.sirrus.ysmlib.legacy.LegacyImportProvider INSTANCE =
                new cc.sirrus.ysmlib.legacy.java.SpmLegacyImportProvider(images());
    }
    public static cc.sirrus.ysmlib.legacy.LegacyImportProvider legacy() { requireOpen(); return Legacy.INSTANCE; }
    private static final class LegacyFormats { static final cc.sirrus.ysmlib.legacy.LegacyFormatRuntime INSTANCE = new cc.sirrus.ysmlib.legacy.LegacyFormatRuntime(); }
    public static cc.sirrus.ysmlib.legacy.LegacyFormatRuntime legacyFormats() { requireOpen(); return LegacyFormats.INSTANCE; }
    private static final RenderProvider RENDER = new JavaRenderProvider();
    public static RenderProvider render() { requireOpen(); return RENDER; }
    private static final BakeProvider BAKE = new JavaBakeProvider();
    public static BakeProvider bake() { requireOpen(); return BAKE; }
    private static final class Models { static final ModelLibrary INSTANCE = new ModelLibrary(); }
    private static final class Images { static final ImageProvider INSTANCE = new JavaImageProvider(); }
    private static final class Audio { static final AudioProvider INSTANCE = new JavaAudioProvider(); }
    private static final ArchiveService ARCHIVES = new ArchiveService(new JavaArchiveProvider(), List.of(), true);
    private static final HashProvider HASHES = new JavaHashProvider();
    private static final CompressionProvider COMPRESSION = new JavaCompressionProvider();
    public static ModelLibrary models() { requireOpen(); return Models.INSTANCE; }
    public static ArchiveService archives() { requireOpen(); return ARCHIVES; }
    public static HashProvider hashes() { requireOpen(); return HASHES; }
    public static CompressionProvider compression() { requireOpen(); return COMPRESSION; }
    public static ImageProvider images() { requireOpen(); return Images.INSTANCE; }
    public static AudioProvider audio() { requireOpen(); return Audio.INSTANCE; }

    /**
     * Host shutdown fence.  Native libraries themselves remain process-loaded
     * by the JVM, but all provider-owned native worlds and deformation sessions
     * are closed here.  Calling this method is idempotent; a later access is a
     * programming error rather than an implicit reinitialization.
     */
    public static synchronized void close() {
        if (closed) return;
        closed = true;
        try { Scenes.closeDeformation(); } finally {
            var provider = Physics.provider;
            if (provider != null) provider.close();
        }
    }

    private static void requireOpen() {
        if (closed) throw new IllegalStateException("OhMyYSMLib runtime is closed");
    }
}

