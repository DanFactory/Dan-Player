/*
 * *************************************************************************
 *  PreferencesAspectRatioAlternativ.kt
 * **************************************************************************
 *  Copyright © 2024 VLC authors and VideoLAN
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
import android.os.Bundle
import androidx.preference.CheckBoxPreference
import androidx.preference.Preference
import org.videolan.television.R
import org.videolan.tools.KEY_AR_MODE
import org.videolan.tools.putSingle
import org.videolan.vlc.PlaybackService

@TargetApi(Build.VERSION_CODES.JELLY_BEAN_MR1)
class PreferencesAspectRatioAlternativ : BasePreferenceFragment(), SharedPreferences.OnSharedPreferenceChangeListener {

    override fun getXml() = R.xml.preferences_aspect_ratio

    override fun getTitleId() = R.string.aspect_ratio_alternativ

    // Cele doua bife ("Universal" / "Rezolutie") sunt acum direct in ecranul "Aspect Ratio",
    // fara pasul intermediar "Mod Aspect Ratio". Sunt o alegere unica si scriu EXACT aceeasi
    // cheie ca vechea ListPreference: KEY_AR_MODE ("ar_mode_selection"), "4" = Universal,
    // "2" = Rezolutie. Comportamentul AR-ului (VLCOptions / PlayerController) e neatins.
    override fun onCreatePreferences(bundle: Bundle?, s: String?) {
        super.onCreatePreferences(bundle, s)
        val universal = findPreference<CheckBoxPreference>("ar_mode_universal")
        val total = findPreference<CheckBoxPreference>("ar_mode_total")
        applyToChecks()
        val listener = Preference.OnPreferenceChangeListener { pref, newValue ->
            val checked = newValue as Boolean
            val target = when {
                pref.key == "ar_mode_universal" -> if (checked) "4" else "2"
                else -> if (checked) "2" else "4"
            }
            preferenceScreen.sharedPreferences?.putSingle(KEY_AR_MODE, target)
            applyToChecks()
            PlaybackService.instance?.playlistManager?.player?.updateVideoAspectRatio()
            false // starea afisata vine din applyToChecks(), nu din persistarea bifei
        }
        universal?.onPreferenceChangeListener = listener
        total?.onPreferenceChangeListener = listener
    }

    private fun applyToChecks() {
        val mode = preferenceScreen.sharedPreferences?.getString(KEY_AR_MODE, "4") ?: "4"
        findPreference<CheckBoxPreference>("ar_mode_universal")?.isChecked = mode == "4"
        findPreference<CheckBoxPreference>("ar_mode_total")?.isChecked = mode == "2"
    }

    override fun onStart() {
        super.onStart()
        preferenceScreen.sharedPreferences!!.registerOnSharedPreferenceChangeListener(this)
    }

    override fun onStop() {
        super.onStop()
        preferenceScreen.sharedPreferences!!.unregisterOnSharedPreferenceChangeListener(this)
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        // AR-ul se actualizeaza in timp real daca filmul ruleaza (identic cu inainte).
        if (key == KEY_AR_MODE)
            PlaybackService.instance?.playlistManager?.player?.updateVideoAspectRatio()
    }
}
