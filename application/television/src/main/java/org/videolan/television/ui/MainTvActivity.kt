/*****************************************************************************
 * MainTvActivity.java
 *
 * Copyright © 2014-2018 VLC authors, VideoLAN and VideoLabs
 * Author: Geoffrey Métais
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston MA 02110-1301, USA.
 */
package org.videolan.television.ui

import android.annotation.TargetApi
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.ProgressBar
import androidx.activity.OnBackPressedCallback
import androidx.core.os.bundleOf
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.television.R
import org.videolan.television.ui.browser.BaseTvActivity
import org.videolan.tools.RESULT_RESCAN
import org.videolan.tools.RESULT_RESTART
import org.videolan.tools.RESULT_RESTART_APP
import org.videolan.tools.Settings
import org.videolan.vlc.ScanProgress
import org.videolan.vlc.StartActivity
import org.videolan.vlc.gui.helpers.hf.StoragePermissionsDelegate
import org.videolan.vlc.reloadLibrary
import org.videolan.vlc.util.LifecycleAwareScheduler
import org.videolan.vlc.util.SchedulerCallback
import org.videolan.vlc.util.Util

@TargetApi(Build.VERSION_CODES.JELLY_BEAN_MR1)
class MainTvActivity : BaseTvActivity(), StoragePermissionsDelegate.CustomActionController, SchedulerCallback {

    private lateinit var browseFragment: DanTvFragment

    /**
     * Dan (2026-11-21): BACK lung -> PAGINA PRINCIPALA. Din 17 noiembrie Plus si "Liste de redare"
     * sunt randuri in Home, deci ajungerea in Home nu mai e de ajuns - randul deschis se inchide,
     * exact ca la BACK scurt (consumeBackFromPlaylists), pana la pagina principala.
     */
    fun showMainPage() {
        if (!::browseFragment.isInitialized) return
        var guard = 0
        while (guard++ < 3 && browseFragment.consumeBackFromPlaylists()) { }
        // Dan (2026-11-28): si randul History derulat la stanga - venind din alt ecran sau direct din Home
        browseFragment.danScrollHistoryToStart()
    }
    private var progressBar: ProgressBar? = null
    lateinit var scheduler: LifecycleAwareScheduler


    override fun onTaskTriggered(id: String, data: Bundle) {
        when (id) {
            SHOW_LOADING -> progressBar?.visibility = View.VISIBLE
            HIDE_LOADING -> {
                scheduler.cancelAction(SHOW_LOADING)
                progressBar?.visibility = View.GONE
            }
        }
    }

    /* Dan (2026-12-18): capatul randului pe Home (DanEdgePulse) - stanga/dreapta spre capat: elementul creste si ramane
     * marit cat tii tasta; la eliberare revine lent. Verificarea se face un cadru mai tarziu (focusul se poate muta dupa). */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (DanFocusDiag.ON) DanFocusDiag.key(event, currentFocus)   // DAN_FOCUSDIAG temporar
        val k = event.keyCode
        if (k != android.view.KeyEvent.KEYCODE_DPAD_LEFT && k != android.view.KeyEvent.KEYCODE_DPAD_RIGHT) return super.dispatchKeyEvent(event)
        // Dan (2026-12-18): bifa "Dezactivare animatii Home" (Setari avansate -> Video) - fara marirea la capatul randului
        if (org.videolan.tools.Settings.getInstance(this).getBoolean("dan_disable_home_animations", false)) return super.dispatchKeyEvent(event)
        if (event.action == android.view.KeyEvent.ACTION_UP) {
            DanEdgePulse.release(k)
            return super.dispatchKeyEvent(event)
        }
        if (event.action != android.view.KeyEvent.ACTION_DOWN || DanEdgePulse.isHeld(k)) return super.dispatchKeyEvent(event)
        DanEdgePulse.diagKey("DOWN", k, currentFocus)   // DAN_EDGEDIAG temporar
        DanEdgePulse.onDown(k)
        val before = currentFocus
        // Dan (2026-12-18): primul / ultimul element din rand -> marire pe loc, INAINTE de tasta (fara asteptare)
        val inHome = before != null && browseFragment.view?.let { root -> generateSequence(before as View?) { it.parent as? View }.any { it === root } } == true
        if (inHome) DanEdgePulse.growNowIfLast(before!!, k, k == android.view.KeyEvent.KEYCODE_DPAD_LEFT)
        val handled = super.dispatchKeyEvent(event)
        if (inHome && !DanEdgePulse.isHeld(k))
            window.decorView.post {
                if (currentFocus === before) DanEdgePulse.growIfAtEdge(before, k, k == android.view.KeyEvent.KEYCODE_DPAD_LEFT)
            }
        return handled
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Orientarea (isTv -> landscape fix, altfel nespecificata) e setata centralizat in
        // BaseTvActivity.onCreate() - vezi acolo pentru explicatie. Home nu are un layout separat
        // de portrait; layout-ul existent (ConstraintLayout, randuri orizontale cu derulare) se
        // adapteaza deja singur la o latime mai ingusta (mai putine carduri vizibile, restul
        // derulabile).
        super.onCreate(savedInstanceState)
        // Dan (2026-12-21): fundalul din Home si pe "Adaugare server" (DialogActivity, modulul comun)
        org.videolan.vlc.gui.DialogActivity.homeBackground = { a, root -> danAttachHomeBackground(a, root) }
        scheduler =  LifecycleAwareScheduler(this)

        Util.checkCpuCompatibility(this)

        setContentView(R.layout.tv_main)
        if (DanFocusDiag.ON) DanFocusDiag.install(this, this)   // DAN_FOCUSDIAG temporar

        val fragmentManager = supportFragmentManager
        browseFragment = fragmentManager.findFragmentById(R.id.browse_fragment) as DanTvFragment
        progressBar = findViewById(resources.getIdentifier("tv_main_progress", "id", packageName))

        // Simple BACK on Home shows a close confirmation - must go through the modern
        // OnBackPressedCallback (predictive-back) dispatcher, not onKeyDown/onKeyUp/onKeyLongPress:
        // those legacy KeyEvent overrides don't stop the system's own predictive-back close
        // animation on this device, so the app was exiting immediately regardless of what they did.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Dan (2026-09-26): cat timp randul de butoane arata listele de redare, BACK doar
                // readuce butoanele obisnuite - dialogul de iesire e doar pentru Home propriu-zis.
                // Intrebat direct aici, nu printr-un callback separat pe dispecer: acolo castiga
                // cine s-a inregistrat ultimul, iar BaseTvActivity isi re-adauga callback-ul la
                // fiecare onResume, deci al fragmentului putea fi ocolit.
                if (browseFragment.consumeBackFromPlaylists()) return
                // Dan (2026-12-29): telefon/tableta - fara meniul de inchidere: BACK iese din program ca HOME, filmul ramane in PIP
                if (!org.videolan.tools.Settings.device.isTv) {
                    moveTaskToBack(true)
                    return
                }
                val dialogView = layoutInflater.inflate(R.layout.dialog_home_close, null)
                val dialog = android.app.AlertDialog.Builder(this@MainTvActivity, org.videolan.vlc.R.style.Theme_VLC_TV_Dialog_Compact)
                    .setView(dialogView)
                    .create()
                dialogView.findViewById<View>(R.id.dialog_home_close_button).setOnClickListener {
                    // Dan - Obiectiv PIP nativ VLC, bug nou 1 (fix): fereastra proprie e a
                    // serviciului, nu a vreunei activitati - supravietuieste prin constructie
                    // inchiderii tuturor activitatilor. Fara acest apel, ramanea orfana la
                    // inchiderea explicita a aplicatiei din acest dialog.
                    // Dan (2026-12-31): si fara fereastra (filmul in fundal, muzica) redarea se opreste - "Inchide" inchide tot
                    dialog.dismiss()
                    org.videolan.vlc.PlaybackService.instance?.closeForStandby()
                    if (!isFinishing) finish()
                }
                // Dan (2026-12-13): fara placa sistemului (rama inchisa cu colturi rotunjite, diferita pe fiecare TV) -
                // ramane doar butonul. Fundalul ferestrei de dialog transparent; butonul neschimbat.
                dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
                // Dan (2026-12-20): butonul in culoarea si setarile temei (colturi rotunjite, gradient / transparenta din Teme),
                // ca butoanele din Home - in locul dreptunghiului gri al sistemului; griul de focus ramane peste el, ca inainte.
                DanButtonTheme.applyToTextButton(this@MainTvActivity, dialogView.findViewById(R.id.dialog_home_close_button))
                dialog.show()
                dialogView.findViewById<View>(R.id.dialog_home_close_button).requestFocus()
            }
        })
    }

    /* Dan (2026-12-29): instalare noua - alegerea pentru PIP in afara programului, o singura data */
    private var pipAsk: android.app.Dialog? = null
    override fun onResume() {
        super.onResume()
        if (pipAsk == null) pipAsk = DanPipFirstAsk.showIfNeeded(this)
    }

    override fun onDestroy() {
        pipAsk?.setOnDismissListener(null)   // inchis de sistem, nu ales -> intrebarea revine
        pipAsk?.dismiss()
        pipAsk = null
        super.onDestroy()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == ACTIVITY_RESULT_PREFERENCES) {
            when (resultCode) {
                RESULT_RESCAN -> this.reloadLibrary()
                RESULT_RESTART, RESULT_RESTART_APP -> {
                    val intent = Intent(this, if (resultCode == RESULT_RESTART_APP) StartActivity::class.java else MainTvActivity::class.java)
                    finish()
                    startActivity(intent)
                }
            }
        }
    }

    override fun onParsingServiceStarted() {
        scheduler.startAction(SHOW_LOADING)
    }

    override fun onParsingServiceProgress(scanProgress: ScanProgress?) {
        if (progressBar?.visibility == View.GONE && Medialibrary.getInstance().isWorking)
            scheduler.startAction(SHOW_LOADING)
    }

    override fun onParsingServiceFinished() {
        if (!Medialibrary.getInstance().isWorking)
            scheduler.scheduleAction(HIDE_LOADING, 500)
    }

    override fun onStorageAccessGranted() {
        refresh()
    }

    override fun refresh() {
        this.reloadLibrary()
    }

    companion object {

        const val ACTIVITY_RESULT_PREFERENCES = 1

        const val BROWSER_TYPE = "browser_type"

        const val TAG = "VLC/MainTvActivity"
        private const val SHOW_LOADING = "show_loading"
        private const val HIDE_LOADING = "hide_loading"
    }
}
