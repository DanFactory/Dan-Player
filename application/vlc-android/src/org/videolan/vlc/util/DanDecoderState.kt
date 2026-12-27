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

import android.os.Handler
import android.os.Looper
import org.videolan.libvlc.MediaPlayer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dan (2026-12-13): decodorul video ACTIV (mediacodec / avcodec / ...) fara sa blocheze firul interfetei.
 * MediaPlayer.getActiveVideoDecoder() ia lacatul intrarii VLC (input_Control -> vlc_mutex_lock); la derulare pe SW
 * motorul il tine ocupat si interfata astepta -> ANR (jurnal .253 13.12 03:56, VideoPlayerActivity "Input dispatching
 * timed out", main in libvlc_video_get_decoder_module). Acum intrebarea se pune pe un fir separat; apelantii primesc
 * ultimul raspuns aflat pentru FILMUL CURENT (axioma 6: tot decodorul real, nu intentia) si, cand vine unul nou,
 * [onChanged] e chemat pe firul interfetei.
 */
object DanDecoderState {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "DanDecoderState").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    private val running = AtomicBoolean(false)
    @Volatile private var key: Any? = null
    @Volatile private var value: String? = null

    /** Ultimul decodor aflat pentru [mediaKey] (null = inca neaflat / alt film); cere in fundal unul proaspat. */
    fun get(mp: MediaPlayer?, mediaKey: Any?, onChanged: (() -> Unit)? = null): String? {
        if (mp == null) return null
        if (mediaKey != key) { key = mediaKey; value = null }
        if (running.compareAndSet(false, true)) {
            worker.execute {
                val fresh = try { if (mp.isReleased) null else mp.getActiveVideoDecoder() } catch (e: Throwable) { null }
                running.set(false)
                if (mediaKey == key && fresh != value) {
                    value = fresh
                    if (onChanged != null) main.post(onChanged)
                }
            }
        }
        return if (mediaKey == key) value else null
    }
}
