#include <jni.h>
#include "muse_pixel.h"

int live_background(int, int);
void live_render(const muse_pose_t *);
uint16_t live_cell(int, int);

#define JNI_METHOD(name) Java_gg_neighbor_musedive_avatar_MusePixel_##name

JNIEXPORT jboolean JNICALL JNI_METHOD(nativeAvailable)(JNIEnv *env, jclass cls) {
    return JNI_TRUE;
}

JNIEXPORT jint JNICALL JNI_METHOD(nativeAccent)(JNIEnv *env, jclass cls, jint mode, jboolean working) {
    return working ? muse_pixel_working_accent() : muse_pixel_accent(mode);
}

JNIEXPORT void JNICALL JNI_METHOD(nativeRender)(
    JNIEnv *env, jclass cls, jboolean still, jint mode, jfloat time, jfloat elapsed,
    jfloat level, jfloat happy, jboolean working, jboolean overlay, jintArray out
) {
    muse_pose_t pose = { mode, time, elapsed, level, happy, working };
    (still ? muse_pixel_render : live_render)(&pose);
    uint16_t (*cell)(int, int) = still ? muse_pixel_cell_rgb565 : live_cell;
    jint pixels[MUSE_PX_W * MUSE_PX_H];
    for (int y = 0; y < MUSE_PX_H; y++) {
        for (int x = 0; x < MUSE_PX_W; x++) {
            if (overlay && live_background(x, y)) {
                pixels[y * MUSE_PX_W + x] = 0;
                continue;
            }
            unsigned c = cell(x, y);
            unsigned r = (c >> 11) * 255 / 31;
            unsigned g = ((c >> 5) & 63) * 255 / 63;
            unsigned b = (c & 31) * 255 / 31;
            pixels[y * MUSE_PX_W + x] = 0xff000000u | (r << 16) | (g << 8) | b;
        }
    }
    (*env)->SetIntArrayRegion(env, out, 0, MUSE_PX_W * MUSE_PX_H, pixels);
}
