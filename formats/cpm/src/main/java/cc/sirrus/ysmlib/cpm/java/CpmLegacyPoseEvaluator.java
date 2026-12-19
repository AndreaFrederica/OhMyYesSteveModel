package cc.sirrus.ysmlib.cpm.java;

import cc.sirrus.ysmlib.cpm.*;
import cc.sirrus.ysmlib.cpm.CpmPoseSession.BonePose;
import java.util.*;

/** Evaluates the legacy bone presentation fields into a YSM-compatible pose snapshot. */
public final class CpmLegacyPoseEvaluator {
    private CpmLegacyPoseEvaluator() {}
    static Map<String,BonePose> evaluate(CpmDocument.Legacy source, Map<String,Double> variables,
                                         CpmPhysicsEngine physics, double seconds) {
        var output=new LinkedHashMap<String,BonePose>();
        for (var host : CpmLegacySceneConverter.HOSTS) {
            var hostDefault = defaultHostPointByCanonical(host);
            output.put("__cpm_origin_" + host, new BonePose(
                    new double[]{-hostDefault[0], 24d - hostDefault[1], hostDefault[2]},
                    new double[]{0, 0, 0}, new double[]{1, 1, 1}, true,
                    new double[]{1, 1, 1}, 1, false));
        }
        for(var bone:source.bones()) {
            var o=bone.source();
            var position=vector(o.fields().get("position"),new double[]{0,0,0},variables);
            var rotation=vector(o.fields().get("rotation"),new double[]{0,0,0},variables);
            if (o.fields().get("physics") instanceof CpmValue.ArrayValue params && params.values().size() == 5)
                rotation = physics.apply(bone.id(), rotation, vector(params, new double[5], variables), seconds);
            var scale=vector(o.fields().get("scale"),new double[]{1,1,1},variables);
            var color=vector(o.fields().get("color"),new double[]{1,1,1},variables);
            boolean visible=bool(o.fields().get("visible"),true,variables);
            boolean emissive=bool(o.fields().get("emissive"),false,variables);
            double alpha=number(o.fields().get("alpha"),1,variables);
            output.put(bone.id(),new BonePose(position,rotation,scale,visible,color,alpha,emissive));
        }
        // CustomModel's skeleton section drives the vanilla ModelRenderer
        // rotation points every frame.  Expose the same local deltas for the
        // canonical host bones so sneak/carry animations move imported CPM
        // roots together with the player rig.
        var skeleton = source.source().fields().get("skeleton");
        if (skeleton instanceof CpmValue.ObjectValue object) {
            /* CustomModel's *_all aliases contain independent vanilla
             * ModelRenderers. They must not be applied to every node in the
             * synthetic YSM grouping chain or one point override is added
             * several times through the hierarchy. */
            var groups = Map.of(
                    "head_all", List.of("Head", "HeadOverlay"),
                    "body_all", List.of("UpperBody", "BodyOverlay"),
                    "right_arm_all", List.of("RightArm", "RightArmOverlay"),
                    "left_arm_all", List.of("LeftArm", "LeftArmOverlay"),
                    "right_leg_all", List.of("RightLeg", "RightLegOverlay"),
                    "left_leg_all", List.of("LeftLeg", "LeftLegOverlay"));
            for (var entry : groups.entrySet()) {
                var value = object.fields().get(entry.getKey());
                if (!(value instanceof CpmValue.ArrayValue array) || array.values().size() < 3) continue;
                /*
                 * CustomModel's updateSkeleton() writes these values directly
                 * to ModelRenderer.setRotationPoint(-x, -y, z).  They are
                 * absolute renderer points, not an AnimatedGeoBone delta.
                 * JavaModelState keeps the vanilla point in the baked host
                 * pivot and consumes the following encoded correction:
                 *
                 *   target YSM delta = (x + defaultX, y + defaultY,
                 *                       z - defaultZ)
                 * JavaModelState consumes attributes as
                 * (-attrX, +attrY, +attrZ), so encode the inverse X sign.
                 */
                var point = vector(value, new double[]{0, 0, 0}, variables);
                for (var name : entry.getValue()) {
                    var defaults = defaultRendererPoint(entry.getKey(), name);
                    // JavaModelState host branch consumes the attribute as
                    // T(pivot.x-attrX, pivot.y+attrY-24, pivot.z+attrZ).
                    // updateSkeleton writes the source point (-x,-y,z), so
                    // the exact encoded correction is [defaultX+x,
                    // defaultY+y, z-defaultZ].
                    var position = new double[]{
                            -(defaults[0] + point[0]),
                            defaults[1] + point[1],
                            point[2] - defaults[2]};
                    output.put(name, new BonePose(position, new double[]{0, 0, 0}, new double[]{1, 1, 1}, true,
                                new double[]{1, 1, 1}, 1, false));
                }
            }
        }
        return Map.copyOf(output);
    }

    private static double[] defaultHostPointByCanonical(String host) {
        return switch (host) {
            case "LeftArm", "LeftArmOverlay" -> new double[]{5, 2, 0};
            case "RightArm", "RightArmOverlay" -> new double[]{-5, 2, 0};
            case "LeftLeg", "LeftLegOverlay" -> new double[]{1.9, 12, 0};
            case "RightLeg", "RightLegOverlay" -> new double[]{-1.9, 12, 0};
            default -> new double[]{0, 0, 0};
        };
    }

    /** Vanilla 1.12 ModelPlayer rotation points before CPM skeleton overrides. */
    private static double[] defaultRendererPoint(String group, String bone) {
        return switch (group) {
            case "left_arm_all" -> new double[]{5, 2, 0};
            case "right_arm_all" -> new double[]{-5, 2, bone.equals("RightArmOverlay") ? 10 : 0};
            case "left_leg_all" -> new double[]{1.9, 12, 0};
            case "right_leg_all" -> new double[]{-1.9, 12, 0};
            default -> new double[]{0, 0, 0};
        };
    }
    private static double[] vector(CpmValue value,double[] fallback,Map<String,Double> vars){
        if(!(value instanceof CpmValue.ArrayValue array))return fallback.clone();var out=fallback.clone();
        for(int i=0;i<Math.min(out.length,array.values().size());i++)out[i]=number(array.values().get(i),out[i],vars);return out;
    }
    private static double number(CpmValue value,double fallback,Map<String,Double> vars){
        if(value instanceof CpmValue.NumberValue n)return Double.parseDouble(n.value());
        if(value instanceof CpmValue.BooleanValue b)return b.value()?1:0;
        if(value instanceof CpmValue.StringValue s){try{return CpmExpressionEvaluator.evaluate(s.value(),vars);}catch(RuntimeException ignored){return fallback;}}
        return fallback;
    }
    private static boolean bool(CpmValue value,boolean fallback,Map<String,Double> vars){
        if(value instanceof CpmValue.BooleanValue b)return b.value();
        if(value instanceof CpmValue.StringValue s){try{return CpmExpressionEvaluator.evaluateBoolean(s.value(),vars);}catch(RuntimeException ignored){return fallback;}}
        return value==null?fallback:number(value,fallback?1:0,vars)!=0;
    }
}
