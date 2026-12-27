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
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.videolan.libvlc.Media
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.medialibrary.MLServiceLocator
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.resources.VLCInstance

private const val TAG = "VLC/DirectNetworkOpen"
private const val NBNS_CORRELATION_TIMEOUT_MS = 400
/** Local, standalone IPv4-shape check - deliberately not shared with/imported
 *  from NetworkLocationParser's own (private) IPV4_REGEX, so this fallback
 *  never touches that parser file. */
private val IPV4_REGEX = Regex("""(?:\d{1,3}\.){3}\d{1,3}""")

/**
 * Matches a [ParsedNetworkLocation] against a candidate list, "first
 * confirmed match wins", no scoring/best-match heuristic. Credentials are
 * never taken from the incoming opaque location - only ever from the
 * matched [NetworkCandidate] (itself carrying no password; libVLC's own
 * native credential store handles auth for the matched host).
 */
object CandidateMatcher {

    /**
     * Lightweight reachability check for a single already-known candidate
     * (a saved favorite), used by [BackgroundNetworkScanner] to confirm a
     * favorite is currently reachable before caching it. Same underlying
     * mechanism as the matching path, just against the candidate's own root
     * path rather than a requested share/filename.
     */
    suspend fun probe(context: Context, candidate: NetworkCandidate, timeoutMs: Int = 3000): Boolean {
        val uri = buildCandidateUri(candidate, candidate.path)
        return existsOnServer(context, uri, timeoutMs)
    }

    /**
     * Dan (2026-12-06): the "drives" of a server - SMB shares, NFS exports,
     * or the root folders of FTP/SFTP/WebDAV - read from its root through the
     * same native listing as everything else here (no login prompt, see
     * [existsOnServer]). Hidden administrative shares ("H$") are skipped.
     * Returns null when the root could not be listed (server not answering,
     * password not saved, protocol without a listable root) - the caller then
     * simply keeps the server as "drives unknown", exactly as before.
     */
    suspend fun listShares(context: Context, candidate: NetworkCandidate, timeoutMs: Int = 2500): List<String>? {
        val rootUri = buildCandidateUri(candidate, "")
        val names = ArrayList<String>()
        val parsed = try {
            existsOnServer(context, rootUri, timeoutMs) { media ->
                val subItems = media.subItems()
                for (i in 0 until subItems.count) {
                    val child = subItems.getMediaAt(i)
                    val name = Uri.decode(child.uri.toString()).trimEnd('/').substringAfterLast('/')
                    if (child.type == IMedia.Type.Directory && name.isNotEmpty() && !name.endsWith("$")) names.add(name)
                    child.release()
                }
                subItems.release()
            }
        } catch (e: Exception) {
            Log.w(TAG, "listShares: unexpected exception for $rootUri", e)
            false
        }
        Log.i(TAG, "listShares: $rootUri parsed=$parsed drives=$names")
        return if (parsed) names else null
    }

    /**
     * Resolves the requested file to a real [MediaWrapper] by browsing the
     * resolved share's ROOT via the exact same native mechanism VLC's own
     * network browser uses (see [MediaBrowser.browse]):
     * `Media.parseAsync(ParseNetwork)` on a directory, then reading
     * `media.subItems()`. This is deliberately NOT a bespoke Direct Network
     * Open code path - it is the same call libVLC's directory listing
     * always makes, so the same native pairing of sibling subtitle files
     * (`item.c :: rdh_attach_slaves`, keyed on filename, protocol-agnostic -
     * confirmed working over smb2) runs exactly as it would for a person
     * browsing to this file by hand. The returned item is converted via
     * [MLServiceLocator.getAbstractMediaWrapper], the same official
     * IMedia->MediaWrapper conversion normal browsing itself uses (see
     * BrowserProvider.findMedia) - never a hand-built URI, never a manually
     * copied slave.
     *
     * Confirmed on-device (read-only diagnostic, prior to this function
     * existing): subItems() for a real share root already carries the
     * matching child with its external .srt as a slave, byte-identical to
     * what normal browsing finds.
     *
     * Also serves the session warm-up role the old warmUp() had: browsing
     * the share root is itself one successful connection on that
     * server+share+username, which populates libVLC's own SMB2
     * access-session cache (modules/access/cache.c) - the real player's
     * later Open() on the deep file finds a cache HIT instead of a cold
     * connect, avoiding the too-tight input-opening timing budget that
     * caused the original interrupted-connection bug.
     *
     * Best-effort: returns null (never throws) on timeout, parse failure,
     * or no matching child - the caller falls back to a bare MediaWrapper
     * built from the text-matched URI, same as before this mechanism
     * existed.
     */
    suspend fun resolveMedia(context: Context, candidate: NetworkCandidate, share: String, targetFileName: String?, timeoutMs: Int = 2500): MediaWrapper? {
        if (targetFileName == null) {
            Log.i(TAG, "resolveMedia: no target filename to match, skipping browse")
            return null
        }
        // targetFileName may be a full relative path ("Filme/Serial/S01E01.mkv") when the file
        // sits in a subfolder of the share - browse that exact parent folder (not just the share
        // root) so rdh_attach_slaves runs where the sibling .srt actually lives, and match on the
        // filename alone. A file directly at the share root keeps parentPath empty, so browsePath
        // stays exactly "share" - unchanged behaviour for that case.
        val parentPath = targetFileName.substringBeforeLast('/', "")
        val fileName = targetFileName.substringAfterLast('/')
        val browsePath = if (parentPath.isEmpty()) share else "$share/$parentPath"
        val browseUri = buildCandidateUri(candidate, browsePath)
        Log.i(TAG, "resolveMedia: start browse=$browseUri target='$fileName' timeoutMs=$timeoutMs")
        val start = System.currentTimeMillis()
        var matched: MediaWrapper? = null
        val parsed = try {
            existsOnServer(context, browseUri, timeoutMs) { media ->
                matched = findMatchingChild(media, fileName)
            }
        } catch (e: Exception) {
            Log.w(TAG, "resolveMedia: unexpected exception", e)
            false
        }
        val elapsed = System.currentTimeMillis() - start
        Log.i(TAG, "resolveMedia: done browse=$browseUri parsed=$parsed matched=${matched != null} elapsed=${elapsed}ms")
        return matched
    }

    /**
     * Scans the already-parsed share-root [Media]'s subItems for a filename
     * match, and if found, converts that specific child to a [MediaWrapper]
     * (carrying whatever slaves libVLC's own directory-listing pairing
     * already attached to it) via the official conversion path. Every
     * child [IMedia] is released after inspection, matching the pattern
     * BrowserProvider itself uses.
     */
    private fun findMatchingChild(media: Media, targetFileName: String): MediaWrapper? {
        val subItems = media.subItems()
        var result: MediaWrapper? = null
        val count = subItems.count
        for (i in 0 until count) {
            val child = subItems.getMediaAt(i)
            if (result == null && Uri.decode(child.uri.toString()).substringAfterLast('/').equals(targetFileName, ignoreCase = true)) {
                result = try {
                    val rawMw = MLServiceLocator.getAbstractMediaWrapper(child)
                    // Same lookup BrowserProvider.findMedia() does for TYPE_AUDIO/TYPE_VIDEO
                    // items (BrowserProvider.kt:398-401): if medialibrary already has an entry
                    // for this exact uri, normal browsing hands THAT object - not the raw
                    // browse-time wrap - down to MediaUtils.openMedia(). Reproducing that step
                    // here is what makes Direct Network Open converge on the same MediaWrapper
                    // representation normal browsing already uses.
                    val chosen = if (rawMw.type == MediaWrapper.TYPE_AUDIO || rawMw.type == MediaWrapper.TYPE_VIDEO) {
                        Log.i(TAG, "findMatchingChild: DIAG rawMw.uri.toString()='${rawMw.uri}' encodeVLCMrl='${org.videolan.medialibrary.Tools.encodeVLCMrl(rawMw.uri.toString())}'")
                        Medialibrary.getInstance().getMedia(rawMw.uri)?.apply {
                            if (artworkURL.isNullOrEmpty() && rawMw.artworkURL?.isNotEmpty() == true) artworkURL = rawMw.artworkURL
                            // Fix: don't discard slaves the native directory listing just found on
                            // rawMw if the Medialibrary entry has none persisted.
                            if (this.slaves.isNullOrEmpty() && !rawMw.slaves.isNullOrEmpty()) this.setSlaves(rawMw.slaves)
                        } ?: rawMw
                    } else rawMw
                    Log.i(TAG, "findMatchingChild: matched '$targetFileName', using ${if (chosen === rawMw) "raw browse wrapper" else "medialibrary entry"} (location=${chosen.location})")
                    chosen.apply { addFlags(MediaWrapper.MEDIA_DIRECT_NETWORK_OPEN) }
                } catch (e: Exception) {
                    Log.w(TAG, "findMatchingChild: failed to wrap matched child", e)
                    null
                }
            }
            child.release()
        }
        subItems.release()
        return result
    }

    /**
     * Text-only matching against protocol/host/share/path first - see
     * [matchByText], unchanged, no network call. Server identity without an
     * IP is inherently unverifiable from text alone (two real, different
     * servers could both textually match the same requested share+filename)
     * - a live existence probe doesn't actually resolve that ambiguity
     * either, since it can't tell "wrong server" from "right server, file
     * briefly unavailable". So instead of probing, this simply takes the
     * first candidate that matches by text, in the caller-supplied priority
     * order (already-configured VLC favorites before background-discovered
     * servers - see [DirectNetworkOpenResolver.resolveInternal]) - exactly
     * the same "trust what's already configured in VLC first" rule a
     * person would apply by hand. Only if that fails and the incoming
     * location carries a bare IP does a single targeted NBNS query run as
     * a last resort (see the fallback below) - never a live probe of the
     * matched candidate's file, and no extra round of real network
     * connections beyond that one targeted query. If the match is wrong, the
     * player fails opening it the same way it would fail on any other bad
     * path - no worse than before.
     */
    suspend fun findMatch(location: ParsedNetworkLocation, candidates: List<NetworkCandidate>): Pair<NetworkCandidate, Uri>? {
        matchByText(location, candidates)?.let { return it }

        // NBNS correlation fallback - ONLY when text matching found nothing AND
        // the incoming location carries a bare IP (e.g. X-plore's proxy scheme
        // embeds the server's raw IP instead of a marker/hostname - see
        // NetworkLocationParser.extractIpv4Token, untouched by this fallback).
        // Asks that exact IP directly for its own registered name
        // (NbnsResolver.queryNodeName - a single targeted query, never the
        // subnet scan, never SubnetScanner), then retries the SAME unmodified
        // text-matching logic with that confirmed hostname substituted in.
        // Purely ephemeral: the substituted location is a local .copy(), never
        // written back anywhere - NetworkCandidateCache, the saved favorite,
        // and NetworkLocationParser's own output are all untouched regardless
        // of outcome. If NBNS doesn't answer, or the confirmed name doesn't
        // match any existing candidate, matchByText's own null-and-log-message
        // behaviour is unchanged - same as before this fallback existed.
        val ip = location.host?.takeIf { IPV4_REGEX.matches(it) } ?: return null
        val confirmedName = NbnsResolver.queryNodeName(ip, NBNS_CORRELATION_TIMEOUT_MS)
        if (confirmedName == null) {
            Log.i(TAG, "findMatch: NBNS correlation for $ip got no answer, no match")
            return null
        }
        Log.i(TAG, "findMatch: NBNS confirmed $ip -> '$confirmedName', retrying text match with that hostname (ephemeral, not persisted)")
        return matchByText(location.copy(host = confirmedName), candidates)
    }

    /**
     * Protocol priority used only by [findMatchByProtocolFallback], when the
     * incoming location doesn't name a protocol at all. SMB first (the most
     * common already-configured source), then UPnP/DLNA ("Media Center"),
     * then WebDAV, then FTP, then HTTP(S) - only relevant if a candidate
     * with that scheme already happens to be cached - then anything else
     * already in [ProtocolTable.NATIVE_PROTOCOLS]. Never used to pick a
     * protocol out of thin air - only to order candidates ALREADY present
     * in the favorites/cache list the caller supplies.
     */
    private val PROTOCOL_PRIORITY = mapOf(
            "smb" to 0,
            "upnp" to 1,
            "dav" to 2, "davs" to 2,
            "ftp" to 3, "ftps" to 3, "sftp" to 3,
            "http" to 4, "https" to 4
    )

    private fun protocolPriority(scheme: String) = PROTOCOL_PRIORITY[scheme.lowercase()] ?: 5

    /**
     * Second-tier fallback, tried ONLY after [findMatch] has already failed
     * (protocol/host/share text matching found nothing, and the NBNS
     * correlation - if attempted - didn't help either), and ONLY when the
     * incoming location doesn't name a protocol at all
     * ([ParsedNetworkLocation.protocol] empty) - if a protocol WAS
     * identified, [findMatch] already used it directly and this is never
     * reached (see [DirectNetworkOpenResolver.resolveInternal]).
     *
     * Unlike [matchByText] (which trusts a text match on protocol/host/share
     * alone, with proven host identity as what makes that trust safe), this
     * drops the host-identity requirement and matches by share/path only,
     * against every already-known candidate - the exact same [candidates]
     * list the caller already assembled from [SavedFavoritesCandidateSource]
     * + [CachedCandidateSource]; no new source, no new scan. Because text
     * alone can no longer prove identity once host isn't required, each
     * candidate that matches by share/path is actually CONFIRMED by asking
     * libVLC whether the resulting deep file path exists (same mechanism as
     * [probe]/[existsOnServer], short caller-controlled timeout per
     * attempt), stopping at the first one that confirms. Candidates whose
     * identifiers DO match the incoming location's host (when one was
     * given, e.g. a bare IP) are tried first - within that same
     * protocol-priority order - before falling through to every other
     * cached candidate regardless of host. Returns null (identical "no
     * match" outcome as today) if nothing confirms - never invents an
     * address.
     */
    suspend fun findMatchByProtocolFallback(context: Context, location: ParsedNetworkLocation, candidates: List<NetworkCandidate>, perCandidateTimeoutMs: Int = 800): Pair<NetworkCandidate, Uri>? {
        if (location.protocol.isNotEmpty()) return null
        val shareOnlyLocation = location.copy(host = null)
        val (hostMatched, hostUnmatched) = candidates.partition { c ->
            location.host != null && c.identifiers.any { it.equals(location.host, ignoreCase = true) }
        }
        val ordered = hostMatched.sortedBy { protocolPriority(it.scheme) } + hostUnmatched.sortedBy { protocolPriority(it.scheme) }
        Log.i(TAG, "findMatchByProtocolFallback: trying ${ordered.size} cached candidate(s) by share/path only, protocol-priority order (host-matched first)")
        for (candidate in ordered) {
            val effectivePath = resolveEffectivePath(candidate, shareOnlyLocation) ?: continue
            val candidateUri = buildCandidateUri(candidate, effectivePath)
            val confirmed = existsOnServer(context, candidateUri, perCandidateTimeoutMs)
            Log.i(TAG, "findMatchByProtocolFallback: probing $candidateUri (scheme=${candidate.scheme}) -> confirmed=$confirmed")
            if (confirmed) return candidate to candidateUri
        }
        Log.i(TAG, "findMatchByProtocolFallback: no cached candidate confirmed")
        return null
    }

    private fun matchByText(location: ParsedNetworkLocation, candidates: List<NetworkCandidate>): Pair<NetworkCandidate, Uri>? {
        Log.i(TAG, "findMatch: matching ${candidates.size} candidate(s) for $location (text-only, no probe)")
        for (candidate in candidates) {
            val effectivePath = resolveEffectivePath(candidate, location)
            if (effectivePath == null) {
                Log.i(TAG, "findMatch: skip candidate host=${candidate.host} aliases=${candidate.aliases} share='${candidate.path}' (${mismatchReason(candidate, location)})")
                continue
            }
            val candidateUri = buildCandidateUri(candidate, effectivePath)
            Log.i(TAG, "findMatch: candidate $candidateUri -> MATCH")
            return candidate to candidateUri
        }
        Log.i(TAG, "findMatch: no candidate matched")
        return null
    }

    /**
     * Null return means "not a candidate for this location" (protocol/host/
     * share mismatch) - never used to signal an error. A candidate whose own
     * saved path is empty (a root-of-server favorite, e.g. smb://host/) is
     * treated as matching ANY requested share, not as a non-match (lesson
     * from the Kodi port: the opposite behaviour failed silently on the
     * first real device test). Host comparison checks every proven
     * [NetworkCandidate.identifiers], not just [NetworkCandidate.host] - an
     * incoming location carrying a bare IP can match a candidate cached
     * under its hostname (and vice versa) once the active scan has proven
     * the two refer to the same server (see [NetworkCandidateCache.addScanned]).
     */
    private fun resolveEffectivePath(candidate: NetworkCandidate, location: ParsedNetworkLocation): String? {
        if (location.protocol.isNotEmpty() && !candidate.scheme.equals(location.protocol, ignoreCase = true)) {
            return null
        }
        if (location.host != null && candidate.identifiers.none { it.equals(location.host, ignoreCase = true) }) {
            return null
        }

        val requestedTail = location.path
        return when {
            candidate.path.isEmpty() -> listOfNotNull(location.share, requestedTail).joinToString("/")
            location.share == null -> candidate.path + (requestedTail?.let { "/$it" } ?: "")
            candidate.path.equals(location.share, ignoreCase = true) -> candidate.path + (requestedTail?.let { "/$it" } ?: "")
            else -> null
        }
    }

    /** Precise skip reason for logging only - mirrors the checks in [resolveEffectivePath] one-by-one, instead of one generic message, so on-device logs unambiguously show which check failed. */
    private fun mismatchReason(candidate: NetworkCandidate, location: ParsedNetworkLocation): String {
        if (location.protocol.isNotEmpty() && !candidate.scheme.equals(location.protocol, ignoreCase = true)) {
            return "protocol mismatch: candidate=${candidate.scheme}, location=${location.protocol}"
        }
        if (location.host != null && candidate.identifiers.none { it.equals(location.host, ignoreCase = true) }) {
            return "host mismatch: candidate identifiers=${candidate.identifiers}, location host=${location.host}"
        }
        return "share mismatch: candidate path='${candidate.path}', location share=${location.share}"
    }

    private fun buildCandidateUri(candidate: NetworkCandidate, path: String): Uri {
        val builder = Uri.Builder()
                .scheme(candidate.scheme)
                .encodedAuthority(buildAuthority(candidate))
        path.trim('/').split('/').filter { it.isNotEmpty() }.forEach { builder.appendPath(it) }
        return builder.build()
    }

    private fun buildAuthority(candidate: NetworkCandidate): String {
        val userPart = candidate.userInfo?.let { "$it@" } ?: ""
        val portPart = if (candidate.port > 0) ":${candidate.port}" else ""
        return "$userPart${candidate.host}$portPart"
    }

    /**
     * Existence check, replacing Kodi's CFile::Exists(). Deliberately no
     * [IMedia.Parse.DoInteract] flag - this must never trigger the native
     * login-dialog prompt. If libVLC already holds stored credentials for
     * this host, parsing succeeds silently; otherwise it fails silently,
     * which is exactly "no prompt, no credentials taken from the opaque uri".
     */
    private suspend fun existsOnServer(context: Context, uri: Uri, timeoutMs: Int, onParsed: ((Media) -> Unit)? = null): Boolean = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { cont ->
            val media = Media(VLCInstance.getInstance(context), uri)
            var finished = false

            fun finish(result: Boolean) {
                if (finished) return
                finished = true
                media.setEventListener(null)
                media.release()
                if (cont.isActive) cont.resume(result) { }
            }

            media.setEventListener { event ->
                if (event.type == IMedia.Event.ParsedChanged) {
                    val done = event.parsedStatus == IMedia.ParsedStatus.Done
                    if (done) onParsed?.invoke(media)
                    finish(done)
                }
            }

            val started = media.parseAsync(IMedia.Parse.ParseNetwork, timeoutMs)
            if (!started) finish(false)

            cont.invokeOnCancellation {
                if (!finished) {
                    finished = true
                    media.setEventListener(null)
                    media.release()
                }
            }
        }
    }
}
