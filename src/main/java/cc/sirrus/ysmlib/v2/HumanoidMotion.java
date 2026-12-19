package cc.sirrus.ysmlib.v2;

import dev.spm.core.api.BonePose;
import dev.spm.core.api.ModelDocument;
import dev.spm.core.api.skeleton.BoneSemantic;
import dev.spm.core.api.skeleton.SkeletonBinding;
import dev.spm.core.scene.PoseAnimationLibrary;
import dev.spm.core.scene.procedural.ProceduralHumanoidPoseSolver;
import dev.spm.core.scene.procedural.ProceduralPoseInput;
import dev.spm.core.scene.procedural.ProceduralPoseOutput;
import dev.spm.core.scene.procedural.HandSide;
import dev.spm.core.scene.procedural.HandState;
import dev.spm.core.scene.procedural.HeldItemKind;
import dev.spm.core.scene.procedural.SpearState;
import java.util.*;

/** Shared author clip resolution and semantic binding for one immutable model variant. */
final class HumanoidMotion {
    private final Map<String,String> aliases = new HashMap<>();
    private final PoseAnimationLibrary library;
    private final SkeletonBinding binding;
    private final Map<BoneSemantic,Integer> targets = new EnumMap<>(BoneSemantic.class);

    HumanoidMotion(ModelDocument document, PoseAnimationLibrary library, boolean controllers) {
        this.library = library;
        for (var name : library.names()) {
            String lower = name.toLowerCase(Locale.ROOT);
            alias(lower, name);
            int separator = Math.max(lower.lastIndexOf('.'), Math.max(lower.lastIndexOf('/'), lower.lastIndexOf(':')));
            if (separator >= 0) alias(lower.substring(separator + 1), name);
        }
        binding = SkeletonBinding.resolve(document.skeleton());
        if (controllers) return;
        var names = document.skeleton().names();
        for (var semantic : ProceduralPoseOutput.POSE_SEMANTICS) {
            String target = binding.targetOf(semantic);
            if (target == null) continue;
            int index = names.indexOf(target);
            if (index >= 0 && !targets.containsValue(index)) targets.put(semantic, index);
        }
    }

    private void alias(String key, String name) {
        aliases.merge(key, name, (a, b) -> a.equals(b) ? a : "");
    }

    String resolve(String state) {
        if (library.hasClip(state)) return state;
        String name = aliases.getOrDefault(state, "");
        if (!name.isEmpty()) return name;
        String alternate = switch (state) {
            case "run" -> "sprint";
            case "elytra_fly" -> "glide";
            case "sneaking" -> "crouch";
            case "ladder_up", "ladder_down" -> "climb";
            case "attacked" -> "hurt";
            default -> "";
        };
        return alternate.isEmpty() ? "" : aliases.getOrDefault(alternate, "");
    }

    private static float query(Map<String,Double> queries, String key) {
        float value = queries.getOrDefault(key, 0d).floatValue();
        return Float.isFinite(value) ? value : 0;
    }

    private static int ordinal(Map<String,Double> queries, String key, int fallback) {
        int value = Math.round(query(queries, key));
        return value >= 0 && value < HeldItemKind.values().length ? value : fallback;
    }

    private static HeldItemKind item(Map<String,Double> queries, String key) {
        return HeldItemKind.values()[ordinal(queries, key, HeldItemKind.NONE.ordinal())];
    }

    private static HandSide side(Map<String,Double> queries, String key) {
        float value = query(queries, key);
        return value < -.5f ? HandSide.LEFT : value > .5f ? HandSide.RIGHT : HandSide.NONE;
    }

    BonePose fallback(BonePose base, Map<String,Double> queries, long time) {
        if (targets.isEmpty() || query(queries,"is_in_ui") != 0 || query(queries,"is_alive") == 0
                || query(queries,"is_sleeping") != 0) return base;
        boolean inWater = query(queries,"is_in_water") != 0;
        boolean grounded = query(queries,"is_on_ground") != 0;
        HeldItemKind main = item(queries, HumanoidPoseQueries.MAIN_ITEM);
        HeldItemKind left = item(queries, HumanoidPoseQueries.LEFT_ITEM);
        HeldItemKind right = item(queries, HumanoidPoseQueries.RIGHT_ITEM);
        var input = ProceduralPoseInput.builder()
                .head(query(queries,"head_x_rotation"), query(queries,"head_y_rotation"))
                .swing(query(queries,"limb_swing"), query(queries,"limb_swing_amount"), time / 50_000_000f)
                .swimming(inWater && !grounded && query(queries,"is_moving") != 0)
                .inWater(inWater).onGround(grounded).sitting(query(queries,"is_riding") != 0)
                .crouching(query(queries,"is_sneaking") != 0).sprinting(query(queries,"is_sprinting") != 0)
                .creativeFlying(query(queries,"is_flying") != 0).fallFlying(query(queries,"is_gliding") != 0)
                .mainHand(main)
                .leftHand(HandState.of(left, query(queries, HumanoidPoseQueries.LEFT_CHARGED) != 0))
                .rightHand(HandState.of(right, query(queries, HumanoidPoseQueries.RIGHT_CHARGED) != 0))
                .useHand(side(queries, HumanoidPoseQueries.USE_HAND))
                .swingHand(side(queries, HumanoidPoseQueries.SWING_HAND))
                .usingItem(query(queries, HumanoidPoseQueries.USING_ITEM) != 0)
                .useTicks(query(queries, HumanoidPoseQueries.USE_TICKS))
                .swingProgress(query(queries, HumanoidPoseQueries.SWING_PROGRESS))
                .swingTicks(query(queries, HumanoidPoseQueries.SWING_TICKS))
                .spearState(SpearState.NONE)
                .build();
        var solved = ProceduralHumanoidPoseSolver.solve(input, binding);
        var rotations = base.rotations();
        targets.forEach((semantic, index) -> {
            var delta = solved.eulerFor(semantic);
            for (int i = 0; i < 3; i++) rotations[index * 3 + i] += delta[i];
        });
        return new BonePose(rotations, base.translations(), base.scales(), base.ownHidden(),
                base.childrenHidden(), base.glow(), base.colorsRgba());
    }
}
