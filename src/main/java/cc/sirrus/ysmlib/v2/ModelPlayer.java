package cc.sirrus.ysmlib.v2;

import dev.spm.core.api.BoneMatrices;
import dev.spm.core.api.CancellationToken;
import dev.spm.core.api.ImportResult;
import dev.spm.core.api.ModelAsset;
import dev.spm.core.api.ResourceBudget;
import dev.spm.core.api.ModelDocument.Locator;
import dev.spm.core.api.skeleton.BoneAliasTable;
import dev.spm.core.api.skeleton.BoneSemantic;
import dev.spm.core.api.skeleton.SkeletonBinding;
import dev.spm.core.format.figura.FiguraAvatarRuntime;
import dev.spm.core.lua.LuaBudget;
import dev.spm.core.render.cpu.BoneEvaluator;
import dev.spm.core.scene.MolangBindings;
import dev.spm.core.scene.MolangException;
import dev.spm.core.scene.PoseAnimationLibrary;
import dev.spm.core.scene.CodedAnimationCollection;
import dev.spm.core.scene.CodedControllerCommand;
import dev.spm.core.scene.CodedControllerDefinition;
import dev.spm.core.scene.CodedLoopMode;
import dev.spm.core.scene.CodedPlayDecision;
import dev.spm.core.scene.PoseControllerDefinition;
import dev.spm.core.scene.SceneInputs;
import dev.spm.core.scene.ScriptBudget;
import java.io.IOException;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Entity-local SPM playback. The host owns static GPU buffers and supplies a monotonic active clock. */
public final class ModelPlayer implements AutoCloseable {
    /** Rigid: one joint per vertex and null weights/inverseBind. BDEF: four padded joint/weight
     * slots per vertex and column-major, skeleton-indexed inverse bind transforms. */
    @FunctionalInterface public interface MeshSink {
        void upload(int material, List<String> keys, ModelLibrary.PreviewResources resources,
                    float[] positions, float[] normals, float[] uv, int[] bones, int[] colorsRgba,
                    int[] glow, int[] indices, float[] weights, float[] inverseBind) throws IOException;
    }

    @FunctionalInterface public interface PaletteSink {
        /** Column-major 4x4 position and 3x3 inverse transpose matrices, numeric 0xAABBGGRR colors. */
        void upload(float[] transforms, float[] normals, boolean[] visible, int[] colorsRgba, int[] glow);
    }

    private static final System.Logger LOG = System.getLogger(ModelPlayer.class.getName());
    private static final long TICK_NANOS = 50_000_000L;
    private final ModelAsset.Lease lease;
    private final String variantKey;
    private final CancellationToken token;
    private final ResourceBudget budget;
    private final Runnable releaseOwner;
    private final ResourceBudget.Reservation retained;
    private final List<String> clips;
    private final HumanoidMotion humanoid;
    private final Locator leftHand, rightHand;
    private static final String MOTION = "omysm.motion", ACTION = "omysm.action";
    private CodedAnimationCollection player;
    private FiguraAvatarRuntime figura;
    private long figuraLastTick = -1;
    private CodedControllerCommand action = CodedControllerCommand.stop();
    private long lastStep = -1;
    private boolean finished;
    private dev.spm.core.api.BonePose sampledPose;
    private BoneMatrices palette;
    private long sampled = -1;
    private static final float[] ROOT = {1,0,0,0, 0,1,0,0, 0,0,1,0, 0,0,0,1};

    ModelPlayer(ModelAsset.Lease lease, String variantKey, ImportResult figuraImport,
                PoseAnimationLibrary library, Map<BoneSemantic, Locator> hands,
                List<CodedControllerDefinition> layers, HumanoidMotion humanoid, ResourceBudget budget,
                CancellationToken token, Runnable releaseOwner) {
        this.lease = lease;
        this.variantKey = Objects.requireNonNull(variantKey);
        this.humanoid = humanoid;
        this.budget = budget;
        this.token = token;
        this.releaseOwner = releaseOwner;
        var document = lease.document();
        retained = budget.reserve((long) document.skeleton().boneCount() * (BoneEvaluator.WORKING_BYTES_PER_BONE + 128L * layers.size()));
        try {
            leftHand = hands.get(BoneSemantic.LEFT_HAND_LOCATOR);
            rightHand = hands.get(BoneSemantic.RIGHT_HAND_LOCATOR);
            clips = library.names().stream().sorted().toList();
            player = new CodedAnimationCollection(library, document.bindPose(), layers, 8, document.identity().hashCode());
            if (figuraImport != null) {
                try {
                    var runtime = FiguraAvatarRuntime.create(
                            figuraImport, LuaBudget.avatarDefault(token), FiguraAvatarRuntime.HostSnapshot.idle("player"));
                    runtime.initialize();
                    this.figura = runtime;
                } catch (IOException | RuntimeException failure) {
                    LOG.log(System.Logger.Level.WARNING,
                            "Disabling Figura Lua runtime for " + document.identity() + ": " + failure.getMessage());
                }
            }
        } catch (RuntimeException | Error failure) {
            retained.close();
            throw failure;
        }
    }

    /** Shared, immutable core definitions; all transition state stays in the entity's collection. */
    static List<CodedControllerDefinition> layers(dev.spm.core.api.ModelDocument document,
                                                  PoseAnimationLibrary library, ScriptBudget budget) {
        var layers = new java.util.ArrayList<CodedControllerDefinition>();
        layers.add(CodedControllerDefinition.hostDriven(MOTION, 2.4));
        var metadata = document.metadata();
        if (metadata.get("animation_controllers") instanceof dev.spm.core.api.ModelDocument.JsonObject controllers) {
            if (controllers.size() > 1024) throw new IllegalArgumentException("Too many animation controllers");
            for (String name : controllers.keySet()) {
                budget.step();
                try {
                    var graph = PoseControllerDefinition.decode(metadata, name, library, budget);
                    String slot = "json." + name;
                    layers.add(CodedControllerDefinition.hostDriven(slot, 0, false, graph));
                } catch (MolangException | IllegalArgumentException error) {
                    if (error instanceof MolangException script && script.reason() == MolangException.Reason.STEPS) throw script;
                    System.getLogger(ModelPlayer.class.getName()).log(System.Logger.Level.WARNING,
                            "Unsupported animation controller " + name + ": " + error.getMessage());
                }
            }
        }
        layers.add(CodedControllerDefinition.hostDriven(ACTION, 2.4));
        return List.copyOf(layers);
    }

    static Map<BoneSemantic, Locator> handLocators(dev.spm.core.api.ModelDocument document) {
        var binding = SkeletonBinding.resolve(document.skeleton());
        var hands = new EnumMap<BoneSemantic, Locator>(BoneSemantic.class);
        var left = handLocator(document, binding, true);
        var right = handLocator(document, binding, false);
        if (left != null) hands.put(BoneSemantic.LEFT_HAND_LOCATOR, left);
        if (right != null) hands.put(BoneSemantic.RIGHT_HAND_LOCATOR, right);
        return Map.copyOf(hands);
    }

    private static Locator handLocator(dev.spm.core.api.ModelDocument document, SkeletonBinding binding, boolean left) {
        var socket = left ? BoneSemantic.LEFT_HAND_LOCATOR : BoneSemantic.RIGHT_HAND_LOCATOR;
        var item = left ? BoneSemantic.LEFT_ITEM : BoneSemantic.RIGHT_ITEM;
        var hand = left ? BoneSemantic.LEFT_HAND : BoneSemantic.RIGHT_HAND;
        // Prefer authored offsets and rotations. Do not move missing hands onto an upper arm.
        for (var semantic : List.of(socket, item, hand)) {
            for (var locator : document.locators()) {
                if (BoneAliasTable.semanticOf(locator.name()) != semantic) continue;
                // 1.3.24 BedrockJsonImporter stores radians, but evaluateLocators expects degrees.
                if (document.sourceFormat().equals("bedrock-json") || document.sourceFormat().startsWith("ysm-raw-")) {
                    // Locator arrays are owned by the shared immutable document.  Do not
                    // convert that array in place: a second entity opening the same
                    // document must not observe radians that were already converted by
                    // the first entity.
                    var degrees = locator.rotation().clone();
                    for (int i = 0; i < degrees.length; i++) degrees[i] = (float) Math.toDegrees(degrees[i]);
                    return new Locator(locator.name(), locator.boneIndex(), locator.offset(), degrees, locator.ignoreInheritedScale());
                }
                return locator;
            }
        }
        var skeleton = document.skeleton();
        for (var semantic : List.of(socket, item, hand)) {
            var name = binding.targetOf(semantic);
            if (name == null) continue;
            int bone = skeleton.names().indexOf(name);
            if (bone < 0) continue;
            var pivot = new float[]{skeleton.pivot(bone, 0), skeleton.pivot(bone, 1), skeleton.pivot(bone, 2)};
            return new Locator(name, bone, pivot, new float[3], false);
        }
        return null;
    }

    /** Column-major attachment in the same model space and frame as the last palette upload. */
    public synchronized java.util.Optional<float[]> handTransform(long frame, boolean left) {
        requireActive();
        var locator = left ? leftHand : rightHand;
        if (locator == null || palette == null || frame != sampled) return java.util.Optional.empty();
        var pose = BoneEvaluator.evaluateLocators(List.of(locator), palette).get(0);
        return pose.visible() ? java.util.Optional.of(pose.transform()) : java.util.Optional.empty();
    }

    public List<String> clips() { return clips; }
    public String locomotion(String state) { return humanoid.resolve(state); }
    public synchronized void play(String clip, double blendSeconds) {
        requireActive();
        if (clip == null || clip.isBlank()) {
            action = CodedControllerCommand.stop();
            finished = false;
        } else if (!clip.equals(action.animation())) {
            request(clip, blendSeconds, false);
        }
    }

    public synchronized void restart(String clip, double blendSeconds) {
        requireActive();
        request(clip, blendSeconds, true);
    }

    private void request(String clip, double blendSeconds, boolean restart) {
        if (!clips.contains(clip) || !Double.isFinite(blendSeconds) || blendSeconds < 0 || blendSeconds > 60)
            throw new IllegalArgumentException("Invalid animation request");
        action = new CodedControllerCommand(CodedPlayDecision.CONTINUE, clip, CodedLoopMode.CLIP_DEFAULT,
                blendSeconds * 20, 1, restart, false);
        finished = false;
    }

    public synchronized boolean finished(String clip) {
        requireActive();
        return finished && action.animation().equals(clip);
    }

    public void draw(long frame, long activeNanos, Map<String, Double> queries, PaletteSink sink) {
        draw(frame, activeNanos, queries, "", sink);
    }

    public synchronized void draw(long frame, long activeNanos, Map<String, Double> queries, String motion, PaletteSink sink) {
        requireActive();
        Objects.requireNonNull(sink);
        advance(frame, activeNanos, queries, motion);
        if (palette == null) palette = BoneEvaluator.evaluate(lease.document().skeleton(), sampledPose, ROOT, budget, token);
        sink.upload(palette.transforms(), palette.normals(), palette.visible(), palette.colorsRgba(), palette.glow());
    }

    /** Run the same controller clock when first person hides the body, without computing or uploading matrices. */
    public synchronized void advance(long frame, long activeNanos, Map<String, Double> queries, String motion) {
        requireActive();
        if (frame < 0 || frame < sampled || activeNanos < 0) throw new IllegalArgumentException("Invalid frame clock");
        if (frame != sampled) {
            var base = motion.isEmpty() || !clips.contains(motion) ? CodedControllerCommand.stop()
                    : CodedControllerCommand.play(motion, CodedLoopMode.CLIP_DEFAULT, 2.4);
            var inputs = new SceneInputs(queries, MolangBindings.empty(), false, SceneInputs.SyncMode.NONE,
                    Map.of(), Map.of(MOTION, base, ACTION, action));
            var pose = player.evaluate(frame, activeNanos, inputs, new ScriptBudget(1_000_000, 64, token));
            // The fixed-step runtime may return the prior pose on high refresh displays. Keep a
            // pending replay until the first actual pulse, not merely the next render callback.
            if (pose.step() != lastStep) {
                lastStep = pose.step();
                if (action.resetPlayback()) action = CodedControllerCommand.play(action.animation(), action.loopMode(), action.transitionTicks());
                var top = pose.controllers().get(pose.controllers().size() - 1);
                finished = !action.animation().isEmpty() && top.selectedClip().isEmpty();
            }
            sampledPose = motion.isEmpty() && action.animation().isEmpty()
                    ? humanoid.fallback(pose.pose(), queries, activeNanos) : pose.pose();
            if (figura != null && action.animation().isEmpty()) {
                var figuraPose = evaluateFigura(activeNanos, queries);
                if (figuraPose != null) sampledPose = figuraPose;
            }
            palette = null;
            sampled = frame;
        }
    }

    private dev.spm.core.api.BonePose evaluateFigura(long activeNanos, Map<String, Double> queries) {
        try {
            var snapshot = figuraSnapshot(activeNanos, queries);
            long tick = activeNanos / TICK_NANOS;
            if (figuraLastTick < 0) {
                figuraLastTick = tick;
                figura.tick(snapshot);
            } else if (tick > figuraLastTick) {
                long steps = Math.min(4L, tick - figuraLastTick);
                figuraLastTick = tick;
                for (long i = 0; i < steps; i++) figura.tick(snapshot);
            }
            float delta = (float) ((activeNanos % TICK_NANOS) / (double) TICK_NANOS);
            var frame = figura.render(delta, snapshot);
            var poses = frame.modelPoses();
            var matched = poses.get(variantKey);
            if (matched != null) return matched;
            return poses.size() == 1 ? poses.values().iterator().next() : null;
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING,
                    "Disabling Figura Lua runtime after script error: " + failure.getMessage());
            figura = null;
            return null;
        }
    }

    private static FiguraAvatarRuntime.HostSnapshot figuraSnapshot(long activeNanos, Map<String, Double> queries) {
        float yaw = (float) queryDouble(queries, "query.yaw", 0.0);
        float pitch = (float) queryDouble(queries, "query.pitch", 0.0);
        float bodyYaw = (float) queryDouble(queries, "query.body_y_rotation", yaw);
        return FiguraAvatarRuntime.HostSnapshot.builder()
                .rotation(yaw, pitch, bodyYaw)
                .health((float) queryDouble(queries, "query.health", 20.0),
                        (float) queryDouble(queries, "query.max_health", 20.0))
                .crouching(queryBool(queries, "query.is_sneaking"))
                .sprinting(queryBool(queries, "query.is_sprinting"))
                .swimming(queryBool(queries, "query.is_swimming"))
                .flying(queryBool(queries, "query.is_gliding"))
                .onGround(queryBool(queries, "query.is_on_ground", true))
                .swingingArm(queryBool(queries, "query.is_swinging"))
                .worldTime(activeNanos / (double) TICK_NANOS)
                .build();
    }

    private static double queryDouble(Map<String, Double> queries, String key, double fallback) {
        if (queries == null) return fallback;
        var value = queries.get(key);
        return value != null && Double.isFinite(value) ? value : fallback;
    }

    private static boolean queryBool(Map<String, Double> queries, String key) {
        return queryBool(queries, key, false);
    }

    private static boolean queryBool(Map<String, Double> queries, String key, boolean fallback) {
        if (queries == null) return fallback;
        var value = queries.get(key);
        return value == null ? fallback : value != 0.0;
    }

    private void requireActive() {
        if (player == null) throw new IllegalStateException("SPM player closed");
        token.check();
    }

    @Override public synchronized void close() {
        if (player == null) return;
        player = null;
        figura = null;
        sampledPose = null;
        palette = null;
        try { lease.close(); } finally {
            retained.close();
            releaseOwner.run();
        }
    }
}
