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

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import java.io.File

/**
 * Dan (2026-12-20): motorul WebP propriu al wallpaper-urilor programului (Suc / Cuburi / Karma) - libwebp (libdanwebp.so),
 * in locul AnimatedImageDrawable. Plan: Tema/PLANURI/Motor-WebP-propriu-2026-12-20.md.
 *
 * Cadrele la duratele din fisier, bucla fara sfarsit. Pornire / oprire dupa DanWallpaperController; oprit = ramane
 * cadrul curent, pornit din nou = continua de la el. PIP cu film: incetinire 0,5 s cu fade intre cadre, apoi fix;
 * reluare: accelerare 0,5 s cu fade. La intrarea in program prima animatie porneste dupa ce Home se incarca.
 *
 * Cadrele se scriu pe rand in 3 memorii HardwareBuffer citite direct de placa video (Bitmap.wrapHardwareBuffer) - fara
 * urcarea pozei de 8 MB la fiecare cadru, care facea desenarea sa dureze ~20 ms din 33 si cadrele sa rateze ecranul
 * (masurat 20.12: ajungeau pe ecran 33/33/100 ms in loc de 67/67/33). Firul motorului scrie in memoria afisata acum
 * doua cadre, firul principal o arata la momentul cadrului. Daca memoriile nu se pot crea -> 2 Bitmap-uri obisnuite.
 */
class DanWebpDrawable private constructor(
    private var handle: Long, private val w: Int, private val h: Int, val frameCount: Int, firstTs: Int,
    private val shown: Array<Bitmap>, private val targets: Array<Any>
) : Drawable(), Animatable {

    companion object {
        /** Dan (2026-12-20): la intrarea in program prima animatie porneste abia dupa ce Home termina de incarcat
         *  (minim 1 s, apoi primul moment liber al firului principal, cel tarziu la 3 s) - masurat pe .253: la pornire
         *  primele cadre stateau 133 ms pe ecran. Pana atunci se vede primul cadru. O singura data pe proces. */
        private var warm = false
        private const val WARM_MIN_MS = 1000L
        private const val WARM_MAX_MS = 3000L

        private val loaded: Boolean by lazy {
            try { System.loadLibrary("danwebp"); true } catch (t: Throwable) { false }
        }
        private val worker: Handler by lazy { Handler(HandlerThread("DanWebp").apply { start() }.looper) }

        /** null = nu se poate (librarie lipsa, fisier stricat, WebP static) -> drumul vechi. Pe fir de fundal. */
        fun open(f: File): DanWebpDrawable? {
            if (!loaded) return null
            return try {
                val info = IntArray(4)
                val hnd = nativeOpen(f.readBytes(), info)
                if (hnd == 0L) return null
                if (info[2] <= 1) { nativeClose(hnd); return null }     // o singura imagine - drumul vechi
                val bufs = hardwareBuffers(info[0], info[1])
                val shown: Array<Bitmap>
                val targets: Array<Any>
                if (bufs != null) { shown = bufs.first; targets = bufs.second }
                else {
                    shown = Array(2) { Bitmap.createBitmap(info[0], info[1], Bitmap.Config.ARGB_8888) }
                    targets = Array(2) { shown[it] }
                }
                val ts = next(hnd, targets[0])
                if (ts < 0) { nativeClose(hnd); return null }
                DanWebpDrawable(hnd, info[0], info[1], info[2], ts, shown, targets)
            } catch (t: Throwable) { null }
        }

        /** Dan (2026-12-21): acelasi motor nativ si pentru wallpaper-ul JSON (DanLottieDrawable). */
        val nativeLoaded get() = loaded
        internal fun hwBuffers(w: Int, h: Int) = hardwareBuffers(w, h)
        internal fun copyToHwb(src: Bitmap, dst: android.hardware.HardwareBuffer): Boolean =
            loaded && try { nativeCopyToHwb(src, dst) == 0 } catch (t: Throwable) { false }
        @JvmStatic private external fun nativeCopyToHwb(bitmap: Bitmap, buffer: android.hardware.HardwareBuffer): Int

        private fun hardwareBuffers(w: Int, h: Int): Pair<Array<Bitmap>, Array<Any>>? = try {
            val usage = android.hardware.HardwareBuffer.USAGE_CPU_WRITE_OFTEN or android.hardware.HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE
            val hbs = Array(3) { android.hardware.HardwareBuffer.create(w, h, android.hardware.HardwareBuffer.RGBA_8888, 1, usage) }
            val cs = android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB)
            val bms = Array(3) { Bitmap.wrapHardwareBuffer(hbs[it], cs) ?: throw IllegalStateException() }
            Pair(bms, Array<Any>(3) { hbs[it] })
        } catch (t: Throwable) { null }

        private fun next(hnd: Long, target: Any): Int =
            if (target is android.hardware.HardwareBuffer) nativeNextHwb(hnd, target) else nativeNext(hnd, target as Bitmap)

        @JvmStatic private external fun nativeOpen(bytes: ByteArray, info: IntArray): Long
        @JvmStatic private external fun nativeNext(handle: Long, bitmap: Bitmap): Int
        @JvmStatic private external fun nativeNextHwb(handle: Long, buffer: android.hardware.HardwareBuffer): Int
        @JvmStatic private external fun nativeReset(handle: Long)
        @JvmStatic private external fun nativeClose(handle: Long)
    }

    private val main = Handler(Looper.getMainLooper())
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var front = 0                     // memoria afisata acum (firul principal)
    private val nextIndex get() = (front + 1) % targets.size

    // doar pe firul principal
    private var running = false
    private var released = false
    private var gen = 0                       // fiecare pornire / oprire invalideaza cererile vechi
    private var curDur = firstTs.coerceAtLeast(1)   // cat sta pe ecran cadrul afisat
    private var shownAt = 0L
    private var backReady = false             // cadrul urmator e deja decodat in "back" (oprit inainte sa fie afisat)
    private var backDur = 0
    // doar pe firul motorului
    private var lastTs = firstTs

    private fun durationOf(ts: Int): Int {
        val d = if (ts > lastTs) ts - lastTs else ts      // ts scade = bucla reluata
        lastTs = ts
        return if (d <= 0) 100 else d
    }

    /** Firul motorului: decodeaza cadrul urmator in memoria urmatoare, apoi il programeaza pe firul principal. */
    private fun requestDecode(g: Int) {
        val target = targets[nextIndex]
        worker.post {
            if (handle == 0L) return@post
            val ts = next(handle, target)
            val dur = if (ts < 0) -1 else durationOf(ts)
            main.post { onDecoded(g, dur) }
        }
    }

    private fun onDecoded(g: Int, dur: Int) {
        if (released) return
        if (dur < 0) { running = false; return }          // eroare de decodare - ramane cadrul curent
        backReady = true
        backDur = dur
        if (g != gen || !running) return                   // oprit intre timp - cadrul asteapta pornirea
        scheduleShow(g)
    }

    private fun scheduleShow(g: Int) {
        var at = shownAt + (curDur * slowFactor()).toLong()
        // Dan (2026-12-20): ultimul cadru al opririi se topeste mai lung (min LAST_FADE_MS) - oprire moale, fara salt la capat
        if (slowing && at - slowStart >= SLOW_MS) at = maxOf(at, shownAt + LAST_FADE_MS)
        // Dan (2026-12-20): oprirea se termina SIGUR la timp (SLOW_MS + LAST_FADE_MS), oricat de incet ar decoda motorul
        // cand placa video / procesorul sunt ocupate - fara sacadare prelungita in timpul opririi
        if (slowing) at = minOf(at, slowStart + SLOW_MS + LAST_FADE_MS)
        // Dan (2026-12-20): in incetinire / accelerare cadrul curent se topeste in urmatorul (fade), redesenat la
        // fiecare improspatare a ecranului - fara salturile cadrelor tinute mai mult pe ecran
        fadeEnd = if (slowing || accelerating) at else 0L
        if (fadeEnd != 0L) invalidateSelf()
        main.postAtTime({
            if (g != gen || !running || released || !backReady) return@postAtTime
            checkLate(SystemClock.uptimeMillis() - at)
            front = nextIndex
            backReady = false
            fadeEnd = 0L
            curDur = backDur
            shownAt = SystemClock.uptimeMillis()
            invalidateSelf()
            // capatul incetinirii: oprire pe un cadru intreg (fara fade ramas la jumatate)
            if (slowing && shownAt - slowStart >= SLOW_MS) { stop(); return@postAtTime }
            requestDecode(g)
        }, this, at.coerceAtLeast(SystemClock.uptimeMillis()))
    }

    // Dan (2026-12-20): sacadarea masurata de wallpaper - cadrul schimbat mai tarziu decat trebuia (decodare / placa video /
    // memorie ocupate, nu doar procesorul). Peste LATE_COUNT cadre intarziate intr-o secunda -> onStutter (o data pe pornire).
    // Ignorat in primele GRACE_MS dupa pornire si in incetinire / accelerare.
    var onStutter: (() -> Unit)? = null
    private val LATE_MS = 50L   // Dan (2026-12-21): era 25 - oprea la orice sacadare mica
    private val LATE_COUNT = 6
    private val GRACE_MS = 1500L
    private val lateAt = ArrayDeque<Long>()
    private var beganAt = 0L
    private var stutterSent = false

    private fun checkLate(late: Long) {
        val now = SystemClock.uptimeMillis()
        if (stutterSent || slowing || accelerating || now - beganAt < GRACE_MS || late <= LATE_MS) return
        // Dan (2026-12-25): efortul deschiderii unui film / piese (pana la 3 s dupa pornire) nu se numara - si se uita
        if (org.videolan.vlc.util.DanMediaOpen.inOpening()) { lateAt.clear(); return }
        // Dan (2026-12-21): un cadru foarte intarziat conteaza ca mai multe (cate un cadru de 66 ms ratat) - altfel, la sacadare
        // mare, vin sub 6 cadre pe secunda si regula nu s-ar mai declansa niciodata
        repeat(1 + (late / 66L).toInt().coerceAtMost(10)) { lateAt.addLast(now) }
        // Dan (2026-12-21): sacadarea trebuie sa TINA - 2 secunde la rand cu cate LATE_COUNT cadre intarziate (ca la procesor, 2 citiri)
        while (lateAt.isNotEmpty() && now - lateAt.first() > 2000L) lateAt.removeFirst()
        val recent = lateAt.count { now - it <= 1000L }
        if (recent >= LATE_COUNT && lateAt.size - recent >= LATE_COUNT) { stutterSent = true; lateAt.clear(); onStutter?.invoke() }
    }

    private var fadeEnd = 0L                  // > 0 = fade in curs spre cadrul urmator, pana la acest moment
    private val fadePaint = Paint(Paint.FILTER_BITMAP_FLAG)

    override fun start() {
        if (running || released) return
        running = true
        gen++
        val g = gen
        if (warm) { begin(g); return }
        val t0 = SystemClock.uptimeMillis()
        main.postAtTime({
            if (g != gen || !running || released) return@postAtTime
            Looper.myQueue().addIdleHandler { main.post { begin(g) }; false }
        }, this, t0 + WARM_MIN_MS)
        main.postAtTime({ begin(g) }, this, t0 + WARM_MAX_MS)
    }

    private var begunGen = -1

    private fun begin(g: Int) {
        if (g != gen || !running || released || begunGen == g) return
        if (begunGen != -1) startAccel(4f)                  // reluare dupa oprire (nu prima pornire a wallpaper-ului)
        begunGen = g
        warm = true
        shownAt = SystemClock.uptimeMillis()
        beganAt = shownAt; lateAt.clear(); stutterSent = false
        if (backReady) scheduleShow(g) else requestDecode(g)
    }

    override fun stop() {
        if (!running) return
        running = false
        slowing = false
        gen++
        main.removeCallbacksAndMessages(this)
    }

    // Dan (2026-12-20): oprire lina (PIP cu film in redare) - in SLOW_MS cadrele stau tot mai mult pe ecran (x1 -> x4),
    // apoi oprirea obisnuita (ramane cadrul curent). Plan: Tema/PLANURI/Wallpaper-oprire-lina-PIP-2026-12-20.md
    private var slowing = false
    private var slowStart = 0L
    private val SLOW_MS = 500L
    private val LAST_FADE_MS = 300L           // Dan 20.12: ultimul fade al opririi

    // reluare lina (Dan 20.12: "acceleratie lina") - in SLOW_MS de la viteza lenta (x4, sau cat ajunsese incetinirea)
    // la viteza normala; din cadrul ramas
    private var accelerating = false
    private var accelStart = 0L
    private var accelFrom = 4f

    private fun slowFactor(): Float {
        val now = SystemClock.uptimeMillis()
        if (slowing) {
            val p = ((now - slowStart).toFloat() / SLOW_MS).coerceIn(0f, 1f)
            return 1f + 3f * p * p
        }
        if (accelerating) {
            val p = (now - accelStart).toFloat() / SLOW_MS
            if (p >= 1f) { accelerating = false; return 1f }
            val q = 1f - p
            return 1f + (accelFrom - 1f) * q * q
        }
        return 1f
    }

    private fun startAccel(from: Float) {
        accelFrom = from.coerceAtLeast(1f)
        accelStart = SystemClock.uptimeMillis()
        accelerating = accelFrom > 1f
    }

    val isSlowing get() = slowing

    fun stopSmooth() {
        if (!running || slowing) return
        if (begunGen != gen) { stop(); return }            // inca in asteptarea pornirii - nimic de incetinit
        accelerating = false
        slowing = true
        slowStart = SystemClock.uptimeMillis()
        val g = gen
        // capatul garantat: cadrul urmator deja decodat se pune (fade-ul ajuns la capat), altfel ramane cel de pe ecran
        main.postAtTime({
            if (g != gen || !slowing || released) return@postAtTime
            if (backReady) { front = nextIndex; backReady = false }
            fadeEnd = 0L
            invalidateSelf()
            stop()
        }, this, slowStart + SLOW_MS + LAST_FADE_MS + 20L)
    }

    /** PIP-ul a disparut cat inca incetinea: viteza normala, din cadrul curent. */
    fun cancelSlow() {
        if (!slowing) return
        val f = slowFactor()
        slowing = false
        startAccel(f)
        main.removeCallbacksAndMessages(this)              // cadrul programat lent + oprirea programata
        if (backReady) scheduleShow(gen)                    // altfel decodarea in curs il programeaza la viteza normala
    }

    override fun isRunning() = running

    /** Elibereaza decodorul nativ (wallpaper schimbat / ecran inchis). Pe firul principal. */
    fun release() {
        if (released) return
        stop()
        released = true
        val hnd = handle
        worker.post {
            if (handle != 0L) { handle = 0L; nativeClose(hnd) }
            for (t in targets) (t as? android.hardware.HardwareBuffer)?.close()
        }
    }

    override fun draw(canvas: Canvas) {
        canvas.drawBitmap(shown[front], null, bounds, paint)
        val end = fadeEnd
        if (end != 0L && running && backReady) {
            val span = (end - shownAt).coerceAtLeast(1L)
            val t = ((SystemClock.uptimeMillis() - shownAt).toFloat() / span).coerceIn(0f, 1f)
            fadePaint.alpha = (t * paint.alpha).toInt()
            fadePaint.colorFilter = paint.colorFilter
            canvas.drawBitmap(shown[nextIndex], null, bounds, fadePaint)
            invalidateSelf()                                 // urmatoarea improspatare a ecranului
        }
    }

    override fun getIntrinsicWidth() = w
    override fun getIntrinsicHeight() = h
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
