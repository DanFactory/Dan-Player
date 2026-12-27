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

package org.videolan.vlc.util

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * DANDIAG_CLIP (2026-12-06) - diagnostic sub comutatorul DanDiag.CLIP: clipirile la trecerea ecran intreg <-> PIP.
 * Scrie fiecare schimbare a ecranului (mod, frecventa, HDR) si pasii trecerii, cu ora lor (din logcat).
 * Nu schimba nimic in comportament.
 */
object DanDiagClip {
    private const val TAG = "DANDIAG_CLIP"
    @Volatile private var started = false

    fun start(context: Context) {
        if (!org.videolan.tools.DanDiag.CLIP) return   // comutatorul diagnosticelor (DanDiag)
        if (started) return
        started = true
        val dm = context.applicationContext.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        dm.registerDisplayListener(object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) { Log.i(TAG, "ecran adaugat id=$displayId") }
            override fun onDisplayRemoved(displayId: Int) { Log.i(TAG, "ecran scos id=$displayId") }
            override fun onDisplayChanged(displayId: Int) {
                val d = dm.getDisplay(displayId)
                val m = d?.mode
                Log.i(TAG, "ecran schimbat id=$displayId mod=${m?.modeId} ${m?.physicalWidth}x${m?.physicalHeight}@${m?.refreshRate} " +
                        "hdr=${d?.hdrCapabilities?.supportedHdrTypes?.joinToString()} stare=${d?.state}")
            }
        }, Handler(Looper.getMainLooper()))
        Log.i(TAG, "pornit")
    }

    fun log(step: String) { if (org.videolan.tools.DanDiag.CLIP) Log.i(TAG, step) }
}
