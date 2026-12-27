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

/*
 * Dan (2026-09-20) - Obiectiv PIP nativ VLC: dublu-BACK deschide meniul ferestrei PIP si IN AFARA
 * aplicatiei (interfata sistemului, alte aplicatii).
 *
 * De ce un serviciu de accesibilitate: e singurul mod prin care o aplicatie poate vedea tastele
 * cand nu e ea in fata. Utilizatorul il activeaza MANUAL din Setari -> Accesibilitate, unde apare
 * cu numele "Dan player PIP" (scurtatura catre acel ecran exista in meniul ferestrei PIP).
 *
 * Comportament, exact ca in aplicatie (BaseTvActivity):
 *  - fereastra PIP INCHISA        -> nu se atinge nimic, BACK merge normal, fara intarziere
 *  - fereastra PIP DESCHISA       -> prima apasare e retinuta 300 ms; daca vine a doua, se deschide
 *                                    meniul ferestrei; daca nu vine, se executa inapoi-ul normal
 *                                    (performGlobalAction), deci apasarea nu se pierde
 *  - aplicatia noastra in fata    -> serviciul se da la o parte, ecranele isi trateaza singure
 *                                    dublu-BACK-ul (altfel meniul s-ar deschide de doua ori)
 *
 * Configurarea (res/xml/dan_pip_accessibility_service.xml) cere DOAR filtrarea tastelor - fara
 * citirea continutului ecranului.
 *
 * 2026-11-22: tot aici, doar pe TV - iesirea pe canale TV / HDMI inchide playerul (vezi
 * onAccessibilityEvent).
 */

package org.videolan.vlc

import android.accessibilityservice.AccessibilityService
import android.media.tv.TvContract
import android.media.tv.TvInputInfo
import android.media.tv.TvInputManager
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import org.videolan.resources.AndroidDevices
import org.videolan.resources.AppContextProvider

class DanPipAccessibilityService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var firstBackTime = 0L

    // Dan: apasarea retinuta se executa ca "inapoi" normal daca nu vine a doua la timp.
    private val deferredBack = Runnable {
        firstBackTime = 0L
        performGlobalAction(GLOBAL_ACTION_BACK)
    }

    /**
     * Dan (2026-11-22): doar pe TV - utilizatorul iese din interfata Android pe canale TV / HDMI
     * (aplicatia de TV a sistemului vine in fata) -> playerul se inchide, ca la standby
     * (PlaybackService.closeForStandby: PIP inchis cu pozitia salvata, redarea oprita, ecranele
     * TV inchise). Aplicatia de TV o spune sistemul (cererea standard Android pentru canal /
     * intrare HDMI) - niciun nume scris de mana. Alte aplicatii (browser, file manager, YouTube,
     * meniul de intrari) -> nimic. Se citeste DOAR numele aplicatiei din fata, nu continutul.
     */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        if (!AndroidDevices.isTv) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg !in tvAppPackages) return
        val service = PlaybackService.instance
        if (service != null) service.closeForStandby()
        else androidx.localbroadcastmanager.content.LocalBroadcastManager.getInstance(this)
                .sendBroadcast(android.content.Intent(PlaybackService.ACTION_DAN_CLOSE_APP))
    }

    /**
     * Aplicatiile care afiseaza intrarile TV pe acest aparat (aflate de la sistem):
     *  - doar daca aparatul ARE intrari reale (tuner digital/analogic, HDMI, component, SCART,
     *    composite, S-Video, DVI, VGA...) - pe boxurile fara intrari multimea e goala, nimic nu se
     *    intampla;
     *  - doar aplicatiile care declara EXPLICIT canalele TV (tipul "channel" sau adresa
     *    android.media.tv) - NU cele care deschid "orice" (file manager, browser), care raspund si
     *    ele la cerere (dovedit pe streamer: doua file managere).
     */
    private val tvAppPackages: Set<String> by lazy(LazyThreadSafetyMode.NONE) {
        val tim = getSystemService(TV_INPUT_SERVICE) as? TvInputManager
        val hasRealInputs = try {
            tim?.tvInputList?.any { it.type != TvInputInfo.TYPE_OTHER } == true
        } catch (e: Exception) { false }
        if (!hasRealInputs) return@lazy emptySet<String>()
        val type = "vnd.android.cursor.item/channel"
        listOf(TvContract.buildChannelUri(1), TvContract.buildChannelUriForPassthroughInput("dan"))
                .flatMap { uri ->
                    packageManager.queryIntentActivities(
                            android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri, type),
                            android.content.pm.PackageManager.MATCH_DEFAULT_ONLY
                                    or android.content.pm.PackageManager.GET_RESOLVED_FILTER)
                }
                .filter { ri -> declaresTvChannels(ri.filter) }
                .map { it.activityInfo.packageName }
                .filter { it != packageName }
                .toSet()
    }

    private fun declaresTvChannels(f: android.content.IntentFilter?): Boolean {
        if (f == null) return false
        for (i in 0 until f.countDataTypes()) {
            if (f.getDataType(i).contains("channel")) return true
        }
        for (i in 0 until f.countDataAuthorities()) {
            if (f.getDataAuthority(i).host == TvContract.AUTHORITY) return true
        }
        return false
    }

    override fun onInterrupt() {}

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_BACK) return false
        val service = PlaybackService.instance ?: return false
        // fereastra PIP inchisa -> nu ne bagam deloc
        if (!service.isPlayingPopup) return false
        // aplicatia noastra e in fata -> dublu-BACK e tratat de ecranul respectiv
        if (AppContextProvider.currentActivity != null) return false
        if (event.action != KeyEvent.ACTION_DOWN) return true

        val now = android.os.SystemClock.elapsedRealtime()
        if (firstBackTime != 0L && now - firstBackTime <= DOUBLE_BACK_DELAY_MS) {
            firstBackTime = 0L
            handler.removeCallbacks(deferredBack)
            handler.post { PlaybackService.instance?.showPopupMenu() }
        } else {
            firstBackTime = now
            handler.removeCallbacks(deferredBack)
            handler.postDelayed(deferredBack, DOUBLE_BACK_DELAY_MS)
        }
        return true
    }

    override fun onDestroy() {
        handler.removeCallbacks(deferredBack)
        super.onDestroy()
    }

    companion object {
        // acelasi interval ca in BaseTvActivity.POPUP_DOUBLE_BACK_DELAY_MS
        private const val DOUBLE_BACK_DELAY_MS = 700L // Dan (2026-12-01): 300 -> 700, ca BaseTvActivity
    }
}
