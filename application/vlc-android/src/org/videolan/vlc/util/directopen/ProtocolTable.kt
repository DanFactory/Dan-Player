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

/**
 * Protocol/marker table for Direct Network Opening. Extending to a new
 * server standard (WebDAV, a specific NAS vendor scheme, etc.) is a table
 * addition here, not new branching code elsewhere in the module - the
 * actual connection is always delegated to libVLC via a plain
 * "scheme://..." URI, never implemented manually in this module.
 */
object ProtocolTable {

    /** Schemes libVLC can open natively that this module is allowed to resolve to. */
    val NATIVE_PROTOCOLS: Set<String> = setOf(
            "smb", "nfs", "ftp", "ftps", "sftp", "dav", "davs", "upnp"
    )

    /**
     * Local-proxy path marker segment -> protocol scheme, e.g. a file manager's
     * loopback HTTP proxy path like ".../SMB/0/H/movie.mkv" names the protocol
     * via the "SMB" segment.
     */
    val PROXY_MARKERS: Map<String, String> = mapOf(
            "SMB" to "smb",
            "NFS" to "nfs",
            "FTP" to "ftp"
    )
}
