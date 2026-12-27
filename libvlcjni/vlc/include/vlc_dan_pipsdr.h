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
 * vlc_dan_pipsdr.h: Dan (2026-12-06) - formula de culoare PIP SDR, UN SINGUR LOC
 *****************************************************************************
 * Folosita de:
 *  - shaderul PIP SDR (modules/video_output/opengl/converter_android.c)
 *  - pozele filmelor HDR facute de VLC (modules/video_output/vmem.c, generatorul de miniaturi)
 * Schimbi aici -> se schimba si PIP SDR si pozele. Valorile sunt scrise cu punct zecimal
 * (intra ca text in shader).
 *
 * Lantul: gamma -> contrast (in jurul lui 0,5) -> saturatie (fata de luma BT.709) -> taiere 0..1.
 *****************************************************************************/
#ifndef VLC_DAN_PIPSDR_H
#define VLC_DAN_PIPSDR_H

#define DAN_PIPSDR_GAMMA      0.775
#define DAN_PIPSDR_CONTRAST   1.35
#define DAN_PIPSDR_SATURATION 2.0

/* Dan (2026-12-06): pozele filmelor HDR (miniaturi + carduri History) - formula SEPARATA de PIP SDR:
 * pe poza statica aceleasi valori aratau altfel. Colorit +50% (saturatie x1,5). */
#define DAN_THUMB_GAMMA       0.775
#define DAN_THUMB_CONTRAST    1.33   /* Dan 06.12: x1,33 (PIP SDR ramane x1,35) */
#define DAN_THUMB_SATURATION  1.45  /* Dan 07.12: colorit +45% */

#define DAN_PIPSDR_STR_(x) #x
#define DAN_PIPSDR_STR(x)  DAN_PIPSDR_STR_(x)

#endif
