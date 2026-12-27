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
import androidx.preference.CheckBoxPreference
import androidx.preference.Preference
import org.videolan.television.R
import org.videolan.television.ui.PlusMenuController
import org.videolan.tools.KEY_HISTORY_MAX_ITEMS
import org.videolan.tools.Settings
import org.videolan.tools.putSingle

/**
 * Dan (2026-12-13): Setari avansate -> Carduri si miniaturi -> "Numar carduri". Aceleasi doua optiuni ca butonul
 * Carduri (ascuns acum): 50 / "Altul" (slider in banda, 1..100), aceeasi setare history_max_items.
 * Ecran in banda de setari, pe modelul PreferencesThumbWidth.
 */
class PreferencesCardsCount : BasePreferenceFragment() {

    override fun getXml() = R.xml.preferences_cards_count

    override fun getTitleId() = org.videolan.resources.R.string.dan_cards_count_title

    private fun current() = Settings.getInstance(activity).getInt(KEY_HISTORY_MAX_ITEMS, PlusMenuController.HISTORY_MAX_ITEMS_DEFAULT)

    override fun onCreatePreferences(bundle: Bundle?, s: String?) {
        super.onCreatePreferences(bundle, s)
        preferenceScreen.title = getString(getTitleId())
        findPreference<CheckBoxPreference>(KEY_DEFAULT)?.apply {
            title = PlusMenuController.HISTORY_MAX_ITEMS_DEFAULT.toString()
            onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, _ ->
                Settings.getInstance(activity).putSingle(KEY_HISTORY_MAX_ITEMS, PlusMenuController.HISTORY_MAX_ITEMS_DEFAULT)
                applyToChecks()
                false // starea afisata vine din applyToChecks(), nu din persistarea bifei
            }
        }
        findPreference<CheckBoxPreference>(KEY_OTHER)?.onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, _ ->
            showCustomInput()
            applyToChecks()
            false
        }
        applyToChecks()
    }

    /** Dan (2026-12-13): "Altul" - slider in banda de setari (PreferencesCardsCountOther), nu fereastra separata. */
    private fun showCustomInput() {
        (parentFragment as? androidx.leanback.preference.LeanbackSettingsFragment)?.startPreferenceFragment(PreferencesCardsCountOther())
    }

    override fun onResume() {
        super.onResume()
        applyToChecks()   // inapoi din slider: bifa pe valoarea noua
    }

    private fun applyToChecks() {
        val isDefault = current() == PlusMenuController.HISTORY_MAX_ITEMS_DEFAULT
        findPreference<CheckBoxPreference>(KEY_DEFAULT)?.isChecked = isDefault
        findPreference<CheckBoxPreference>(KEY_OTHER)?.isChecked = !isDefault
    }

    companion object {
        private const val KEY_DEFAULT = "dan_cards_count_default"
        private const val KEY_OTHER = "dan_cards_count_other"
    }
}
