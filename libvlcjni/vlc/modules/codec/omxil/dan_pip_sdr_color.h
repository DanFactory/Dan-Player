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

/* Dan (2026-12-04): "PIP SDR 2" - rescrierea culorilor din antetul fluxului (dan_pip_sdr_color.c).
 * HEVC: daca intoarce true si *pp_out != NULL -> blocul nou (malloc, de eliberat). AV1: rescris pe loc. */
#ifndef DAN_PIP_SDR_COLOR_H
#define DAN_PIP_SDR_COLOR_H
#include <vlc_common.h>
bool DanPipSdr_RewriteColour(vlc_fourcc_t i_codec, uint8_t *p, size_t n,
                             uint8_t **pp_out, size_t *pi_out);
#endif
