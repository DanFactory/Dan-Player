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

package org.videolan.vlc.repository

import android.content.Context
import android.database.sqlite.SQLiteException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.videolan.tools.IOScopedObject
import org.videolan.tools.SingletonHolder
import org.videolan.vlc.database.MediaDatabase
import org.videolan.vlc.database.NetworkCandidateDao
import org.videolan.vlc.mediadb.models.NetworkCandidateEntity
import org.videolan.vlc.util.directopen.NetworkCandidate

private const val MAX_NETWORK_CANDIDATES = 50

/**
 * Room-backed persistence for the Direct Network Open candidate cache. Room is
 * the single active source of truth; NetworkCandidateJsonBackup is a
 * write-after/read-on-recovery-only backup, never a second live database (see
 * NetworkCandidateCache, the only caller of this repository). A candidate that
 * fails a one-off resolve attempt is never removed here - eviction only
 * happens incrementally, oldest-first, when the entry count exceeds
 * MAX_NETWORK_CANDIDATES.
 */
class NetworkCandidateRepository(private val networkCandidateDao: NetworkCandidateDao) : IOScopedObject() {

    suspend fun getAll(): List<NetworkCandidateEntity> = withContext(Dispatchers.IO) {
        try {
            networkCandidateDao.getAll()
        } catch (e: SQLiteException) {
            emptyList()
        }
    }

    /** Upsert (REPLACE on the [scheme, host, path] key), then evict oldest entries if over the limit. */
    suspend fun upsert(candidate: NetworkCandidate, hasCredentials: Boolean, lastSeen: Long = System.currentTimeMillis()) {
        withContext(Dispatchers.IO) {
            try {
                networkCandidateDao.insert(candidate.toEntity(hasCredentials, lastSeen))
                evictOldestIfOverLimit()
            } catch (e: SQLiteException) { }
        }
    }

    /**
     * Moves a candidate from its current [scheme, host, path] key to a new one
     * (host swapped for a proven alias) - used when a resolve succeeded via an
     * alias form so future resolves try that form first. Primary key changes,
     * so this is a delete-then-insert, not a REPLACE.
     */
    suspend fun rekey(old: NetworkCandidate, new: NetworkCandidate, hasCredentials: Boolean, lastSeen: Long = System.currentTimeMillis()) {
        withContext(Dispatchers.IO) {
            try {
                networkCandidateDao.delete(old.scheme, old.host, old.path)
                networkCandidateDao.insert(new.toEntity(hasCredentials, lastSeen))
            } catch (e: SQLiteException) { }
        }
    }

    private fun evictOldestIfOverLimit(limit: Int = MAX_NETWORK_CANDIDATES) {
        val overBy = networkCandidateDao.count() - limit
        if (overBy > 0) {
            networkCandidateDao.getOldest(overBy).forEach { networkCandidateDao.delete(it.scheme, it.host, it.path) }
        }
    }

    companion object : SingletonHolder<NetworkCandidateRepository, Context>({ NetworkCandidateRepository(MediaDatabase.getInstance(it).networkCandidateDao()) })
}

private fun NetworkCandidate.toEntity(hasCredentials: Boolean, lastSeen: Long) = NetworkCandidateEntity(
        scheme = scheme, host = host, path = path, userInfo = userInfo, port = port,
        aliases = aliases, hasCredentials = hasCredentials, lastSeen = lastSeen
)

fun NetworkCandidateEntity.toCandidate() = NetworkCandidate(
        scheme = scheme, userInfo = userInfo, host = host, port = port, path = path, aliases = aliases
)
