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

import android.os.Bundle
import androidx.core.os.bundleOf
import androidx.preference.CheckBoxPreference
import androidx.preference.Preference
import org.videolan.television.R
import org.videolan.tools.BitmapCache
import org.videolan.tools.KEY_DAN_HISTORY_THUMB_WIDTH
import org.videolan.tools.KEY_DAN_THUMB_WIDTH
import org.videolan.tools.Settings
import org.videolan.tools.putSingle
import org.videolan.vlc.util.DanHistoryThumbs
import org.videolan.vlc.util.ThumbnailsProvider

/**
 * Dan (2026-11-24): Setari -> Video -> "Rezolutie carduri" (randul History, 500/600/700/800) si
 * "Rezolutie miniaturi" (restul programului, 160/200/240/352). Ecran in banda de setari, pe modelul
 * Aspect Ratio (alegere unica prin bife), in locul ferestrei de dialog generice.
 */
class PreferencesThumbWidth : BasePreferenceFragment() {

    private val isHistory get() = arguments?.getBoolean(ARG_HISTORY, true) ?: true
    private val widths get() = if (isHistory) DanHistoryThumbs.WIDTHS else ThumbnailsProvider.REST_WIDTHS
    private fun current() = if (isHistory) DanHistoryThumbs.width() else ThumbnailsProvider.REST_THUMB_WIDTH

    override fun getXml() = R.xml.preferences_thumb_width

    override fun getTitleId() = if (isHistory) org.videolan.vlc.R.string.dan_history_thumb_width_title else org.videolan.vlc.R.string.dan_thumb_width_title

    override fun onCreatePreferences(bundle: Bundle?, s: String?) {
        super.onCreatePreferences(bundle, s)
        preferenceScreen.title = getString(getTitleId())
        widths.forEachIndexed { i, w ->
            findPreference<CheckBoxPreference>(KEYS[i])?.apply {
                title = "$w px"
                onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, _ ->
                    choose(w)
                    false // starea afisata vine din applyToChecks(), nu din persistarea bifei
                }
            }
        }
        applyToChecks()
    }

    private fun choose(w: Int) {
        if (w == current()) { applyToChecks(); return }
        Settings.getInstance(activity).putSingle(if (isHistory) KEY_DAN_HISTORY_THUMB_WIDTH else KEY_DAN_THUMB_WIDTH, w)
        // Miniaturile din restul programului: memoria comuna se goleste, ca noua latime sa se
        // aplice imediat (si, la o latime mai mica, sa se elibereze RAM-ul). History isi goleste
        // singur memoria proprie la schimbarea latimii.
        if (!isHistory) BitmapCache.clear()
        applyToChecks()
    }

    private fun applyToChecks() {
        val cur = current()
        widths.forEachIndexed { i, w -> findPreference<CheckBoxPreference>(KEYS[i])?.isChecked = w == cur }
    }

    companion object {
        private const val ARG_HISTORY = "dan_thumb_width_history"
        private val KEYS = listOf("dan_thumb_width_0", "dan_thumb_width_1", "dan_thumb_width_2", "dan_thumb_width_3")
        fun newInstance(history: Boolean) = PreferencesThumbWidth().apply { arguments = bundleOf(ARG_HISTORY to history) }
    }
}
