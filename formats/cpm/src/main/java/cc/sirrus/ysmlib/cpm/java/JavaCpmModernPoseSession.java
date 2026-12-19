package cc.sirrus.ysmlib.cpm.java;

import cc.sirrus.ysmlib.cpm.*;
import java.util.*;

/** Modern CustomPlayerModel runtime: host sync, animation.js and ScriptBone units. */
final class JavaCpmModernPoseSession implements CpmPoseSession {
    private final CpmJavascriptRuntime script;
    private final Map<String,CpmJavascriptRuntime.Bone> bones = new LinkedHashMap<>();
    private final Map<String,double[]> hostOffsets = new LinkedHashMap<>();
    private final Map<String,String> authored;
    private final Map<String,String> hosts;
    private final CpmPhysicsEngine physics = new CpmPhysicsEngine();
    private final CpmParticleEmitter particles;
    private List<CpmFeatures.Spawn> pending = List.of();
    private long lastTick = Long.MIN_VALUE;
    private boolean initialized;

    JavaCpmModernPoseSession(CpmDocument.Remake source) {
        particles = new CpmParticleEmitter(source);
        authored = CpmModernSceneConverter.authoredNames(source);
        // A child can refer to an authored bone in a different part.
        var byName = new LinkedHashMap<String,CpmGeometry.Bone>();
        for (var part : source.parts()) for (var model : part.geometry().models())
            for (var bone : model.bones()) byName.putIfAbsent(bone.name(), bone);
        for (var bone : byName.values()) {
            var local = restPosition(source, bone, byName);
            var rotation = bone.rotation();
            bones.put(bone.name(), new CpmJavascriptRuntime.Bone(local[0], local[1], local[2],
                    rotation.x(), rotation.y(), rotation.z()));
            String host = CpmModernSceneConverter.parent(bone, source.skeleton().type(), byName.keySet());
            if (host != null && !host.isEmpty() && !"none".equals(host) && !byName.containsKey(host)) {
                hostOffsets.put(bone.name(), hostPointBedrock(source, host));
            }
        }
        var bindings = new LinkedHashMap<String,String>();
        String type = source.skeleton().type();
        for (var name : CpmModernSceneConverter.hostBones(type)) {
            if (authored.containsKey(name)) continue;
            bindings.put(name, CpmModernSceneConverter.hostTarget(type, name));
            bones.put(name, new CpmJavascriptRuntime.Bone());
        }
        hosts = Map.copyOf(bindings);
        script = source.animationScript().map(text -> new CpmJavascriptRuntime(text, bones)).orElse(null);
    }

    @Override public Map<String,String> hostBones() { return hosts; }
    @Override public String renderBoneName(String name) {
        return authored.getOrDefault(name, hosts.getOrDefault(name, name));
    }

    @Override public void init(double age) { initialize(age, Map.of()); }
    private void initialize(double age, Map<String,Double> inputs) {
        if (initialized) return;
        if (script != null) script.init(age, inputs);
        initialized = true;
    }

    @Override public void setHostPose(Map<String,BonePose> host) {
        if (host == null) return;
        for (var binding : hosts.entrySet()) {
            var pose = host.get(binding.getKey());
            if (pose == null) pose = host.get(binding.getValue());
            if (pose == null) continue;
            var r = pose.rotation();
            bones.get(binding.getKey()).setHostPose(pose.position(), new double[]{Math.toDegrees(r[0]),
                    Math.toDegrees(r[1]), Math.toDegrees(r[2])}, pose.scale(), pose.visible(),
                    pose.color(), pose.alpha(), pose.emissive());
        }
    }

    @Override public Map<String,BonePose> tick(double age, Map<String,Double> inputs) {
        initialize(age, inputs == null ? Map.of() : inputs);
        boolean advance = (long)Math.floor(age) != lastTick;
        if (advance) lastTick = (long)Math.floor(age);
        if (script != null) {
            script.update(age, inputs == null ? Map.of() : inputs);
            if (advance) script.tick(age, inputs == null ? Map.of() : inputs);
        }
        var out = new LinkedHashMap<String,BonePose>();
        double seconds = age / 20d;
        // The script holds these same bone objects. Its virtual equipment slots are not geometry.
        bones.forEach((name, bone) -> {
            var current = bone.physicsEnabled()
                    ? physics.apply(name, bone.rotation(), bone.physics(), seconds)
                    : bone.rotation();
            // ScriptBone exposes the complete authored/script rotation and
            // pixel position.  The YSM render adapter consumes this complete
            // channel once; keeping a delta here would require a second,
            // format-specific rest rotation in the baked GeoBone.
            // ScriptBone exposes Bedrock [rx, ry, rz] in degrees directly.
            var rotation = new double[]{current[0], current[1], current[2]};
            var position = bone.position();
            var offset = hostOffsets.get(name);
            if (offset != null) {
                position = new double[]{position[0] + offset[0], position[1] + offset[1], position[2] + offset[2]};
            }
            out.put(name, new BonePose(position, rotation, bone.scale(), bone.visible(),
                    bone.color(), bone.alpha(), bone.emissive()));
        });
        if (advance) pending = particles.tick(age, inputs == null ? Map.of() : inputs);
        return Map.copyOf(out);
    }
    @Override public List<CpmFeatures.Spawn> drainParticles(){var out=pending;pending=List.of();return out;}
    @Override public void close(){if(script!=null)script.close();}
    private static double[] restPosition(CpmDocument.Remake model, CpmGeometry.Bone bone, Map<String,CpmGeometry.Bone> by) {
        String host = CpmModernSceneConverter.parent(bone, model.skeleton().type(), by.keySet());
        if (host != null && by.containsKey(host)) {
            var p = by.get(host).pivot();
            return new double[]{bone.pivot().x()-p.x(), bone.pivot().y()-p.y(), bone.pivot().z()-p.z()};
        }
        if(host!=null&&!host.isEmpty()&&!"none".equals(host)) {
            var hp=hostPointBedrock(model,host);
            return new double[]{bone.pivot().x()-hp[0], bone.pivot().y()-hp[1], bone.pivot().z()-hp[2]};
        }
        return new double[]{bone.pivot().x(),bone.pivot().y(),bone.pivot().z()};
    }
    private static double[] hostPointBedrock(CpmDocument.Remake model, String host) {
        var p=model.skeleton().parameters();
        double armX=p.getOrDefault("arm_interval",10d)/2d;
        double legX=p.getOrDefault("leg_interval",3.8d)/2d;
        return switch(host) {
            case "left_arm" -> new double[]{armX,p.getOrDefault("arm_pivot_height",22d),p.getOrDefault("arm_offset",0d)};
            case "right_arm" -> new double[]{-armX,p.getOrDefault("arm_pivot_height",22d),p.getOrDefault("arm_offset",0d)};
            case "left_leg" -> new double[]{legX,p.getOrDefault("leg_length",12d),p.getOrDefault("leg_offset",0d)};
            case "right_leg" -> new double[]{-legX,p.getOrDefault("leg_length",12d),p.getOrDefault("leg_offset",0d)};
            case "left_front_leg" -> new double[]{legX,p.getOrDefault("leg_length",6d),p.getOrDefault("leg_offset",1d)+p.getOrDefault("body_length",12d)};
            case "right_front_leg" -> new double[]{-legX,p.getOrDefault("leg_length",6d),p.getOrDefault("leg_offset",1d)+p.getOrDefault("body_length",12d)};
            case "left_back_leg" -> new double[]{legX,p.getOrDefault("leg_length",6d),p.getOrDefault("leg_offset",1d)};
            case "right_back_leg" -> new double[]{-legX,p.getOrDefault("leg_length",6d),p.getOrDefault("leg_offset",1d)};
            case "head" -> new double[]{0,p.getOrDefault("head_pivot_height",24d),p.getOrDefault("head_offset",0d)};
            case "body" -> new double[]{0,p.getOrDefault("body_pivot_height",24d),p.getOrDefault("body_offset",0d)};
            default -> new double[]{0,0,0};
        };
    }
}
