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

package org.videolan.television.util

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Cache de AFIȘARE generic, exclusiv pentru randarea inițială (pornire rece) a rândurilor
 * de pe Home care au o sursă reală persistentă (Room/Medialibrary/etc.). NU e sursă de
 * adevăr - sursa reală rămâne mereu autoritativă; acest cache nu e folosit NICIODATĂ
 * pentru verificarea existenței, scanare de foldere/servere, sau orice alt proces - doar
 * pentru a furniza Home-ului o listă de afișat imediat, înainte ca sursa reală să răspundă.
 *
 * O singură instanță fizică de SharedPreferences, chei distincte per listă (`cacheKey`) -
 * SINGURUL loc din aplicație care atinge acest SharedPreferences pentru orice rând Home.
 * Nu specific niciunui tip de element - reutilizat identic pentru Favorite, Playlisturi,
 * sau orice altă listă persistentă viitoare, fără workaround separat per tip.
 */
class PersistentRowCache<T>(
    private val context: Context,
    private val cacheKey: String,
    private val serialize: (T) -> JSONObject,
    private val deserialize: (JSONObject) -> T?
) {
    private fun prefs() = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Dacă intrarea e absentă, goală sau coruptă, întoarce listă goală - niciodată o eroare;
     *  cache-ul e doar un accelerator de afișare, nu o condiție pentru funcționare. */
    fun read(): List<T> = try {
        val raw = prefs().getString(cacheKey, null)
        if (raw.isNullOrEmpty()) emptyList()
        else {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                try {
                    deserialize(array.getJSONObject(i))
                } catch (e: Exception) {
                    null
                }
            }
        }
    } catch (e: Exception) {
        emptyList()
    }

    /** Scrie starea confirmată de sursa reală. Eșecul de scriere e ignorat intenționat. */
    fun write(list: List<T>) {
        try {
            val array = JSONArray()
            list.forEach { array.put(serialize(it)) }
            prefs().edit().putString(cacheKey, array.toString()).apply()
        } catch (e: Exception) {
            // ignorat intenționat - vezi nota de clasă
        }
    }

    private companion object {
        const val PREFS_NAME = "home_row_display_cache"
    }
}
