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

import android.content.Context
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.drawable.Drawable
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import org.videolan.libvlc.AWindow
import org.videolan.tools.KEY_DAN_HDR_PSIHOVIZUAL
import org.videolan.tools.Settings

/**
 * Dan (2026-11-27): "HDR psihovizual" (Setari -> Video, doar pe box).
 *
 * Pe un box, cand afisarea trece pe HDR, televizorul trece TOT semnalul in HDR si interfata (desenata
 * in SDR) iese prea luminoasa/spalata. Motorul anunta exact momentul (AWindow.danSetHdrOutput, din
 * android/display.c: cadre HW direct pe suprafata + film PQ/HLG) si revenirea. Cu bifa pornita, cat
 * e HDR, culorile alese ale interfetei se inchid cu 30% ([dim]): butoanele si selectia (oricare ar fi
 * culoarea temei - DanButtonTheme), fundalul file manager-ului si al playlistului.
 *
 * Pe televizor (Android integrat) nu se intampla nimic - acolo interfata nu se schimba la HDR.
 */
object DanHdrUi {

    // Cat se inchide fiecare element (luminozitatea inmultita cu factorul; nuanta ramane aceeasi).
    // Dan (2026-11-27): wallpaper neatins, verde butoane 38%, selectie verde 35%, selectie portocalie 45%,
    // fundal file manager si playlist + randurile playlistului 50%, restul (iconuri, texte) 30%.
    const val DEFAULT = 0.7f
    const val BUTTON = 0.62f
    const val SELECTION = 0.65f
    const val SELECTION_ORANGE = 0.55f
    const val WALLPAPER = 1f   // Dan (2026-11-27): wallpaper-ul NU se mai inchide
    const val BACKGROUND = 0.5f   // fundalul file manager-ului si al playlistului

    // Dan (2026-11-27): matrice de culoare (R,G,B x factor, transparenta neatinsa) in loc de MULTIPLY -
    // cu MULTIPLY randurile selectate din meniurile contextuale ieseau negre.
    private fun filterFor(factor: Float): android.graphics.ColorFilter =
            android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply { setScale(factor, factor, factor, 1f) })

    // ---- Portocaliul din interfata de redare (player) ----
    private val originalTints = java.util.WeakHashMap<android.view.View, android.content.res.ColorStateList?>()
    private val originalProgress = java.util.WeakHashMap<android.view.View, android.content.res.ColorStateList?>()
    private val rippleTouched = java.util.WeakHashMap<android.view.View, Boolean>()

    /**
     * Selectia portocalie a playerului (fundalul de focus al butoanelor = ripple cu colorControlHighlight,
     * bara de derulare) inchisa cu [SELECTION_ORANGE] cat e HDR; la iesire, culorile originale.
     */
    fun applyPlayerOrange(root: android.view.View) {
        val ta = root.context.obtainStyledAttributes(intArrayOf(android.R.attr.colorControlHighlight, android.R.attr.colorAccent))
        val highlight = ta.getColor(0, Color.TRANSPARENT)
        val accent = ta.getColor(1, Color.TRANSPARENT)
        ta.recycle()
        fun walk(v: android.view.View) {
            (v.background as? android.graphics.drawable.RippleDrawable)?.let { r ->
                // doar cat e HDR (si inapoi la culoarea temei dupa) - celelalte ripple-uri nu se ating
                if (isDark()) { r.mutate(); r.setColor(android.content.res.ColorStateList.valueOf(dim(highlight, SELECTION_ORANGE))); rippleTouched[v] = true }
                else if (rippleTouched.remove(v) != null) r.setColor(android.content.res.ColorStateList.valueOf(highlight))
            }
            // butonul HW/SW are selectia lui (disc portocaliu, dan_hw_sw_toggle_bg) - aceeasi inchidere
            if (v.id == org.videolan.vlc.R.id.player_hw_sw_toggle) {
                if (isDark()) { v.background?.mutate()?.colorFilter = filterFor(SELECTION_ORANGE); rippleTouched[v] = true }
                else if (rippleTouched.remove(v) != null) v.background?.colorFilter = null
            }
            if (v is android.widget.SeekBar) {
                // Se atinge DOAR cat e HDR; la iesire se pun inapoi exact valorile de dinainte.
                if (isDark()) {
                    if (!originalTints.containsKey(v)) {
                        originalTints[v] = v.thumbTintList
                        originalProgress[v] = v.progressTintList
                    }
                    val c = dim(originalTints[v]?.defaultColor ?: accent, SELECTION_ORANGE)
                    v.thumbTintList = android.content.res.ColorStateList.valueOf(c)
                    v.progressTintList = android.content.res.ColorStateList.valueOf(c)
                } else if (originalTints.containsKey(v)) {
                    v.thumbTintList = originalTints.remove(v)
                    v.progressTintList = originalProgress.remove(v)
                }
            }
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
    }

    private const val KEY_INIT = "dan_hdr_psihovizual_init"

    @Volatile private var hdrOutput = false
    @Volatile private var installed = false
    private var appContext: Context? = null

    private val _dark = MutableLiveData(false)
    /** true = culorile interfetei sunt acum inchise (box + bifa + HDR activ). */
    val dark: LiveData<Boolean> get() = _dark

    fun isDark(): Boolean = _dark.value == true

    /** Iesirea spre televizor e HDR acum (anuntul motorului), indiferent de bifa - pentru "Informatii video". */
    fun isHdrOutput(): Boolean = hdrOutput

    /** Dan (2026-11-29): fereastra PIP ("TextureView HDR") afla iesirea HDR/SDR a fiecarui film. Pe firul principal. */
    var danPipHdrListener: ((Boolean) -> Unit)? = null

    /** Box (aparat care trimite semnal HDMI), nu televizor: ro.hdmi.device_type contine 4 (TV = 0). */
    val isBox: Boolean by lazy {
        try {
            val sp = Class.forName("android.os.SystemProperties")
            val v = sp.getMethod("get", String::class.java).invoke(null, "ro.hdmi.device_type") as? String ?: ""
            v.split(',').map { it.trim() }.contains("4")
        } catch (e: Exception) { false }
    }

    // Dan (2026-11-27): doar bifa decide (box-ul se verifica O SINGURA DATA, la prima pornire - vezi install)
    fun enabled(context: Context): Boolean =
            Settings.getInstance(context).getBoolean(KEY_DAN_HDR_PSIHOVIZUAL, false)

    /** Se instaleaza o data, la pornirea aplicatiei. */
    fun install(context: Context) {
        if (installed) return
        installed = true
        appContext = context.applicationContext
        // Dan (2026-11-27): la PRIMA pornire bifa se seteaza o data, apoi ramane cum e (o schimbi doar tu din
        // Setari) - nu se mai verifica la pornirile urmatoare.
        // Dan (2026-11-28): bifata DOAR pe Android 14+ si doar pe box sau telefon/tableta; televizor si Android
        // 11-13 -> debifata (pe Android 11 sistemul nu spune sigur daca iesirea e HDR - Mi Stick minte).
        val prefs = Settings.getInstance(context)
        if (!prefs.getBoolean(KEY_INIT, false)) {

            // Dan (2026-12-05): instalarea implicita = psihovizual DEZACTIVAT peste tot (il pornesti tu din Setari)
            val on = false
            prefs.edit().putBoolean(KEY_DAN_HDR_PSIHOVIZUAL, on).putBoolean(KEY_INIT, true).apply()
        }
        AWindow.danHdrOutputListener = AWindow.DanHdrOutputListener { hdr ->
            hdrOutput = hdr
            // Dan (2026-11-30): "dinamic" - HDR imediat; SDR dupa 1,5 s (la inchiderea unui film HDR motorul anunta SDR
            // si cand urmatorul e tot HDR - fara clipire inutila intre ele)
            dynHandler.removeCallbacks(dynOff)
            if (hdr) dynHdr = true else dynHandler.postDelayed(dynOff, 1500)
            recompute()
            danPipHdrListener?.invoke(hdr)
        }
    }

    /** Bifa s-a schimbat (sau orice alta conditie) - se reevalueaza pe loc. Pe firul principal. */
    fun recompute() {
        val ctx = appContext ?: return
        val dyn = dynEnabled(ctx)
        // Dan (2026-11-30): dinamic - NU pe ecran complet; doar in PIP, imediat, si numai daca iesirea ramane HDR: film HDR
        // si nimic de-al nostru care trece iesirea pe SDR (stratul gol din PIP, TextureView HDR). Regula universala: pe
        // Streamer stratul gol e pus -> culori normale.
        val sdrForced = org.videolan.vlc.gui.video.DanSurfaceLayer.danSdrShown || org.videolan.vlc.gui.video.DanSurfaceLayer.danTexturePip || org.videolan.vlc.gui.video.DanSurfaceLayer.danGlesPip
        val now = if (dyn) dynHdr && pipOpen && !sdrForced else hdrOutput && enabled(ctx) && outputCanBeHdr(ctx)
        if (_dark.value != now) _dark.value = now
    }

    /* Dan (2026-11-30): "HDR psihovizual dinamic" - butoanele se inchid doar in PIP, imediat, cu film HDR (semnalul
     * motorului) si iesire ramasa HDR (fara stratul gol / TextureView HDR). Pe ecran complet si fara film: normale. */
    fun dynEnabled(context: Context): Boolean =
            Settings.getInstance(context).getBoolean(org.videolan.tools.KEY_DAN_HDR_PSIHOVIZUAL_DYN, false)
    private var dynHdr = false
    private val dynHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val dynOff = Runnable { dynHdr = false; recompute() }
    /** Fereastra PIP deschisa (PopupManager). Pe firul principal. */
    private var pipOpen = false
    /** Playerul video e in fata (VideoPlayerActivity onResume/onPause): fara video pe ecran, "dinamic" nu inchide nimic,
     *  oricare ar fi semnalul primit. */
    private var videoOnScreen = false
    fun setVideoOnScreen(on: Boolean) { if (videoOnScreen != on) { videoOnScreen = on; recompute() } }
    fun setPipOpen(open: Boolean) { if (pipOpen != open) { pipOpen = open; recompute() } }

    /** Filmul s-a oprit de tot: "dinamic" revine imediat la culori normale (fara asteptarea de 1,5 s dintre filme). */
    fun onPlaybackStopped() = dynHandler.post {
        dynHandler.removeCallbacks(dynOff)
        if (dynHdr) { dynHdr = false; recompute() }
    }

    /**
     * Dan (2026-11-28): iesirea spre televizor POATE fi HDR acum? Anuntul din motor spune doar ca FILMUL e HDR
     * si merge pe drumul direct; un box care converteste singur in SDR (Mi Stick) lasa televizorul in SDR, iar
     * inchiderea culorilor pe un ecran SDR iese mult prea inchisa si deformata.
     * Android 14+: modul de iesire ACTIV trebuie sa accepte HDR, iar sistemul sa nu forteze conversia in SDR.
     * Sub Android 14 nu exista informatie sigura -> decide doar bifa.
     */
    private fun outputCanBeHdr(context: Context): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 34) return true
        return try {
            val dm = context.getSystemService(android.hardware.display.DisplayManager::class.java) ?: return true
            val display = dm.getDisplay(android.view.Display.DEFAULT_DISPLAY) ?: return true
            if (display.mode.supportedHdrTypes.isEmpty()) return false
            val conv = dm.hdrConversionMode
            !(conv.conversionMode == android.hardware.display.HdrConversionMode.HDR_CONVERSION_FORCE &&
                    conv.preferredHdrOutputType == android.view.Display.HdrCapabilities.HDR_TYPE_INVALID)
        } catch (e: Exception) { true }
    }

    /** Culoare inchisa cu 30% cat e HDR; altfel neschimbata. */
    fun dim(color: Int, factor: Float = DEFAULT): Int {
        if (!isDark()) return color
        return Color.argb(Color.alpha(color), (Color.red(color) * factor).toInt(),
                (Color.green(color) * factor).toInt(), (Color.blue(color) * factor).toInt())
    }

    /** Factorul ca valoare de inmultire (alb = neschimbat) - pentru filtrele puse direct pe imagini. */
    fun multiplyColor(factor: Float): Int {
        if (!isDark()) return Color.WHITE
        val v = (255 * factor).toInt().coerceIn(0, 255)
        return Color.rgb(v, v, v)
    }

    /** Desen inchis cu 30% cat e HDR (copie proprie, originalul neatins); altfel neschimbat. */
    fun dim(drawable: Drawable?, factor: Float = DEFAULT): Drawable? {
        if (drawable == null || !isDark()) return drawable
        return drawable.mutate().also { it.colorFilter = filterFor(factor) }
    }
}
