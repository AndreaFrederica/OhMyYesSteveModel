package cc.sirrus.ysmlib.v2;

import cc.sirrus.ysmlib.SceneDiskCache;
import cc.sirrus.ysmlib.SceneProfiles;
import cc.sirrus.ysmlib.YsmRuntime;
import cc.sirrus.ysmlib.scene.*;
import cc.sirrus.ysmlib.scene.fbx.FbxSurfaceAdapter;
import cc.sirrus.ysmlib.scene.io.ReadLimits;
import cc.sirrus.ysmlib.scene.mmd.MmdMaterials;
import java.io.IOException;
import java.util.ArrayList;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Worker scope for native scenes. Both catalogue encoding and client preparation can hold
 * the entire expanded package, so they share one memory gate. Never enter it on the GL thread. */
public final class ScenePreparation {
    private ScenePreparation() {}
    private static final Semaphore SLOT = new Semaphore(1, true);

    @FunctionalInterface public interface Catalogue<T> {
        T write(ScenePackageAssets assets) throws IOException;
    }
    @FunctionalInterface public interface Renderer<T> {
        T prepare(ScenePackageAssets assets, SceneDiskCache.Rest rest, GeometryFrame geometry,
                  SceneModelProfile profile, SceneAsset surface, MmdMaterials mmd,
                  ScenePackageImages images, SceneDiskCache.Session cache) throws IOException;
    }

    public static <T> T catalogue(SceneDiskCache.Build<ScenePackage> read, ReadLimits limits, Catalogue<T> writer) throws IOException {
        return exclusive(() -> false, () -> writer.write(load(read.run(), limits, null)));
    }

    public static <T> T prepare(SceneDiskCache.Build<ScenePackage> read, ReadLimits limits, BooleanSupplier cancelled,
                                SceneDiskCache cache, Consumer<SceneDiskCache.Event> progress,
                                Renderer<T> renderer) throws IOException {
        return exclusive(cancelled, () -> {
            var source = read.run();
            active(cancelled);
            var services = YsmRuntime.scenes();
            var session = cache == null ? null : cache.session(services, limits, progress, cancelled);
            var assets = load(source, limits, session);
            active(cancelled);
            SceneAsset surface = null;
            MmdMaterials mmd = null;
            if (assets.model() instanceof ScenePackageAssets.Gltf gltf) surface = gltf.value().scene();
            else if (assets.model() instanceof ScenePackageAssets.Fbx fbx) {
                SceneDiskCache.Build<SceneAsset> build = () -> FbxSurfaceAdapter.scene(fbx.value(), fbx.assets());
                surface = session == null ? build.run() : session.scene(assets, "fbx-surface-2", build);
            } else if (assets.model() instanceof ScenePackageAssets.Pmx pmx) mmd = services.materials(pmx.value());
            else if (assets.model() instanceof ScenePackageAssets.Pmd pmd) mmd = services.materials(pmd.value());
            else if (assets.model() instanceof ScenePackageAssets.Pmm pmm) {
                for (var model : pmm.value().models()) {
                    var child = pmm.models().get(model.index());
                    if (child instanceof ScenePackageAssets.Pmx pmx) { mmd = services.materials(pmx.value()); break; }
                    if (child instanceof ScenePackageAssets.Pmd pmd) { mmd = services.materials(pmd.value()); break; }
                }
                if (mmd == null) throw new IOException("PMM project has no playable MMD material domain");
            }
            active(cancelled);
            var rest = session == null ? SceneDiskCache.Rest.evaluate(services, assets, limits) : session.rest(assets);
            if (assets.model() instanceof ScenePackageAssets.Vrm && rest.vrmMaterials() == null)
                throw new IOException("VRM playback did not publish materials");
            active(cancelled);
            var draws = new ArrayList<>(rest.thirdPerson().draws());
            draws.addAll(rest.firstPerson().draws());
            var geometry = new GeometryFrame(0, rest.thirdPerson().coordinates(), draws);
            var profile = profile(assets, geometry, cancelled);
            SceneSkeleton.validate(SceneSkeleton.of(assets), profile.bones());
            profile.validateAnimations(source, rest.animations());
            active(cancelled);
            var images = session == null ? services.images(assets, limits) : session.images(assets);
            active(cancelled);
            return renderer.prepare(assets, rest, geometry, profile, surface, mmd, images, session);
        });
    }

    private static ScenePackageAssets load(ScenePackage source, ReadLimits limits, SceneDiskCache.Session session)
            throws IOException {
        var assets = session == null ? YsmRuntime.scenes().loadPackage(source, limits) : session.loadPackage(source);
        var model = assets.model();
        boolean valid = switch (source.model().format()) {
            case PMX -> model instanceof ScenePackageAssets.Pmx;
            case PMD -> model instanceof ScenePackageAssets.Pmd;
            case FBX -> model instanceof ScenePackageAssets.Fbx;
            case GLTF -> model instanceof ScenePackageAssets.Gltf;
            case VRM -> model instanceof ScenePackageAssets.Vrm;
            case PMM -> model instanceof ScenePackageAssets.Pmm;
            default -> false;
        };
        if (!valid) throw new IOException("Scene package format mismatch: " + source.model().format());
        return assets;
    }

    private static SceneModelProfile profile(ScenePackageAssets assets, GeometryFrame geometry, BooleanSupplier cancelled) {
        var saved = assets.source().files().get(SceneModelProfile.PACKAGE_PATH);
        if (saved != null) return YsmRuntime.scenes().readModelProfile(saved);
        double low = Double.POSITIVE_INFINITY, high = Double.NEGATIVE_INFINITY;
        for (var draw : geometry.draws()) for (var primitive : draw.geometry().primitives()) {
            var position = primitive.attributes().get("POSITION");
            if (position == null) continue;
            var values = position.values();
            var indices = primitive.indices();
            for (int i = 0; i < indices.size(); i++) {
                if ((i & 4095) == 0) active(cancelled);
                int offset = indices.get(i) * position.components();
                var point = draw.world().transformPoint(new Vec3(values.get(offset), values.get(offset+1), values.get(offset+2)));
                double y = switch (geometry.coordinates().upAxis()) {
                    case "X" -> point.x(); case "Z" -> point.z(); default -> point.y();
                };
                low = Math.min(low, y);
                high = Math.max(high, y);
            }
        }
        return SceneProfiles.defaults(assets, Double.isFinite(high-low) && high > low ? high-low : 1,
                Double.isFinite(low) ? low : 0);
    }

    static <T> T exclusive(BooleanSupplier cancelled, SceneDiskCache.Build<T> task) throws IOException {
        active(cancelled);
        try {
            while (!SLOT.tryAcquire(50, TimeUnit.MILLISECONDS)) active(cancelled);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted waiting for scene memory", interrupted);
        }
        try {
            active(cancelled);
            return task.run();
        } finally {
            SLOT.release();
        }
    }

    private static void active(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) throw new CancellationException("Scene preparation cancelled");
    }
}
