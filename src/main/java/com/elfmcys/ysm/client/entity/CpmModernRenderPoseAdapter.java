package com.elfmcys.ysm.client.entity;

import cc.sirrus.ysmlib.cpm.CpmPoseSession;
import com.elfmcys.ysm.geckolib3.model.AnimatedGeoBone;

/** Applies the Modern ModelBone/ScriptBone channels to a YSM bone. */
final class CpmModernRenderPoseAdapter {
    private CpmModernRenderPoseAdapter() {}
    static void apply(AnimatedGeoBone bone, CpmPoseSession.BonePose pose) {
        var p=pose.position(); var r=pose.rotation(); var s=pose.scale();
        // Java mode 2 produces [-attrX,+attrY,+attrZ]/16.  Remake geometry is
        // X-reflected to match YSM's Bedrock player skeleton, so encode
        // (-x,+y,+z) as attributes [x,+y,+z].
        bone.setPosition((float)p[0], (float)p[1], (float)p[2]);
        // Modern pose session returns Bedrock [rx, ry, rz] in degrees.
        // In X-reflected Bedrock +Y-up space (matching GeoBuilder), rotations
        // are (-rx, -ry, +rz).
        bone.setRotation((float)-Math.toRadians(r[0]),
                (float)-Math.toRadians(r[1]),
                (float)Math.toRadians(r[2]));
        bone.setScale((float)s[0],(float)s[1],(float)s[2]); bone.setHidden(!pose.visible());
    }
}
