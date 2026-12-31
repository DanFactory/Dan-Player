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
import org.videolan.television.R
import org.videolan.tools.Settings

/**
 * Dan (2026-12-20): Setari -> "Resetare setari" - confirmarea, in banda de setari (fara fereastra), ca la "Refa miniaturile".
 * La apasare: DanSettingsReset (doar setarile; History, playlisturi, wallpaper neatinse), apoi programul se inchide si reporneste.
 */
class PreferencesSettingsReset : BasePreferenceFragment() {

    override fun getXml() = R.xml.preferences_settings_reset

    override fun getTitleId() = org.videolan.vlc.R.string.dan_reset_settings

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        if (preference.key != KEY_CONFIRM) return super.onPreferenceTreeClick(preference)
        val ctx = preferenceManager.context.applicationContext
        DanSettingsReset.reset(ctx)
        // Dan (2026-12-29): la final programul se inchide si reporneste, ca la butonul din Avansate ("quit_app"): filmul din PIP nu mai
        // ramane pe motorul vechi. commit() gol = asteapta scrierea pe disc a tot ce a pus Reset-ul, altfel oprirea l-ar pierde.
        Settings.getInstance(ctx).edit().commit()
        android.os.Process.killProcess(android.os.Process.myPid())
        return true
    }

    companion object {
        private const val KEY_CONFIRM = "dan_reset_settings_confirm"
    }
}
