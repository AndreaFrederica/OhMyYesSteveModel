package cc.sirrus.ysmlib.v2;

import cc.sirrus.ysmlib.YsmRuntime;
import cc.sirrus.ysmlib.cpm.CpmDocument;
import cc.sirrus.ysmlib.cpm.CpmPoseSession;
import cc.sirrus.ysmlib.render.BakedModel;
import cc.sirrus.ysmlib.render.java.JavaBakeProvider;
import cc.sirrus.ysmlib.render.java.JavaModelState;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.*;

/**
 * Verifies numerical and structural parity between the legacy CpmBake/JavaModelState
 * path and the unified SPM ModelDocument/CpmSpmBridge path.
 */
public final class CpmParityVerifier {
    public record Report(int boneCount, int vertexCount, double maxPositionError,
                         double maxNormalError, double maxUvError, double maxMatrixError,
                         List<String> mismatches) {
        public boolean equivalent() { return mismatches.isEmpty(); }
    }

    private CpmParityVerifier() {}

    public static Report verify(CpmDocument document, byte[] identity,
                                Map<String, CpmPoseSession.BonePose> samplePoses,
                                float tolerance) throws IOException {
        var compiled = YsmRuntime.cpm().compileCanonical(document);
        var bake = CpmBake.build(compiled);
        var projected = CpmSpmBridge.project(document, bake, identity);
        var mismatches = new ArrayList<String>();

        // 1. Compare skeleton structure
        var oldBones = bake.model().bones();
        var newSkeleton = projected.document().skeleton();
        if (oldBones.size() != newSkeleton.boneCount()) {
            mismatches.add("Bone count mismatch: old=" + oldBones.size() + " new=" + newSkeleton.boneCount());
            return new Report(oldBones.size(), 0, Double.NaN, Double.NaN, Double.NaN, Double.NaN, List.copyOf(mismatches));
        }
        var nameToIndex = new HashMap<String, Integer>();
        for (int i = 0; i < oldBones.size(); i++) nameToIndex.put(oldBones.get(i).name(), i);
        for (int i = 0; i < oldBones.size(); i++) {
            var ob = oldBones.get(i);
            if (!ob.name().equals(newSkeleton.names().get(i))) {
                mismatches.add("Bone[" + i + "] name mismatch: " + ob.name() + " vs " + newSkeleton.names().get(i));
            }
            int expectedParent = ob.parent() == null ? -1 : nameToIndex.get(ob.parent());
            if (expectedParent != newSkeleton.parent(i)) {
                mismatches.add("Bone[" + i + "] parent mismatch: " + expectedParent + " vs " + newSkeleton.parent(i));
            }
        }

        // 2. Compare static geometry vertices, normals, UVs, and bone indices
        var mesh = projected.document().meshes().get(0);
        var batch = mesh.vertices();
        var pos = batch.positions();
        var norm = batch.normals();
        var uvs = mesh.uvs();
        var bi = batch.boneIndices();
        int v = 0;
        double maxPosErr = 0, maxNormErr = 0, maxUvErr = 0;
        for (int b = 0; b < oldBones.size(); b++) {
            for (var cube : oldBones.get(b).cubes()) {
                var verts = cube.positions();
                for (var face : cube.faces()) {
                    var corners = face.indices();
                    var faceUvs = face.uv();
                    var fn = face.normal();
                    for (int k = 0; k < 4; k++) {
                        if (v >= batch.vertexCount()) {
                            mismatches.add("Vertex count mismatch at vertex " + v);
                            break;
                        }
                        var pt = verts.get(corners.get(k));
                        var uv = faceUvs.get(k);
                        maxPosErr = Math.max(maxPosErr, maxDiff3(pt.x(), pt.y(), pt.z(), pos[v * 3], pos[v * 3 + 1], pos[v * 3 + 2]));
                        maxNormErr = Math.max(maxNormErr, maxDiff3(fn.x(), fn.y(), fn.z(), norm[v * 3], norm[v * 3 + 1], norm[v * 3 + 2]));
                        maxUvErr = Math.max(maxUvErr, Math.max(Math.abs(uv.x() - uvs[v * 2]), Math.abs(uv.y() - uvs[v * 2 + 1])));
                        if (bi[v] != b) mismatches.add("Vertex[" + v + "] boneIndex mismatch: " + b + " vs " + bi[v]);
                        v++;
                    }
                }
            }
        }
        if (v != batch.vertexCount()) {
            mismatches.add("Total vertex count mismatch: old=" + v + " new=" + batch.vertexCount());
        }
        if (maxPosErr > tolerance) mismatches.add("Position error exceeded tolerance: " + maxPosErr);
        if (maxNormErr > tolerance) mismatches.add("Normal error exceeded tolerance: " + maxNormErr);
        if (maxUvErr > tolerance) mismatches.add("UV error exceeded tolerance: " + maxUvErr);

        // 3. Compare evaluated per-bone world matrices & visibility against JavaBakeProvider + JavaModelState
        var rgba = new byte[Math.max(1, bake.width() * bake.height()) * 4];
        Arrays.fill(rgba, (byte) 0xFF);
        BakedModel oldBaked = new JavaBakeProvider().bake(bake.model(), ByteBuffer.wrap(rgba), bake.width(), bake.height(),
                new cc.sirrus.ysmlib.render.Geometry.Options(14, false, false, false));
        var attrs = new float[oldBaked.bones().size() * JavaModelState.ATTRIBUTE_COUNT];
        boolean legacy = document instanceof CpmDocument.Legacy;
        for (int i = 0; i < oldBaked.bones().size(); i++) {
            int o = i * JavaModelState.ATTRIBUTE_COUNT;
            attrs[o + 6] = 1f; attrs[o + 7] = 1f; attrs[o + 8] = 1f;
            attrs[o + 11] = 1f;
            attrs[o + 12] = 0xFFFFFF;
            attrs[o + 13] = (255 << 8) | 255;
            var boneName = oldBones.get(oldBaked.bones().get(i).originalIndex()).name();
            var pose = samplePoses.get(boneName);
            if (pose == null) continue;
            var pp = pose.position(); var pr = pose.rotation(); var ps = pose.scale();
            if (legacy) {
                attrs[o] = (float) -Math.toRadians(pr[1]);
                attrs[o + 1] = (float) -Math.toRadians(pr[0]);
                attrs[o + 2] = (float) Math.toRadians(pr[2]);
                attrs[o + 3] = (float) -pp[0];
                attrs[o + 4] = (float) pp[1];
                attrs[o + 5] = (float) pp[2];
            } else {
                attrs[o] = (float) -Math.toRadians(pr[0]);
                attrs[o + 1] = (float) -Math.toRadians(pr[1]);
                attrs[o + 2] = (float) Math.toRadians(pr[2]);
                attrs[o + 3] = (float) pp[0];
                attrs[o + 4] = (float) pp[1];
                attrs[o + 5] = (float) pp[2];
            }
            attrs[o + 6] = (float) ps[0];
            attrs[o + 7] = (float) ps[1];
            attrs[o + 8] = (float) ps[2];
            attrs[o + 9] = pose.visible() ? 0f : 1f;
            attrs[o + 10] = pose.visible() ? 0f : 1f;
            attrs[o + 11] = 1f;
            int r = (int) Math.round(pose.color()[0] * 255);
            int g = (int) Math.round(pose.color()[1] * 255);
            int bl = (int) Math.round(pose.color()[2] * 255);
            int a = (int) Math.round(pose.alpha() * 255);
            attrs[o + 12] = (r << 16) | (g << 8) | bl;
            attrs[o + 13] = ((pose.emissive() ? 15 : 255) << 8) | a;
        }
        var oldState = new JavaModelState();
        if (!oldState.extract(oldBaked, attrs)) {
            mismatches.add("JavaModelState.extract returned false");
            return new Report(oldBones.size(), v, maxPosErr, maxNormErr, maxUvErr, Double.NaN, List.copyOf(mismatches));
        }
        var newMatrices = CpmSpmBridge.evaluateMatrices(projected, null, samplePoses);
        var oldVisible = new HashSet<>(oldState.locators());
        var oldMat = new org.joml.Matrix4f();
        var oldTransforms = new float[16];
        double maxMatErr = 0;
        for (int oldIdx = 0; oldIdx < oldBaked.bones().size(); oldIdx++) {
            var boneName = oldBones.get(oldBaked.bones().get(oldIdx).originalIndex()).name();
            var newIdx = projected.boneIndexByName().get(boneName);
            boolean oldVis = oldVisible.contains(oldIdx);
            boolean newVis = newMatrices.visible()[newIdx];
            if (oldVis != newVis) {
                mismatches.add("Bone " + boneName + " visibility mismatch: old=" + oldVis + " new=" + newVis);
                continue;
            }
            if (!oldVis) continue;
            oldState.pose(oldIdx, oldMat).get(oldTransforms);
            for (int k = 0; k < 16; k++) {
                double diff = Math.abs(oldTransforms[k] - newMatrices.matrix(newIdx, k));
                if (diff > maxMatErr) maxMatErr = diff;
            }
        }
        if (maxMatErr > tolerance) mismatches.add("Matrix error exceeded tolerance: " + maxMatErr);
        return new Report(oldBones.size(), v, maxPosErr, maxNormErr, maxUvErr, maxMatErr, List.copyOf(mismatches));
    }

    private static double maxDiff3(float ax, float ay, float az, float bx, float by, float bz) {
        return Math.max(Math.abs(ax - bx), Math.max(Math.abs(ay - by), Math.abs(az - bz)));
    }
}
