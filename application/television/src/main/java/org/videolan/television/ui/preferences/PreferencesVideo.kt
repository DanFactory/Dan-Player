/*
 * *************************************************************************
 *  PreferencesVideo.java
 * **************************************************************************
 *  Copyright © 2016 VLC authors and VideoLAN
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

package org.videolan.television.ui.preferences

import android.annotation.TargetApi
import android.content.SharedPreferences
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import org.videolan.resources.VLCInstance
import org.videolan.tools.KEY_HARDWARE_ACCELERATION
import org.videolan.tools.KEY_PREFERRED_RESOLUTION
import org.videolan.vlc.R
import org.videolan.vlc.gui.helpers.restartMediaPlayer

@TargetApi(Build.VERSION_CODES.JELLY_BEAN_MR1)
class PreferencesVideo : BasePreferenceFragment(), SharedPreferences.OnSharedPreferenceChangeListener, CoroutineScope by MainScope() {

    override fun getXml() = R.xml.preferences_video

    override fun getTitleId() = R.string.video_prefs_category

    override fun onCreatePreferences(bundle: android.os.Bundle?, s: String?) {
        super.onCreatePreferences(bundle, s)
        // Dan (2026-11-27): "HDR psihovizual" vizibila pe orice aparat (bifata implicit doar pe box - DanHdrUi.install)
        findPreference<androidx.preference.Preference>(org.videolan.tools.KEY_DAN_HDR_PSIHOVIZUAL)?.isVisible = true
        // Dan (2026-12-13): "Suprafata (Surface)" mutata aici - stratul video propriu cere Android 10+ (regula din PreferencesFragment)
        findPreference<androidx.preference.CheckBoxPreference>(org.videolan.tools.DAN_SURFACE_LAYER)?.isEnabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        // Dan (2026-12-12): "GLES 3" se poate bifa DOAR daca sistemul are GLES 3.0+ (3.1 / 3.2 incluse); altfel gri, ramane GLES 2
        if (!org.videolan.resources.VLCOptions.danHasGles3(preferenceManager.context))
            findPreference<androidx.preference.CheckBoxPreference>("dan_gles3")?.apply { isChecked = false; isEnabled = false }
    }

    override fun onStart() {
        super.onStart()
        preferenceScreen.sharedPreferences!!.registerOnSharedPreferenceChangeListener(this)
    }

    override fun onStop() {
        super.onStop()
        preferenceScreen.sharedPreferences!!.unregisterOnSharedPreferenceChangeListener(this)
    }

    // Dan (2026-12-13): "Aspect Ratio" mutat aici din lista principala - deschide acelasi meniu ca inainte.
    override fun onPreferenceTreeClick(preference: androidx.preference.Preference): Boolean {
        if (preference.key == "ar_alternate_category") {
            (parentFragment as androidx.leanback.preference.LeanbackSettingsFragment).startPreferenceFragment(PreferencesAspectRatioAlternativ())
            return true
        }
        if (preference.key == "dan_gles_quality_menu") {   // Dan (2026-12-26): "Calitate GLES"
            (parentFragment as androidx.leanback.preference.LeanbackSettingsFragment).startPreferenceFragment(PreferencesGlesQuality())
            return true
        }
        return super.onPreferenceTreeClick(preference)
    }

    // Dan (2026-11-24): Rezolutie carduri / miniaturi, Miniaturi la deschidere si Refa miniaturile
    // s-au mutat in Setari -> "Carduri si miniaturi" (PreferencesCardsThumbs).

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        if (sharedPreferences == null || key == null) return
        when (key) {
            // Dan (2026-11-30): "HDR psihovizual" si "HDR psihovizual dinamic" se exclud
            org.videolan.tools.KEY_DAN_HDR_PSIHOVIZUAL, org.videolan.tools.KEY_DAN_HDR_PSIHOVIZUAL_DYN -> {
                val other = if (key == org.videolan.tools.KEY_DAN_HDR_PSIHOVIZUAL)
                    org.videolan.tools.KEY_DAN_HDR_PSIHOVIZUAL_DYN else org.videolan.tools.KEY_DAN_HDR_PSIHOVIZUAL
                if (sharedPreferences.getBoolean(key, false))
                    findPreference<androidx.preference.CheckBoxPreference>(other)?.takeIf { it.isChecked }?.isChecked = false
                org.videolan.vlc.util.DanHdrUi.recompute()
            }
            KEY_PREFERRED_RESOLUTION, org.videolan.tools.KEY_DAN_GPU_COMPOSITOR, org.videolan.tools.KEY_OPENGL, "dan_gles3" -> {   // Dan (2026-12-05): gles mutat aici + GLES 3
                launch {
                    VLCInstance.restart()
                    restartMediaPlayer()
                }
            }
        }
    }
}
