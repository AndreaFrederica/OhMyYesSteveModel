package cc.sirrus.ysmlib;

import cc.sirrus.ysmlib.scene.*;
import cc.sirrus.ysmlib.scene.bvh.*;
import java.util.*;

/** Sample in the authored Euler channel order. Ambiguous names never choose a bone by file order. */
final class BvhMmdMotion {
    private record Binding(int joint, int bone, boolean rotation, boolean translation) {}
    private final List<Binding> bindings;
    private final BvhEvaluation evaluator;
    private final BvhDocument document;
    private final boolean nativeAxes;

    private static void alias(Map<String,Integer> names, String name, int index) {
        if (name != null && !name.isBlank())
            names.merge(name, index, (left, right) -> left.equals(right) ? left : -1);
    }

    private static List<Binding> bind(List<SceneSkeleton.Bone> bones, BvhDocument motion, boolean nativeAxes) {
        if (motion.frames() == 0) return List.of();
        var names = new HashMap<String,Integer>();
        for (var bone : bones) {
            alias(names, bone.name(), bone.index());
            alias(names, bone.alternate(), bone.index());
        }
        var claimed = new HashSet<Integer>();
        var duplicates = new HashSet<Integer>();
        var result = new ArrayList<Binding>();
        for (int i = 0; i < motion.joints().size(); i++) {
            var joint = motion.joints().get(i);
            int bone = names.getOrDefault(joint.name(), -1);
            if (joint.endSite() || bone < 0) continue;
            boolean rotation = false, translation = false;
            for (var channel : joint.channels()) {
                switch (channel) {
                    case Xrotation, Yrotation, Zrotation -> rotation = true;
                    case Xposition, Yposition, Zposition -> translation = nativeAxes;
                }
            }
            if (!rotation && !translation) continue;
            if (!claimed.add(bone)) duplicates.add(bone);
            result.add(new Binding(i, bone, rotation, translation));
        }
        result.removeIf(binding -> duplicates.contains(binding.bone()));
        return List.copyOf(result);
    }

    private static boolean nativeAxes(String path) {
        return path.toLowerCase(Locale.ROOT).endsWith(".mmd.bvh");
    }

    static boolean playable(List<SceneSkeleton.Bone> bones, BvhDocument motion, String path) {
        return !bind(bones, motion, nativeAxes(path)).isEmpty();
    }

    BvhMmdMotion(SceneProvider services, ScenePackageAssets assets, String id, BvhDocument motion) {
        var source = assets.source();
        String path = source.animations().stream().filter(s -> s.id().equals(id)).findFirst().orElseThrow().path();
        document = motion;
        nativeAxes = nativeAxes(path);
        bindings = bind(SceneSkeleton.of(assets), motion, nativeAxes);
        if (bindings.isEmpty()) throw new IllegalArgumentException("No unique BVH joint bindings for " + path);
        evaluator = services.evaluator(motion, nativeAxes
                ? new SceneAsset.Coordinates(false, source.settings().metersPerUnit(), "Y")
                : SceneAsset.Coordinates.GLTF);
    }

    AnimationFrame sample(double seconds) {
        var local = evaluator.evaluate(seconds, BvhEvaluation.Sampling.LINEAR_CHANNELS).localMatrices();
        var channels = new ArrayList<AnimationFrame.Channel>(bindings.size());
        for (var binding : bindings) {
            var matrix = local.get(binding.joint());
            if (binding.rotation()) {
                var q = SceneRig.rotation(matrix);
                // Conventional Y-up right-handed BVH to left-handed MMD by reflecting Z.
                float sign = nativeAxes ? 1 : -1;
                channels.add(new AnimationFrame.Channel(AnimationClip.Property.ROTATION, binding.bone(), "", "",
                        new FloatData(sign * q.x(), sign * q.y(), q.z(), q.w())));
            }
            if (binding.translation()) {
                var t = SceneRig.position(matrix).subtract(document.joints().get(binding.joint()).offset());
                channels.add(new AnimationFrame.Channel(AnimationClip.Property.TRANSLATION, binding.bone(), "", "",
                        new FloatData(t.x(), t.y(), t.z())));
            }
        }
        return new AnimationFrame(seconds, channels);
    }
}
