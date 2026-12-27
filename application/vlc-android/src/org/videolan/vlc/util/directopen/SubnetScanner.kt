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
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.os.Process
import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory

private const val TAG = "VLC/DirectNetworkOpen"
private const val SMB_PORT = 445
private const val PROBE_TIMEOUT_MS = 500
private const val SCAN_CONCURRENCY = 24
private const val MAX_HOST_BITS = 10 // 2^10 = 1024 addresses - same safety cap as Kodi's NetworkScan.cpp

/**
 * Active TCP subnet scan for SMB servers (port 445), adapted from Kodi's
 * NetworkScan.cpp - unlike Kodi (which fires one unbounded std::async probe
 * per candidate IP at default OS thread priority, with no throttling at
 * all), this is deliberately bounded: a small fixed thread pool with
 * lowered Android thread priority caps real concurrency, so the scan never
 * competes aggressively for CPU/network with normal VLC activity. Never
 * does any hostname resolution itself (matches Kodi exactly there) - name
 * correlation, when possible, is [NbnsResolver]'s job, called separately
 * per discovered IP by [BackgroundNetworkScanner].
 */
object SubnetScanner {

    /** Shared low-priority dispatcher for this scan and [NbnsResolver]'s follow-up NBNS queries - a dedicated thread pool, not the shared Dispatchers.IO pool used by the rest of the app. */
    val lowPriorityDispatcher: CoroutineDispatcher by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        var counter = 0
        val factory = ThreadFactory { runnable ->
            Thread {
                Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT + Process.THREAD_PRIORITY_LESS_FAVORABLE)
                runnable.run()
            }.apply {
                name = "vlc-direct-network-subnet-scan-${counter++}"
                isDaemon = true
            }
        }
        Executors.newFixedThreadPool(SCAN_CONCURRENCY, factory).asCoroutineDispatcher()
    }

    suspend fun scanForOpenSmbHosts(context: Context): List<String> {
        val linkAddress = localIpv4LinkAddress(context)
        if (linkAddress == null) {
            Log.i(TAG, "subnetScan: no active IPv4 network, skipping")
            return emptyList()
        }
        val hosts = candidateHosts(linkAddress)
        if (hosts == null) {
            Log.i(TAG, "subnetScan: subnet too large (prefix=${linkAddress.prefixLength}), skipping")
            return emptyList()
        }
        Log.i(TAG, "subnetScan: probing ${hosts.size} address(es) on port $SMB_PORT")
        val found = coroutineScope {
            hosts.map { ip -> async(lowPriorityDispatcher) { if (probeTcpPort(ip, SMB_PORT, PROBE_TIMEOUT_MS)) ip else null } }
                    .mapNotNull { it.await() }
        }
        Log.i(TAG, "subnetScan: found ${found.size} host(s) with port $SMB_PORT open")
        return found
    }

    private fun localIpv4LinkAddress(context: Context): LinkAddress? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        val network = cm.activeNetwork ?: return null
        val linkProperties = cm.getLinkProperties(network) ?: return null
        return linkProperties.linkAddresses.firstOrNull { it.address is Inet4Address }
    }

    /** Null means "unsafe/unusable to scan" (subnet larger than the 1024-address cap, or a degenerate /32). */
    private fun candidateHosts(linkAddress: LinkAddress): List<String>? {
        val prefixLength = linkAddress.prefixLength
        val hostBits = 32 - prefixLength
        if (hostBits > MAX_HOST_BITS || hostBits <= 1) return null
        val addressBytes = linkAddress.address.address
        val addressInt = ((addressBytes[0].toInt() and 0xFF) shl 24) or
                ((addressBytes[1].toInt() and 0xFF) shl 16) or
                ((addressBytes[2].toInt() and 0xFF) shl 8) or
                (addressBytes[3].toInt() and 0xFF)
        val maskInt = -1 shl hostBits
        val networkInt = addressInt and maskInt
        val hostCount = 1 shl hostBits
        // exclude the network address (.0) and the broadcast address (all-ones host part)
        return (1 until hostCount - 1).map { intToIp(networkInt or it) }
    }

    private fun intToIp(value: Int): String =
            "${(value shr 24) and 0xFF}.${(value shr 16) and 0xFF}.${(value shr 8) and 0xFF}.${value and 0xFF}"

    /** Also used by DirectNetworkOpenResolver's parallel reachability check at open time (Dan, 2026-12-06). */
    internal fun probeTcpPort(ip: String, port: Int, timeoutMs: Int): Boolean = try {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(ip, port), timeoutMs)
            true
        }
    } catch (t: Throwable) {
        false
    }
}
