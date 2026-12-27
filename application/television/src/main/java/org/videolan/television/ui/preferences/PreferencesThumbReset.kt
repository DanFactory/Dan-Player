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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.television.R
import org.videolan.tools.AppScope
import org.videolan.vlc.util.ThumbnailsProvider

/**
 * Dan (2026-11-24): Setari -> Video -> "Refa miniaturile" - confirmarea, in banda de setari.
 * Sterge TOATE miniaturile (playlisturi, file manager, History, poze din retea); se refac singure,
 * la rezolutiile curente, pe masura ce apar pe ecran. Vezi ThumbnailsProvider.danResetAllThumbnails.
 */
class PreferencesThumbReset : BasePreferenceFragment() {

    override fun getXml() = R.xml.preferences_thumb_reset

    override fun getTitleId() = org.videolan.vlc.R.string.dan_thumbs_reset_title

    @Volatile private var running = false

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        if (preference.key != KEY_CONFIRM) return super.onPreferenceTreeClick(preference)
        if (running) return true
        running = true
        preference.summary = getString(org.videolan.vlc.R.string.dan_thumbs_reset_running)
        AppScope.launch {
            val removed = withContext(Dispatchers.IO) { ThumbnailsProvider.danResetAllThumbnails() }
            withContext(Dispatchers.Main) {
                running = false
                if (isAdded) findPreference<Preference>(KEY_CONFIRM)?.summary =
                        getString(org.videolan.vlc.R.string.dan_thumbs_reset_done, removed)
            }
        }
        return true
    }

    companion object {
        private const val KEY_CONFIRM = "dan_thumbs_reset_confirm"
    }
}
