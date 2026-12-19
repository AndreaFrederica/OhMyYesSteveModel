/* YSM adapter; the included MikkTSpace algorithm is unmodified. */
#include <stdlib.h>
#include <stddef.h>
#include <stdint.h>
#include <string.h>
#include <math.h>
#include <jni.h>
#include "mikktspace.h"

#if defined(_MSC_VER)
#define THREAD_LOCAL __declspec(thread)
#else
#define THREAD_LOCAL _Thread_local
#endif
static THREAD_LOCAL size_t allocated, budget;
static THREAD_LOCAL int exhausted;
#if defined(_MSC_VER)
/* MSVC C lacks max_align_t. Preserve the Windows x64/ARM64 heap alignment after the header. */
typedef struct __declspec(align(16)) { size_t size; } Allocation;
#else
typedef union { size_t size; max_align_t alignment; } Allocation;
#endif
static void *bounded_malloc(size_t size) {
    if (size > budget || allocated > budget - size || size > SIZE_MAX - sizeof(Allocation)) {
        exhausted = 1; return NULL;
    }
    Allocation *p = malloc(sizeof(Allocation) + size);
    if (!p) { exhausted = 1; return NULL; }
    p->size = size; allocated += size; return p + 1;
}
static void bounded_free(void *ptr) {
    if (!ptr) return;
    Allocation *p = (Allocation *)ptr - 1; allocated -= p->size; free(p);
}
#define malloc bounded_malloc
#define free bounded_free
#include "mikktspace.c"
#undef malloc
#undef free

typedef struct { int faces; const float *input; float *output; } Mesh;
static Mesh *mesh(const SMikkTSpaceContext *c) { return c->m_pUserData; }
static int faces(const SMikkTSpaceContext *c) { return mesh(c)->faces; }
static int vertices(const SMikkTSpaceContext *c, int f) { (void)c; (void)f; return 3; }
static void position(const SMikkTSpaceContext *c, float *out, int f, int v) { memcpy(out, mesh(c)->input + (f*3+v)*8, 12); }
static void normal(const SMikkTSpaceContext *c, float *out, int f, int v) { memcpy(out, mesh(c)->input + (f*3+v)*8+3, 12); }
static void texcoord(const SMikkTSpaceContext *c, float *out, int f, int v) { memcpy(out, mesh(c)->input + (f*3+v)*8+6, 8); }
static void tangent(const SMikkTSpaceContext *c, const float *t, float sign, int f, int v) {
    float *out = mesh(c)->output + (f*3+v)*4; memcpy(out, t, 12); out[3] = sign;
}
int ysm_tangent_abi(void) { return 1; }
/* Input/output buffers are included in the same byte limit as algorithm scratch storage. */
int ysm_tangents(const float *input, float *output, int corners, int limit) {
    if (corners <= 0 || corners % 3 || corners > INT32_MAX / 48 || limit <= 0) return -1;
    size_t io = (size_t)corners * 48;
    if (io > (size_t)limit) return -2;
    allocated = io; budget = (size_t)limit; exhausted = 0;
    Mesh m = { corners / 3, input, output };
    SMikkTSpaceInterface callbacks = { faces, vertices, position, normal, texcoord, tangent, NULL };
    SMikkTSpaceContext context = { &callbacks, &m };
    int ok = genTangSpaceDefault(&context);
    if (allocated != io) return -3;
    // Mikk has optional allocation fallbacks; exceeding the caller budget still fails explicitly.
    return exhausted ? -2 : ok ? 0 : -1;
}

JNIEXPORT jint JNICALL Java_cc_sirrus_ysmlib_scene_mesh_MikkTangents_nativeAbi(JNIEnv *env, jclass type) {
    (void)env; (void)type;
    return ysm_tangent_abi();
}

JNIEXPORT jint JNICALL Java_cc_sirrus_ysmlib_scene_mesh_MikkTangents_nativeGenerate(
        JNIEnv *env, jclass type, jfloatArray input, jfloatArray output, jint corners, jint limit) {
    (void)type;
    if (!input || !output || corners <= 0 || corners % 3 || corners > INT32_MAX / 48 || limit <= 0 ||
        (*env)->GetArrayLength(env, input) != corners * 8 || (*env)->GetArrayLength(env, output) != corners * 4) return -1;
    /* Account conservatively for copies made by the JVM. */
    if ((int64_t)corners * 96 > limit) return -2;
    jfloat *in = (*env)->GetFloatArrayElements(env, input, NULL);
    if (!in) return -2;
    jfloat *out = (*env)->GetFloatArrayElements(env, output, NULL);
    if (!out) {
        (*env)->ReleaseFloatArrayElements(env, input, in, JNI_ABORT);
        return -2;
    }
    int result = ysm_tangents(in, out, corners, limit - corners * 48);
    (*env)->ReleaseFloatArrayElements(env, output, out, result == 0 ? 0 : JNI_ABORT);
    (*env)->ReleaseFloatArrayElements(env, input, in, JNI_ABORT);
    return result;
}
