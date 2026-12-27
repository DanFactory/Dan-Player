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
import android.net.Uri
import android.os.Bundle
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import org.videolan.medialibrary.MLServiceLocator
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.tools.KEY_DIRECT_NETWORK_OPEN
import org.videolan.tools.Settings
import org.videolan.vlc.repository.BrowserFavRepository

private const val TAG = "VLC/DirectNetworkOpen"
// Dan (2026-12-06): 3 s + 3 s more if not done yet (was 3000)
private const val RESOLVE_BUDGET_MS = 6000
// Dan (2026-12-06): parallel reachability check at open time - same TCP check/timeout as SubnetScanner
private const val REACH_PROBE_TIMEOUT_MS = 500
private val IPV4_FORM = Regex("""(?:\d{1,3}\.){3}\d{1,3}""")

/**
 * Single public entry point for "Direct Network Opening": given an opaque
 * incoming [Uri] from another app (content:// or a local proxy URI), tries
 * to recognize the real network location behind it and resolve it to a
 * [MediaWrapper] this app can hand straight to `MediaUtils.openMedia()` -
 * the exact same entry point normal network browsing uses once a file is
 * clicked - instead of going through whatever slow/fragile proxy handed it
 * to us.
 *
 * Tries already-configured favorites first, then whatever
 * [BackgroundNetworkScanner] has already put in [NetworkCandidateCache] by
 * this point - it never waits for a fresh scan, it only ever reads what's
 * already there. Candidate/share selection is text-only (see
 * [CandidateMatcher.findMatch]) - no network call happens for that step.
 * The actual file resolution then browses the matched share's root via
 * [CandidateMatcher.resolveMedia], so the returned [MediaWrapper] carries
 * whatever libVLC's own directory-listing already paired with it (external
 * subtitles, etc.) - identical to what a person browsing to the file by
 * hand would get. Falls back to a bare, text-resolved [MediaWrapper] (no
 * slaves, but still playable - same as before this mechanism existed) if
 * the browse/match doesn't succeed within budget.
 *
 * On failure (nothing recognized, or no candidate matches at all) this
 * returns null. The caller is responsible for NOT silently falling back to
 * indirect opening when the feature is enabled - direct-only means
 * direct-only, see [org.videolan.vlc.StartActivity].
 *
 * This is the ONLY point where this module touches the rest of the app: it
 * hands back a resolved [MediaWrapper] to whatever already calls
 * MediaUtils.openMedia() / openMediaNoUi() - it never reaches into
 * PlayerController, AR/subtitle code, or native decoding.
 */
object DirectNetworkOpenResolver {

    suspend fun tryResolve(context: Context, incoming: Uri?, extras: Bundle? = null): MediaWrapper? {
        if (!Settings.getInstance(context).getBoolean(KEY_DIRECT_NETWORK_OPEN, false)) {
            Log.i(TAG, "tryResolve: feature disabled, skipping")
            return null
        }
        if (incoming == null) {
            Log.i(TAG, "tryResolve: null incoming uri, skipping")
            return null
        }

        val start = System.currentTimeMillis()
        val result = withTimeoutOrNull(RESOLVE_BUDGET_MS.toLong()) {
            resolveInternal(context, incoming, extras)
        }
        val elapsed = System.currentTimeMillis() - start
        if (result == null) {
            Log.i(TAG, "tryResolve: no match (elapsed=${elapsed}ms, budget=${RESOLVE_BUDGET_MS}ms)")
        } else {
            Log.i(TAG, "tryResolve: resolved to ${result.uri} (elapsed=${elapsed}ms)")
        }
        return result
    }

    private suspend fun resolveInternal(context: Context, incoming: Uri, extras: Bundle?): MediaWrapper? {
        // Extras first: when a manager volunteers the real location alongside an
        // opaque proxy uri (see NetworkLocationParser.parseFromExtras), that's
        // strictly more reliable than anything guessed from the proxy uri's own
        // text - falls through to the normal uri-based strategies when absent.
        val location = NetworkLocationParser.parseFromExtras(extras) ?: NetworkLocationParser.parse(incoming) ?: run {
            Log.i(TAG, "resolveInternal: no network location recognized in incoming uri or extras")
            return null
        }

        // Warms the persistent candidate cache into memory if this process
        // hasn't touched it yet - a resolve landing before any scan has run in
        // THIS process still sees whatever was already discovered and
        // persisted in an earlier run (see NetworkCandidateCache.ensureLoaded).
        NetworkCandidateCache.ensureLoaded(context)

        // Priority order: already-configured favorites first, then whatever
        // the background scan has already discovered and cached. Never the
        // other way around.
        val favorites = SavedFavoritesCandidateSource(BrowserFavRepository.getInstance(context)).getCandidates()
        val discovered = CachedCandidateSource().getCandidates()
        Log.i(TAG, "resolveInternal: ${favorites.size} saved favorite(s), ${discovered.size} cached discovered candidate(s)")
        var candidates = favorites + discovered
        if (candidates.isEmpty()) {
            Log.i(TAG, "resolveInternal: no candidates available (no favorites, empty cache)")
            return null
        }
        candidates = orderByReachAndDrive(candidates, location)

        var lastUri: Uri? = null
        // Try successive candidates - and, per candidate, successive IP/hostname
        // alias forms of the SAME server - until one actually browses
        // successfully or the pool is exhausted. The outer RESOLVE_BUDGET_MS
        // timeout in tryResolve() is what ultimately bounds this loop, not a
        // count here. A candidate/form that doesn't pan out is only ever
        // skipped for THIS resolve - never removed from the cache (see
        // NetworkCandidateCache doc) - "don't abandon at the first one that
        // doesn't respond".
        while (candidates.isNotEmpty()) {
            // Strict fallback tier, only when the text match found nothing AND
            // the location doesn't name a protocol at all - tries the same
            // remaining candidates by share/path, confirmed live per-candidate -
            // see CandidateMatcher.findMatchByProtocolFallback doc.
            val (candidate, uri) = CandidateMatcher.findMatch(location, candidates)
                    ?: CandidateMatcher.findMatchByProtocolFallback(context, location, candidates)
                    ?: break
            lastUri = uri
            if (location.share == null) {
                Log.i(TAG, "resolveInternal: no share in parsed location, cannot browse for a match")
                break
            }

            // Browse the matched share's root via the same native mechanism normal
            // network navigation uses, so the returned MediaWrapper already carries
            // whatever slaves (external subtitles) libVLC's own directory-listing
            // pairing found - see CandidateMatcher.resolveMedia doc. This also
            // serves as the SMB2 session warm-up (same connection, same cache key)
            // that avoids the real player's too-tight input-opening timing budget.
            //
            // Preference + fallback BETWEEN alias forms of this same candidate:
            // try the form already known to VLC as a favorite (where VLC may hold
            // native credentials) first, then whatever other form is available
            // (e.g. the raw IP if only the hostname is a favorite, or vice versa)
            // - never an arbitrary pick between them.
            for (form in preferredHostForms(candidate, favorites)) {
                val attemptCandidate = if (form.equals(candidate.host, ignoreCase = true)) candidate
                        else candidate.copy(host = form, aliases = (candidate.aliases - form) + candidate.host)
                val browsed = CandidateMatcher.resolveMedia(context, attemptCandidate, location.share, location.path)
                if (browsed != null) {
                    if (!form.equals(candidate.host, ignoreCase = true)) {
                        Log.i(TAG, "resolveInternal: succeeded via alias form '$form' (primary was '${candidate.host}') - promoting for next time")
                        NetworkCandidateCache.promoteAlias(context, candidate, form)
                    }
                    return browsed
                }
            }
            candidates = candidates.filterNot { it === candidate }
        }

        // Best-effort fallback: no candidate/alias-form browse succeeded within
        // budget (or there's no share to browse) - fall back to a bare
        // MediaWrapper built from the last text-matched URI, same as before this
        // mechanism existed. No slaves, but still playable; the PiP-relaunch fix
        // still applies since the flag is set here too. If not even a single
        // text match was ever found, there's no URI to fall back to - return
        // null so the caller falls through to the standard indirect open.
        val fallbackUri = lastUri ?: return null
        Log.i(TAG, "resolveInternal: browse-based match unavailable for any candidate, falling back to bare media for $fallbackUri")
        return MLServiceLocator.getAbstractMediaWrapper(fallbackUri).apply {
            addFlags(MediaWrapper.MEDIA_DIRECT_NETWORK_OPEN)
        }
    }

    /**
     * Dan (2026-12-06): reorders - never removes - the candidates before the
     * one-by-one browse loop (libVLC's parser handles one browse at a time,
     * so a dead server tried first used to eat the whole budget):
     * 1. ALL candidates with a known IP (host or alias) are TCP-checked at
     *    once, in parallel, on their protocol's port (~0.5 s max in total).
     *    Answered first; no IP / no fixed port (e.g. UPnP) next; IP known but
     *    nobody answered last - still tried, as the old fallback.
     * 2. Within each group, entries known to hold the requested drive (e.g.
     *    "SERVER/H", recorded by the background scan) come before server
     *    roots whose drives are unknown.
     * Order inside the same rank is kept as before (favorites first).
     */
    private suspend fun orderByReachAndDrive(candidates: List<NetworkCandidate>, location: ParsedNetworkLocation): List<NetworkCandidate> {
        val start = System.currentTimeMillis()
        val reach: List<Int> = coroutineScope {
            candidates.map { c ->
                async(Dispatchers.IO) {
                    val port = reachPort(c)
                    val ips = c.identifiers.filter { IPV4_FORM.matches(it) }
                    when {
                        port <= 0 || ips.isEmpty() -> 1                                                   // can't check: middle
                        ips.any { SubnetScanner.probeTcpPort(it, port, REACH_PROBE_TIMEOUT_MS) } -> 0    // answered: first
                        else -> 2                                                                          // silent: last
                    }
                }
            }.awaitAll()
        }
        val share = location.share
        val orderedIdx = candidates.indices.sortedWith(compareBy<Int>({ reach[it] }, {
            if (share != null && candidates[it].path.equals(share, ignoreCase = true)) 0 else 1
        }))
        Log.i(TAG, "resolveInternal: order after parallel check (${System.currentTimeMillis() - start}ms): " +
                orderedIdx.joinToString { "${candidates[it].host}/${candidates[it].path}=${arrayOf("raspunde", "necunoscut", "tace")[reach[it]]}" })
        return orderedIdx.map { candidates[it] }
    }

    /** The candidate's own port if saved, else its protocol's default; 0 = no fixed port to check (UPnP, unknown). */
    private fun reachPort(c: NetworkCandidate): Int {
        if (c.port > 0) return c.port
        return when (c.scheme.lowercase()) {
            "smb" -> 445
            "nfs" -> 2049
            "ftp" -> 21
            "ftps" -> 990
            "sftp" -> 22
            "dav" -> 80
            "davs" -> 443
            else -> 0
        }
    }

    /**
     * Orders a candidate's own host + aliases (IP and/or hostname forms proven
     * to be the same server) for resolve attempts: the form that matches an
     * already-configured VLC favorite (where VLC may hold native credentials)
     * first, then the remaining forms in their existing order. If none matches
     * a favorite, tries the candidate's primary host first (e.g. a scanned IP),
     * then its aliases - never an arbitrary/random pick.
     */
    private fun preferredHostForms(candidate: NetworkCandidate, favorites: List<NetworkCandidate>): List<String> {
        val allForms = listOf(candidate.host) + candidate.aliases
        val favoriteForm = allForms.firstOrNull { form -> favorites.any { it.host.equals(form, ignoreCase = true) } }
        return if (favoriteForm != null) {
            listOf(favoriteForm) + allForms.filterNot { it.equals(favoriteForm, ignoreCase = true) }
        } else {
            allForms
        }
    }
}
