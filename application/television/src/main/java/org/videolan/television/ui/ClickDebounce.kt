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

package org.videolan.television.ui

import android.os.SystemClock
import android.view.View

private const val DEBOUNCE_INTERVAL_MS = 600L

// Timestamp per-view (in closure), nu global pe proces - altfel doua butoane DIFERITE atinse la
// mai putin de 600ms distanta se blocau reciproc (al doilea click era inghitit silentios).
fun View.setOnClickListenerDebounced(action: (View) -> Unit) {
    var lastClickElapsedRealtime = 0L
    setOnClickListener { v ->
        val now = SystemClock.elapsedRealtime()
        if (now - lastClickElapsedRealtime >= DEBOUNCE_INTERVAL_MS) {
            lastClickElapsedRealtime = now
            action(v)
        }
    }
}
