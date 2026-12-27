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

import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.leanback.widget.Row
import androidx.leanback.widget.RowPresenter
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.medialibrary.media.MediaLibraryItem

/**
 * Dan (2026-12-12): Cautarea ca LISTA - fiecare rezultat e un rand pe toata latimea (poza patrata mica, ca lista din
 * file manager + titlul intreg + folderul si durata), unul sub altul. Titlul grupei (Video, Melodii, ...) e deasupra
 * PRIMULUI rand al grupei, in acelasi rand (un rand doar cu titlu nu poate primi focus si bloca intrarea in lista).
 */
class DanSearchEntry(val item: MediaLibraryItem, val section: String?) : Row()

private fun dp(v: View, x: Float) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, x, v.resources.displayMetrics).toInt()

/** Un rezultat - rand cu focus; OK deschide (onOpen). */
class DanSearchEntryPresenter(private val onOpen: (MediaLibraryItem) -> Unit) : RowPresenter() {
    init { headerPresenter = null; selectEffectEnabled = false }

    private class EntryVH(view: View, val header: TextView, val image: ImageView, val title: TextView, val sub: TextView) : ViewHolder(view)

    override fun isUsingDefaultSelectEffect() = false

    override fun createRowViewHolder(parent: ViewGroup): ViewHolder {
        val ctx = parent.context
        val outer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = true
            isFocusableInTouchMode = true
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val header = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(outer, 8f), dp(outer, 14f), dp(outer, 8f), dp(outer, 4f))
        }
        // randul propriu-zis: fundalul alb transparent cand randul (parintele) are focus
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isDuplicateParentStateEnabled = true
            setBackgroundResource(org.videolan.television.R.drawable.dan_table_cell_bg)
            minimumHeight = dp(outer, 62f)
            setPadding(0, 0, dp(outer, 8f), 0)
        }
        val image = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP   // ca lista din file manager: umple patratul
            layoutParams = LinearLayout.LayoutParams(dp(outer, 62f), dp(outer, 62f)).apply { marginEnd = dp(outer, 12f) }
        }
        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val title = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val sub = TextView(ctx).apply {
            setTextColor(0xFFB0B0B0.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }
        texts.addView(title)
        texts.addView(sub)
        row.addView(image)
        row.addView(texts)
        outer.addView(header)
        outer.addView(row)
        return EntryVH(outer, header, image, title, sub)
    }

    override fun onBindRowViewHolder(vh: ViewHolder, item: Any) {
        super.onBindRowViewHolder(vh, item)
        val h = vh as EntryVH
        val e = item as DanSearchEntry
        val it = e.item
        h.header.text = e.section
        h.header.visibility = if (e.section.isNullOrEmpty()) View.GONE else View.VISIBLE
        h.title.text = it.title
        h.sub.text = when (it) {
            // Dan (2026-12-12): doar folderul - fara durata (cerut de Dan)
            is MediaWrapper -> it.uri?.let { u -> Uri.decode(u.toString().substringBeforeLast('/', "")) } ?: ""
            else -> it.description ?: ""
        }
        h.sub.visibility = if (h.sub.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        h.image.setImageDrawable(null)
        org.videolan.vlc.gui.helpers.loadImage(h.image, it, h.image.layoutParams.width, tv = true)
        h.view.setOnClickListener { _ -> onOpen(it) }
    }

    override fun onUnbindRowViewHolder(vh: ViewHolder) {
        vh.view.setOnClickListener(null)
        super.onUnbindRowViewHolder(vh)
    }
}
