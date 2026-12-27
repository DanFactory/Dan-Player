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

package org.videolan.resources.util

import org.videolan.medialibrary.interfaces.media.MediaWrapper
import java.util.concurrent.ConcurrentHashMap

/**
 * Dan (2026-12-13): memoria antetului video al fiecarui film ("fourcc:hex", anuntat de motor - es_out.c "dan-video-hdr").
 * - In memoria SESIUNII (RAM, pe adresa filmului): pentru orice film, si in Incognito / DNO - nu lasa nimic pe disc.
 * - In BIBLIOTECA (META_DAN_VIDEO_HDR, langa pozitie / butonul HW-SW / subtitrari): doar in afara Incognito / DNO.
 * La deschidere antetul e dat motorului (":dan-video-hdr-in"), care il foloseste DOAR daca pista n-are alt antet.
 */
object DanVideoHdrMemory {
    private val session = ConcurrentHashMap<String, String>()

    /** Antetul tinut minte pentru film (sesiune, apoi biblioteca); null = nimic. De apelat pe un fir de fundal. */
    fun get(mw: MediaWrapper?): String? {
        val uri = mw?.uri?.toString() ?: return null
        session[uri]?.let { return it }
        if (mw.id <= 0L) return null
        return try { mw.getMetaString(MediaWrapper.META_DAN_VIDEO_HDR)?.takeIf { it.length > 6 } } catch (e: Throwable) { null }
    }

    /** Tine minte antetul filmului; [savedOnDisk] = false in Incognito / DNO (doar sesiunea). De apelat pe un fir de fundal. */
    fun remember(mw: MediaWrapper?, hdr: String?, savedOnDisk: Boolean) {
        val uri = mw?.uri?.toString() ?: return
        if (hdr.isNullOrEmpty() || hdr.length <= 6 || hdr.length > 8200) return
        if (session[uri] == hdr && !savedOnDisk) return
        session[uri] = hdr
        if (savedOnDisk && mw.id > 0L) {
            try {
                if (mw.getMetaString(MediaWrapper.META_DAN_VIDEO_HDR) != hdr)
                    mw.setStringMeta(MediaWrapper.META_DAN_VIDEO_HDR, hdr)
            } catch (e: Throwable) { }
        }
    }
}
