/*****************************************************************************
 * VLCApplication.ki
 *
 * Copyright © 2010-2020 VLC authors and VideoLAN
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
package org.videolan.mobile.app

import android.annotation.TargetApi
import android.content.res.Configuration
import android.os.Build
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import androidx.multidex.MultiDexApplication
import org.videolan.libvlc.Dialog
import org.videolan.tools.BitmapCache
import org.videolan.vlc.ArtworkProvider
import org.videolan.vlc.util.DialogDelegate

private const val TAG = "VLC/VLCApplication"

class VLCApplication : MultiDexApplication(), Dialog.Callbacks by DialogDelegate, AppDelegate by AppSetupDelegate() {

    init {
        AppCompatDelegate.setCompatVectorFromResourcesEnabled(true)
    }

    @TargetApi(Build.VERSION_CODES.O)
    override fun onCreate() {
        setupApplication()
        super.onCreate()
        // Dan (2026-11-27): "HDR psihovizual" - asculta anuntul HDR din motor
        org.videolan.vlc.util.DanHdrUi.install(this)
        // Dan (2026-12-05): recunoasterea box-ului la prima instalare (lista res/raw/dan_box_list.json) + setari universale
        org.videolan.vlc.util.DanBoxPresets.applyOnFirstInstall(this)
        // Dan (2026-12-11): PIP-ul vechi ("2") scos din meniu - cine il avea salvat trece pe "PIP" (fostul PIP2, "4")
        org.videolan.tools.Settings.getInstance(this).let { s ->
            if (s.getString(org.videolan.tools.KEY_VIDEO_APP_SWITCH, "0") == "2")
                s.edit().putString(org.videolan.tools.KEY_VIDEO_APP_SWITCH, "4").apply()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        appContextProvider.updateContext()
    }

    /**
     * Called when the overall system is running low on memory
     */
    override fun onLowMemory() {
        super.onLowMemory()
        Log.w(TAG, "System is running low on memory")
        BitmapCache.clear()
        ArtworkProvider.clear()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        Log.w(TAG, "onTrimMemory, level: $level")
        BitmapCache.clear()
        ArtworkProvider.clear()
    }
}
