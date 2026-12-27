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

package org.videolan.vlc.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import org.videolan.vlc.mediadb.models.NetworkCandidateEntity

@Dao
interface NetworkCandidateDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insert(candidate: NetworkCandidateEntity)

    @Query("SELECT * FROM network_candidates")
    fun getAll(): List<NetworkCandidateEntity>

    @Query("SELECT COUNT(*) FROM network_candidates")
    fun count(): Int

    @Query("SELECT * FROM network_candidates ORDER BY last_seen ASC LIMIT :n")
    fun getOldest(n: Int): List<NetworkCandidateEntity>

    @Query("DELETE FROM network_candidates WHERE scheme = :scheme AND host = :host AND path = :path")
    fun delete(scheme: String, host: String, path: String)
}
