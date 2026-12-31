/*
 * Dan player
 * Copyright (C) 2026 Daniel Iorga
 *
 * This program is free software; you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation; either version 2.1 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Lesser General Public License for more details.
 */

/*****************************************************************************
 * libvlcjni-dan-pipsdr.c : semnalul "fereastra PIP SDR 2 deschisa"
 *****************************************************************************
 * Dan (2026-12-04). Fisier propriu al pachetului PIP SDR 2. Seteaza variabila
 * "dan-pip-sdr2" pe instanta libvlc; o citeste DOAR decodorul separat dan_pip_sdr
 * (modules/codec/omxil/dan_pip_sdr.c) la pornire. Motorul original nu o foloseste.
 *****************************************************************************/

#include <jni.h>

#include <lib/libvlc_internal.h>
#include <vlc_variables.h>
#include <stdlib.h>

#include "libvlcjni-vlcobject.h"

void
Java_org_videolan_libvlc_LibVLC_nativeDanSetPipSdr2(JNIEnv *env, jobject thiz, jboolean on)
{
    vlcjni_object *p_obj = VLCJniObject_getInstance(env, thiz);
    if (!p_obj || !p_obj->u.p_libvlc || !p_obj->u.p_libvlc->p_libvlc_int)
        return;
    vlc_object_t *p_vlc = VLC_OBJECT(p_obj->u.p_libvlc->p_libvlc_int);
    if (var_Type(p_vlc, "dan-pip-sdr2") == 0)
        var_Create(p_vlc, "dan-pip-sdr2", VLC_VAR_INTEGER);
    var_SetInteger(p_vlc, "dan-pip-sdr2", on ? 1 : 0);
}

/* Dan (2026-12-06): transferul HDR citit de motor din FLUXUL video la deschiderea decodorului (mediacodec.c /
 * dan_pip_sdr.c, var "dan-bs-transfer": 6 = ST2084/PQ, 8 = HLG, 0 = altceva). Cunoscut inainte de primul cadru,
 * independent de container si de box - aplicatia afla din el ca filmul e HDR (PIP SDR / SDR 2 / SDR 3). */
jint
Java_org_videolan_libvlc_LibVLC_nativeDanGetBsTransfer(JNIEnv *env, jobject thiz)
{
    vlcjni_object *p_obj = VLCJniObject_getInstance(env, thiz);
    if (!p_obj || !p_obj->u.p_libvlc || !p_obj->u.p_libvlc->p_libvlc_int)
        return 0;
    vlc_object_t *p_vlc = VLC_OBJECT(p_obj->u.p_libvlc->p_libvlc_int);
    if (var_Type(p_vlc, "dan-bs-transfer") == 0)
        return 0;
    return (jint)var_GetInteger(p_vlc, "dan-bs-transfer");
}

/* Dan (2026-12-06): fereastra PIP a unui mod PIP View - 0 = nu (PIP original / fara PIP), 1 = PIP View activ,
 * 2 = PIP View cu motorul PIP SDR (gles2 propriu). Citit de afisajul gles2 si modulul de imagine dan_adjust:
 * setarile de imagine nu ating PIP-ul cu PIP View activ. */
void
Java_org_videolan_libvlc_LibVLC_nativeDanSetPipViewWin(JNIEnv *env, jobject thiz, jint mode)
{
    vlcjni_object *p_obj = VLCJniObject_getInstance(env, thiz);
    if (!p_obj || !p_obj->u.p_libvlc || !p_obj->u.p_libvlc->p_libvlc_int)
        return;
    vlc_object_t *p_vlc = VLC_OBJECT(p_obj->u.p_libvlc->p_libvlc_int);
    if (var_Type(p_vlc, "dan-pip-view-win") == 0)
        var_Create(p_vlc, "dan-pip-view-win", VLC_VAR_INTEGER);
    var_SetInteger(p_vlc, "dan-pip-view-win", mode);
}

/* Dan (2026-12-11): "Subtitrari in PIP" debifata (1) - afisajul gles2 al motorului PIP SDR nu picteaza subtitrarea. */
void
Java_org_videolan_libvlc_LibVLC_nativeDanSetPipNoSubs(JNIEnv *env, jobject thiz, jboolean on)
{
    vlcjni_object *p_obj = VLCJniObject_getInstance(env, thiz);
    if (!p_obj || !p_obj->u.p_libvlc || !p_obj->u.p_libvlc->p_libvlc_int)
        return;
    vlc_object_t *p_vlc = VLC_OBJECT(p_obj->u.p_libvlc->p_libvlc_int);
    if (var_Type(p_vlc, "dan-pip-no-subs") == 0)
        var_Create(p_vlc, "dan-pip-no-subs", VLC_VAR_INTEGER);
    var_SetInteger(p_vlc, "dan-pip-no-subs", on ? 1 : 0);
}

/* Dan (2026-12-12): PIP SDR cu tranzitie - reluarea GOP-ului la repornirea pistei video (src/input/es_out.c "DAN GOP"). */
void
Java_org_videolan_libvlc_LibVLC_nativeDanSetGopReplay(JNIEnv *env, jobject thiz, jboolean on)
{
    vlcjni_object *p_obj = VLCJniObject_getInstance(env, thiz);
    if (!p_obj || !p_obj->u.p_libvlc || !p_obj->u.p_libvlc->p_libvlc_int)
        return;
    vlc_object_t *p_vlc = VLC_OBJECT(p_obj->u.p_libvlc->p_libvlc_int);
    if (var_Type(p_vlc, "dan-gop-replay") == 0)
        var_Create(p_vlc, "dan-gop-replay", VLC_VAR_INTEGER);
    var_SetInteger(p_vlc, "dan-gop-replay", on ? 1 : 0);
}

/* Dan (2026-12-30): TV, "fundal" din meniul PIP - imaginea de la ultimul cadru-cheie pastrata cat merge doar sunetul (es_out.c). */
void
Java_org_videolan_libvlc_LibVLC_nativeDanSetGopBg(JNIEnv *env, jobject thiz, jboolean on)
{
    vlcjni_object *p_obj = VLCJniObject_getInstance(env, thiz);
    if (!p_obj || !p_obj->u.p_libvlc || !p_obj->u.p_libvlc->p_libvlc_int)
        return;
    vlc_object_t *p_vlc = VLC_OBJECT(p_obj->u.p_libvlc->p_libvlc_int);
    if (var_Type(p_vlc, "dan-gop-bg") == 0)
        var_Create(p_vlc, "dan-gop-bg", VLC_VAR_INTEGER);
    var_SetInteger(p_vlc, "dan-gop-bg", on ? 1 : 0);
}

/* Dan (2026-12-05, H264): memoria "profil nedeclarat = se incearca pe hardware"
 * (modules/codec/omxil/dan_hw_profile_mem.h) - data motorului din setari si citita inapoi. */
void
Java_org_videolan_libvlc_LibVLC_nativeDanSetHwProfileMem(JNIEnv *env, jobject thiz, jstring jmem)
{
    vlcjni_object *p_obj = VLCJniObject_getInstance(env, thiz);
    if (!p_obj || !p_obj->u.p_libvlc || !p_obj->u.p_libvlc->p_libvlc_int || !jmem)
        return;
    vlc_object_t *p_vlc = VLC_OBJECT(p_obj->u.p_libvlc->p_libvlc_int);
    const char *psz = (*env)->GetStringUTFChars(env, jmem, NULL);
    if (!psz)
        return;
    if (var_Type(p_vlc, "dan-hw-profile-mem") == 0)
        var_Create(p_vlc, "dan-hw-profile-mem", VLC_VAR_STRING);
    var_SetString(p_vlc, "dan-hw-profile-mem", psz);
    (*env)->ReleaseStringUTFChars(env, jmem, psz);
}

jstring
Java_org_videolan_libvlc_LibVLC_nativeDanGetHwProfileMem(JNIEnv *env, jobject thiz)
{
    vlcjni_object *p_obj = VLCJniObject_getInstance(env, thiz);
    if (!p_obj || !p_obj->u.p_libvlc || !p_obj->u.p_libvlc->p_libvlc_int)
        return NULL;
    vlc_object_t *p_vlc = VLC_OBJECT(p_obj->u.p_libvlc->p_libvlc_int);
    if (var_Type(p_vlc, "dan-hw-profile-mem") == 0)
        return NULL;
    char *psz = var_GetString(p_vlc, "dan-hw-profile-mem");
    if (!psz)
        return NULL;
    jstring js = (*env)->NewStringUTF(env, psz);
    free(psz);
    return js;
}

/* Dan (2026-12-05): tipul filmului curent, asa cum l-a decis MOTORUL (mediacodec.c: container + flux, apoi decodorul):
 * variabila "dan-hdr-kind" - 0 SDR, 1 SDR gama larga, 2 HLG, 3 PQ. Folosita de PIP SDR ca sa aleaga drumul. */
jint
Java_org_videolan_libvlc_LibVLC_nativeDanGetHdrKind(JNIEnv *env, jobject thiz)
{
    vlcjni_object *p_obj = VLCJniObject_getInstance(env, thiz);
    if (!p_obj || !p_obj->u.p_libvlc || !p_obj->u.p_libvlc->p_libvlc_int)
        return 0;
    vlc_object_t *p_vlc = VLC_OBJECT(p_obj->u.p_libvlc->p_libvlc_int);
    if (var_Type(p_vlc, "dan-hdr-kind") == 0)
        return 0;
    return (jint)var_GetInteger(p_vlc, "dan-hdr-kind");
}

/* Dan (2026-12-06): PIP SDR 2 - contorul "primul cadru SDR scos" (dan_pip_sdr.c); aplicatia reafiseaza stratul
 * cu imaginea HDR ramasa abia cand contorul creste. */
jint
Java_org_videolan_libvlc_LibVLC_nativeDanGetVoutGen(JNIEnv *env, jobject thiz)
{
    /* Dan (2026-12-06): numarul celui mai nou afisaj deschis (android_display / gles2) */
    vlcjni_object *p_obj = VLCJniObject_getInstance(env, thiz);
    if (!p_obj || !p_obj->u.p_libvlc || !p_obj->u.p_libvlc->p_libvlc_int)
        return 0;
    vlc_object_t *p_vlc = VLC_OBJECT(p_obj->u.p_libvlc->p_libvlc_int);
    if (var_Type(p_vlc, "dan-vout-gen") == 0)
        return 0;
    return (jint)var_GetInteger(p_vlc, "dan-vout-gen");
}

/* Dan (2026-12-29): film dovedit SDR peste 1080p desenat acum prin modulul de imagine (GLES)? (converter_android_adjust.c) */
jboolean
Java_org_videolan_libvlc_LibVLC_nativeDanIsGlesSdrBig(JNIEnv *env, jobject thiz)
{
    vlcjni_object *p_obj = VLCJniObject_getInstance(env, thiz);
    if (!p_obj || !p_obj->u.p_libvlc || !p_obj->u.p_libvlc->p_libvlc_int)
        return JNI_FALSE;
    vlc_object_t *p_vlc = VLC_OBJECT(p_obj->u.p_libvlc->p_libvlc_int);
    return var_Type(p_vlc, "dan-gles-sdr-big") != 0 && var_GetInteger(p_vlc, "dan-gles-sdr-big") > 0 ? JNI_TRUE : JNI_FALSE;
}

jint
Java_org_videolan_libvlc_LibVLC_nativeDanGetVoutFrame(JNIEnv *env, jobject thiz)
{
    /* Dan (2026-12-06): contorul cadrelor afisate de afisaj (android_display / gles2) - PIP: negrul din rama */
    vlcjni_object *p_obj = VLCJniObject_getInstance(env, thiz);
    if (!p_obj || !p_obj->u.p_libvlc || !p_obj->u.p_libvlc->p_libvlc_int)
        return 0;
    vlc_object_t *p_vlc = VLC_OBJECT(p_obj->u.p_libvlc->p_libvlc_int);
    if (var_Type(p_vlc, "dan-vout-frame") == 0)
        return 0;
    return (jint)var_GetInteger(p_vlc, "dan-vout-frame");
}

jint
Java_org_videolan_libvlc_LibVLC_nativeDanGetPipSdr2Frame(JNIEnv *env, jobject thiz)
{
    vlcjni_object *p_obj = VLCJniObject_getInstance(env, thiz);
    if (!p_obj || !p_obj->u.p_libvlc || !p_obj->u.p_libvlc->p_libvlc_int)
        return 0;
    vlc_object_t *p_vlc = VLC_OBJECT(p_obj->u.p_libvlc->p_libvlc_int);
    if (var_Type(p_vlc, "dan-pip-sdr2-frame") == 0)
        return 0;
    return (jint)var_GetInteger(p_vlc, "dan-pip-sdr2-frame");
}

/* Dan (2026-12-06): optiunea HDR "709" - filmul e in fereastra PIP (1) / pe ecran intreg (0). Citit de afisajul gles2
 * (opengl/display.c) la fiecare cadru: firul video trece pe prioritate minima cat e in PIP, normala pe ecran intreg. */
void
Java_org_videolan_libvlc_LibVLC_nativeDanSet709Pip(JNIEnv *env, jobject thiz, jboolean on)
{
    vlcjni_object *p_obj = VLCJniObject_getInstance(env, thiz);
    if (!p_obj || !p_obj->u.p_libvlc || !p_obj->u.p_libvlc->p_libvlc_int)
        return;
    vlc_object_t *p_vlc = VLC_OBJECT(p_obj->u.p_libvlc->p_libvlc_int);
    if (var_Type(p_vlc, "dan-709-pip") == 0)
        var_Create(p_vlc, "dan-709-pip", VLC_VAR_INTEGER);
    var_SetInteger(p_vlc, "dan-709-pip", on ? 1 : 0);
}

/* Dan (2026-12-13): antetul video folosit de filmul curent al ACESTUI player ("fourcc:hex", pus de es_out.c pe obiectul
 * playerului; "" = fara antet). Aplicatia il tine minte (sesiune / biblioteca) si il da inapoi la deschidere ca
 * ":dan-video-hdr-in" - folosit DOAR daca pista n-are alt antet. */

jstring
Java_org_videolan_libvlc_MediaPlayer_nativeDanGetVideoHdr(JNIEnv *env, jobject thiz)
{
    vlcjni_object *p_obj = VLCJniObject_getInstance(env, thiz);
    if (!p_obj || !p_obj->u.p_mp)
        return NULL;
    /* libvlc_media_player_t incepe cu membrii comuni ai unui obiect VLC (VLC_COMMON_MEMBERS) */
    vlc_object_t *p_mp = (vlc_object_t *)p_obj->u.p_mp;
    if (var_Type(p_mp, "dan-video-hdr") == 0)
        return NULL;
    char *psz = var_GetString(p_mp, "dan-video-hdr");
    if (!psz)
        return NULL;
    jstring js = psz[0] ? (*env)->NewStringUTF(env, psz) : NULL;
    free(psz);
    return js;
}
