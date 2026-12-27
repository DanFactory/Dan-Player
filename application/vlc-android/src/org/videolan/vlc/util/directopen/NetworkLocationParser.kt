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
import android.os.Bundle
import android.util.Log

/**
 * A network location recognized inside an opaque incoming URI (content://
 * from a file manager, or a local HTTP proxy URI). [protocol] may be empty
 * when only a bare host was recognized (see [NetworkLocationParser.extractIpv4Token]) -
 * in that case the matcher tries the host against every candidate protocol.
 */
data class ParsedNetworkLocation(
        val protocol: String,
        val host: String?,
        val share: String?,
        val path: String?
)

/**
 * Recognizes a real network location (protocol + host + share + path/filename)
 * hidden inside an opaque URI handed to the app by another application, using
 * three generic (not app-specific) strategies ported from the Kodi "Direct
 * Network Opening" module. Every branch logs its outcome deliberately -
 * a silent "nothing recognized" path is the single biggest failure mode of
 * this kind of code (see the Kodi session notes this was ported from).
 */
object NetworkLocationParser {

    private const val TAG = "VLC/DirectNetworkOpen"

    private val SCHEME_REGEX = Regex("""([a-zA-Z][a-zA-Z0-9+.-]*)://""")
    private val IPV4_REGEX = Regex("""(?:\d{1,3}\.){3}\d{1,3}""")

    fun parse(rawUri: Uri?): ParsedNetworkLocation? {
        if (rawUri == null) {
            Log.i(TAG, "parse: null incoming uri, nothing to do")
            return null
        }
        val decoded = Uri.decode(rawUri.toString())

        extractEmbeddedNetworkLocation(decoded)?.let {
            Log.i(TAG, "parse: matched via embedded-scheme strategy: $it")
            return it
        }
        parseMarkerPath(decoded)?.let {
            Log.i(TAG, "parse: matched via proxy-marker strategy: $it")
            return it
        }
        extractIpv4Token(decoded)?.let {
            Log.i(TAG, "parse: matched via bare-IPv4-token strategy: $it")
            return it
        }
        Log.i(TAG, "parse: no strategy recognized a network location in '$decoded'")
        return null
    }

    /**
     * Known Android Intent extras some file managers use to hand over the
     * real network location alongside an opaque proxy URI in `data` -
     * confirmed on-device: MiXplorer's "real_path" extra carries a full
     * smb:// URL with the real server IP, sitting right next to a
     * completely opaque `data` (a local http://127.0.0.1:PORT/<index>/...
     * proxy that alone gives away nothing - see the session's passive
     * Intent-extras diagnostic). Purely passive/table-driven, like
     * [ProtocolTable.PROXY_MARKERS]: checked by extra key name only, never
     * by sender package - any file manager using the same convention
     * benefits the same way. Returns null (never invents anything) for any
     * manager that doesn't actually provide one of these keys - e.g. FX and
     * RS Explorer, confirmed on-device to carry no such extra at all.
     */
    private val KNOWN_REAL_PATH_EXTRA_KEYS = listOf("real_path")

    fun parseFromExtras(extras: Bundle?): ParsedNetworkLocation? {
        if (extras == null) return null
        for (key in KNOWN_REAL_PATH_EXTRA_KEYS) {
            val value = extras.getString(key) ?: continue
            val location = uriToLocation(value)
            if (location != null) {
                Log.i(TAG, "parseFromExtras: matched via extra '$key': $location")
                return location
            }
            Log.i(TAG, "parseFromExtras: extra '$key' present but not parseable as a native location: '$value'")
        }
        return null
    }

    /**
     * Scans the decoded opaque string for an embedded "<scheme>://..." substring
     * naming a protocol we know how to open (see [ProtocolTable.NATIVE_PROTOCOLS]).
     * Generic across the app that produced the opaque URI (not tied to any one
     * file manager).
     */
    fun extractEmbeddedNetworkLocation(decoded: String): ParsedNetworkLocation? {
        val match = SCHEME_REGEX.find(decoded)
        if (match == null) {
            Log.i(TAG, "extractEmbeddedNetworkLocation: no scheme substring found")
            return null
        }
        val scheme = match.groupValues[1].lowercase()
        if (scheme !in ProtocolTable.NATIVE_PROTOCOLS) {
            Log.i(TAG, "extractEmbeddedNetworkLocation: scheme '$scheme' not a known network protocol")
            return null
        }

        // The outer decode pass may have stopped at this marker (proxy apps
        // frequently double-encode the embedded location) - decode again on
        // just the extracted substring.
        var remainder = Uri.decode(decoded.substring(match.range.first))

        // Proxy apps append their own query params (e.g. "?size=...&time=...")
        // onto their own outer path; if that lands inside the extracted
        // substring, it isn't part of the real network path - cut it.
        val questionMarkIndex = remainder.indexOf('?')
        if (questionMarkIndex >= 0) remainder = remainder.substring(0, questionMarkIndex)

        val location = uriToLocation(remainder)
        if (location == null) {
            Log.i(TAG, "extractEmbeddedNetworkLocation: could not parse extracted substring '$remainder'")
        }
        return location
    }

    /**
     * Recognizes a local-proxy path shaped like
     * ".../<MARKER>/<idx>/<share>/<path...>" where MARKER is a known key of
     * [ProtocolTable.PROXY_MARKERS] (e.g. "SMB"). The offset (marker, then an
     * opaque index segment, then the share) is table-driven, not hardcoded to
     * one file manager's layout.
     */
    fun parseMarkerPath(decoded: String): ParsedNetworkLocation? {
        val segments = decoded.split('/')
        for ((index, segment) in segments.withIndex()) {
            val protocol = ProtocolTable.PROXY_MARKERS[segment] ?: continue
            val shareIndex = index + 2 // marker, index, then share
            if (shareIndex >= segments.size) continue
            val share = segments[shareIndex]
            val path = segments.drop(shareIndex + 1).joinToString("/").ifEmpty { null }
            return ParsedNetworkLocation(protocol, host = null, share = share, path = path)
        }
        Log.i(TAG, "parseMarkerPath: no known marker segment found")
        return null
    }

    /**
     * Generic scan for a bare IPv4-shaped token embedded in the path, for
     * proxy apps that embed the real IP directly using some separator other
     * than a recognizable scheme prefix or marker segment. Protocol-agnostic:
     * returns an empty protocol so the matcher tries the host against every
     * candidate's protocol.
     */
    fun extractIpv4Token(decoded: String): ParsedNetworkLocation? {
        val match = IPV4_REGEX.find(decoded)
        if (match == null) {
            Log.i(TAG, "extractIpv4Token: no IPv4-shaped token found")
            return null
        }
        val host = match.value
        var after = decoded.substring(match.range.last + 1)
        val questionMarkIndex = after.indexOf('?')
        if (questionMarkIndex >= 0) after = after.substring(0, questionMarkIndex)
        // Same lesson as extractEmbeddedNetworkLocation: some proxies (e.g.
        // Xplore) embed the real path already percent-encoded a second time
        // (literal "%20" survives the outer decode pass in parse()) - decode
        // again here so the extracted path/share are plain text, matching
        // what buildCandidateUri()'s own encoding pass expects.
        after = Uri.decode(after)
        val segments = after.split('/', '!', '\\').filter { it.isNotEmpty() }
        val share = segments.getOrNull(0)
        val path = if (segments.size > 1) segments.drop(1).joinToString("/") else null
        return ParsedNetworkLocation(protocol = "", host = host, share = share, path = path)
    }

    private fun uriToLocation(text: String): ParsedNetworkLocation? {
        val uri = runCatching { Uri.parse(text) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme !in ProtocolTable.NATIVE_PROTOCOLS) return null
        val segments = uri.pathSegments
        val share = segments.getOrNull(0)
        val path = if (segments.size > 1) segments.drop(1).joinToString("/") else null
        return ParsedNetworkLocation(scheme, uri.host, share, path)
    }
}
