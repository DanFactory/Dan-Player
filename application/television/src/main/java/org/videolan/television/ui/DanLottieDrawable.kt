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
import android.os.Process
import android.os.SystemClock
import com.airbnb.lottie.LottieComposition
import com.airbnb.lottie.LottieDrawable

/**
 * Dan (2026-12-21): wallpaper JSON (Lottie) desenat ca WebP-ul propriu - pe FIRUL LUI, cu prioritate minima, nu pe firul
 * interfetei. Dan: "la WebP interfata are prioritate, sacadeaza WebP-ul = se opreste; la JSON JSON-ul are prioritate si
 * sacadeaza interfata = nu se mai opreste la filme grele". Acum interfata doar afiseaza cadrul gata facut (3 memorii
 * HardwareBuffer citite direct de placa video, ca la DanWebpDrawable); JSON-ul ramas in urma = cadre intarziate ->
 * aceeasi regula de sacadare ca la WebP.
 *  - prima pornire dupa ce Home termina de incarcat (minim 1 s, apoi primul moment liber, cel tarziu 3 s), o data pe proces;
 *  - oprire lina (0,5 s, durata cadrului x1 -> x4) / pornire lina invers, din acelasi cadru;
 *  - sacadare: cadru afisat cu peste 25 ms intarziere, 6 intr-o secunda, dupa 1,5 s de la pornire -> onStutter.
 * Cadrele merg unul cate unul (cadrele fisierului, la fps-ul lui), ca la WebP.
 */
class DanLottieDrawable private constructor(
    private val renderer: LottieDrawable, private val w: Int, private val h: Int,
    private val shown: Array<Bitmap>, private val hwbs: Array<android.hardware.HardwareBuffer>?, private val soft: Bitmap?,
    private val gpu: GpuOut? = null
) : Drawable(), Animatable {

    /** Dan (2026-12-21): desenare cu PLACA VIDEO de pe firul propriu (Android 10+): Lottie inregistreaza formele intr-un
     *  RenderNode, HardwareRenderer le deseneaza pe GPU intr-un ImageReader, interfata afiseaza imaginea primita.
     *  Pe procesor (Canvas pe Bitmap) un cadru costa ~110 ms pe .253 -> sacada mereu. */
    @androidx.annotation.RequiresApi(29)
    class GpuOut private constructor(private val w: Int, private val h: Int) {
        private val reader = android.media.ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 4,
                android.hardware.HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or android.hardware.HardwareBuffer.USAGE_GPU_COLOR_OUTPUT)
        private val node = android.graphics.RenderNode("DanLottie").apply { setPosition(0, 0, w, h) }
        private val hr = android.graphics.HardwareRenderer().apply {
            setContentRoot(node); setSurface(reader.surface); isOpaque = false
        }
        private val cs = android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB)
        private var pending: ((android.media.Image?, Bitmap?) -> Unit)? = null
        private val timeout = Runnable { finish(null) }

        init {
            reader.setOnImageAvailableListener({ r ->
                val img = try { r.acquireNextImage() } catch (t: Throwable) { null }
                if (pending == null) img?.close() else finish(img)
            }, worker)
        }

        private fun finish(img: android.media.Image?) {
            worker.removeCallbacks(timeout)
            val p = pending; pending = null
            if (p == null) { img?.close(); return }
            val bmp = try { img?.hardwareBuffer?.let { Bitmap.wrapHardwareBuffer(it, cs) } } catch (t: Throwable) { null }
            if (img != null && bmp == null) img.close()
            p(if (bmp != null) img else null, bmp)
        }

        /** pe firul worker; done(imagine, bitmap) tot pe worker - (null, null) = nu s-a putut */
        fun render(lottie: LottieDrawable, frame: Int, done: (android.media.Image?, Bitmap?) -> Unit) {
            pending = done
            try {
                val c = node.beginRecording(w, h)
                try {
                    c.drawColor(0, android.graphics.PorterDuff.Mode.CLEAR)
                    lottie.frame = frame
                    lottie.draw(c)
                } finally { node.endRecording() }
                val res = hr.createRenderRequest().syncAndDraw()
                val bad = android.graphics.HardwareRenderer.SYNC_CONTEXT_IS_STOPPED or
                        android.graphics.HardwareRenderer.SYNC_LOST_SURFACE_REWARD_IF_FOUND
                if ((res and bad) != 0) { finish(null); return }
                worker.postDelayed(timeout, 2000L)
            } catch (t: Throwable) { finish(null) }
        }

        fun release() { try { hr.destroy() } catch (t: Throwable) {}; try { reader.close() } catch (t: Throwable) {} }

        companion object {
            fun create(w: Int, h: Int): GpuOut? = try { GpuOut(w, h) } catch (t: Throwable) { null }
        }
    }

    companion object {
        private var warm = false
        private const val WARM_MIN_MS = 1000L
        private const val WARM_MAX_MS = 3000L
        private const val SLOW_MS = 500f
        private const val LATE_MS = 50L   // Dan (2026-12-21): era 25 - oprea la orice sacadare mica
        private const val LATE_COUNT = 6
        private const val GRACE_MS = 1500L

        private val worker: Handler by lazy {
            Handler(HandlerThread("DanLottie", Process.THREAD_PRIORITY_LOWEST).apply { start() }.looper)
        }

        /** null = nu se poate -> drumul vechi (LottieDrawable pe firul interfetei). Pe fir de fundal. */
        fun create(comp: LottieComposition, w: Int, h: Int): DanLottieDrawable? = try {
            if (w <= 0 || h <= 0) null
            else {
                val r = LottieDrawable().apply {
                    setComposition(comp)
                    setSafeMode(true)
                    setBounds(0, 0, w, h)
                }
                val gpu = if (android.os.Build.VERSION.SDK_INT >= 29) GpuOut.create(w, h) else null
                val bufs = if (gpu == null && DanWebpDrawable.nativeLoaded) DanWebpDrawable.hwBuffers(w, h) else null
                if (gpu != null) {
                    // primul cadru (vizibil chiar oprit) pe procesor, o data; apoi totul pe placa video
                    DanLottieDrawable(r, w, h, arrayOf(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)), null, null, gpu)
                } else if (bufs != null) {
                    @Suppress("UNCHECKED_CAST")
                    val hb = bufs.second.map { it as android.hardware.HardwareBuffer }.toTypedArray()
                    DanLottieDrawable(r, w, h, bufs.first, hb, Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888))
                } else {
                    DanLottieDrawable(r, w, h, Array(3) { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) }, null, null)
                }
            }
        } catch (t: Throwable) { null }
    }

    private val main = Handler(Looper.getMainLooper())
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val first = renderer.minFrame.toInt()
    private val count = (renderer.maxFrame - renderer.minFrame).toInt().coerceAtLeast(1)
    private val period = 1000f / (renderer.composition?.frameRate?.takeIf { it > 0f } ?: 30f)

    var onStutter: (() -> Unit)? = null

    private var cur = 0                 // memoria afisata acum
    // placa video: imaginea afisata + cea dinainte (poate fi inca citita de placa video la cadrul in curs)
    private var gpuBmp: Bitmap? = null
    private var gpuImg: android.media.Image? = null
    private var gpuPrev: android.media.Image? = null
    private var frame = 0               // cadrul afisat (relativ la first)
    private var hasFrame = false        // un cadru a fost desenat (pana atunci se deseneaza primul, sincron)
    private var released = false

    private var wanted = false
    private var running = false
    private var gen = 0
    private var begunGen = -1
    private var everBegun = false

    init { renderOn(0, 0); hasFrame = true }   // primul cadru - vizibil chiar oprit

    // ---- desenare pe firul propriu
    /** deseneaza cadrul f in memoria idx (pe firul apelant). */
    private fun renderOn(idx: Int, f: Int): Boolean = try {
        renderer.frame = first + f
        val target = soft ?: shown[idx]
        target.eraseColor(0)
        renderer.draw(Canvas(target))
        if (hwbs != null) DanWebpDrawable.copyToHwb(target, hwbs[idx]) else true
    } catch (t: Throwable) { false }

    // ---- afisare
    private var due = 0L                // cand trebuie afisat cadrul urmator

    private fun factor(): Float {
        val now = SystemClock.uptimeMillis()
        if (slowing) {
            val p = ((now - slowStart) / SLOW_MS).coerceIn(0f, 1f)
            return slowFrom + (4f - slowFrom) * p * p
        }
        if (accelerating) {
            val p = (now - accelStart) / SLOW_MS
            if (p >= 1f) { accelerating = false; return 1f }
            val q = 1f - p
            return 1f + (accelFrom - 1f) * q * q
        }
        return 1f
    }

    private fun requestNext(g: Int) {
        if (g != gen || !running || released) return
        val idx = (cur + 1) % 3
        val f = (frame + 1) % count
        if (gpu != null && android.os.Build.VERSION.SDK_INT >= 29) {
            worker.post {
                if (g != gen || released) return@post
                gpu.render(renderer, first + f) { img, bmp -> main.post { onReadyGpu(g, img, bmp, f) } }
            }
            return
        }
        worker.post {
            if (g != gen || released) return@post
            val ok = renderOn(idx, f)
            main.post { onReady(g, idx, f, ok) }
        }
    }

    private fun onReadyGpu(g: Int, img: android.media.Image?, bmp: Bitmap?, f: Int) {
        if (g != gen || !running || released || img == null || bmp == null) {
            img?.close()
            if (g == gen && running && (img == null || bmp == null)) stopNow()
            return
        }
        val now = SystemClock.uptimeMillis()
        if (now >= due) showGpu(g, img, bmp, f) else main.postAtTime({ showGpu(g, img, bmp, f) }, this, due)
    }

    private fun showGpu(g: Int, img: android.media.Image, bmp: Bitmap, f: Int) {
        if (g != gen || !running || released) { img.close(); return }
        val now = SystemClock.uptimeMillis()
        checkLate(now - due)
        gpuPrev?.close(); gpuPrev = gpuImg; gpuImg = img; gpuBmp = bmp
        frame = f
        invalidateSelf()
        if (slowing && now - slowStart >= SLOW_MS) { slowing = false; stopNow(); return }
        due = now + (period * factor()).toLong()
        requestNext(g)
    }

    private fun onReady(g: Int, idx: Int, f: Int, ok: Boolean) {
        if (g != gen || !running || released) return
        if (!ok) { stopNow(); return }
        val now = SystemClock.uptimeMillis()
        if (now >= due) show(g, idx, f) else main.postAtTime({ show(g, idx, f) }, this, due)
    }

    private fun show(g: Int, idx: Int, f: Int) {
        if (g != gen || !running || released) return
        val now = SystemClock.uptimeMillis()
        checkLate(now - due)
        cur = idx; frame = f
        invalidateSelf()
        if (slowing && now - slowStart >= SLOW_MS) { slowing = false; stopNow(); return }   // oprire pe cadru intreg
        due = now + (period * factor()).toLong()
        requestNext(g)
    }

    // ---- pornire / oprire (acelasi contract ca inainte)
    val isSlowing get() = slowing
    val isWanted get() = wanted

    fun startSmooth() {
        if (released) return
        if (slowing) { cancelSlow(); return }
        if (wanted) return
        wanted = true
        gen++
        val g = gen
        if (warm) { begin(g); return }
        val t0 = SystemClock.uptimeMillis()
        main.postAtTime({
            if (g != gen || !wanted) return@postAtTime
            Looper.myQueue().addIdleHandler { main.post { begin(g) }; false }
        }, this, t0 + WARM_MIN_MS)
        main.postAtTime({ begin(g) }, this, t0 + WARM_MAX_MS)
    }

    private fun begin(g: Int) {
        if (g != gen || !wanted || released || begunGen == g) return
        begunGen = g
        warm = true
        running = true
        if (everBegun) startAccel(4f)
        everBegun = true
        val now = SystemClock.uptimeMillis()
        beganAt = now; lateAt.clear(); stutterSent = false
        due = now + (period * factor()).toLong()
        requestNext(g)
    }

    fun stopSmooth() {
        if (!wanted || slowing) return
        if (!running) { stopNow(); return }
        slowFrom = factor()
        accelerating = false
        slowing = true
        slowStart = SystemClock.uptimeMillis()
    }

    fun cancelSlow() {
        if (!slowing) return
        val f = factor()
        slowing = false
        startAccel(f)
    }

    fun stopNow() {
        wanted = false
        running = false
        slowing = false
        accelerating = false
        gen++
        main.removeCallbacksAndMessages(this)
    }

    private var slowing = false
    private var slowStart = 0L
    private var slowFrom = 1f
    private var accelerating = false
    private var accelStart = 0L
    private var accelFrom = 4f

    private fun startAccel(from: Float) {
        accelFrom = from.coerceAtLeast(1f)
        accelStart = SystemClock.uptimeMillis()
        accelerating = accelFrom > 1f
    }

    // ---- sacadare
    private val lateAt = ArrayDeque<Long>()
    private var beganAt = 0L
    private var stutterSent = false

    private fun checkLate(late: Long) {
        val now = SystemClock.uptimeMillis()
        if (stutterSent || slowing || accelerating || now - beganAt < GRACE_MS || late <= LATE_MS) return
        // Dan (2026-12-25): efortul deschiderii unui film / piese (pana la 3 s dupa pornire) nu se numara - ca la WebP
        if (org.videolan.vlc.util.DanMediaOpen.inOpening()) { lateAt.clear(); return }
        // Dan (2026-12-21): un cadru foarte intarziat conteaza ca mai multe (cate un cadru de 66 ms ratat) - altfel, la sacadare
        // mare, vin sub 6 cadre pe secunda si regula nu s-ar mai declansa niciodata
        repeat(1 + (late / 66L).toInt().coerceAtMost(10)) { lateAt.addLast(now) }
        // Dan (2026-12-21): sacadarea trebuie sa TINA - 2 secunde la rand cu cate LATE_COUNT cadre intarziate (ca la procesor, 2 citiri)
        while (lateAt.isNotEmpty() && now - lateAt.first() > 2000L) lateAt.removeFirst()
        val recent = lateAt.count { now - it <= 1000L }
        if (recent >= LATE_COUNT && lateAt.size - recent >= LATE_COUNT) {
            stutterSent = true; lateAt.clear()
            onStutter?.invoke()
        }
    }

    /** eliberare memorii (pe firul principal). */
    fun release() {
        if (released) return
        stopNow()
        released = true
        gpuBmp = null
        val a = gpuImg; val b = gpuPrev; gpuImg = null; gpuPrev = null
        worker.post {
            try { hwbs?.forEach { it.close() } } catch (t: Throwable) {}
            try { a?.close(); b?.close() } catch (t: Throwable) {}
            gpu?.release()
        }
    }

    // ---- Drawable / Animatable
    override fun draw(canvas: Canvas) {
        if (released || !hasFrame) return
        canvas.drawBitmap(gpuBmp ?: shown[cur], null, bounds, paint)
    }
    override fun getIntrinsicWidth() = w
    override fun getIntrinsicHeight() = h
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
    override fun start() = startSmooth()
    override fun stop() = stopNow()
    override fun isRunning() = running
}
