package com.elfmcys.ysm.client.entity;

import cc.sirrus.ysmlib.cpm.CpmPoseSession;
import com.elfmcys.ysm.geckolib3.model.AnimatedGeoBone;

/** Applies the Legacy CustomModel channels to a YSM bone. */
final class CpmLegacyRenderPoseAdapter {
    private CpmLegacyRenderPoseAdapter() {}
    static void apply(AnimatedGeoBone bone, CpmPoseSession.BonePose pose) {
        var p=pose.position(); var r=pose.rotation(); var s=pose.scale();
        // Legacy CustomModel positions are authored in YSM's un-reflected X, +Y-up frame.
        // JavaModelState's Legacy local branch consumes T(-attrX,+attrY,+attrZ),
        // so encode [+x,+y,+z] as attributes [-x,+y,+z].
        bone.setPosition((float)-p[0], (float)p[1], (float)p[2]);
        // Legacy CustomModel rotation is [yaw(Y), pitch(X), roll(Z)] in +Y-up space.
        bone.setRotation((float)-Math.toRadians(r[1]), (float)-Math.toRadians(r[0]), (float)Math.toRadians(r[2]));
        bone.setScale((float)s[0],(float)s[1],(float)s[2]); bone.setHidden(!pose.visible());
    }
}
