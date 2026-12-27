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

import android.util.Log
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

private const val TAG = "VLC/DirectNetworkOpen"
private const val NBNS_PORT = 137
private const val NBSTAT_QTYPE = 0x0021
private const val IN_QCLASS = 0x0001
private const val UNIQUE_FILE_SERVER_SUFFIX = 0x20
private const val GROUP_FLAG_BIT = 0x8000

/**
 * NetBIOS Name Service "Node Status" query (RFC 1002, section 4.2.18), the
 * same technique `nbtstat -A <ip>` / `nmblookup -A <ip>` use to ask a
 * machine directly for its own registered name. Not present anywhere in
 * Kodi's DirectNetworkOpen/NetworkScan code (confirmed by reading that
 * source) - this is the one legitimate (not invented) way to prove that an
 * IP found by [SubnetScanner] and a hostname a favorite was saved under
 * name the same physical server: the answer comes directly from that IP,
 * not a guess. On any failure/timeout/malformed response this returns null
 * silently - it must never be able to crash the background scan on an
 * untrusted network response.
 */
object NbnsResolver {

    suspend fun queryNodeName(ip: String, timeoutMs: Int = 400): String? = withContext(SubnetScanner.lowPriorityDispatcher) {
        try {
            DatagramSocket().use { socket ->
                socket.soTimeout = timeoutMs
                val query = buildNbstatQuery((0..0xFFFF).random())
                socket.send(DatagramPacket(query, query.size, InetAddress.getByName(ip), NBNS_PORT))
                val buffer = ByteArray(576)
                val response = DatagramPacket(buffer, buffer.size)
                socket.receive(response)
                val name = parseNodeName(buffer, response.length)
                Log.i(TAG, "nbns: query $ip -> ${name ?: "no usable answer"}")
                name
            }
        } catch (t: Throwable) {
            Log.i(TAG, "nbns: query $ip failed (${t.javaClass.simpleName}: ${t.message})")
            null
        }
    }

    /** Encodes the standard wildcard "*" NBSTAT query, per RFC 1002 4.2.18 / first-level NetBIOS name encoding. */
    private fun buildNbstatQuery(transactionId: Int): ByteArray {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).apply {
            writeShort(transactionId)
            writeShort(0x0000) // flags: standard query, no recursion
            writeShort(1)      // QDCOUNT
            writeShort(0)      // ANCOUNT
            writeShort(0)      // NSCOUNT
            writeShort(0)      // ARCOUNT

            val rawName = ByteArray(16).also { it[0] = '*'.code.toByte() } // wildcard name, zero-padded to 16 bytes
            writeByte(32) // encoded length: 16 bytes -> 32 nibble-encoded bytes
            for (b in rawName) {
                val value = b.toInt() and 0xFF
                writeByte('A'.code + ((value shr 4) and 0x0F))
                writeByte('A'.code + (value and 0x0F))
            }
            writeByte(0) // no scope: root label terminator

            writeShort(NBSTAT_QTYPE)
            writeShort(IN_QCLASS)
        }
        return buffer.toByteArray()
    }

    /**
     * Extracts the first unique (non-group) name with the "file server
     * service" suffix (0x20) from a Node Status response - the actual
     * server/computer name used to register SMB shares. Every step is
     * bounds-checked; any unexpected/truncated shape yields null rather
     * than throwing.
     */
    private fun parseNodeName(response: ByteArray, length: Int): String? {
        try {
            var offset = 12 // fixed 12-byte header, same layout as the query
            if (offset >= length) return null

            val echoedNameLen = response[offset].toInt() and 0xFF
            offset += 1
            if (echoedNameLen != 32 || offset + 32 + 1 + 2 + 2 + 4 + 2 + 1 > length) return null
            offset += 32 // echoed encoded name
            offset += 1  // root label terminator
            offset += 2  // TYPE
            offset += 2  // CLASS
            offset += 4  // TTL
            offset += 2  // RDLENGTH (value not needed - bounds are checked per-entry below)

            val numNames = response[offset].toInt() and 0xFF
            offset += 1

            repeat(numNames) {
                if (offset + 18 > length) return null
                val nameBytes = response.copyOfRange(offset, offset + 15)
                val suffix = response[offset + 15].toInt() and 0xFF
                val flags = ((response[offset + 16].toInt() and 0xFF) shl 8) or (response[offset + 17].toInt() and 0xFF)
                offset += 18

                val isGroup = (flags and GROUP_FLAG_BIT) != 0
                if (!isGroup && suffix == UNIQUE_FILE_SERVER_SUFFIX) {
                    val name = String(nameBytes, Charsets.US_ASCII).trim()
                    if (name.isNotEmpty()) return name
                }
            }
        } catch (t: Throwable) {
            return null
        }
        return null
    }
}
