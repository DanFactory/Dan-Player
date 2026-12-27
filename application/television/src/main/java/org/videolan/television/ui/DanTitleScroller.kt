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

import android.animation.ValueAnimator
import android.text.TextUtils
import android.view.animation.DecelerateInterpolator
import android.widget.TextView

/**
 * Dan (2026-11-28): "Derulare alternativa" (Setari -> Istoric, bifa DOAR pornita) - titlul cardului cu focus din
 * History se deruleaza pe BUCATI, mereu spre stanga: inceputul sta 7 s, celelalte bucati cate 4 s, intre ele derulare; dupa
 * ultima bucata continua spre stanga pana revine inceputul, care sta 7 s, apoi reia. Textul se misca doar cat se deruleaza
 * (textul derulant Android se redesena de 60 de ori pe secunda tot timpul).
 * Implicit: Alternativ.
 * Dan (2026-11-29): Setari -> Istoric -> "Derulare": Alternativ = aici; Original = textul derulant Android, neatins (nu
 * trece pe aici); Oprit = titlul pe loc, taiat cu "...".
 * Textul care incape nu se misca deloc.
 */
object DanTitleScroller {
    // Dan (2026-11-29): Setari -> Istoric -> "Derulare": original / alt / off (implicit alt, Dan 29.11 seara)
    const val KEY = "dan_history_scroll"
    const val MODE_ORIGINAL = "original"
    const val MODE_ALT = "alt"
    const val MODE_OFF = "off"

    fun mode(ctx: android.content.Context): String =
            org.videolan.tools.Settings.getInstance(ctx).getString(KEY, MODE_ALT) ?: MODE_ALT

    /** Oprit: titlul sta pe loc, taiat la capat cu "...". */
    fun setStill(tv: TextView) {
        stop(tv)
        tv.isSelected = false
        if (tv.ellipsize != TextUtils.TruncateAt.END) tv.ellipsize = TextUtils.TruncateAt.END
    }

    private const val CHUNK_HOLD_MS = 4000L    // bucatile de dupa prima (de la a 2-a)
    private const val START_HOLD_MS = 7000L    // inceputul textului (prima bucata), la fiecare ciclu
    private const val FAST_MOVE_MS = 2240L     // derulare: o latime de text in 2,24 s (Dan 29.11: -50%, apoi inca -25%)
    private const val FIRST_HOLD_MS = 2000L    // prima asteptare, la atingerea cardului cu focusul

    private val running = java.util.WeakHashMap<TextView, Runnable>()
    private val animators = java.util.WeakHashMap<TextView, ValueAnimator>()

    /**
     * Pregatirea titlului pentru derularea alternativa, la LEGAREA cardului (nu la focus): schimbarea modului
     * textului reface asezarea lui, iar facuta la focus, prima derulare pornea peste o asezare inca veche si
     * iesea brusca (Dan 28.11: "prima derulare e brusca, abia a doua normala").
     */
    fun prepare(tv: TextView) {
        if (tv.ellipsize != null) {
            tv.isSelected = false
            tv.ellipsize = null
            tv.setHorizontallyScrolling(true)
        }
    }

    // Dan (2026-11-28): "mereu spre stanga" si intoarcerea la inceput la fel de lenta: textul e pus de doua ori
    // (titlu + spatiu + titlu); dupa ultima bucata se deruleaza mai departe spre stanga pana la a doua copie,
    // care arata exact ca inceputul, apoi se sare pe loc la prima copie (nu se vede nicio diferenta).
    private const val GAP = "   "
    private val originals = java.util.WeakHashMap<TextView, CharSequence>()

    fun start(tv: TextView) {
        stop(tv)
        prepare(tv)
        val orig = tv.text
        // Dan (2026-12-19): numele care INCAPE nu se mai dubleaza deloc - dublat aici si scos abia la urmatorul cadru
        // (step), a doua copie aparea o clipa in dreapta numelui la fiecare focus. Latimea inca necunoscuta -> ca inainte.
        val visible = tv.width - tv.totalPaddingLeft - tv.totalPaddingRight
        if (visible > 0 && tv.paint.measureText(orig, 0, orig.length) <= visible) { tv.scrollTo(0, 0); return }
        originals[tv] = orig
        tv.text = android.text.SpannableStringBuilder(orig).append(GAP).append(orig)
        tv.scrollTo(0, 0)
        val first = Runnable { step(tv, 0, firstTime = true) }
        running[tv] = first
        tv.post(first)
    }

    fun stop(tv: TextView) {
        running.remove(tv)?.let { tv.removeCallbacks(it) }
        animators.remove(tv)?.cancel()
        originals.remove(tv)?.let { tv.text = it }
        tv.scrollTo(0, 0)
    }

    /**
     * Dan (2026-11-29): titlul pus la LEGAREA cardului. Cardul cu focus e legat din nou cand ii vine poza (primul card
     * citit, la afisarea randului): rescrierea titlului scotea a doua copie a textului si intoarcerea la inceput
     * intra in gol, apoi inceputul aparea brusc. Acelasi nume cat se deruleaza -> nu se atinge nimic; alt nume ->
     * pus nou si derularea reluata.
     */
    fun setTitle(tv: TextView, text: CharSequence) {
        val orig = originals[tv]
        if (orig == null) { tv.text = text; return }
        if (orig.toString() == text.toString()) return
        stop(tv)
        tv.text = text
        start(tv)
    }

    private fun origWidth(tv: TextView): Int {
        val t = originals[tv] ?: tv.text
        return tv.paint.measureText(t, 0, t.length).toInt()
    }

    /** Bifa oprita: titlul revine la textul derulant original. */
    fun restoreOriginal(tv: TextView) {
        stop(tv)
        if (tv.ellipsize != TextUtils.TruncateAt.MARQUEE) tv.ellipsize = TextUtils.TruncateAt.MARQUEE
    }

    private fun maxScroll(tv: TextView): Int {
        val visible = tv.width - tv.totalPaddingLeft - tv.totalPaddingRight
        if (visible <= 0) return 0
        return (origWidth(tv) - visible).coerceAtLeast(0)
    }

    private fun later(tv: TextView, delay: Long, r: () -> Unit) {
        val run = Runnable { if (running.containsKey(tv)) r() }
        running[tv] = run
        tv.postDelayed(run, delay)
    }

    /** Derulare continua, liniara, cu viteza textului derulant original al Android (30 dp pe secunda). */
    private fun animateMarquee(tv: TextView, to: Int, end: () -> Unit) {
        val dist = kotlin.math.abs(to - tv.scrollX)
        val duration = (dist * 1000L / (30f * tv.resources.displayMetrics.density)).toLong().coerceAtLeast(1)
        val a = ValueAnimator.ofInt(tv.scrollX, to).setDuration(duration)
        a.interpolator = android.view.animation.LinearInterpolator()
        a.addUpdateListener { tv.scrollTo(it.animatedValue as Int, 0) }
        a.addListener(object : android.animation.AnimatorListenerAdapter() {
            var cancelled = false
            override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
            override fun onAnimationEnd(animation: android.animation.Animator) {
                if (!cancelled && running.containsKey(tv)) end()
            }
        })
        animators[tv] = a
        a.start()
    }

    private fun animateTo(tv: TextView, to: Int, slow: Boolean = false, end: () -> Unit) {
        // aceeasi viteza la orice distanta: o latime vizibila de text in FAST_MOVE_MS (slow: cu 30% mai lent,
        // continuu, pentru restul textului cand are mai mult de 2 bucati - ca sa se poata citi extensia)
        val visible = (tv.width - tv.totalPaddingLeft - tv.totalPaddingRight).coerceAtLeast(1)
        val dist = kotlin.math.abs(to - tv.scrollX)
        val perWidth = if (slow) (FAST_MOVE_MS * 13 / 10) else FAST_MOVE_MS
        val duration = (perWidth * dist / visible).coerceAtLeast(perWidth / 2) // viteza constanta, la orice distanta
        val a = ValueAnimator.ofInt(tv.scrollX, to).setDuration(duration)
        a.interpolator = if (slow) android.view.animation.LinearInterpolator()
                         else android.view.animation.AccelerateDecelerateInterpolator() // porneste si se opreste lin
        a.addUpdateListener { tv.scrollTo(it.animatedValue as Int, 0) }
        a.addListener(object : android.animation.AnimatorListenerAdapter() {
            var cancelled = false
            override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
            override fun onAnimationEnd(animation: android.animation.Animator) {
                if (!cancelled && running.containsKey(tv)) end()
            }
        })
        animators[tv] = a
        a.start()
    }

    private fun step(tv: TextView, pos: Int, firstTime: Boolean) {
        if (!running.containsKey(tv)) return
        val max = maxScroll(tv)
        // Dan (2026-12-09): titlul INCAPE - nu se misca si se pune la loc textul simplu (o singura copie); altfel ramanea
        // pe ecran dublat pentru derulare ("Titlu   Titlu": doua bucati, inceputul la coada)
        if (max <= 0) { originals.remove(tv)?.let { tv.text = it }; running.remove(tv); tv.scrollTo(0, 0); return }
        val visible = (tv.width - tv.totalPaddingLeft - tv.totalPaddingRight).coerceAtLeast(1)
        // Dan (2026-11-29): la atingerea cardului cu focusul, prima derulare porneste dupa 2 s; apoi dupa program
        // (7 s la inceput, 4 s celelalte bucati)
        val hold = if (firstTime) FIRST_HOLD_MS else if (pos == 0) START_HOLD_MS else CHUNK_HOLD_MS
        later(tv, hold) {
            // mereu spre stanga: la final se deruleaza pana la a doua copie a textului (identica cu inceputul),
            // apoi se sare pe loc la prima copie
            val wrapTo = origWidth(tv) + tv.paint.measureText(GAP).toInt()
            when {
                // Dan (2026-11-29): orice lungime - inceputul (7 s) -> a doua bucata (4 s) -> derulare continua, aceeasi
                // viteza, pana la capat si inapoi la inceput
                pos == 0 -> { val next = visible.coerceAtMost(max); animateTo(tv, next) { step(tv, next, false) } }
                // a doua bucata (4 s) -> tot restul pana reapare inceputul, aceeasi viteza
                else -> animateTo(tv, wrapTo) { tv.scrollTo(0, 0); step(tv, 0, false) }
            }
        }
    }
}
