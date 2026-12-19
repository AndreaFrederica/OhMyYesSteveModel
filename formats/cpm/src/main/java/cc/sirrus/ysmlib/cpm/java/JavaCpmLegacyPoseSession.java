package cc.sirrus.ysmlib.cpm.java;

import cc.sirrus.ysmlib.cpm.*;
import java.util.*;

/** Legacy CustomModel runtime: expression position, ModelRenderer rotation and tickVars. */
final class JavaCpmLegacyPoseSession implements CpmPoseSession {
    private static final Map<String,String> HOSTS = CpmLegacySceneConverter.HOSTS.stream()
            .collect(java.util.stream.Collectors.toUnmodifiableMap(name -> name, name -> name));
    @Override public Map<String,String> hostBones() { return HOSTS; }
    private final CpmDocument.Legacy source;
    private final CpmLegacySession legacy;
    private final CpmPhysicsEngine physics = new CpmPhysicsEngine();
    private final CpmParticleEmitter particles;
    private List<CpmFeatures.Spawn> pending = List.of();
    private long lastTick = Long.MIN_VALUE;
    JavaCpmLegacyPoseSession(CpmDocument.Legacy source) { this.source = Objects.requireNonNull(source); legacy = new CpmLegacySession(source); particles = new CpmParticleEmitter(source); }
    @Override public void init(double age) { }
    @Override public Map<String, BonePose> tick(double age, Map<String, Double> inputs) {
        long tick = (long) Math.floor(age);
        boolean advance = tick != lastTick;
        var values = legacy.sample(inputs, advance);
        var poses = CpmLegacyPoseEvaluator.evaluate(source, values, physics, age / 20d);
        if (advance) {
            lastTick = tick;
            pending = particles.tick(age, values);
        }
        return poses;
    }
    @Override public List<CpmFeatures.Spawn> drainParticles() { var out = pending; pending = List.of(); return out; }
}
