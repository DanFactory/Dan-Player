/*
 * Dan player
 * Copyright (C) 2026 Daniel Iorga
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 */
package org.videolan.television.ui.preferences

import androidx.preference.Preference

/** Dan (2026-12-22, mutat aici 2026-12-25): textele licentelor in setarile TV - folosit de "Despre Dan player" si "Biblioteci". */

/** Cel mult atatea randuri intr-o bucata selectabila. */
private const val LINES_PER_ROW = 5

/** Scrisul descrierii din setarile TV (leanback). */
internal fun danLicensePaint(dm: android.util.DisplayMetrics) = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
    textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 12f, dm)   // = summary leanback
    typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.NORMAL)
}

/** Textul in bucati de cel mult 5 randuri; al doilea = bucata incepe un paragraf. */
internal fun danLicensePieces(text: String, paint: android.text.TextPaint, width: Int): List<Pair<String, Boolean>> {
    val out = ArrayList<Pair<String, Boolean>>()
    text.split(Regex("""\n\s*\n""")).map { it.trim().replace(Regex("""\s*\n\s*"""), " ") }.filter { it.isNotEmpty() }
            .forEach { p ->
                // Dan (2026-12-22): bucatile se termina la SFARSIT DE FRAZA (. ; :), cat incap in 5 randuri asezate
                // ca pe ecran; doar o fraza mai lunga de 5 randuri se taie la capat de rand (continua in bucata urmatoare)
                fun lines(s: String) = android.text.StaticLayout.Builder.obtain(s, 0, s.length, paint, width)
                        .setBreakStrategy(android.text.Layout.BREAK_STRATEGY_HIGH_QUALITY)
                        .setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE)
                        .setIncludePad(true).build()
                val sentences = Regex("""[^.;:]+(?:[.;:]+(?=\s|$)|$)|[^\s]+""").findAll(p).map { it.value.trim() }.filter { it.isNotEmpty() }.toList()
                var first = true
                var cur = ""
                fun flush() { if (cur.isNotEmpty()) { out.add(cur to first); first = false; cur = "" } }
                for (s in sentences) {
                    val tryText = if (cur.isEmpty()) s else "$cur $s"
                    if (lines(tryText).lineCount <= LINES_PER_ROW) { cur = tryText; continue }
                    flush()
                    if (lines(s).lineCount <= LINES_PER_ROW) { cur = s; continue }
                    // fraza mai lunga de 5 randuri: taiata la capat de rand
                    val l = lines(s)
                    var line = 0
                    while (line < l.lineCount) {
                        val last = minOf(line + LINES_PER_ROW, l.lineCount) - 1
                        cur = s.substring(l.getLineStart(line), l.getLineEnd(last)).trim()
                        if (last < l.lineCount - 1) flush()
                        line = last + 1
                    }
                }
                flush()
            }
    return out
}

/** Rand de licenta: descrierea fara limita de randuri (bucata are deja cel mult 5) - nimic din text nu se taie,
 *  chiar daca masurarea ar iesi cu un rand diferit fata de ecran. */
internal class DanLicenseRow(ctx: android.content.Context, private val paragraphStart: Boolean) : Preference(ctx) {
    override fun onBindViewHolder(holder: androidx.preference.PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val summary = holder.findViewById(android.R.id.summary) as? android.widget.TextView ?: return
        summary.maxLines = Int.MAX_VALUE
        // Dan (2026-12-22): textul curge CONTINUU - fara spatiile de sus / jos ale randului de setari (14 / 13 dp);
        // doar la inceput de paragraf un rand liber deasupra. Selectia ramane bucata de cel mult 5 randuri.
        if (summary.text.isNullOrEmpty()) return
        val col = summary.parent as? android.view.ViewGroup ?: return
        val top = col.getChildAt(0)
        val bottom = col.getChildAt(col.childCount - 1)
        if (top is android.widget.Space) top.layoutParams = top.layoutParams.apply { height = if (paragraphStart) summary.lineHeight else 0 }
        if (bottom is android.widget.Space) bottom.layoutParams = bottom.layoutParams.apply { height = 0 }
    }
}
