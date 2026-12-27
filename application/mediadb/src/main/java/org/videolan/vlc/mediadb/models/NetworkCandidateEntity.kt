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

package org.videolan.vlc.mediadb.models

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * Persistent form of a Direct Network Open candidate server. Mirrors
 * org.videolan.vlc.util.directopen.NetworkCandidate (the in-memory/business
 * model, untouched) plus two persistence-only fields (hasCredentials,
 * lastSeen) that model doesn't carry. Never stores a password - only whether
 * libVLC/VLC already has credentials stored for this host.
 */
@Entity(tableName = "network_candidates", primaryKeys = ["scheme", "host", "path"])
data class NetworkCandidateEntity(
    @ColumnInfo(name = "scheme")
    val scheme: String,
    @ColumnInfo(name = "host")
    val host: String,
    @ColumnInfo(name = "path")
    val path: String,
    @ColumnInfo(name = "user_info")
    val userInfo: String?,
    @ColumnInfo(name = "port")
    val port: Int,
    @ColumnInfo(name = "aliases")
    val aliases: Set<String>,
    @ColumnInfo(name = "has_credentials")
    val hasCredentials: Boolean,
    @ColumnInfo(name = "last_seen")
    val lastSeen: Long
)
