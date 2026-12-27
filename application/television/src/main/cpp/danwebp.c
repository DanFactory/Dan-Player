/*
 * Dan player
 * Copyright (C) 2026 Daniel Iorga
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 */

/*
 * Dan (2026-12-20): puntea motorului WebP propriu (DanWebpDrawable.kt) - libwebp WebPAnimDecoder.
 * Cadrele se compun de libwebp (blending / disposal) in panza lui; aici doar se copiaza panza in Bitmap-ul dat.
 * Toate apelurile pentru un handle vin de pe ACELASI fir (firul motorului), deci fara blocari aici.
 */

#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <stdint.h>
#include <android/bitmap.h>
#include <android/hardware_buffer_jni.h>
#include "src/webp/demux.h"

typedef struct {
    uint8_t *data;              /* fisierul intreg - trebuie sa traiasca cat decodorul */
    size_t size;
    WebPAnimDecoder *dec;
    WebPAnimInfo info;
} DanWebp;

#define FN(name) Java_org_videolan_television_ui_DanWebpDrawable_##name

/* fisierul (octeti) -> handle; info[] = latime, inaltime, numar cadre, repetari. 0 = nu se poate deschide */
JNIEXPORT jlong JNICALL FN(nativeOpen)(JNIEnv *env, jclass cls, jbyteArray bytes, jintArray info) {
    jsize n = (*env)->GetArrayLength(env, bytes);
    if (n <= 0) return 0;
    DanWebp *w = calloc(1, sizeof(DanWebp));
    if (!w) return 0;
    w->data = malloc((size_t) n);
    if (!w->data) { free(w); return 0; }
    (*env)->GetByteArrayRegion(env, bytes, 0, n, (jbyte *) w->data);
    w->size = (size_t) n;

    WebPAnimDecoderOptions opt;
    if (!WebPAnimDecoderOptionsInit(&opt)) { free(w->data); free(w); return 0; }
    opt.color_mode = MODE_rgbA;     /* RGBA premultiplicat = ordinea din Bitmap ARGB_8888 */
    opt.use_threads = 0;
    WebPData d = { w->data, w->size };
    w->dec = WebPAnimDecoderNew(&d, &opt);
    if (!w->dec || !WebPAnimDecoderGetInfo(w->dec, &w->info) || w->info.canvas_width == 0 || w->info.canvas_height == 0) {
        if (w->dec) WebPAnimDecoderDelete(w->dec);
        free(w->data); free(w);
        return 0;
    }
    jint out[4] = { (jint) w->info.canvas_width, (jint) w->info.canvas_height,
                    (jint) w->info.frame_count, (jint) w->info.loop_count };
    (*env)->SetIntArrayRegion(env, info, 0, 4, out);
    return (jlong) (intptr_t) w;
}

/* cadrul urmator in bitmap (marimea panzei, ARGB_8888). Intoarce timpul de sfarsit al cadrului (ms de la inceputul
 * buclei); -1 = eroare. La capatul buclei reia singur de la primul cadru. */
JNIEXPORT jint JNICALL FN(nativeNext)(JNIEnv *env, jclass cls, jlong handle, jobject bitmap) {
    DanWebp *w = (DanWebp *) (intptr_t) handle;
    if (!w) return -1;
    if (!WebPAnimDecoderHasMoreFrames(w->dec)) WebPAnimDecoderReset(w->dec);
    uint8_t *buf = NULL;
    int ts = 0;
    if (!WebPAnimDecoderGetNext(w->dec, &buf, &ts) || !buf) return -1;

    AndroidBitmapInfo bi;
    if (AndroidBitmap_getInfo(env, bitmap, &bi) != ANDROID_BITMAP_RESULT_SUCCESS) return -1;
    if (bi.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || bi.width != w->info.canvas_width || bi.height != w->info.canvas_height) return -1;
    void *px = NULL;
    if (AndroidBitmap_lockPixels(env, bitmap, &px) != ANDROID_BITMAP_RESULT_SUCCESS || !px) return -1;
    const size_t row = (size_t) w->info.canvas_width * 4;
    if (bi.stride == row) {
        memcpy(px, buf, row * w->info.canvas_height);
    } else {
        for (uint32_t y = 0; y < w->info.canvas_height; y++)
            memcpy((uint8_t *) px + (size_t) y * bi.stride, buf + (size_t) y * row, row);
    }
    AndroidBitmap_unlockPixels(env, bitmap);
    return ts;
}

/* Dan (2026-12-20): acelasi lucru, dar cadrul se scrie direct intr-un HardwareBuffer citit ca atare de placa video
 * (Bitmap.wrapHardwareBuffer) - fara urcarea pozei de 8 MB in placa video la fiecare cadru. */
JNIEXPORT jint JNICALL FN(nativeNextHwb)(JNIEnv *env, jclass cls, jlong handle, jobject hwb) {
    DanWebp *w = (DanWebp *) (intptr_t) handle;
    if (!w) return -1;
    AHardwareBuffer *hb = AHardwareBuffer_fromHardwareBuffer(env, hwb);
    if (!hb) return -1;
    AHardwareBuffer_Desc desc;
    AHardwareBuffer_describe(hb, &desc);
    if (desc.width != w->info.canvas_width || desc.height != w->info.canvas_height ||
        desc.format != AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM) return -1;
    if (!WebPAnimDecoderHasMoreFrames(w->dec)) WebPAnimDecoderReset(w->dec);
    uint8_t *buf = NULL;
    int ts = 0;
    if (!WebPAnimDecoderGetNext(w->dec, &buf, &ts) || !buf) return -1;
    void *px = NULL;
    if (AHardwareBuffer_lock(hb, AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN, -1, NULL, &px) != 0 || !px) return -1;
    const size_t row = (size_t) w->info.canvas_width * 4;
    const size_t stride = (size_t) desc.stride * 4;
    if (stride == row) {
        memcpy(px, buf, row * w->info.canvas_height);
    } else {
        for (uint32_t y = 0; y < w->info.canvas_height; y++)
            memcpy((uint8_t *) px + (size_t) y * stride, buf + (size_t) y * row, row);
    }
    AHardwareBuffer_unlock(hb, NULL);
    return ts;
}

/* inapoi la primul cadru */
JNIEXPORT void JNICALL FN(nativeReset)(JNIEnv *env, jclass cls, jlong handle) {
    DanWebp *w = (DanWebp *) (intptr_t) handle;
    if (w) WebPAnimDecoderReset(w->dec);
}

JNIEXPORT void JNICALL FN(nativeClose)(JNIEnv *env, jclass cls, jlong handle) {
    DanWebp *w = (DanWebp *) (intptr_t) handle;
    if (!w) return;
    WebPAnimDecoderDelete(w->dec);
    free(w->data);
    free(w);
}

/* Dan (2026-12-21): wallpaper JSON (Lottie) desenat pe firul propriu intr-un Bitmap obisnuit -> copiat in HardwareBuffer
 * (citit direct de placa video), ca la WebP. 0 = ok. */
JNIEXPORT jint JNICALL FN(nativeCopyToHwb)(JNIEnv *env, jclass cls, jobject bitmap, jobject hwb) {
    AHardwareBuffer *hb = AHardwareBuffer_fromHardwareBuffer(env, hwb);
    if (!hb) return -1;
    AHardwareBuffer_Desc desc;
    AHardwareBuffer_describe(hb, &desc);
    AndroidBitmapInfo bi;
    if (AndroidBitmap_getInfo(env, bitmap, &bi) != ANDROID_BITMAP_RESULT_SUCCESS) return -1;
    if (bi.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || bi.width != desc.width || bi.height != desc.height ||
        desc.format != AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM) return -1;
    void *src = NULL;
    if (AndroidBitmap_lockPixels(env, bitmap, &src) != ANDROID_BITMAP_RESULT_SUCCESS || !src) return -1;
    void *dst = NULL;
    if (AHardwareBuffer_lock(hb, AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN, -1, NULL, &dst) != 0 || !dst) {
        AndroidBitmap_unlockPixels(env, bitmap);
        return -1;
    }
    const size_t row = (size_t) bi.width * 4;
    const size_t dstride = (size_t) desc.stride * 4;
    if (bi.stride == row && dstride == row) {
        memcpy(dst, src, row * bi.height);
    } else {
        for (uint32_t y = 0; y < bi.height; y++)
            memcpy((uint8_t *) dst + (size_t) y * dstride, (uint8_t *) src + (size_t) y * bi.stride, row);
    }
    AHardwareBuffer_unlock(hb, NULL);
    AndroidBitmap_unlockPixels(env, bitmap);
    return 0;
}
