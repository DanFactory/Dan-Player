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

package org.videolan.vlc.util.directopen

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

private const val TAG = "VLC/DirectNetworkOpen"
private const val BACKUP_FILE_NAME = "network_candidates_backup.json"

/**
 * Plain JSON backup/recovery for the persistent network candidate cache. Room
 * (NetworkCandidateRepository) is the single active source of truth - this
 * file is only ever written as a snapshot after a successful Room write, and
 * only ever read back at startup if Room itself is empty or unreadable (see
 * NetworkCandidateCache.ensureLoaded). Never a second live database consulted
 * in parallel with Room. Never contains a password - NetworkCandidate itself
 * never carries one.
 */
object NetworkCandidateJsonBackup {

    data class Entry(val candidate: NetworkCandidate, val hasCredentials: Boolean, val lastSeen: Long)

    private fun file(context: Context) = File(context.filesDir, BACKUP_FILE_NAME)

    /** Overwrites the backup with the full current list - cheap, infrequent (only on real cache changes). */
    fun write(context: Context, entries: List<Entry>) {
        try {
            val array = JSONArray()
            entries.forEach { (candidate, hasCredentials, lastSeen) ->
                array.put(JSONObject().apply {
                    put("scheme", candidate.scheme)
                    put("userInfo", candidate.userInfo ?: JSONObject.NULL)
                    put("host", candidate.host)
                    put("port", candidate.port)
                    put("path", candidate.path)
                    put("aliases", JSONArray(candidate.aliases.toList()))
                    put("hasCredentials", hasCredentials)
                    put("lastSeen", lastSeen)
                })
            }
            file(context).writeText(array.toString())
        } catch (t: Throwable) {
            Log.i(TAG, "jsonBackup: write failed (${t.javaClass.simpleName}: ${t.message})")
        }
    }

    fun read(context: Context): List<Entry> {
        return try {
            val f = file(context)
            if (!f.exists()) return emptyList()
            val array = JSONArray(f.readText())
            (0 until array.length()).map { i ->
                val o = array.getJSONObject(i)
                val aliasesArray = o.getJSONArray("aliases")
                val candidate = NetworkCandidate(
                        scheme = o.getString("scheme"),
                        userInfo = if (o.isNull("userInfo")) null else o.getString("userInfo"),
                        host = o.getString("host"),
                        port = o.getInt("port"),
                        path = o.getString("path"),
                        aliases = (0 until aliasesArray.length()).map { j -> aliasesArray.getString(j) }.toSet()
                )
                Entry(candidate, o.getBoolean("hasCredentials"), o.getLong("lastSeen"))
            }
        } catch (t: Throwable) {
            Log.i(TAG, "jsonBackup: read failed (${t.javaClass.simpleName}: ${t.message})")
            emptyList()
        }
    }
}
