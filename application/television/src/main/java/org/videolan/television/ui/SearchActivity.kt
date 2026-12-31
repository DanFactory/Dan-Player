/*****************************************************************************
 * SearchActivity.java
 *
 * Copyright © 2014-2015 VLC authors, VideoLAN and VideoLabs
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
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.TextView
import org.videolan.television.R
import org.videolan.television.ui.browser.BaseTvActivity

@TargetApi(Build.VERSION_CODES.JELLY_BEAN_MR1)
class SearchActivity : BaseTvActivity() {

    private lateinit var fragment: SearchFragment
    private var emptyView: TextView? = null

    public override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.tv_search)
        fragment = supportFragmentManager.findFragmentById(R.id.search_fragment) as SearchFragment
        emptyView = findViewById(R.id.empty)
    }

    override fun refresh() { }

    // Dan (2026-12-12): protectia PIP la Cautare - stratul gol cat e deschisa (vezi DanSurfaceLayer.danPipProtect)
    override fun onResume() { super.onResume(); org.videolan.vlc.gui.video.DanSurfaceLayer.danPipProtect(true) }

    // Dan (2026-12-12): BACK cu tastatura deschisa inchidea Cautarea. Leanback, la "tastatura se inchide" (onKeyPreIme),
    // muta focusul pe rezultate -> tastatura se ascundea inainte sa consume BACK-ul -> BACK ajungea la ecran -> iesire.
    // Fara mutarea focusului: BACK doar inchide tastatura (o consuma ea), ramai in Cautare cu focusul in caseta.
    override fun onStart() {
        super.onStart()
        findViewById<androidx.leanback.widget.SearchEditText>(androidx.leanback.R.id.lb_search_text_editor)
                ?.setOnKeyboardDismissListener { }
    }
    override fun onDestroy() { org.videolan.vlc.gui.video.DanSurfaceLayer.danPipProtect(false); super.onDestroy() }

    // Dan (2026-12-30): iesirea din Cautare inchidea programul (tableta, Android 10): dictarea se elibereaza la onPause,
    // dar serviciul ei nu mai era legat -> IllegalArgumentException "Service not registered". Nu mai e nimic de dezlegat.
    override fun unbindService(conn: android.content.ServiceConnection) {
        try {
            super.unbindService(conn)
        } catch (e: IllegalArgumentException) {
            android.util.Log.w(TAG, "unbindService: ${e.message}")
        }
    }

    fun updateEmptyView(empty: Boolean) {
        emptyView!!.visibility = if (empty) View.VISIBLE else View.GONE
    }

    override fun onSearchRequested(): Boolean {
        fragment.startRecognition()
        return true
    }

    companion object {
        private const val TAG = "VLC/SearchActivity"
    }
}
