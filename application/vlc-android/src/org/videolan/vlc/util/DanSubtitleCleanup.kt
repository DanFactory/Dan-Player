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

package org.videolan.vlc.util

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.content.edit
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.medialibrary.interfaces.media.Playlist
import org.videolan.resources.AppContextProvider
import org.videolan.resources.util.waitForML
import org.videolan.tools.PLAYBACK_HISTORY
import org.videolan.tools.Settings
import org.videolan.vlc.database.MediaDatabase
import org.videolan.vlc.media.PlaylistManager
import org.videolan.vlc.util.DanSubtitleCleanupRules.Item
import org.videolan.vlc.util.DanSubtitleCleanupRules.Sub
import java.io.File

/**
 * Dan (2026-12-28): subtitrarea DESCARCATA traieste cat timp filmul ei e in istoric (ultimele 100) sau intr-un
 * playlist. Cand a iesit din amandoua se sterge fisierul si legatura.
 * Cand: la pornirea programului (dupa ce biblioteca e gata si nu ruleaza nimic), la Reset / scoaterea cardului si la
 * "Sterge istoricul". La nesiguranta se PASTREAZA: film pornit sau in PIP, istoric oprit ori gol, disc scos, film care
 * n-a avut niciodata card (ex. dintr-un .m3u), eroare de citire. Subtitrarile de langa film nu se ating niciodata.
 */
object DanSubtitleCleanup {
    private const val TAG = "DanSubtitleCleanup"
    private const val PREFS = "dan_subtitle_cleanup"
    private const val SEEN = "seen"
    private const val CLEARED = "history_cleared"

    private val mutex = Mutex()
    private fun prefs() = AppContextProvider.appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun seen(): Set<String> = prefs().getStringSet(SEEN, null)?.toSet() ?: emptySet()

    /** La pornire. */
    suspend fun atStartup() {
        waitForML()
        do {
            delay(15_000L)
            while (PlaylistManager.hasMedia()) delay(30_000L)
            delay(10_000L)   // pozitia filmului abia oprit se scrie in istoric pe alt fir
        } while (PlaylistManager.hasMedia())
        sweep()
    }

    /** Filmul a iesit din istoric la cererea utilizatorului (sau ruleaza incognito, deci nu intra deloc). */
    suspend fun mediaLeft(mediaPath: String?, sweepNow: Boolean = true) {
        if (mediaPath.isNullOrEmpty()) return
        withContext(Dispatchers.IO) { mutex.withLock { prefs().edit { putStringSet(SEEN, seen() + mediaPath) } } }
        if (sweepNow) sweep(mediaPath)
    }

    /** "Sterge istoricul". Cu un film pornit ramane notat pentru urmatoarea pornire. */
    suspend fun historyCleared() {
        withContext(Dispatchers.IO) { mutex.withLock { prefs().edit { putBoolean(CLEARED, true) } } }
        sweep()
    }

    /** @param only doar subtitrarile acestui film (Reset); null = toate */
    private suspend fun sweep(only: String? = null) = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                doSweep(only)
            } catch (e: Exception) {
                Log.w(TAG, "nothing more deleted", e)
            }
        }
    }

    private fun MediaWrapper.toItem() = Item(uri?.path, fileName, !isPresent || uri?.scheme == "missing")

    private fun canonical(path: String) = File(Uri.decode(path.removePrefix("file://"))).canonicalPath

    private fun doSweep(only: String?) {
        val context = AppContextProvider.appContext
        if (!Settings.getInstance(context).getBoolean(PLAYBACK_HISTORY, true)) return
        val ownDir = (context.getExternalFilesDir(null) ?: return).canonicalPath + File.separator
        val db = MediaDatabase.getInstance(context)
        val dao = db.externalSubDao()
        val own = dao.getAll().map { Sub(it.mediaPath, it.idSubtitle, canonical(it.subtitlePath)) }.filter { it.file.startsWith(ownDir) }
        val cleared = only == null && prefs().getBoolean(CLEARED, false)
        val subs = if (only == null) own else own.filter { it.mediaPath == only }
        if (subs.isEmpty()) {
            if (only == null) prefs().edit { remove(SEEN).remove(CLEARED) }
            return
        }

        val ml = Medialibrary.getInstance()
        if (!ml.isStarted) return
        val history = ml.history(Medialibrary.HISTORY_TYPE_GLOBAL)?.filterNotNull()?.map { it.toItem() } ?: return
        if (history.isEmpty() && !cleared && only == null) return
        val paths = subs.mapTo(HashSet()) { it.mediaPath }
        val kept = paths.filterTo(HashSet()) { DanSubtitleCleanupRules.matches(it, history) }
        if (kept.size < paths.size) for (playlist in ml.getPlaylists(Playlist.Type.All, Medialibrary.SORT_DEFAULT, false, true, false) ?: return) {
            val tracks = playlist.getTracks(true, false)?.filterNotNull()?.map { it.toItem() } ?: return
            if (tracks.isEmpty() && playlist.tracksCount > 0) return
            paths.filterTo(kept) { DanSubtitleCleanupRules.matches(it, tracks) }
        }
        val known = seen() + kept
        if (!cleared) prefs().edit { putStringSet(SEEN, if (only == null) known intersect own.mapTo(HashSet()) { it.mediaPath } else known) }

        // Filmele scanate de pe un disc scos sunt ascunse din istoric, nu iesite din el.
        if (DanSubtitleCleanupRules.toDelete(subs, kept, known, cleared).isNotEmpty() && only == null && !cleared) {
            val missing = ml.getPagedVideos(Medialibrary.SORT_DEFAULT, false, true, false, 0, 0)?.filterNotNull()?.map { it.toItem() }?.filter { it.missing } ?: return
            paths.filterTo(kept) { DanSubtitleCleanupRules.matches(it, missing) }
        }

        val linked = db.slaveDao().getAllUris().mapNotNullTo(HashSet()) { uri -> uri.toUri().takeIf { it.scheme == null || it.scheme == "file" }?.let { runCatching { canonical(uri) }.getOrNull() } }
        val remaining = own.toMutableList()
        for (sub in DanSubtitleCleanupRules.toDelete(subs, kept, known, cleared)) {
            if (PlaylistManager.hasMedia()) return
            dao.delete(sub.mediaPath, sub.id)
            remaining.remove(sub)
            if (DanSubtitleCleanupRules.fileUnused(sub.file, remaining, linked)) File(sub.file).delete()
        }
        if (cleared) prefs().edit { remove(CLEARED) }
    }
}
