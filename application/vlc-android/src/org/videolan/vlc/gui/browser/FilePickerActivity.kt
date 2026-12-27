/*
 * *************************************************************************
 *  FilePickerActivity.java
 * **************************************************************************
 *  Copyright © 2015 VLC authors and VideoLAN
 *  Author: Geoffrey Métais
 *
 *  This program is free software; you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation; either version 2 of the License, or
 *  (at your option) any later version.
 *
 *  This program is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with this program; if not, write to the Free Software
 *  Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston MA 02110-1301, USA.
 *  ***************************************************************************
 */

package org.videolan.vlc.gui.browser

import android.content.res.Configuration
import android.os.Bundle
import android.view.Gravity
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.core.os.bundleOf
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.resources.util.parcelable
import org.videolan.vlc.R
import org.videolan.vlc.gui.BaseActivity
import org.videolan.vlc.gui.video.VideoPlayerActivity
import kotlin.reflect.jvm.jvmName

class FilePickerActivity : BaseActivity() {
    override fun getSnackAnchorView(overAudioPlayer:Boolean): View? = findViewById(android.R.id.content)

    // Dan (2026-12-20): BACK lung -> pagina principala, ca din orice ecran TV (cascada din BaseTvActivity, pornita prin
    // DanNav - ca la egalizator). Deschis din player (alegerea subtitrarii) - neschimbat: inapoi in player.
    override fun onKeyLongPress(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (keyCode == android.view.KeyEvent.KEYCODE_BACK && callingActivity?.className != VideoPlayerActivity::class.jvmName) {
            org.videolan.tools.DanNav.closeToHomeRequested = true
            finish()
            return true
        }
        return super.onKeyLongPress(keyCode, event)
    }

    /**
     * Forces the dark theme if the dialog is opened from the VideoPlayerActivity
     */
    override fun forcedTheme() =
        if (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_NO && callingActivity?.className == VideoPlayerActivity::class.jvmName)
            R.style.Theme_VLC_PickerDialog_Dark
        else null

    public override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.file_picker_activity)
        val ft = supportFragmentManager.beginTransaction()
        ft.replace(R.id.fragment_placeholder, FilePickerFragment().apply { arguments = bundleOf(KEY_MEDIA to intent.parcelable<MediaWrapper>(KEY_MEDIA), KEY_PICKER_TYPE to intent.getIntExtra(KEY_PICKER_TYPE, 0)) }, "picker")
        ft.commit()
        window.attributes.gravity = Gravity.CENTER
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val fpf = supportFragmentManager.findFragmentById(R.id.fragment_placeholder) as FilePickerFragment
                when {
                    fpf.isRootDirectory -> finish()
                    else -> fpf.browseUp()
                }
            }
        })
    }

    /**
     * Dan (2026-12-15): selectia de wallpaper = file manager -> fereastra PIP in coltul dreapta-jos (pozitia standard a
     * ecranelor care nu au una proprie, ca in BaseTvActivity.applyPopupAnchor). La inchidere, pagina din care s-a venit
     * (Home / Plus) o readuce singura la locul ei, in onResume-ul ei. Doar wallpaper, doar TV, doar cu PIP deschis
     * (altfel pozitia ar ramane retinuta pentru o fereastra creata mai tarziu).
     */
    override fun onResume() {
        super.onResume()
        if (intent.getIntExtra(KEY_PICKER_TYPE, 0) == org.videolan.vlc.providers.PickerType.WALLPAPER.ordinal
                && org.videolan.tools.Settings.device.isTv) {
            val service = org.videolan.vlc.PlaybackService.instance
            if (service?.isPlayingPopup == true) service.setPopupAnchor(org.videolan.vlc.gui.view.PopupLayout.ANCHOR_BOTTOM_RIGHT, 0)
        }
    }

    fun onCloseClick(@Suppress("UNUSED_PARAMETER") v:View) {
        finish()
    }

    /**
     * Dan (2026-11-23): navigarea cu telecomanda in lista (wallpaper / subtitrare). Tinand apasat
     * jos, lista deruleaza mai repede decat isi pregateste randurile; randul cu focus era refolosit
     * in timpul derularii, focusul se pierdea si Android il dadea primului element din fereastra -
     * butonul X (dovedit 23.11 pe Sony prin capturile structurii ferestrei). Aici sus/jos in lista:
     * daca randul vecin e pregatit -> focus pe el; daca nu -> lista deruleaza la el si focusul RAMANE
     * pe randul curent, apoi trece pe cel nou cand e gata; pe ultimul rand focusul ramane pe loc.
     * Sus de pe primul rand al folderului -> comportamentul normal (titlul / X).
     */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val code = event.keyCode
        // Dan (2026-11-23): stanga / dreapta pe un rand din lista -> butonul X (inchidere), ca sa nu
        // trebuiasca derulat pana sus. De pe X, jos -> inapoi in lista (navigarea normala Android).
        if (event.action == android.view.KeyEvent.ACTION_DOWN
                && (code == android.view.KeyEvent.KEYCODE_DPAD_LEFT || code == android.view.KeyEvent.KEYCODE_DPAD_RIGHT)) {
            val list = findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.network_list)
            val focused = currentFocus
            if (list != null && focused != null && list.findContainingItemView(focused) != null) {
                val close = findViewById<View>(R.id.imageView12)
                if (close != null && close.requestFocus()) return true
            }
        }
        if (event.action == android.view.KeyEvent.ACTION_DOWN
                && (code == android.view.KeyEvent.KEYCODE_DPAD_DOWN || code == android.view.KeyEvent.KEYCODE_DPAD_UP)) {
            val list = findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.network_list)
            val focused = currentFocus
            if (list != null && focused != null) {
                val item = list.findContainingItemView(focused)
                val count = list.adapter?.itemCount ?: 0
                if (item != null && count > 0) {
                    val pos = list.getChildAdapterPosition(item)
                    if (pos != androidx.recyclerview.widget.RecyclerView.NO_POSITION) {
                        val target = if (code == android.view.KeyEvent.KEYCODE_DPAD_DOWN) pos + 1 else pos - 1
                        if (target < 0) return super.dispatchKeyEvent(event)   // sus de pe primul rand
                        if (target >= count) return true                       // ultimul rand: ramane
                        // Dan (2026-11-23, v2): focusul STA FIX pe marginea listei, lista curge pe sub el.
                        // Daca randul tinta nu e complet vizibil, lista se muta EXACT cat lipseste,
                        // instant (scrollBy, fara animatie) - RecyclerView pregateste randurile noi in
                        // acelasi pas, deci focusul trece pe tinta imediat, in aceeasi pozitie. La fel
                        // in sus (focus fix pe primul rand vizibil, lista coboara).
                        val top = list.paddingTop
                        val bottom = list.height - list.paddingBottom
                        var next = list.findViewHolderForAdapterPosition(target)?.itemView
                        val delta = when {
                            next == null && code == android.view.KeyEvent.KEYCODE_DPAD_DOWN -> item.bottom + item.height - bottom
                            next == null -> item.top - item.height - top
                            next.bottom > bottom -> next.bottom - bottom
                            next.top < top -> next.top - top
                            else -> 0
                        }
                        if (delta != 0) list.scrollBy(0, delta)
                        next = list.findViewHolderForAdapterPosition(target)?.itemView
                        if (next != null) next.requestFocus()
                        else {
                            // rar: randul tot nu e pregatit - focusul ramane pe loc, se muta cand apare
                            list.scrollToPosition(target)
                            list.post { list.findViewHolderForAdapterPosition(target)?.itemView?.requestFocus() }
                        }
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }
}
