/*
 * ************************************************************************
 *  BitmapCache.kt
 * *************************************************************************
 * Copyright © 2020 VLC authors and VideoLAN
 * Author: Nicolas POMEPUY
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston MA 02110-1301, USA.
 * **************************************************************************
 *
 *
 */

/*****************************************************************************
 * BitmapCache.java
 *
 * Copyright © 2012 VLC authors and VideoLAN
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston MA 02110-1301, USA.
 */

package org.videolan.tools

import android.graphics.Bitmap
import android.util.Log
import android.util.LruCache
import videolan.org.commontools.BuildConfig

object BitmapCache {
    private const val TAG = "VLC/BitmapCache"
    private val memCache: LruCache<String, Bitmap>

    init {

        // Use 20% of the available memory for this memory cache.
        val cacheSize = Runtime.getRuntime().maxMemory() / 5

        if (BuildConfig.DEBUG)
            Log.i(TAG, "LRUCache size set to " + cacheSize.readableSize())

        memCache = object : LruCache<String, Bitmap>(cacheSize.toInt()) {

            override fun sizeOf(key: String, value: Bitmap): Int {
                return value.rowBytes * value.height
            }
        }
    }

    @Synchronized
    fun getBitmapFromMemCache(key: String?): Bitmap? {
        if (key == null) return null
        val b = memCache.get(key)
        if (b == null) {
            memCache.remove(key)
            return null
        }
        return b
    }

    @Synchronized
    fun addBitmapToMemCache(key: String?, bitmap: Bitmap?) {
        if (key != null && bitmap != null && getBitmapFromMemCache(key) == null) {
            memCache.put(key, bitmap)
        }
    }

    // Dan (2026-09-28): Reset complet pe film - scoate din memorie toate variantele (latimi)
    // miniaturii unui film; cheile sunt "<cale>_<latime>".
    @Synchronized
    fun removeByPrefix(prefix: String) {
        memCache.snapshot().keys.filter { it.startsWith(prefix) }.forEach { memCache.remove(it) }
    }

    // Dan (2026-11-25): scoate o singura cheie - preincarcarea pozelor din file manager isi sterge
    // la iesirea din folder exact pozele pe care le-a pus ea (BaseBrowserTvFragment).
    @Synchronized
    fun remove(key: String) {
        memCache.remove(key)
    }

    @Synchronized
    fun clear() {
        memCache.evictAll()
    }
}
