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
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.MediaBrowser
import org.videolan.resources.VLCInstance
import org.videolan.tools.AppScope
import org.videolan.vlc.repository.BrowserFavRepository
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "VLC/DirectNetworkOpen"
private const val DISCOVERY_WINDOW_MS = 8000L
private const val MIN_RESCAN_INTERVAL_MS = 5 * 60 * 1000L
private const val FAVORITE_PROBE_TIMEOUT_MS = 3000

/**
 * Low-priority, best-effort background refresh of [NetworkCandidateCache],
 * triggered once per normal app start (see StartActivity.startApplication())
 * - NEVER triggered by a direct-open ("Open with") flow, which only ever
 * reads whatever this has already produced by the time it runs.
 *
 * Two steps, both allowed to take as long as they need - nothing here is on
 * any user-facing critical path:
 *  1. Re-verify already-saved network favorites (cheap, reuses the same
 *     existence-check CandidateMatcher already uses for real resolves).
 *  2. Passive discovery of new servers via the same MediaBrowser mechanism
 *     the existing Network Browser screen already uses (SAP/mDNS/UPnP
 *     announcements) - not a new active network scan.
 *
 * Threading: callbacks from MediaBrowser are marshaled through a dedicated
 * HandlerThread at reduced priority, mirroring the exact pattern already
 * used in production by BrowserProvider.browserHandler - not a new,
 * untested threading scheme.
 */
object BackgroundNetworkScanner {

    private val running = AtomicBoolean(false)

    @Volatile
    private var lastScanStart = 0L

    private val scannerHandlerThread by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        HandlerThread("vlc-direct-network-scan", Process.THREAD_PRIORITY_DEFAULT + Process.THREAD_PRIORITY_LESS_FAVORABLE).apply { start() }
    }

    /**
     * Fire-and-forget. Safe to call on every normal app start, AND right
     * after the user turns the feature flag on (see FeatureFlagManager.enable)
     * - throttled internally either way, so the persistent candidate list
     * stays warm regardless of when/whether the flag happens to be on at any
     * given moment (the flag only gates DirectNetworkOpenResolver's actual
     * use of the cache, never the scan that builds it).
     */
    fun scanIfNeeded(context: Context) {
        val appContext = context.applicationContext
        val now = System.currentTimeMillis()
        if (now - lastScanStart < MIN_RESCAN_INTERVAL_MS) {
            Log.i(TAG, "scanIfNeeded: throttled (${(now - lastScanStart) / 1000}s since last scan)")
            return
        }
        if (!running.compareAndSet(false, true)) {
            Log.i(TAG, "scanIfNeeded: a scan is already running")
            return
        }
        lastScanStart = now
        AppScope.launch(Dispatchers.IO) {
            try {
                Log.i(TAG, "scan: starting (favorites refresh, then passive discovery, then active subnet scan)")
                NetworkCandidateCache.ensureLoaded(appContext)
                refreshSavedFavorites(appContext)
                discoverNewShares(appContext)
                activeSubnetScan(appContext)
                listDrives(appContext)
                Log.i(TAG, "scan: done, cache now has ${NetworkCandidateCache.snapshot().size} entries")
            } catch (t: Throwable) {
                // Best-effort only - a failed/aborted scan must never surface
                // as an error anywhere else in the app, and the next normal
                // start will simply try again.
                Log.i(TAG, "scan: aborted (${t.javaClass.simpleName}: ${t.message})")
            } finally {
                running.set(false)
            }
        }
    }

    private suspend fun refreshSavedFavorites(context: Context) {
        val favorites = SavedFavoritesCandidateSource(BrowserFavRepository.getInstance(context)).getCandidates()
        Log.i(TAG, "scan: verifying ${favorites.size} saved favorite(s)")
        for (favorite in favorites) {
            yield() // cooperative: step aside immediately for anything else pending
            val reachable = CandidateMatcher.probe(context, favorite, FAVORITE_PROBE_TIMEOUT_MS)
            if (reachable) NetworkCandidateCache.addIfAbsent(context, favorite)
        }
    }

    private suspend fun discoverNewShares(context: Context) {
        Log.i(TAG, "scan: starting passive network discovery (${DISCOVERY_WINDOW_MS}ms window)")
        val handler = Handler(scannerHandlerThread.looper)
        var browser: MediaBrowser? = null
        try {
            suspendCancellableCoroutine<Unit> { cont ->
                val listener = object : MediaBrowser.EventListener {
                    override fun onMediaAdded(index: Int, media: IMedia) {
                        candidateFromMedia(media)?.let { NetworkCandidateCache.addIfAbsent(context, it) }
                    }
                    override fun onMediaRemoved(index: Int, media: IMedia) {}
                    override fun onBrowseEnd() {}
                }
                val stopRunnable = Runnable {
                    if (cont.isActive) cont.resumeWith(Result.success(Unit))
                }
                cont.invokeOnCancellation { handler.removeCallbacks(stopRunnable) }
                try {
                    browser = MediaBrowser(VLCInstance.getInstance(context), listener, handler)
                    browser?.discoverNetworkShares()
                    handler.postDelayed(stopRunnable, DISCOVERY_WINDOW_MS)
                } catch (t: Throwable) {
                    Log.i(TAG, "scan: passive discovery could not start (${t.message})")
                    if (cont.isActive) cont.resumeWith(Result.success(Unit))
                }
            }
        } finally {
            withContext(Dispatchers.IO) {
                try { browser?.release() } catch (t: Throwable) { }
            }
        }
    }

    /**
     * Active TCP subnet scan for SMB servers (see [SubnetScanner]), adapted
     * from Kodi's ScanSubnetForSmb. For each host found with port 445 open,
     * a follow-up NBNS Node Status query ([NbnsResolver]) tries to learn its
     * registered server name directly from the machine itself - a proven
     * alias, not an invented one - so it can be recognized in the cache
     * whether an incoming location later names it by IP or by that name
     * (see [NetworkCandidateCache.addScanned]).
     */
    private suspend fun activeSubnetScan(context: Context) {
        Log.i(TAG, "scan: starting active subnet scan (port 445)")
        val hosts = SubnetScanner.scanForOpenSmbHosts(context)
        for (ip in hosts) {
            yield() // cooperative: step aside immediately for anything else pending
            val name = NbnsResolver.queryNodeName(ip)
            NetworkCandidateCache.addScanned(context, host = ip, alias = name, scheme = "smb", port = -1)
        }
    }

    /**
     * Dan (2026-12-06): for every known server root (path ""), lists its
     * drives (SMB shares / NFS exports / FTP-SFTP-WebDAV root folders) and
     * records each one as its own "server/drive" entry, so an open naming a
     * drive (e.g. ".../SMB/0/H/...") goes FIRST to the server known to have
     * it. Tries the server's name, then its proven aliases (IP). A server
     * whose root can't be listed (not answering, password not saved, UPnP)
     * simply stays "drives unknown" - unchanged fallback behaviour.
     */
    private suspend fun listDrives(context: Context) {
        val roots = NetworkCandidateCache.snapshot().filter { it.path.isEmpty() && !it.scheme.equals("upnp", ignoreCase = true) }
        Log.i(TAG, "scan: listing drives of ${roots.size} server(s)")
        for (root in roots) {
            yield() // cooperative: step aside immediately for anything else pending
            var drives: List<String>? = null
            for (form in listOf(root.host) + root.aliases) {
                val attempt = if (form.equals(root.host, ignoreCase = true)) root
                        else root.copy(host = form, aliases = (root.aliases - form) + root.host)
                drives = CandidateMatcher.listShares(context, attempt)
                if (drives != null) break
            }
            drives?.forEach { drive -> NetworkCandidateCache.addIfAbsent(context, root.copy(path = drive)) }
        }
    }

    private fun candidateFromMedia(media: IMedia): NetworkCandidate? {
        val uri = media.uri ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme !in ProtocolTable.NATIVE_PROTOCOLS) return null
        val host = uri.host ?: return null
        val port = if (uri.port > 0) uri.port else -1
        return NetworkCandidate(scheme, uri.userInfo, host, port, "")
    }
}
