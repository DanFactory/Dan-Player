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
 * libvlcjni-dan-fetch.c : aducerea unui fisier de pe retea intr-un fisier local
 *****************************************************************************
 * Dan (2026-09-27)
 *
 * Rost: miniaturile de card la imaginile din retea (SMB, FTP, SFTP, NFS, HTTP).
 *
 * Decodorul de imagini al Androidului stie sa citeasca doar o cale pe disc - de
 * aceea AudioUtil.fetchCoverBitmap refuza din start orice cale de retea, si de
 * aceea pozele din retea nu primeau niciodata cartonas cu poza lor.
 * VLC insa stie sa citeasca reteaua. Deci aici VLC face UN SINGUR lucru: copiaza
 * octetii fisierului intr-un fisier local. Nu decodeaza nimic, nu deschide nicio
 * redare, nu atinge nici medialibrary, nici playerul.
 *
 * Miniatura se face mai departe exact ca la pozele locale, cu citirea la scara
 * redusa (inJustDecodeBounds + inSampleSize), care nu desface niciodata poza
 * intreaga in memorie. Asa nu conteaza cat de mare e poza.
 *
 * Limita de octeti nu e pentru memorie (decodarea la scara redusa o rezolva), ci
 * ca sa nu se tragi zeci de megaocteti prin wifi pentru un cartonas de 500 de
 * pixeli.
 *****************************************************************************/

#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>
#include <jni.h>

#include <lib/libvlc_internal.h>
#include <vlc_stream.h>

#include "libvlcjni-vlcobject.h"

/* Bucata citita dintr-o data de pe retea. */
#define DAN_FETCH_CHUNK (64 * 1024)

jboolean
Java_org_videolan_libvlc_LibVLC_nativeDanFetchToFile(JNIEnv *env, jobject thiz,
                                                     jstring jurl, jstring jdest,
                                                     jlong jmaxBytes)
{
    vlcjni_object *p_obj = VLCJniObject_getInstance(env, thiz);
    if (!p_obj || !p_obj->u.p_libvlc || !p_obj->u.p_libvlc->p_libvlc_int)
        return JNI_FALSE;

    if (!jurl || !jdest || jmaxBytes <= 0)
        return JNI_FALSE;

    const char *psz_url = (*env)->GetStringUTFChars(env, jurl, 0);
    const char *psz_dest = (*env)->GetStringUTFChars(env, jdest, 0);
    jboolean b_ret = JNI_FALSE;
    stream_t *p_stream = NULL;
    FILE *p_file = NULL;
    void *p_buf = NULL;

    if (!psz_url || !psz_dest)
        goto end;

    p_stream = vlc_stream_NewURL(p_obj->u.p_libvlc->p_libvlc_int, psz_url);
    if (!p_stream)
    {
        LOGE("dan-fetch: nu s-a putut deschide %s", psz_url);
        goto end;
    }

    /* Daca sursa isi declara dimensiunea si e peste limita, nu se incepe deloc
     * descarcarea - altfel am citi degeaba pana sa aflam. */
    uint64_t i_size;
    if (vlc_stream_GetSize(p_stream, &i_size) == VLC_SUCCESS
     && i_size > (uint64_t) jmaxBytes)
    {
        LOGE("dan-fetch: %s are %llu octeti, peste limita",
             psz_url, (unsigned long long) i_size);
        goto end;
    }

    p_buf = malloc(DAN_FETCH_CHUNK);
    if (!p_buf)
        goto end;

    p_file = fopen(psz_dest, "wb");
    if (!p_file)
        goto end;

    uint64_t i_total = 0;
    for (;;)
    {
        ssize_t i_read = vlc_stream_Read(p_stream, p_buf, DAN_FETCH_CHUNK);
        if (i_read < 0)
            goto end;           /* eroare de citire */
        if (i_read == 0)
            break;              /* sfarsit de fisier */

        i_total += (uint64_t) i_read;
        if (i_total > (uint64_t) jmaxBytes)
        {
            LOGE("dan-fetch: %s depaseste limita in timpul citirii", psz_url);
            goto end;
        }

        if (fwrite(p_buf, 1, (size_t) i_read, p_file) != (size_t) i_read)
            goto end;
    }

    if (i_total == 0)
        goto end;               /* fisier gol: nu e miniatura */

    if (fclose(p_file) != 0)
    {
        p_file = NULL;
        goto end;
    }
    p_file = NULL;
    b_ret = JNI_TRUE;

end:
    if (p_file)
        fclose(p_file);
    if (p_stream)
        vlc_stream_Delete(p_stream);
    free(p_buf);

    /* Orice esec lasa in urma un fisier trunchiat, care ar fi luat drept
     * miniatura valida la urmatoarea incercare. Se sterge. */
    if (b_ret == JNI_FALSE && psz_dest)
        unlink(psz_dest);

    if (psz_url)
        (*env)->ReleaseStringUTFChars(env, jurl, psz_url);
    if (psz_dest)
        (*env)->ReleaseStringUTFChars(env, jdest, psz_dest);
    return b_ret;
}
