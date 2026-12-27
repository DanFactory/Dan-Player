/*****************************************************************************
 * dan_hdr.h: Dan Player Universal - stare HDR unica a redarii curente
 *****************************************************************************
 * Copyright (C) 2026 Daniel Iorga
 *
 * Subsistem GENERIC (zero cunostinte despre GPU/SoC/device) care raspunde la
 * intrebarea "ce e continutul" - NU "ce poate device-ul".
 *
 * Motivatie: informatia HDR ajunge din surse multiple, la momente diferite:
 *   - container (colr/Colour) - la deschiderea input-ului, DAR poate minti;
 *   - packetizer (SPS/OBU)    - rar (doar cand se instantiaza);
 *   - MediaCodec (color_*)    - ADEVARUL din bitstream, dar dupa primele cadre.
 * Layer 1 (opengl/display.c) alege calea de vout o SINGURA data, la Open(),
 * inainte ca MediaCodec sa porneasca. Layer 2 (converter_android_adjust.c)
 * reevalueaza per cadru. Ambele citesc aceeasi variabila publicata aici.
 *
 * Stocare: variabila VLC_VAR_INTEGER "dan-hdr-kind" pe obiectul libvlc
 * (mereu pe lantul de mostenire din vout si glconv). Resetata la baseline-ul
 * din container la fiecare OpenDecoder (mediacodec.c) => fara valoare stale
 * intre filme. Regula MONOTONA in timpul unei redari: valoarea poate DOAR
 * urca (o sursa mai buna corecteaza SDR->HDR), niciodata cobori - asa cazul
 * "MediaCodec raporteaza gresit SDR la a 3-a rulare" nu strica redarea.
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
 *****************************************************************************/

#ifndef DAN_HDR_H
#define DAN_HDR_H

#include <vlc_common.h>
#include <vlc_es.h>
#include <vlc_variables.h>

#define DAN_HDR_KIND_VAR "dan-hdr-kind"

/* Dan Player Universal (2026-11-22) - 1B: filmele SIGUR SDR ocolesc conversia (gles2) pe
 * setarile SDR/SDRD/SDRD2 cu "Setari imagine HW" oprit (--dan-tonemap-only).
 * DAN_SRC_SDR_VAR: 1 = continut SIGUR SDR (parametrii fluxului cititi si fara PQ/HLG/BT.2020,
 *   sau codec care nu poate purta HDR); 0 = HDR sau nesigur (-> gles2, ca inainte).
 *   Publicat de mediacodec.c la deschidere, INAINTE de crearea afisarii; citit de
 *   opengl/display.c (Layer 1). */
#define DAN_SRC_SDR_VAR "dan-src-sdr"

/* Dan (2026-12-16, varianta E): fereastra PIP OpenGL ("dan-pip-view-win" = 2) - drumul ales de afisajul deschis in ea
 * (1 = afisajul normal, film sigur SDR; 0 = gles2 / PIP OpenGL; lipsa = nestiut). Scris de DanPipSepDecide
 * (android/display.c) si de decizia gles2 fortat (opengl/display.c). video_output.c refoloseste afisajul de la filmul
 * anterior DOAR daca filmul nou cere acelasi drum. */
#define DAN_PIP_SEP_DIRECT_VAR "dan-pip-sep-direct"

/* Dan (2026-12-16, varianta E): cerere O SINGURA DATA de redecizie a afisajului din fereastra PIP OpenGL - pusa de
 * mediacodec.c cand primul cadru-cheie VP9 arata un film SIGUR SDR dupa ce afisajul se deschisese pe gles2 (containerul
 * nu spunea nimic). decoder.c o consuma (o sterge) si cere afisajul din nou -> decizia se reface cu informatia noua. */
#define DAN_PIP_SEP_REDECIDE_VAR "dan-pip-sep-redecide"

/* Dan (2026-11-22): drumul ales de afisarea deschisa pe --dan-tonemap-only (1 = direct,
 * 0 = conversie gles2). video_output.c refoloseste afisarea de la filmul anterior DOAR daca
 * filmul nou cere acelasi drum (altfel un HDR dupa un SDR ar ramane neconvertit). */
#define DAN_VOUT_DIRECT_VAR "dan-vout-direct"

/* Dan (2026-12-27): functiile de imagine (Setari imagine, claritate) merg DOAR pana la 1080p (+2%, pt 1920x1088). */
/* Dan (2026-12-27): glisorul "Rezolutia maxima" de sub bifa "Activeaza pana la 4K": filmul incape in rama 16:9 de i_p linii, pe fiecare
 * latura (+2%)? 1300 = 2311x1300. Filmele verticale: latura lunga / scurta. 2160 (implicit) = tot pana la 4096x2160, ca inainte. */
static inline bool
dan_over_frame(unsigned w, unsigned h, int64_t i_p)
{
    if ((uint64_t) w * h <= (uint64_t) 1920 * 1080 * 102 / 100)
        return false;
    if (i_p <= 0 || i_p >= 2160)
        return (uint64_t) w * h > (uint64_t) 4096 * 2160 * 102 / 100;
    const uint64_t i_long = w > h ? w : h, i_short = w > h ? h : w;
    return i_long * 900 > (uint64_t) i_p * 1600 * 102 / 100 || i_short * 100 > (uint64_t) i_p * 102;
}

static inline bool
dan_over_1080p(vlc_object_t *obj, const video_format_t *v)
{
    /* bifa "Activeaza pana la 4K" (--dan-hw-force4k): limita urca la rezolutia glisorului (--dan-hw-max-p) */
    if (var_InheritBool(obj, "dan-hw-force4k"))
        return dan_over_frame(v->i_visible_width, v->i_visible_height, var_InheritInteger(obj, "dan-hw-max-p"));
    return (uint64_t) v->i_visible_width * v->i_visible_height > (uint64_t) 1920 * 1080 * 102 / 100;
}

static inline int
dan_var_get_int(vlc_object_t *p_obj, const char *psz_name, int i_default)
{
    return var_Type(p_obj, psz_name) != 0 ? (int) var_GetInteger(p_obj, psz_name)
                                          : i_default;
}

static inline void
dan_var_set_int(vlc_object_t *p_obj, const char *psz_name, int i_value)
{
    if (var_Type(p_obj, psz_name) == 0)
        var_Create(p_obj, psz_name, VLC_VAR_INTEGER);
    var_SetInteger(p_obj, psz_name, i_value);
}

/* Ordinea conteaza: comparatia monotona foloseste valoarea numerica.
 * SDR_WIDE_GAMUT = BT.2020 primaries + transfer SDR: continut legitim, NU e HDR
 * si NU e SDR clasic. Pentru alegerea caii de vout se trateaza ca HDR (nu
 * supravietuieste unei suprafete EGL 8-bit sRGB). Pentru tone-map se trateaza
 * ca SDR (n-are ce tone-mapa). */
enum dan_hdr_kind
{
    DAN_HDR_SDR        = 0,
    DAN_HDR_SDR_WIDE   = 1,
    DAN_HDR_HLG        = 2,
    DAN_HDR_PQ         = 3,
};

/* Clasificare dintr-o pereche (transfer, primaries) VLC. Folosita atat de
 * display.c (din vd->fmt) cat si de mediacodec.c (din fmt_in.video pentru
 * baseline, si din color_* MediaCodec mapate la enum VLC). */
static inline int
dan_hdr_classify(video_transfer_func_t transfer,
                 video_color_primaries_t primaries)
{
    if (transfer == TRANSFER_FUNC_SMPTE_ST2084)
        return DAN_HDR_PQ;
    if (transfer == TRANSFER_FUNC_HLG)
        return DAN_HDR_HLG;
    if (primaries == COLOR_PRIMARIES_BT2020)
        return DAN_HDR_SDR_WIDE;
    return DAN_HDR_SDR;
}

/* Continutul NU trebuie sa treaca printr-o suprafata EGL 8-bit sRGB (gles2)
 * decat daca se face conversie explicita. */
static inline bool
dan_hdr_kind_wide(int kind)
{
    return kind >= DAN_HDR_SDR_WIDE;
}

/* Doar PQ/HLG au ce tone-mapa (SDR_WIDE_GAMUT nu). */
static inline bool
dan_hdr_kind_tonemappable(int kind)
{
    return kind == DAN_HDR_HLG || kind == DAN_HDR_PQ;
}

#endif /* DAN_HDR_H */
