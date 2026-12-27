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
import android.view.View
import androidx.leanback.preference.LeanbackSettingsFragment
import androidx.preference.Preference
import org.videolan.television.R
import org.videolan.tools.KEY_DAN_HISTORY_THUMB_WIDTH
import org.videolan.tools.KEY_DAN_THUMB_WIDTH
import org.videolan.vlc.util.DanHistoryThumbs
import org.videolan.vlc.util.ThumbnailsProvider

/**
 * Dan (2026-11-24): Setari -> "Carduri si miniaturi" (dupa Suprafata). Contine setarile mutate din
 * Setari -> Video: Rezolutie carduri, Rezolutie miniaturi, Miniaturi la deschidere, Refa miniaturile.
 * Logica e cea de dinainte din PreferencesVideo, neschimbata.
 */
class PreferencesCardsThumbs : BasePreferenceFragment() {

    override fun getXml() = R.xml.preferences_cards_thumbs

    override fun getTitleId() = org.videolan.vlc.R.string.dan_cards_thumbs_title

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        updateThumbSummaries()
    }

    override fun onResume() {
        super.onResume()
        updateThumbSummaries()
    }

    private fun updateThumbSummaries() {
        findPreference<Preference>(KEY_DAN_HISTORY_THUMB_WIDTH)?.summary = "${DanHistoryThumbs.width()} px"
        findPreference<Preference>(KEY_DAN_THUMB_WIDTH)?.summary = "${ThumbnailsProvider.REST_THUMB_WIDTH} px"
        // Dan (2026-12-13): "Numar carduri" - valoarea curenta (aceeasi setare ca butonul Carduri)
        findPreference<Preference>("dan_cards_count")?.summary = org.videolan.tools.Settings.getInstance(activity)
                .getInt(org.videolan.tools.KEY_HISTORY_MAX_ITEMS, org.videolan.television.ui.PlusMenuController.HISTORY_MAX_ITEMS_DEFAULT).toString()
    }

    // "Rezolutie carduri" / "Rezolutie miniaturi" / "Refa miniaturile" - se deschid in banda de
    // setari, ca la Aspect Ratio, nu intr-o fereastra de dialog.
    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        if (preference.key == "dan_cards_count") {   // Dan (2026-12-13)
            (parentFragment as? LeanbackSettingsFragment)?.startPreferenceFragment(PreferencesCardsCount())
            return true
        }
        if (preference.key == "dan_thumbs_reset") {
            (parentFragment as? LeanbackSettingsFragment)?.startPreferenceFragment(PreferencesThumbReset())
            return true
        }
        val history = when (preference.key) {
            KEY_DAN_HISTORY_THUMB_WIDTH -> true
            KEY_DAN_THUMB_WIDTH -> false
            else -> return super.onPreferenceTreeClick(preference)
        }
        (parentFragment as? LeanbackSettingsFragment)?.startPreferenceFragment(PreferencesThumbWidth.newInstance(history))
        return true
    }
}
