package cc.sirrus.ysmlib.scene.mesh;

import cc.sirrus.ysmlib.scene.FloatData;
import cc.sirrus.ysmlib.scene.io.ReadLimits;
import cc.sirrus.ysmlib.internal.NativeArtifacts;

/** Native MikkTSpace, emitting one tangent XYZW per triangle corner. */
public final class MikkTangents {
    private static boolean loaded;

    private static synchronized void requireNative() {
        if (loaded) return;
        var library = NativeArtifacts.find("tangents");
        if (library == null) {
            throw new IllegalStateException("No native MikkTSpace distribution for this platform");
        }
        try {
            System.load(library.toAbsolutePath().normalize().toString());
            if (nativeAbi() != 1) throw new IllegalStateException("Native MikkTSpace ABI mismatch");
            loaded = true;
        } catch (LinkageError failure) {
            throw new IllegalStateException("Cannot load native MikkTSpace: " + library, failure);
        }
    }

    public FloatData generate(FloatData positions, FloatData normals, FloatData uv, ReadLimits limits) {
        int corners = positions.size() / 3;
        if (positions.size() % 9 != 0 || normals.size() != positions.size() || uv.size() != (long) corners * 2) {
            throw new IllegalArgumentException("MikkTSpace requires matching triangle corner positions/normals/UV");
        }
        if (corners > limits.maxElements() || (long) corners * 64 > limits.maxBytes()) {
            throw new IllegalArgumentException("MikkTSpace input/output budget exceeded");
        }
        if (corners == 0) return FloatData.EMPTY;
        requireNative();
        float[] input = new float[corners * 8];
        float[] output = new float[corners * 4];
        for (int i = 0; i < corners; i++) {
            double length = 0;
            for (int axis = 0; axis < 3; axis++) {
                input[i * 8 + axis] = positions.get(i * 3 + axis);
                double value = normals.get(i * 3 + axis);
                length += value * value;
            }
            length = Math.sqrt(length);
            for (int axis = 0; axis < 3; axis++) {
                input[i * 8 + 3 + axis] = length == 0 ? 0 : (float) (normals.get(i * 3 + axis) / length);
            }
            input[i * 8 + 6] = uv.get(i * 2);
            input[i * 8 + 7] = uv.get(i * 2 + 1);
        }
        int result = nativeGenerate(input, output, corners, limits.maxBytes() - corners * 16);
        if (result != 0) throw new IllegalArgumentException(result == -2
                ? "MikkTSpace scratch budget exceeded" : "MikkTSpace failed: " + result);
        return new FloatData(output);
    }

    private static native int nativeAbi();
    private static native int nativeGenerate(float[] input, float[] output, int corners, int byteLimit);
}
