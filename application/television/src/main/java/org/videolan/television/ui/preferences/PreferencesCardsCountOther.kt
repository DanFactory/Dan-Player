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

import org.videolan.television.R

/**
 * Dan (2026-12-13): Setari avansate -> Carduri si miniaturi -> Numar carduri -> "Altul": slider in banda de setari
 * (din unu in unu, 1..100), aceeasi setare history_max_items. Inlocuieste fereastra separata cu numar.
 */
class PreferencesCardsCountOther : BasePreferenceFragment() {
    override fun getXml() = R.xml.preferences_cards_count_other
    override fun getTitleId() = org.videolan.resources.R.string.other

    override fun onCreatePreferences(bundle: android.os.Bundle?, s: String?) {
        super.onCreatePreferences(bundle, s)
        preferenceScreen.title = getString(getTitleId())
    }
}
