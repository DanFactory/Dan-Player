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
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.tools.KEY_DAN_BLOCK_PROTECTION
import org.videolan.tools.Settings
import org.videolan.tools.isAppStarted
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.R
import kotlin.math.abs

/**
 * Dan (2026-12-27): Setari avansate -> Video -> "Protectie blocare interfata" (implicit OPRITA). Sacadarea e PERMISA; se
 * opreste doar filmul care practic nu se mai reda, dupa cadrele NOI ajunse pe ecran: cel mult [FEW] in ultimele [WINDOW] ms, sau
 * sub [SHARE] din cadrele filmului in ultimele [LONG] ms. Cadre noi = decodate minus pierdute (motorul numara doar imaginile terminate, decoder.c); "displayedPictures" NU e bun
 * (motorul redeseneaza acelasi cadru la 80 ms si il numara). Transmisiunile din internet nu sunt atinse (Dan). Atunci: filmul e pus pe PAUZA (ultimul cadru
 * ramane pe ecran) si nu mai poate fi pornit pana la inchidere, mesaj; PIP-ul ramane pe ecran si se inchide din meniu, din ecran intreg cu BACK. In afara
 * programului (PIP peste alte aplicatii) nu se aplica.
 *
 * REGULA: nicio intrebare catre motor pe firul principal (blocajul din 27.12 17:26). Totul se citeste pe firul de aici; daca
 * motorul nu raspunde, asteapta doar acest fir. Bifa oprita = nu porneste nimic.
 */
object DanBlockProtection {
    private const val TAG = "VLC/DanBlockProtection"
    private const val PERIOD = 250L
    private const val WINDOW = 2000L
    private const val FEW = 2
    private const val LONG = 4000L
    private const val SHARE = 0.25f
    /** Dupa pornire / salt / schimbare de ecran se masoara de la primul cadru nou; daca nu apare niciunul, de la atat. */
    private const val MAX_WAIT = 6000L

    private class Sample(val at: Long, val shown: Int, val lost: Int, val read: Int)

    /** Fisiere (box, stick, disc, retea locala). Restul = transmisiuni, neatinse. */
    private val LOCAL = setOf("file", "content", "fd", "smb", "nfs", "ftp", "ftps", "ftpes", "sftp")

    private val main = Handler(Looper.getMainLooper())
    private val worker by lazy { Handler(HandlerThread("DanBlock").apply { start() }.looper) }

    @Volatile private var running = false
    /** Incarcare din retea, ecran nou, pista noua: masurarea o ia de la capat. */
    @Volatile private var restartAt = 0L

    // doar pe firul de verificare
    private var player: MediaPlayer? = null
    private var restartSeen = 0L
    private var time = 0L
    private var at = 0L
    private var freshAt = 0L
    private var freshShown = 0
    private var measuring = false
    private val samples = ArrayDeque<Sample>()

    /** Evenimentele playerului (firul principal). */
    fun onEvent(service: PlaybackService, event: MediaPlayer.Event) {
        when (event.type) {
            MediaPlayer.Event.Buffering -> if (event.buffering < 100f) restartAt = SystemClock.uptimeMillis()
            MediaPlayer.Event.Vout, MediaPlayer.Event.ESSelected -> restartAt = SystemClock.uptimeMillis()
            MediaPlayer.Event.Playing -> {
                restartAt = SystemClock.uptimeMillis()
                if (!running && isOn(service)) {
                    running = true
                    worker.postDelayed(tick, PERIOD)
                }
            }
        }
    }

    private fun isOn(service: PlaybackService) = Settings.getInstance(service).getBoolean(KEY_DAN_BLOCK_PROTECTION, false)

    private val tick = object : Runnable {
        override fun run() {
            val service = PlaybackService.instance
            if (service == null || !service.playlistManager.player.isPlaying() || !isOn(service)) {
                player = null
                running = false
                return
            }
            try {
                check(service)
            } catch (e: Exception) {
                player = null
            }
            worker.postDelayed(this, PERIOD)
        }
    }

    private fun check(service: PlaybackService) {
        val controller = service.playlistManager.player
        val mp = controller.mediaplayer
        if (!isAppStarted() || controller.hasRenderer || !controller.pausable || mp.danIsFilmBlocked() ||
                service.currentMediaWrapper?.type == MediaWrapper.TYPE_AUDIO) {
            player = null
            return
        }
        if (!mp.retain()) return   // playerul nu poate fi eliberat cat e citit
        try {
            val media = mp.media ?: return
            try {
                if (media.uri?.scheme?.lowercase() !in LOCAL) {
                    player = null
                    return
                }
                val stats = media.stats ?: return
                val now = SystemClock.uptimeMillis()
                val t = controller.getCurrentTime()
                val dt = now - at
                val shown = stats.decodedVideo - stats.lostPictures   // cadre noi, fara redesenari
                val restart = restartAt
                // film nou, revenire in program, salt in film, incarcare, ecran nou -> de la zero
                val fresh = player !== mp || (restart != restartSeen && (measuring || shown > freshShown)) ||
                        shown < (samples.lastOrNull()?.shown ?: 0) - 5 ||
                        dt > 3000L || abs((t - time) - dt * (controller.speed.value ?: 1f)) > 3000f
                player = mp
                restartSeen = restart
                time = t
                at = now
                if (fresh) {
                    samples.clear()
                    measuring = false
                    freshAt = now
                    freshShown = shown
                }
                if (!measuring) {
                    measuring = now - freshAt >= MAX_WAIT || (shown > freshShown && now - freshAt >= 1000L)
                    if (!measuring) return
                }
                samples.addLast(Sample(now, shown, stats.lostPictures, stats.demuxReadBytes))
                while (samples.size > 1 && now - samples[1].at >= LONG) samples.removeFirst()
                val last = samples.last()
                val short = samples.lastOrNull { now - it.at >= WINDOW } ?: return
                val long = samples.first().takeIf { now - it.at >= LONG }
                val rate = frameRate(media) * (controller.speed.value ?: 1f)
                val share = if (long != null && rate > 0f) (last.shown - long.shown) * 1000f / (now - long.at) / rate else 1f
                val first = if (last.shown - short.shown <= FEW) short else if (long != null && share < SHARE) long else return
                if (last.read == first.read) return   // nu mai vin date (retea / sfarsitul fisierului), nu e vina decodorului
                val length = controller.getLength()
                if (length > 0 && length - t < 5000L) return
                // film facut din poze (cateva cadre pe secunda din fabrica) -> nu e blocaj, afara de cazul cu cadre pierdute
                if (last.lost == first.lost && rate < 5f) return
                Log.w(TAG, "film oprit (pauza): ${last.shown - first.shown} cadre in ${now - first.at} ms, pierdute ${last.lost - first.lost}")
                player = null
                mp.danBlockFilm()
                main.post { showMessage() }
            } finally {
                media.release()
            }
        } finally {
            mp.release()
        }
    }

    fun showMessage() {
        PlaybackService.instance?.let { it.showToast(it.getString(R.string.dan_block_protection_msg), Toast.LENGTH_LONG) }
    }

    /** Cadre pe secunda declarate de fisier; 0 = necunoscut. */
    private fun frameRate(media: IMedia): Float {
        var best = 0f
        for (i in 0 until media.trackCount) (media.getTrack(i) as? IMedia.VideoTrack)?.let {
            if (it.frameRateDen > 0) (it.frameRateNum.toFloat() / it.frameRateDen).let { f -> if (f <= 130f) best = maxOf(best, f) }
        }
        return best
    }
}
