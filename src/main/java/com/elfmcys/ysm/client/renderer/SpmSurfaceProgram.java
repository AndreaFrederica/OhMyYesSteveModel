package com.elfmcys.ysm.client.renderer;

import cc.sirrus.ysmlib.v2.ModelPlayer;
import com.elfmcys.ysm.api.rendering.v0.SceneLightmap;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;
import java.io.IOException;
import java.nio.FloatBuffer;
import static org.lwjgl.opengl.GL33C.*;

/** One palette texture buffer per target. Per-entity poses replace its contents before drawing. */
final class SpmSurfaceProgram implements AutoCloseable, ModelPlayer.PaletteSink {
    private static final String VERTEX = """
            #version 330 core
            layout(location=0) in vec3 position;
            layout(location=1) in vec3 normal;
            layout(location=2) in vec2 uv;
            layout(location=3) in vec4 joints;
            layout(location=4) in vec4 tint;
            layout(location=5) in float light;
            layout(location=6) in vec4 weights;
            uniform samplerBuffer bindPose;
            uniform bool weighted;
            uniform samplerBuffer bones;
            uniform mat4 view, projection;
            out vec2 texCoord;
            out vec4 color;
            out float brightness;
            out float emission;
            void main() {
                vec3 p = vec3(0.), n = vec3(0.);
                float total = 0., dominant = -1., glow = light;
                color = vec4(0.);
                for (int slot = 0; slot < (weighted ? 4 : 1); ++slot) {
                    float w = weighted ? weights[slot] : 1.;
                    if (w <= 0.) break;
                    int i = int(joints[slot])*8;
                    vec4 x = texelFetch(bones,i+4);
                    if (x.w == 0.) continue;
                    vec4 y = texelFetch(bones,i+5), z = texelFetch(bones,i+6);
                    mat4 pose = mat4(texelFetch(bones,i), texelFetch(bones,i+1),
                                     texelFetch(bones,i+2), texelFetch(bones,i+3));
                    vec3 point = position, direction = normal;
                    if (weighted) {
                        int b = int(joints[slot])*7;
                        mat4 inv = mat4(texelFetch(bindPose,b), texelFetch(bindPose,b+1),
                                        texelFetch(bindPose,b+2), texelFetch(bindPose,b+3));
                        point = (inv * vec4(point,1.)).xyz;
                        direction = mat3(texelFetch(bindPose,b+4).xyz,texelFetch(bindPose,b+5).xyz,
                                         texelFetch(bindPose,b+6).xyz) * direction;
                    }
                    p += w * (pose * vec4(point,1.)).xyz;
                    n += w * (mat3(x.xyz,y.xyz,z.xyz) * direction);
                    total += w;
                    if (w > dominant) {
                        dominant = w;
                        color = tint * texelFetch(bones,i+7);
                        glow = y.w;
                    }
                }
                gl_Position = projection * view * vec4(p / max(total, 1e-30), 1.);
                n = mat3(view) * n;
                brightness = .65 + .35 * max(0., dot(n / max(length(n), .00001),normalize(vec3(.3,.7,1.))));
                emission = (glow < 16. ? glow : (light < 16. ? light : 0.)) / 15.;
                texCoord = uv;
            }
            """;
    private static final String FRAGMENT = """
            #version 330 core
            /*HOST_LIGHTMAP*/
            uniform sampler2D skin;
            uniform float opacity;
            in vec2 texCoord;
            in vec4 color;
            in float brightness;
            in float emission;
            out vec4 result;
            void main() {
                vec4 c = texture(skin,texCoord)*color;
                if (c.a < .01) discard;
                result = vec4(c.rgb * max(hostLightNumeric()*brightness,vec3(emission)),c.a*opacity);
            }
            """;
    private final int program, buffer, texture, maxBones;
    private final SceneLightmapUniforms light;
    private final int weightedLocation;
    private FloatBuffer palette;
    private final java.util.List<Integer> bindTextures = new java.util.ArrayList<>();

    SpmSurfaceProgram() throws IOException {
        program = glCreateProgram();
        buffer = glGenBuffers();
        texture = glGenTextures();
        maxBones = glGetInteger(GL_MAX_TEXTURE_BUFFER_SIZE) / 8;
        int vs = 0, fs = 0;
        try {
            if (program == 0 || buffer == 0 || texture == 0) throw new IOException("SPM GL allocation failed");
            vs = compile(GL_VERTEX_SHADER, VERTEX);
            fs = compile(GL_FRAGMENT_SHADER, SceneLightmapUniforms.source(FRAGMENT));
            glAttachShader(program, vs); glAttachShader(program, fs);
            glLinkProgram(program);
            if (glGetProgrami(program, GL_LINK_STATUS) == 0) throw new IOException(glGetProgramInfoLog(program));
            light = new SceneLightmapUniforms(program);
            weightedLocation = glGetUniformLocation(program, "weighted");
        } catch (IOException | RuntimeException | Error failure) {
            close();
            throw failure;
        } finally {
            if (vs != 0) glDeleteShader(vs);
            if (fs != 0) glDeleteShader(fs);
        }
    }

    private static int compile(int type, String source) throws IOException {
        int shader = glCreateShader(type);
        try {
            glShaderSource(shader, source);
            glCompileShader(shader);
            if (glGetShaderi(shader, GL_COMPILE_STATUS) == 0) throw new IOException(glGetShaderInfoLog(shader));
            return shader;
        } catch (IOException | RuntimeException | Error failure) {
            glDeleteShader(shader);
            throw failure;
        }
    }

    Binding bind(Matrix4f view, Matrix4f projection, SceneLightmap map, boolean ghost) {
        var state = new Binding();
        try {
            state.raster.configure(false, false);
            glDisable(GL_CULL_FACE);
            glUseProgram(program);
            glUniform1i(glGetUniformLocation(program, "skin"), 0);
            glUniform1i(glGetUniformLocation(program, "bones"), 1);
            glUniform1i(glGetUniformLocation(program, "bindPose"), 3);
            glUniform1f(glGetUniformLocation(program, "opacity"), ghost ? .15f : 1f);
            glUniformMatrix4fv(glGetUniformLocation(program, "view"), false, view.get(new float[16]));
            glUniformMatrix4fv(glGetUniformLocation(program, "projection"), false, projection.get(new float[16]));
            state.lightmap = light.bind(map, 2);
            glBindSampler(0, 0);
            glActiveTexture(GL_TEXTURE1);
            glBindTexture(GL_TEXTURE_BUFFER, texture);
            glBindBuffer(GL_TEXTURE_BUFFER, buffer);
            glActiveTexture(GL_TEXTURE0);
            return state;
        } catch (RuntimeException | Error failure) {
            state.close();
            throw failure;
        }
    }

    /** The texture retains its immutable buffer storage until this draw set closes. */
    int createBindPalette(float[] data) throws IOException {
        if (data.length == 0 || data.length / 4 > glGetInteger(GL_MAX_TEXTURE_BUFFER_SIZE))
            throw new IOException("SPM inverse bind palette exceeds GL texture buffer limit");
        int oldBuffer = glGetInteger(GL_TEXTURE_BUFFER), oldTexture = glGetInteger(GL_TEXTURE_BINDING_BUFFER);
        int storage = glGenBuffers(), id = glGenTextures();
        try {
            if (storage == 0 || id == 0) throw new IOException("Cannot allocate SPM bind palette");
            glBindBuffer(GL_TEXTURE_BUFFER, storage);
            glBufferData(GL_TEXTURE_BUFFER, data, GL_STATIC_DRAW);
            glBindTexture(GL_TEXTURE_BUFFER, id);
            glTexBuffer(GL_TEXTURE_BUFFER, GL_RGBA32F, storage);
            if (glGetError() != GL_NO_ERROR) throw new IOException("Failed to upload SPM bind palette");
            bindTextures.add(id);
            return id;
        } catch (IOException | RuntimeException | Error failure) {
            glDeleteTextures(id);
            throw failure;
        } finally {
            glBindTexture(GL_TEXTURE_BUFFER, oldTexture);
            glBindBuffer(GL_TEXTURE_BUFFER, oldBuffer);
            glDeleteBuffers(storage);
        }
    }

    void inverseBind(int id) {
        glUniform1i(weightedLocation, id == 0 ? 0 : 1);
        if (id == 0) return;
        glActiveTexture(GL_TEXTURE3);
        try { glBindTexture(GL_TEXTURE_BUFFER, id); }
        finally { glActiveTexture(GL_TEXTURE0); }
    }

    @Override public void upload(float[] transforms, float[] normals, boolean[] visible, int[] colors, int[] glow) {
        if (visible.length > maxBones) throw new IllegalArgumentException("SPM palette exceeds GL texture buffer limit");
        int floats = Math.multiplyExact(visible.length, 32);
        if (palette == null || palette.capacity() < floats) palette = MemoryUtil.memRealloc(palette, floats);
        palette.clear();
        for (int i = 0; i < visible.length; i++) {
            palette.put(transforms, i*16, 16);
            palette.put(normals, i*9, 3).put(visible[i] ? 1f : 0f);
            palette.put(normals, i*9+3, 3).put(glow[i]);
            palette.put(normals, i*9+6, 3).put(0f);
            for (int shift = 0; shift < 32; shift += 8) palette.put(((colors[i] >>> shift) & 255) / 255f);
        }
        glBufferData(GL_TEXTURE_BUFFER, palette.flip(), GL_STREAM_DRAW);
        glActiveTexture(GL_TEXTURE1);
        try { glTexBuffer(GL_TEXTURE_BUFFER, GL_RGBA32F, buffer); }
        finally { glActiveTexture(GL_TEXTURE0); }
    }

    @Override public void close() {
        if (palette != null) MemoryUtil.memFree(palette);
        for (int id : bindTextures) glDeleteTextures(id);
        bindTextures.clear();
        glDeleteTextures(texture);
        glDeleteBuffers(buffer);
        glDeleteProgram(program);
    }

    static final class Binding implements AutoCloseable {
        final SceneRasterState raster = new SceneRasterState();
        private final int program = glGetInteger(GL_CURRENT_PROGRAM), active = glGetInteger(GL_ACTIVE_TEXTURE);
        private final int buffer = glGetInteger(GL_TEXTURE_BUFFER), skin, sampler, bones, bindPose;
        private SceneLightmapUniforms.Binding lightmap;
        Binding() {
            glActiveTexture(GL_TEXTURE0);
            skin = glGetInteger(GL_TEXTURE_BINDING_2D);
            sampler = glGetInteger(GL_SAMPLER_BINDING);
            glActiveTexture(GL_TEXTURE1);
            bones = glGetInteger(GL_TEXTURE_BINDING_BUFFER);
            glActiveTexture(GL_TEXTURE3);
            bindPose = glGetInteger(GL_TEXTURE_BINDING_BUFFER);
            glActiveTexture(active);
        }
        @Override public void close() {
            if (lightmap != null) lightmap.close();
            glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, skin); glBindSampler(0, sampler);
            glActiveTexture(GL_TEXTURE1); glBindTexture(GL_TEXTURE_BUFFER, bones);
            glActiveTexture(GL_TEXTURE3); glBindTexture(GL_TEXTURE_BUFFER, bindPose);
            glBindBuffer(GL_TEXTURE_BUFFER, buffer);
            glActiveTexture(active);
            glUseProgram(program);
            raster.close();
        }
    }
}
