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
 * dan_hw_profile_mem.h: Dan (2026-12-04, R1) - regula universala "nedeclarat = se incearca pe hardware"
 *****************************************************************************
 * Daca niciun decodor hardware nu declara profilul filmului (H264/HEVC), se incearca totusi decodorul
 * hardware de acel tip (mediacodec_jni.c). Rezultatul (merge / nu merge) e tinut minte per box, per
 * (tip + profil), in variabila libvlc "dan-hw-profile-mem" (sir "video/avc:110=1;video/hevc:2=0;").
 * Aplicatia o da la pornire din setari si o salveaza inapoi. 1 = direct HW, 0 = direct SW, lipsa = se incearca.
 *****************************************************************************/
#ifndef DAN_HW_PROFILE_MEM_H
#define DAN_HW_PROFILE_MEM_H

#include <stdio.h>
#include <string.h>
#include <stdlib.h>
#include <vlc_common.h>
#include <vlc_variables.h>

#define DAN_HW_PROFILE_MEM_VAR "dan-hw-profile-mem"

/* -1 = necunoscut, 0 = nu merge, 1 = merge */
static inline int DanHwProfileMemGet(vlc_object_t *p_libvlc, const char *psz_mime, int i_profile)
{
    if (!psz_mime || var_Type(p_libvlc, DAN_HW_PROFILE_MEM_VAR) == 0)
        return -1;
    char *psz = var_GetString(p_libvlc, DAN_HW_PROFILE_MEM_VAR);
    if (!psz)
        return -1;
    char key[96];
    snprintf(key, sizeof(key), "%s:%d=", psz_mime, i_profile);
    int r = -1;
    const char *p = strstr(psz, key);
    if (p && (p == psz || p[-1] == ';'))
    {
        const char c = p[strlen(key)];
        r = c == '1' ? 1 : c == '0' ? 0 : -1;
    }
    free(psz);
    return r;
}

static inline void DanHwProfileMemSet(vlc_object_t *p_libvlc, const char *psz_mime, int i_profile, bool b_ok)
{
    if (!psz_mime)
        return;
    if (var_Type(p_libvlc, DAN_HW_PROFILE_MEM_VAR) == 0)
        var_Create(p_libvlc, DAN_HW_PROFILE_MEM_VAR, VLC_VAR_STRING);
    char *psz = var_GetString(p_libvlc, DAN_HW_PROFILE_MEM_VAR);
    char key[96];
    snprintf(key, sizeof(key), "%s:%d=", psz_mime, i_profile);
    const size_t i_len = psz ? strlen(psz) : 0;
    char *out = malloc(i_len + sizeof(key) + 4);
    if (!out) { free(psz); return; }
    size_t o = 0;
    /* copiaza toate intrarile, in afara de cea veche pentru aceeasi cheie */
    const char *p = psz ? psz : "";
    while (*p)
    {
        const char *e = strchr(p, ';');
        const size_t n = e ? (size_t)(e - p) : strlen(p);
        if (n > 0 && strncmp(p, key, strlen(key)) != 0)
        {
            memcpy(&out[o], p, n);
            o += n;
            out[o++] = ';';
        }
        p += n + (e ? 1 : 0);
    }
    o += sprintf(&out[o], "%s%c;", key, b_ok ? '1' : '0');
    out[o] = '\0';
    var_SetString(p_libvlc, DAN_HW_PROFILE_MEM_VAR, out);
    free(out);
    free(psz);
}

#endif
