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

import android.net.Uri
import kotlinx.coroutines.flow.first
import org.videolan.vlc.repository.BrowserFavRepository

/**
 * A candidate network server this app already knows about, built from an
 * existing VLC network favorite. No password is ever carried here - libVLC
 * manages its own native credential store per host (see [VlcLoginDialog]);
 * this module only ever needs enough of the URI to ask libVLC to try it.
 */
data class NetworkCandidate(
        val scheme: String,
        val userInfo: String?,
        val host: String,
        val port: Int,
        /** Share/root path of the saved source, e.g. "H" for smb://host/H/, or "" for a root-only source. */
        val path: String,
        /**
         * Alternate identifiers (IP and/or hostname) PROVEN to name the same
         * physical server, e.g. an NBNS-confirmed hostname for an
         * actively-scanned IP (see [NbnsResolver]). Empty for saved favorites
         * (never invented for what the user configured manually) and for
         * passively-discovered shares (libVLC's IMedia never exposes a
         * second form to correlate). Never used to build the connection URI
         * itself - only [host] is - only used for matching an incoming
         * location under a different representation of the same server.
         */
        val aliases: Set<String> = emptySet()
) {
    val identifiers: Set<String> get() = aliases + host
}

/**
 * A source of [NetworkCandidate]s to try when resolving an opaque incoming
 * URI. Kept as an interface so a future passive/active-discovery tier can be
 * added later (see plan doc) without touching [CandidateMatcher] or
 * [DirectNetworkOpenResolver].
 */
interface CandidateSource {
    suspend fun getCandidates(): List<NetworkCandidate>
}

/**
 * Tier 1 (and, in v1, the only tier): already-configured VLC network
 * favorites, in existing list order - "already-configured sources first, in
 * list order" is satisfied for free since Room returns fav_table rows in
 * insertion order (no ORDER BY).
 */
class SavedFavoritesCandidateSource(
        private val browserFavRepository: BrowserFavRepository
) : CandidateSource {

    override suspend fun getCandidates(): List<NetworkCandidate> {
        val favs = browserFavRepository.networkFavs.first()
        return favs.mapNotNull { fav -> favToCandidate(fav.uri) }
    }

    private fun favToCandidate(uri: Uri): NetworkCandidate? {
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host ?: return null
        val port = if (uri.port > 0) uri.port else -1
        val path = uri.pathSegments.firstOrNull() ?: ""
        return NetworkCandidate(scheme, uri.userInfo, host, port, path)
    }
}

/**
 * Tier 2: servers found by [BackgroundNetworkScanner]'s background scan,
 * tried only after already-configured favorites (see priority requirement).
 * Purely a cache read - never triggers a scan itself.
 */
class CachedCandidateSource : CandidateSource {
    override suspend fun getCandidates(): List<NetworkCandidate> = NetworkCandidateCache.snapshot()
}
