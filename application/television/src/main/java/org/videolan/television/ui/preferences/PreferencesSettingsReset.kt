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

package org.videolan.television.ui.preferences

import androidx.preference.Preference
import kotlinx.coroutines.launch
import org.videolan.resources.VLCInstance
import org.videolan.television.R
import org.videolan.tools.AppScope
import org.videolan.vlc.gui.helpers.restartMediaPlayer

/**
 * Dan (2026-12-20): Setari -> "Resetare setari" - confirmarea, in banda de setari (fara fereastra), ca la "Refa miniaturile".
 * La apasare: DanSettingsReset (doar setarile; History, playlisturi, wallpaper neatinse), apoi motorul VLC repornit.
 */
class PreferencesSettingsReset : BasePreferenceFragment() {

    override fun getXml() = R.xml.preferences_settings_reset

    override fun getTitleId() = org.videolan.vlc.R.string.dan_reset_settings

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        if (preference.key != KEY_CONFIRM) return super.onPreferenceTreeClick(preference)
        DanSettingsReset.reset(preferenceManager.context.applicationContext)
        // setarile motorului (instanta VLC) se aplica pe loc, ca la celelalte setari de acest fel
        AppScope.launch { VLCInstance.restart(); restartMediaPlayer() }
        preference.summary = getString(org.videolan.vlc.R.string.dan_reset_settings_done)
        return true
    }

    companion object {
        private const val KEY_CONFIRM = "dan_reset_settings_confirm"
    }
}
