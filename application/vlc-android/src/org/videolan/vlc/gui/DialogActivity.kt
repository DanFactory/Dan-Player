/*
 * ***************************************************************************
 * DialogActivity.java
 * ***************************************************************************
 * Copyright © 2016 VLC authors and VideoLAN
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
 * ***************************************************************************
 */

package org.videolan.vlc.gui

import android.os.Bundle
import android.view.View
import androidx.lifecycle.MutableLiveData
import org.videolan.libvlc.Dialog
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.resources.util.parcelable
import org.videolan.resources.util.parcelableList
import org.videolan.vlc.R
import org.videolan.vlc.gui.dialogs.DeviceDialog
import org.videolan.vlc.gui.dialogs.NetworkServerDialog
import org.videolan.vlc.media.MediaUtils
import org.videolan.vlc.util.showVlcDialog

class DialogActivity : BaseActivity() {
    override fun getSnackAnchorView(overAudioPlayer:Boolean): View? = findViewById<View>(android.R.id.content)
    private var preventFinish = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.transparent)
        val key = intent.action
        if (key.isNullOrEmpty()) {
            finish()
            return
        }
        when (key) {
            KEY_SERVER -> setupServerDialog()
            KEY_SUBS_DL -> setupSubsDialog()
            KEY_DEVICE -> setupDeviceDialog()
            KEY_DIALOG -> {
                dialog?.run {
                    showVlcDialog(this)
                    loginDialogShown.postValue(true)
                    dialog = null
                } ?: finish()
            }
            else -> finish()
        }
    }

    private fun setupDeviceDialog() {
        window.decorView.alpha = 0f
        val dialog = DeviceDialog()
        val intent = intent
        dialog.setDevice(intent.getStringExtra(EXTRA_PATH)!!, intent.getStringExtra(EXTRA_UUID)!!, intent.getBooleanExtra(EXTRA_SCAN, false))
        dialog.show(supportFragmentManager, "device_dialog")
    }


    // Dan (2026-12-21): PIP ascuns abia dupa ce ecranul "Adaugare server" a aparut; (2026-12-29): imediat ce fereastra lui e
    // afisata (vezi setupServerDialog), aici doar rezerva
    override fun onEnterAnimationComplete() {
        super.onEnterAnimationComplete()
        danHidePip()
    }

    private fun danHidePip() {
        if (!isFinishing && intent.getBooleanExtra(EXTRA_HIDE_PIP, false)) {
            intent.removeExtra(EXTRA_HIDE_PIP)
            org.videolan.vlc.PlaybackService.instance?.let { if (it.isPlayingPopup) it.setPopupHiddenForMenu(true) }
        }
    }

    private fun setupServerDialog() {
        val networkServerDialog = NetworkServerDialog()
        intent.parcelable<MediaWrapper>(EXTRA_MEDIA)?.let {
            networkServerDialog.setServer(it)
        }
        // Dan (2026-12-30): Android TV - in spate chiar Home / Plus, doar cu wallpaper-ul (nu se mai incarca inca o data)
        val over = org.videolan.vlc.util.DanScreenBehind.isOver(this)
        // Dan (2026-12-29): focusul il primeste fereastra dialogului, nu a activitatii -> atunci ecranul e afisat
        networkServerDialog.lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onStart(owner: androidx.lifecycle.LifecycleOwner) {
                networkServerDialog.dialog?.window?.decorView?.viewTreeObserver?.addOnWindowFocusChangeListener { if (it) danHidePip() }
                if (over) networkServerDialog.dialog?.window?.decorView?.let { org.videolan.vlc.util.DanScreenBehind.hideWhenDrawn(it) }
            }
        })
        networkServerDialog.show(supportFragmentManager, "fragment_edit_network")
        // Dan (2026-12-21): in spate fundalul din Home (culoare + wallpaper), ca la "Adaugare fluxuri"
        // Fereastra activitatii e de tip dialog plutitor (cat continutul ei, gol) -> intinsa pe tot ecranul si opaca, altfel
        // fundalul nu are unde sa se vada si in spate ramane Plus. Randul de titlu gol (90 px sus) scos din tema (styles.xml).
        if (over) {
            org.videolan.vlc.util.DanScreenBehind.prepare(this)
            org.videolan.vlc.util.DanScreenBehind.transparentWindow(this)
            return
        }
        val danRoot = findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.view.ViewGroup
        homeBackground?.let {
            window.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
            it.invoke(this, danRoot)
            // si fereastra insasi opaca, in culoarea pusa pe radacina (fereastra e transparenta din tema)
            (danRoot.background as? android.graphics.drawable.ColorDrawable)?.color?.let { c -> window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(c)) }
        }
    }

    private fun setupSubsDialog() {
        val medialist = intent.parcelable<MediaWrapper>(EXTRA_MEDIA)
        if (medialist != null)
            MediaUtils.getSubs(this, medialist)
        else
            finish()
    }

    override fun finish() {
        loginDialogShown.postValue(false)
        if (preventFinish) {
            preventFinish = false
            return
        }
        super.finish()
        // Dan (2026-12-29): "Adaugare server" - PIP revine cand incepe inchiderea, nu dupa ce Home e activ (Home e deja in
        // spate, s-ar vedea intai el si apoi PIP-ul)
        if (intent.action == KEY_SERVER) {
            intent.removeExtra(EXTRA_HIDE_PIP)
            if (org.videolan.vlc.util.DanScreenBehind.isOver(this)) org.videolan.vlc.util.DanScreenBehind.show()
            org.videolan.vlc.PlaybackService.instance?.setPopupHiddenForMenu(false)
        }
    }

    fun preventFinish() {
        preventFinish = true
    }

    companion object {

        var dialog : Dialog? = null
        var loginDialogShown = MutableLiveData(false)
        const val KEY_SERVER = "serverDialog"
        const val EXTRA_HIDE_PIP = "dan_hide_pip_after_draw"
        /** Dan (2026-12-21): pune fundalul din Home pe ecran - dat de modulul TV (wallpaper-ul e acolo) */
        var homeBackground: ((androidx.fragment.app.FragmentActivity, android.view.ViewGroup) -> Unit)? = null
        const val KEY_SUBS_DL = "subsdlDialog"
        const val KEY_DEVICE = "deviceDialog"
        const val KEY_DIALOG = "vlcDialog"

        const val EXTRA_MEDIA = "extra_media"
        const val EXTRA_PATH = "extra_path"
        const val EXTRA_UUID = "extra_uuid"
        const val EXTRA_SCAN = "extra_scan"
    }
}
