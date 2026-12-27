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
 * dan_vp9_hdr.h: Dan (2026-12-11) - VP9 HDR sau SDR, citit din FLUX (antetul cadrului-cheie).
 * O SINGURA functie, folosita peste tot (fara copii - regula din CITESTE BUILD).
 * La VP9 fluxul nu poarta transferul (PQ/HLG), dar poarta adancimea si spatiul de culoare:
 *   HDR cere 10/12 biti (profil 2/3) si BT.2020; 8 biti sau alt spatiu de culoare = SIGUR SDR.
 *****************************************************************************/
#ifndef DAN_VP9_HDR_H
#define DAN_VP9_HDR_H

#include <stdint.h>
#include <stddef.h>

typedef struct { const uint8_t *p; size_t n; size_t bit; } dan_vp9_bits_t;

/* urmatorul bit, -1 la capatul datelor */
static inline int dan_vp9_bit(dan_vp9_bits_t *b)
{
    if (b->bit >= b->n * 8) return -1;
    const int v = (b->p[b->bit / 8] >> (7 - (b->bit % 8))) & 1;
    b->bit++;
    return v;
}

/* 1 = poate fi HDR (10/12 biti si BT.2020 / spatiu necunoscut), 0 = SIGUR SDR,
 * -1 = nu se poate sti (nu e cadru-cheie / date insuficiente). */
static inline int dan_vp9_keyframe_hdr(const uint8_t *p, size_t n)
{
    if (p == NULL || n < 4) return -1;
    dan_vp9_bits_t b = { p, n, 0 };
    const int m1 = dan_vp9_bit(&b), m0 = dan_vp9_bit(&b);
    if (m1 != 1 || m0 != 0) return -1;                 /* frame_marker = 2 */
    const int pl = dan_vp9_bit(&b), ph = dan_vp9_bit(&b);
    if (pl < 0 || ph < 0) return -1;
    const int profile = (ph << 1) | pl;
    if (profile == 3 && dan_vp9_bit(&b) < 0) return -1; /* reserved_zero */
    if (dan_vp9_bit(&b) != 0) return -1;               /* show_existing_frame */
    if (dan_vp9_bit(&b) != 0) return -1;               /* frame_type: 0 = cadru-cheie */
    if (dan_vp9_bit(&b) < 0 || dan_vp9_bit(&b) < 0) return -1;   /* show_frame, error_resilient_mode */
    uint32_t sync = 0;
    for (int i = 0; i < 24; i++)
    {
        const int v = dan_vp9_bit(&b);
        if (v < 0) return -1;
        sync = (sync << 1) | (uint32_t) v;
    }
    if (sync != 0x498342) return -1;                   /* frame_sync_code */
    int bitdepth = 8;
    if (profile >= 2)
    {
        const int t = dan_vp9_bit(&b);
        if (t < 0) return -1;
        bitdepth = t ? 12 : 10;
    }
    int cs = 0;
    for (int i = 0; i < 3; i++)
    {
        const int v = dan_vp9_bit(&b);
        if (v < 0) return -1;
        cs = (cs << 1) | v;
    }
    if (bitdepth == 8) return 0;                       /* 8 biti: niciodata HDR */
    /* color_space: 0 necunoscut, 1 BT.601, 2 BT.709, 3 SMPTE-170, 4 SMPTE-240, 5 BT.2020, 6 rezervat, 7 sRGB */
    /* Dan (2026-12-23): DOAR BT.2020 scris in flux = HDR. Necunoscut / rezervat = SDR (filmele SDR pe 10 biti sunt
     * peste tot; un VP9 HDR fara BT.2020 nu e un caz cunoscut - regula prudenta din 11.12 nu avea niciun caz). */
    if (cs == 5) return 1;
    return 0;
}

#endif
