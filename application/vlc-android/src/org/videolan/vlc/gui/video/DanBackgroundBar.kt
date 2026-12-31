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

package org.videolan.vlc.gui.video

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.widget.TextViewCompat
import org.videolan.tools.Settings
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.R
import org.videolan.vlc.gui.view.PopupLayout

/** Dan (2026-12-31): banda cu text a PIP-ului si a barei de fundal, doar in afara programului - alb, 30% transparent */
const val DAN_OUTSIDE_BAND = 0xB3FFFFFF.toInt()

/**
 * Dan (2026-12-31): redare in "fundal" (din start doar pe Google TV, vezi ONLY_GOOGLE_TV) cat esti in afara programului. Fereastra PIP nu mai exista, dar banda ei ramane:
 * pe aceeasi verticala ca PIP-ul din colt, la 1 px de marginea de sus. Comanda din "Control PIP extern" (VOLUME / MUTE / HOME) deschide sub ea
 * butoanele PIP, care comanda redarea din fundal; ecranul complet, la prima apasare, doar aduce PIP-ul inapoi. BACK inchide butoanele.
 * Creata si inchisa de PlaybackService.danUpdateBar(); tastele si textele vin din PopupManager.
 */
class DanBackgroundBar(private val service: PlaybackService, private val keys: PopupManager, barWidth: Int) {

    private val windowManager = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val root = Root(service)
    private val params: WindowManager.LayoutParams
    private val hint: TextView
    private val panel: View
    private val still: ImageView

    var menuOpen = false
        private set

    init {
        LayoutInflater.from(service).inflate(R.layout.dan_background_bar, root, true)
        hint = root.findViewById(R.id.dan_bar_hint)
        panel = root.findViewById(R.id.dan_bar_panel)
        still = root.findViewById(R.id.dan_bar_still)
        TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(hint, 8, 12, 1, android.util.TypedValue.COMPLEX_UNIT_SP)   // limbi cu text lung
        (hint.background?.mutate() as? GradientDrawable)?.setColor(DAN_OUTSIDE_BAND)   // ca banda PIP din afara programului
        root.findViewById<View>(R.id.dan_bar_previous).setOnClickListener { service.previous(false) }
        root.findViewById<View>(R.id.dan_bar_next).setOnClickListener { service.next() }
        still.setOnClickListener { if (service.isPlaying) service.pause() else service.play() }
        root.findViewById<View>(R.id.dan_bar_close).setOnClickListener { keys.danBarStop() }
        root.findViewById<View>(R.id.dan_bar_expand).setOnClickListener { keys.hideMenu(); service.danBringPipFromBar() }
        params = WindowManager.LayoutParams(barWidth, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.END
            x = PopupLayout.CORNER_SIDE_MARGIN
            y = 1
        }
        hint.text = keys.danBarHint()
        updatePlayIcon()
    }

    fun show(): Boolean = try {
        windowManager.addView(root, params)
        true
    } catch (e: RuntimeException) {   // fara permisiune / fereastra refuzata de sistem
        Log.w(TAG, "bara de fundal refuzata", e)
        false
    }

    fun remove() {
        menuOpen = false
        try { windowManager.removeViewImmediate(root) } catch (e: IllegalArgumentException) { }
    }

    fun openMenu() = setMenu(true)
    fun closeMenu() = setMenu(false)

    private fun setMenu(open: Boolean) {
        if (menuOpen == open) return
        menuOpen = open
        panel.visibility = if (open) View.VISIBLE else View.GONE
        params.flags = if (open) params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
                else params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        try { windowManager.updateViewLayout(root, params) } catch (e: IllegalArgumentException) { }
        if (open) root.findViewById<View>(R.id.dan_bar_expand).requestFocus()
        hint.text = keys.danBarHint()
    }

    fun updatePlayIcon() = still.setImageResource(if (service.isPlaying) R.drawable.dan_popup_menu_pause else R.drawable.dan_popup_menu_play)

    @SuppressLint("ViewConstructor")
    private inner class Root(context: Context) : FrameLayout(context) {
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (menuOpen && event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_UP) keys.hideMenu()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
    }

    companion object {
        private const val TAG = "VLC/DanBackgroundBar"
        private const val KEY_GOOGLE_TV = "dan_google_tv"
        /** Dan (2026-12-31): bara pornita din start doar pe Google TV; in rest e DEZACTIVATA, nu blocata (se poate bifa). Pe Android TV clasic (si cu Projectivy / ATV Launcher, vezi isOtherHome) filmul se deschide din cardul de
         *  sistem, din notificare sau deschizand programul. false = pornita din start pe orice TV / box (V1.56 - V1.58 beta) */
        private const val ONLY_GOOGLE_TV = true

        /** Bifa "Bara fundal": neatinsa = pornita doar unde [onByDefault]; bifata / debifata de utilizator = cum a ales el, pe orice box */
        fun enabled(context: Context): Boolean =
                Settings.getInstance(context).getBoolean(org.videolan.tools.KEY_DAN_PIP_BACKGROUND_BAR, onByDefault(context))

        fun onByDefault(context: Context): Boolean = (isGoogleTv(context) || !ONLY_GOOGLE_TV) && !isOtherHome(context)

        /** Dan (2026-12-31): Projectivy si ATV Launcher (gratuit / Pro) */
        private val OTHER_HOMES = arrayOf("com.spocky.projengmenu", "ca.dstudio.atvlauncher")

        private fun homePackage(context: Context): String? = context.packageManager.resolveActivity(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName

        /** Dan (2026-12-31): ecranul clasic Google (Android TV) e la HOME - acolo exista cardul de sistem cu "Deschide" */
        fun isClassicHome(context: Context): Boolean {   // tinut minte 5 s: comanda se citeste des (la 40 ms, cat se asculta volumul)
            val now = android.os.SystemClock.elapsedRealtime()
            if (classicAt == 0L || now - classicAt > 5000L) {
                classic = homePackage(context) == "com.google.android.tvlauncher" && !isOtherHome(context)
                classicAt = now
            }
            return classic
        }
        private var classic = false
        private var classicAt = 0L

        /** Comanda din "Control PIP extern"; nimic ales: "Card sistem" pe ecranul clasic Google (daca sistemul e anuntat ca se reda), altfel
         *  dupa aparat (danPipControlValue). */
        fun pipControl(context: Context): String {
            val prefs = Settings.getInstance(context)
            val saved = prefs.getString(org.videolan.tools.KEY_DAN_PIP_CONTROL, null)
            return if (saved == null && prefs.getBoolean(org.videolan.tools.KEY_DAN_ANNOUNCE_PLAYBACK, true) && isClassicHome(context)) org.videolan.tools.DAN_PIP_CONTROL_CARD
            else org.videolan.tools.danPipControlValue(saved, !org.videolan.vlc.util.DanHdrUi.isBox)
        }

        /** Unul din ele raspunde la HOME -> bara oprita din start, si pe Google TV. Raspunde ca lansator principal SAU prin accesibilitate (asa le
         *  foloseste Dan: pentru sistem, principal ramane cel Google). Citit de fiecare data - se poate schimba oricand. */
        private fun isOtherHome(context: Context): Boolean {
            fun other(name: String?) = name != null && OTHER_HOMES.any { name.startsWith(it) }
            if (other(homePackage(context))) return true
            val resolver = context.contentResolver
            return android.provider.Settings.Secure.getInt(resolver, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1
                    && android.provider.Settings.Secure.getString(resolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                            .orEmpty().split(':').any { other(it) }
        }

        /** Boxul are Google TV? Citit o singura data (semnul sistemului, nu lansatorul ales: un alt lansator nu il ascunde) si tinut minte. */
        fun isGoogleTv(context: Context): Boolean {
            val prefs = Settings.getInstance(context)
            if (!prefs.contains(KEY_GOOGLE_TV))
                prefs.edit().putBoolean(KEY_GOOGLE_TV, context.packageManager.hasSystemFeature("com.google.android.feature.AMATI_EXPERIENCE")).apply()
            return prefs.getBoolean(KEY_GOOGLE_TV, false)
        }
    }
}
