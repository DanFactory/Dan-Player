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
import android.util.Log
import android.view.View
import android.view.ViewTreeObserver
import org.videolan.resources.AppContextProvider
import org.videolan.tools.DanDiag
import org.videolan.vlc.PlaybackService
import java.io.File
import java.util.WeakHashMap

/**
 * Dan (2026-11-28): log TEMPORAR DIAG_LOAD (DanDiag.LOAD). La fiecare 2 s, cat ruleaza un film:
 *  - mod: ecran intreg / PIP
 *  - cadre decodate / afisate / pierdute (statisticile VLC)
 *  - de cate ori s-a redesenat fiecare fereastra a interfetei (ecranul din fata, fereastra PIP)
 *  - procesorul pe fir (main, RenderThread, decodor VlcObject, AWindowHandler), in % dintr-un nucleu
 * Doar citeste si scrie in log - nu schimba nimic in redare.
 */
object DanDiagLoad {
    private const val TAG = "DIAG_LOAD"
    private const val PERIOD = 2000L
    private val handler = Handler(Looper.getMainLooper())
    private var running = false

    private var lastDecoded = -1
    private var lastDisplayed = -1
    private var lastLost = -1
    private val drawCounts = WeakHashMap<View, IntArray>()
    private val listeners = WeakHashMap<View, ViewTreeObserver.OnDrawListener>()
    private var lastCpu: Map<String, Long> = emptyMap()
    private val hz = 100L // USER_HZ pe Android

    // contoare puse din PopupManager / PopupLayout (fir principal)
    @JvmField var newLayout = 0
    @JvmField var setAr = 0
    @JvmField var applyLayout = 0
    @JvmField var applyAnchor = 0
    private val layoutCounts = WeakHashMap<View, IntArray>()

    private fun watchLayout(v: View?) {
        if (v == null || layoutCounts.containsKey(v)) return
        val c = IntArray(1)
        v.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> c[0]++ }
        layoutCounts[v] = c
    }

    private fun layoutsOf(v: View?): Int {
        val c = v?.let { layoutCounts[it] } ?: return -1
        val n = c[0]; c[0] = 0
        return n
    }

    /** elementele din fereastra cu o animatie in curs (care cer redesenare la fiecare cadru) */
    private fun animating(root: View?): String {
        if (root == null) return "-"
        val out = ArrayList<String>()
        fun name(v: View) = try { if (v.id != View.NO_ID) v.resources.getResourceEntryName(v.id) else v.javaClass.simpleName } catch (e: Exception) { v.javaClass.simpleName }
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE) return
            val a = v.animation
            if (a != null && a.hasStarted() && !a.hasEnded()) out.add("${name(v)}:animatie")
            val bg = v.background
            if (bg is android.graphics.drawable.Animatable && bg.isRunning) out.add("${name(v)}:fundal-animat")
            if (v is android.widget.ImageView) (v.drawable as? android.graphics.drawable.Animatable)?.takeIf { it.isRunning }?.let { out.add("${name(v)}:imagine-animata") }
            if (v is android.widget.ProgressBar && v.isIndeterminate) out.add("${name(v)}:progres-nedeterminat")
            if (v is android.widget.TextView && v.ellipsize == android.text.TextUtils.TruncateAt.MARQUEE && v.isSelected) out.add("${name(v)}:text-derulant")
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return if (out.isEmpty()) "nimic" else out.joinToString(",")
    }

    fun start() {
        if (!DanDiag.LOAD || running) return
        running = true
        lastCpu = threadTicks()
        handler.postDelayed(tick, PERIOD)
    }

    private fun watch(v: View?) {
        if (v == null || listeners.containsKey(v)) return
        val counter = IntArray(1)
        val l = ViewTreeObserver.OnDrawListener { counter[0]++ }
        try { v.viewTreeObserver.addOnDrawListener(l) } catch (e: Exception) { return }
        listeners[v] = l
        drawCounts[v] = counter
    }

    private fun drawsOf(v: View?): Int {
        val c = v?.let { drawCounts[it] } ?: return -1
        val n = c[0]; c[0] = 0
        return n
    }

    /** ticks de procesor (utime+stime) pe numele firului, insumate pe nume */
    private fun threadTicks(): Map<String, Long> {
        val out = HashMap<String, Long>()
        val tasks = File("/proc/self/task").listFiles() ?: return out
        for (t in tasks) {
            try {
                val stat = File(t, "stat").readText()
                val name = stat.substring(stat.indexOf('(') + 1, stat.lastIndexOf(')'))
                val rest = stat.substring(stat.lastIndexOf(')') + 2).split(' ')
                val ticks = rest[11].toLong() + rest[12].toLong()
                val key = when {
                    name.startsWith("VlcObject") -> "decodor/VLC"
                    name.startsWith("AWindowHandler") -> "AWindowHandler"
                    name == "RenderThread" -> "RenderThread"
                    t.name == android.os.Process.myPid().toString() -> "main"
                    else -> "altele"
                }
                out[key] = (out[key] ?: 0L) + ticks
            } catch (e: Exception) { }
        }
        return out
    }

    private val tick = object : Runnable {
        override fun run() {
            val service = PlaybackService.instance
            if (service == null || !DanDiag.LOAD) { running = false; return }
            if (service.isPlaying && service.videoTracksCount > 0) {
                val activity = AppContextProvider.currentActivity
                val actView = activity?.window?.decorView
                val popupView = service.danPopupRoot()
                watch(actView); watch(popupView)
                val stats = try { service.mediaplayer.media?.let { m -> m.stats.also { m.release() } } } catch (e: Exception) { null }
                val dec = stats?.decodedVideo ?: -1
                val disp = stats?.displayedPictures ?: -1
                val lost = stats?.lostPictures ?: -1
                val dDec = if (lastDecoded >= 0 && dec >= 0) dec - lastDecoded else -1
                val dDisp = if (lastDisplayed >= 0 && disp >= 0) disp - lastDisplayed else -1
                val dLost = if (lastLost >= 0 && lost >= 0) lost - lastLost else -1
                lastDecoded = dec; lastDisplayed = disp; lastLost = lost
                val cpu = threadTicks()
                val sec = PERIOD / 1000.0
                val cpuTxt = cpu.keys.sorted().joinToString(" ") { k ->
                    val d = (cpu[k] ?: 0L) - (lastCpu[k] ?: 0L)
                    "$k=${(d * 100.0 / hz / sec).toInt()}%"
                }
                lastCpu = cpu
                val mode = if (service.isPlayingPopup) "PIP" else "ECRAN INTREG"
                watchLayout(popupView)
                Log.i(TAG, "$mode | 2s: decodate=$dDec afisate=$dDisp pierdute=$dLost | redesenari: " +
                        "${activity?.javaClass?.simpleName}=${drawsOf(actView)} fereastraPIP=${drawsOf(popupView)} | procesor: $cpuTxt")
                if (service.isPlayingPopup) {
                    Log.i(TAG, "PIP | 2s: asezariNoi(onNewVideoLayout)=$newLayout raport(setVideoAspectRatio)=$setAr " +
                            "applyLayout=$applyLayout applyAnchor=$applyAnchor reasezariFereastra=${layoutsOf(popupView)} | " +
                            "animatii fereastraPIP: ${animating(popupView)} | animatii ${activity?.javaClass?.simpleName}: ${animating(actView)}")
                }
                newLayout = 0; setAr = 0; applyLayout = 0; applyAnchor = 0
            }
            handler.postDelayed(this, PERIOD)
        }
    }
}
