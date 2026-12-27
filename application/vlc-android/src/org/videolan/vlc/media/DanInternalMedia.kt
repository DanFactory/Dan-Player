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

package org.videolan.vlc.media

import android.os.Environment
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.medialibrary.interfaces.media.MediaWrapper

/**
 * Dan (2026-12-11): lista "media" (tot ce e pe MEMORIA INTERNA, video + audio) - aici, in player, ca s-o
 * poata reface si modul izolat (cardul din History, Resetarea), nu doar ecranul de playlist din TV.
 * NU e playlist in biblioteca (nu scrie nimic in ea) - vezi DanInternalMediaItem.
 *
 * ISOLATED_ID = numarul rezervat cu care "media" intra in modul izolat (doar pe TV). Pozitiv (modul izolat
 * cere > 0) si urias, ca sa nu se ciocneasca niciodata cu un playlist real din biblioteca.
 * Izolarea ramane conditionata de setare (PlaylistManager.playlistIsolated) - oprita = "media" normal.
 */
object DanInternalMedia {
    const val ISOLATED_ID = 9_000_000_000_000_009_001L

    private val INTERNAL_ROOTS = listOfNotNull(
            runCatching { Environment.getExternalStorageDirectory()?.absolutePath }.getOrNull(),
            "/storage/emulated/0",
            "/sdcard")

    fun isOnInternalStorage(media: MediaWrapper): Boolean {
        val uri = media.uri ?: return false
        if (uri.scheme != null && uri.scheme != "file") return false
        val path = uri.path ?: return false
        return INTERNAL_ROOTS.any { path.startsWith(it) }
    }

    /** Piesele "media" - interogare completa a bibliotecii; de apelat pe un fir de fundal. */
    fun tracks(): Array<MediaWrapper> {
        val ml = Medialibrary.getInstance()
        if (!ml.isStarted) return Medialibrary.EMPTY_COLLECTION
        return (ml.videos + ml.audio).filter { isOnInternalStorage(it) }.toTypedArray()
    }
}
