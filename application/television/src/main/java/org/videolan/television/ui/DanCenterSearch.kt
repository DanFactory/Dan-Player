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

import android.content.Intent
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import org.videolan.television.R
import org.videolan.vlc.gui.helpers.setupDpadClickable

/**
 * Dan (2026-12-11): "Cautare" in centru-sus, in ACELASI loc cu "Acum se reda" (Home, Plus, Teme).
 * Element separat (nu face parte din "Acum se reda"): cand ruleaza ceva, "Acum se reda" il acopera ->
 * ascuns si neselectabil; cand nu ruleaza nimic -> scris gri deschis, cu focusul identic cu "Acum se reda"
 * (ridicat, scrisul in culoarea de accent). Deschide cautarea generala.
 */
object DanCenterSearch {
    /** [home] = Dan (2026-12-18), DOAR Home: neselectat = fara fundal, doar textul (gri inchis cand e pus un
     *  wallpaper, gri deschis fara); selectat = EXACT ca inainte (fundalul original pus la loc). */
    fun setup(root: View, home: Boolean = false) {
        val label = root.findViewById<TextView>(R.id.dan_center_search) ?: return
        val ctx = root.context
        val bgOriginal = label.background
        label.setOnClickListener { ctx.startActivity(searchIntent(ctx)) }
        label.setupDpadClickable(onFocus = { hasFocus ->
            label.z = if (hasFocus) 15f else 0f
            if (home) setBackgroundKeepPadding(label, if (hasFocus) bgOriginal else null)
            label.setTextColor(if (hasFocus) DanButtonTheme.accentOrGreen(ctx)
                               else idleColor(ctx, home))
        })
        if (home) {
            if (!label.hasFocus()) setBackgroundKeepPadding(label, null)
            refreshHome(root)
        }
        setupIcon(root, home)
        applyPosition(root)
        // ca la "Acum se reda": stanga/dreapta nu muta focusul in alta zona
        label.setOnKeyListener { _, keyCode, event ->
            event.action == KeyEvent.ACTION_DOWN && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
        }
    }

    /** Culoarea textului neselectat: pe Home gri inchis cand e pus un wallpaper; altfel gri deschis (ca inainte). */
    private fun idleColor(ctx: android.content.Context, home: Boolean): Int =
        ctx.getColor(if (home && DanWallpaper.file(ctx).exists()) R.color.dan_grey_selected else R.color.dan_center_search_text)

    private fun setBackgroundKeepPadding(label: TextView, bg: android.graphics.drawable.Drawable?) {
        val pS = label.paddingStart; val pT = label.paddingTop; val pE = label.paddingEnd; val pB = label.paddingBottom
        label.background = bg
        label.setPaddingRelative(pS, pT, pE, pB)
    }

    /** Home: la incarcarea / stergerea wallpaper-ului se reface culoarea textului neselectat. */
    fun refreshHome(root: View?) {
        val label = root?.findViewById<TextView>(R.id.dan_center_search) ?: return
        if (!label.hasFocus()) label.setTextColor(idleColor(label.context, true))
    }

    /** Ascuns (deci neselectabil) cat timp "Acum se reda" e afisat peste el. */
    fun onNowPlayingShown(root: View?, shown: Boolean) {
        val label = root?.findViewById<View>(R.id.dan_center_search) ?: return
        label.setTag(R.id.dan_center_search, shown)
        applyPosition(root)
    }

    // Dan (2026-12-18): Setari -> Interfata -> "Pozitie cautare TV": off = ascuns, center = ca inainte, right = lupa langa ceas (implicit).
    private const val KEY_POSITION = "dan_search_position"

    private fun position(ctx: android.content.Context): String =
        org.videolan.tools.Settings.getInstance(ctx).getString(KEY_POSITION, "right") ?: "right"

    /** Arata "Cautare" din centru SAU lupa de langa ceas, dupa setare. Apelat la creare, la "Acum se reda" si in onResume. */
    fun applyPosition(root: View?) {
        root ?: return
        val pos = position(root.context)
        root.findViewById<View>(R.id.dan_center_search)?.let { label ->
            val nowPlaying = label.getTag(R.id.dan_center_search) == true
            label.visibility = when {
                pos != "center" -> View.GONE
                nowPlaying -> View.INVISIBLE
                else -> View.VISIBLE
            }
        }
        root.findViewById<View>(R.id.dan_search_icon)?.visibility = if (pos == "right") View.VISIBLE else View.GONE
        updateIconFocus(root, root.findFocus())
    }

    /* Dan (2026-12-18): lupa se poate selecta DOAR in timpul unei taste a utilizatorului (BaseTvActivity.dispatchKeyEvent).
     * Focusul pus de Android singur (la intrare, la refacere) nu o poate alege. */
    private var inUserKey = false

    /* Dan (2026-12-25): cautarea pornita DIN HOME -> ce se deschide din lista apare in Home direct cu focusul pe "Acum se reda".
     * Home (inca in spatele cautarii) e anuntat la alegere si isi pune focusul INAINTE sa se vada (DanTvFragment.danOpenedFromSearch). */
    private const val FROM_HOME = "dan_search_from_home"
    var onOpenedFromHome: ((String) -> Unit)? = null

    fun searchIntent(ctx: android.content.Context): Intent =
            Intent(ctx, SearchActivity::class.java).putExtra(FROM_HOME, ctx is MainTvActivity)

    fun resultOpened(search: android.app.Activity, title: String?) {
        if (search.intent.getBooleanExtra(FROM_HOME, false)) onOpenedFromHome?.invoke(title ?: "")
    }

    fun onUserKey(activity: android.app.Activity, down: Boolean) {
        inUserKey = down
        val decor = activity.window?.decorView ?: return
        updateIconFocus(decor, decor.findFocus())
    }

    private fun nowPlayingShown(root: View): Boolean =
        root.findViewById<View>(R.id.dan_center_search)?.getTag(R.id.dan_center_search) == true

    /**
     * Dan (2026-12-18): cat timp "Acum se reda" e pe ecran, din History cu SUS se ajunge MEREU pe "Acum se reda"
     * (lupa din dreapta-sus nu mai concureaza): lupa e selectabila doar cand focusul e pe "Acum se reda" sau pe ea.
     * De pe "Acum se reda" SUS -> lupa; de pe lupa JOS -> "Acum se reda". Fara "Acum se reda": ca inainte.
     */
    private fun updateIconFocus(root: View, focused: View?) {
        val icon = root.findViewById<View>(R.id.dan_search_icon) ?: return
        if (!org.videolan.tools.Settings.device.isTv) return   // pe telefon/tableta neselectabila oricum (setupDpadClickable)
        val nowPlaying = root.findViewById<View>(R.id.now_playing_container)
        val playing = nowPlayingShown(root)
        // Dan (2026-12-18): Android nu o poate selecta singur (focus initial / refacut) - doar o tasta a utilizatorului
        icon.isFocusable = (inUserKey || focused === icon) && (!playing || focused === icon || (nowPlaying != null && focused === nowPlaying))
        icon.nextFocusDownId = if (playing && nowPlaying != null) R.id.now_playing_container else View.NO_ID
        nowPlaying?.nextFocusUpId = if (playing && icon.visibility == View.VISIBLE) R.id.dan_search_icon else View.NO_ID
    }

    /** Lupa de langa ceas: neselectata = culoarea ceasului; selectata = ridicata, lupa in culoarea de accent (ca "Cautare"). */
    private fun setupIcon(root: View, home: Boolean) {
        val icon = root.findViewById<android.widget.ImageView>(R.id.dan_search_icon) ?: return
        val ctx = root.context
        icon.setOnClickListener { ctx.startActivity(searchIntent(ctx)) }
        // colt fix dreapta-sus pentru marire: pus la FIECARE asezare pe ecran (la selectie latimea poate fi inca 0 -> centru)
        icon.addOnLayoutChangeListener { v, l, _, r, _, _, _, _, _ -> v.pivotX = (r - l).toFloat(); v.pivotY = 0f }
        if (home && !org.videolan.tools.Settings.device.isTv) {   // Dan (2026-12-29): telefon/tableta - mereu la marimea de pe TV cand e selectata
            icon.scaleX = 1.5f
            icon.scaleY = 1.5f
        }
        icon.setupDpadClickable(onFocus = { hasFocus ->
            icon.z = if (hasFocus) 15f else 0f
            // Dan (2026-12-18): selectata = marita animat cu 50% pe fiecare latura (casuta + lupa), coltul dreapta-sus fix
            val s = if (hasFocus) 1.5f else 1f
            icon.animate().scaleX(s).scaleY(s)
            icon.imageTintList = android.content.res.ColorStateList.valueOf(
                if (hasFocus) android.graphics.Color.BLACK else ctx.getColor(R.color.dan_text_dark))   // Dan (2026-12-19): selectata = lupa NEAGRA (accentul temei nu se vedea pe culoarea selectiei)
        })
        // focusul se urmareste cat timp ecranul e afisat (lupa devine selectabila doar de pe "Acum se reda")
        val focusWatcher = android.view.ViewTreeObserver.OnGlobalFocusChangeListener { _, newFocus -> updateIconFocus(root, newFocus) }
        root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { v.viewTreeObserver.addOnGlobalFocusChangeListener(focusWatcher) }
            override fun onViewDetachedFromWindow(v: View) { v.viewTreeObserver.removeOnGlobalFocusChangeListener(focusWatcher) }
        })
        if (root.isAttachedToWindow) root.viewTreeObserver.addOnGlobalFocusChangeListener(focusWatcher)
        icon.setOnKeyListener { _, keyCode, event ->
            event.action == KeyEvent.ACTION_DOWN && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
        }
    }
}
