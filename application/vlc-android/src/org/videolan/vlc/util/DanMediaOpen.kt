/*
 * Dan player
 * Copyright (C) 2026 Daniel Iorga
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 */

package org.videolan.vlc.util

import android.os.SystemClock

/** Dan (2026-12-25): momentul deschiderii fiecarui film / piese - pentru wallpaper-ul animat: efortul deschiderii (de la
 *  inceputul deschiderii pana la [GRACE_MS] dupa pornire) NU se numara la regulile care il opresc (sacadare / procesor). */
object DanMediaOpen {
    const val GRACE_MS = 3000L          // Dan: 3 s deocamdata
    private const val MAX_OPEN_MS = 15000L   // deschidere fara pornire (eroare) - nu ramane "in deschidere" la nesfarsit
    @Volatile private var openAt = 0L
    @Volatile private var playingAt = 0L

    fun onOpen() { openAt = SystemClock.uptimeMillis() }
    fun onPlaying() { playingAt = SystemClock.uptimeMillis() }

    /** true = in deschidere sau in primele [GRACE_MS] dupa pornire. */
    fun inOpening(): Boolean {
        val now = SystemClock.uptimeMillis()
        if (openAt == 0L) return false
        if (playingAt < openAt) return now - openAt < MAX_OPEN_MS
        return now - playingAt < GRACE_MS
    }
}
