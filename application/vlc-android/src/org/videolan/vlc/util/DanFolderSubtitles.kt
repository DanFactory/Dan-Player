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
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.videolan.libvlc.Media
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.resources.VLCInstance
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * Dan (2026-11-24): subtitrarea externa a unui film din RETEA, cand filmul porneste fara ea
 * (din playlist, History, lista reluata - filmul vine din biblioteca, fara nimic legat).
 *
 * Pe server, motorul leaga .srt-ul de film DOAR la citirea folderului (item.c, rdh_attach_slaves,
 * cu optiunea ":dan-keep-slave-nodes" - acelasi mecanism ca file manager-ul); cautarea proprie a
 * VLC la redare merge doar local. Aici se citeste folderul filmului exact ca in file manager si se
 * iau subtitrarile legate de film. Un folder se citeste o singura data la 10 minute (toate filmele
 * dintr-un playlist din acelasi folder iau subtitrarea din memorie).
 */
object DanFolderSubtitles {

    private const val TTL_MS = 10 * 60 * 1000L
    private const val PARSE_TIMEOUT_MS = 20000

    private class Entry(val at: Long, val slaves: Map<String, List<IMedia.Slave>>)
    private val cache = ConcurrentHashMap<String, Entry>()
    private val mutex = Mutex()

    /** Filmele locale isi cauta singure subtitrarea in VLC; doar reteaua are nevoie de asta. */
    fun isNetwork(uri: Uri?): Boolean {
        val scheme = uri?.scheme?.lowercase() ?: return false
        return scheme != "file" && scheme != "content" && scheme != "fd"
    }

    private fun cached(folderKey: String): Map<String, List<IMedia.Slave>>? {
        val e = cache[folderKey] ?: return null
        if (SystemClock.elapsedRealtime() - e.at > TTL_MS) { cache.remove(folderKey); return null }
        return e.slaves
    }

    /** Subtitrarile legate de [film] in folderul lui (lista goala daca nu are). */
    suspend fun find(context: Context, film: Uri): List<IMedia.Slave> {
        val filmKey = Uri.decode(film.toString())
        val folder = film.toString().substringBeforeLast('/', "")
        if (!folder.contains("://") || folder.endsWith("://")) return emptyList()
        val folderKey = Uri.decode(folder)
        cached(folderKey)?.let { return it[filmKey].orEmpty() }
        return mutex.withLock {
            var map = cached(folderKey)
            // Un esec (SMB ocupat de pornirea filmului / generatorul de poze) NU se memoreaza:
            // se reincearca de 3 ori, la 4 s distanta.
            var tries = 0
            while (map == null && tries < 3) {
                if (tries > 0) kotlinx.coroutines.delay(4000)
                map = parseFolder(context, Uri.parse(folder))
                tries++
            }
            if (map != null) cache[folderKey] = Entry(SystemClock.elapsedRealtime(), map)
            map?.get(filmKey).orEmpty()
        }
    }

    /** null = citirea folderului a esuat (nu se memoreaza). */
    private suspend fun parseFolder(context: Context, folderUri: Uri): Map<String, List<IMedia.Slave>>? = withContext(Dispatchers.IO) {
        val media = Media(VLCInstance.getInstance(context), folderUri)
        media.addOption(":dan-keep-slave-nodes")
        try {
            val done = suspendCancellableCoroutine<Boolean> { cont ->
                media.setEventListener { event ->
                    if (event.type == IMedia.Event.ParsedChanged && cont.isActive)
                        cont.resume(event.parsedStatus == IMedia.ParsedStatus.Done)
                }
                if (!media.parseAsync(IMedia.Parse.ParseNetwork, PARSE_TIMEOUT_MS) && cont.isActive) cont.resume(false)
            }
            media.setEventListener(null)
            if (!done) return@withContext null
            val result = HashMap<String, List<IMedia.Slave>>()
            val list = media.subItems()
            for (i in 0 until list.count) {
                val sub = list.getMediaAt(i) ?: continue
                val slaves = sub.slaves
                if (slaves != null && slaves.isNotEmpty()) sub.uri?.let { result[Uri.decode(it.toString())] = slaves.toList() }
                sub.release()
            }
            list.release()
            result
        } catch (e: Exception) {
            null
        } finally {
            media.release()
        }
    }
}
