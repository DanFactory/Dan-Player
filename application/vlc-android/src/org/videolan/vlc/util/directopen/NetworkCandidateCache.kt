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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.videolan.vlc.repository.NetworkCandidateRepository
import org.videolan.vlc.repository.toCandidate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "VLC/DirectNetworkOpen"

/**
 * Thread-safe holding place for network locations discovered/verified by
 * [BackgroundNetworkScanner], read by [DirectNetworkOpenResolver]'s resolve
 * step. Only the scanner (and [DirectNetworkOpenResolver.promoteAlias] on a
 * successful resolve) ever writes here - the resolve step otherwise never
 * triggers a scan itself, matching the two-phase design.
 *
 * Persistent: [NetworkCandidateRepository] (Room) is the single active source
 * of truth, [NetworkCandidateJsonBackup] a write-after/read-on-recovery-only
 * backup (consulted ONLY when Room is empty/unreadable at [ensureLoaded] -
 * never read in parallel with Room). Entries are never wiped wholesale -
 * eviction only happens incrementally, oldest-first, past the persistence
 * layer's limit (see [NetworkCandidateRepository]). A candidate that fails a
 * one-off resolve attempt is never removed here - callers just skip it and
 * try the next one.
 */
object NetworkCandidateCache {

    private data class Meta(val hasCredentials: Boolean, val lastSeen: Long)

    private val candidates = CopyOnWriteArrayList<NetworkCandidate>()
    private val meta = ConcurrentHashMap<String, Meta>()
    private val loaded = AtomicBoolean(false)

    @Volatile
    var lastUpdated: Long = 0L
        private set

    private fun key(scheme: String, host: String, path: String) = "$scheme|${host.lowercase()}|$path"

    fun snapshot(): List<NetworkCandidate> = candidates.toList()

    fun isEmpty(): Boolean = candidates.isEmpty()

    /**
     * Warms the in-memory list from Room (falling back to, and reconstructing
     * Room from, the JSON backup if Room is empty/unreadable). Safe to call
     * from any background thread - every caller in this module already runs
     * on one (scanner's dedicated thread/IO coroutine, resolver's IO
     * dispatcher) - idempotent, only does real work once per process.
     */
    fun ensureLoaded(context: Context) {
        if (!loaded.compareAndSet(false, true)) return
        runBlocking(Dispatchers.IO) {
            val repo = NetworkCandidateRepository.getInstance(context)
            var entities = repo.getAll()
            if (entities.isEmpty()) {
                val backup = NetworkCandidateJsonBackup.read(context)
                if (backup.isNotEmpty()) {
                    Log.i(TAG, "ensureLoaded: Room empty, reconstructing ${backup.size} entries from JSON backup")
                    backup.forEach { repo.upsert(it.candidate, it.hasCredentials, it.lastSeen) }
                    entities = repo.getAll()
                }
            }
            entities.forEach { e ->
                candidates.add(e.toCandidate())
                meta[key(e.scheme, e.host, e.path)] = Meta(e.hasCredentials, e.lastSeen)
            }
            Log.i(TAG, "ensureLoaded: warmed in-memory cache with ${entities.size} persisted candidate(s)")
        }
    }

    fun addIfAbsent(context: Context, candidate: NetworkCandidate) {
        ensureLoaded(context)
        val alreadyPresent = candidates.any {
            it.scheme == candidate.scheme &&
                    it.host.equals(candidate.host, ignoreCase = true) &&
                    it.path == candidate.path
        }
        if (!alreadyPresent) candidates.add(candidate)
        lastUpdated = System.currentTimeMillis()
        persist(context, candidate)
    }

    /**
     * Records a server found by the active subnet scan ([SubnetScanner]),
     * identified by [host] (the IP that was actually TCP-probed and
     * confirmed reachable - always what a connection URI is built from),
     * with an optional [alias] (an NBNS-confirmed hostname for that same
     * IP, see [NbnsResolver] - only ever a name PROVEN by a direct protocol
     * answer from that IP, never guessed).
     *
     * If [alias] matches an identifier of an already-cached candidate
     * (e.g. a passively-discovered or previously-scanned entry known under
     * that name), [host] is merged into that candidate's alias set rather
     * than creating a second, duplicate entry for the same physical server -
     * the SAME persisted row is updated in place (its key, built from the
     * existing candidate's own host, doesn't change - only its aliases
     * column grows). Otherwise a new candidate is added with [host] as its
     * primary identifier and [alias] (if any) as its sole alias - if no
     * alias was found, the entry is kept standalone rather than invented
     * into a merge, per "if identity can't be proven, keep them separate".
     */
    fun addScanned(context: Context, host: String, alias: String?, scheme: String, port: Int) {
        ensureLoaded(context)
        if (alias != null) {
            val existingIndex = candidates.indexOfFirst { c -> c.identifiers.any { it.equals(alias, ignoreCase = true) } }
            if (existingIndex >= 0) {
                val existing = candidates[existingIndex]
                if (existing.identifiers.none { it.equals(host, ignoreCase = true) }) {
                    val updated = existing.copy(aliases = existing.aliases + host)
                    candidates[existingIndex] = updated
                    lastUpdated = System.currentTimeMillis()
                    persist(context, updated)
                } else {
                    lastUpdated = System.currentTimeMillis()
                }
                return
            }
        }
        addIfAbsent(context, NetworkCandidate(scheme, null, host, port, "", aliases = if (alias != null) setOf(alias) else emptySet()))
    }

    /**
     * Called after an Open-With resolve actually succeeded using a
     * non-primary alias form of [original] (see
     * DirectNetworkOpenResolver's alias preference/fallback) - swaps
     * [original]'s primary host for [winningHost] (moving the old host into
     * aliases) so future resolves try the proven-working form first. No-op
     * if [winningHost] is already primary or isn't a known alias of
     * [original] - never invents a new alias here.
     */
    fun promoteAlias(context: Context, original: NetworkCandidate, winningHost: String) {
        if (winningHost.equals(original.host, ignoreCase = true)) return
        if (original.aliases.none { it.equals(winningHost, ignoreCase = true) }) return
        ensureLoaded(context)
        val index = candidates.indexOfFirst {
            it.scheme == original.scheme && it.host.equals(original.host, ignoreCase = true) && it.path == original.path
        }
        val promoted = original.copy(host = winningHost, aliases = (original.aliases - winningHost) + original.host)
        if (index >= 0) candidates[index] = promoted else candidates.add(promoted)
        lastUpdated = System.currentTimeMillis()
        val oldKey = key(original.scheme, original.host, original.path)
        val hasCredentials = meta[oldKey]?.hasCredentials ?: false
        val now = System.currentTimeMillis()
        runBlocking(Dispatchers.IO) {
            NetworkCandidateRepository.getInstance(context).rekey(original, promoted, hasCredentials, now)
        }
        meta.remove(oldKey)
        meta[key(promoted.scheme, promoted.host, promoted.path)] = Meta(hasCredentials, now)
        writeJsonBackup(context)
    }

    private fun persist(context: Context, candidate: NetworkCandidate) {
        // No native API queried here for real credential presence - a non-empty
        // userInfo on the resolved URI is the only signal already available in
        // this module, kept only as a hint, never a password.
        val hasCredentials = !candidate.userInfo.isNullOrEmpty()
        val now = System.currentTimeMillis()
        meta[key(candidate.scheme, candidate.host, candidate.path)] = Meta(hasCredentials, now)
        runBlocking(Dispatchers.IO) {
            NetworkCandidateRepository.getInstance(context).upsert(candidate, hasCredentials, now)
        }
        writeJsonBackup(context)
    }

    private fun writeJsonBackup(context: Context) {
        val entries = candidates.map { c ->
            val m = meta[key(c.scheme, c.host, c.path)]
            NetworkCandidateJsonBackup.Entry(c, m?.hasCredentials ?: false, m?.lastSeen ?: System.currentTimeMillis())
        }
        NetworkCandidateJsonBackup.write(context, entries)
    }
}
