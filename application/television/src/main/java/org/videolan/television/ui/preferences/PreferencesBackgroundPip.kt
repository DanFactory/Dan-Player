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

import androidx.leanback.preference.LeanbackSettingsFragment
import androidx.preference.ListPreference
import androidx.preference.Preference
import org.videolan.television.R
import org.videolan.tools.KEY_VIDEO_APP_SWITCH
import org.videolan.tools.POPUP_FORCE_LEGACY
import org.videolan.tools.Settings
import org.videolan.resources.AndroidDevices

/**
 * Dan (2026-12-13): meniul "Mod fundal/PIP" - mutat din Setari avansate impreuna cu "Utilizati fereastra pop-up
 * personalizata" (de sine statatoare) si "PIP View" (cu optiunile lui). Aceleasi chei si aceeasi logica ca inainte
 * in PreferencesFragment (filtrarea modurilor PIP, rezumatul PIP View) - doar locul s-a schimbat.
 */
class PreferencesBackgroundPip : BasePreferenceFragment() {

    override fun getXml() = R.xml.preferences_background_pip

    override fun getTitleId() = org.videolan.vlc.R.string.video_app_switch_title

    override fun onStart() {
        super.onStart()
        updateVideoAppSwitchOptions()
        findPreference<Preference>(org.videolan.tools.KEY_DAN_PIP_CENTER_MSG)?.isVisible = AndroidDevices.isTv
        findPreference<Preference>("dan_pip_control_menu")?.let { p ->   // Dan (2026-12-28)
            p.isVisible = AndroidDevices.isTv
            p.summary = PreferencesPipControl.summary(p.context)
        }
        // sub "PIP View" - modul ales (ca in lista principala de pana acum)
        findPreference<Preference>("dan_pip_view_menu")?.let { p ->
            val ctx = p.context
            val i = ctx.resources.getStringArray(org.videolan.resources.R.array.dan_pip_view_values)
                    .indexOf(org.videolan.vlc.gui.video.PopupManager.pipView(ctx))
            p.summary = ctx.resources.getStringArray(org.videolan.resources.R.array.dan_pip_view_titles).getOrNull(i)
        }
    }

    /** Copie identica a regulii din PreferencesFragment: PIP/PIP2/Auto raman selectabile fara PIP nativ daca fereastra
     *  personalizata e activa; altfel se scot din lista si modul revine la Stop. */
    private fun updateVideoAppSwitchOptions() {
        val pref = findPreference<ListPreference>(KEY_VIDEO_APP_SWITCH) ?: return
        pref.setOnPreferenceChangeListener { p, value ->   // Dan (2026-12-31): "Fundal" -> si PIP extern trece pe Fundal (ca la butonul PIP)
            if (value == "1") Settings.getInstance(p.context).edit().putBoolean(org.videolan.tools.KEY_DAN_PIP_EXIT_BACKGROUND, true).apply()
            true
        }
        val forceLegacy = Settings.getInstance(preferenceManager.context).getBoolean(POPUP_FORCE_LEGACY, true)
        if (AndroidDevices.hasPiP || forceLegacy) return
        val pipValues = setOf("2", "4", "5", "6")
        val allowedIndices = pref.entryValues.indices.filter { pref.entryValues[it] !in pipValues }
        pref.entries = allowedIndices.map { pref.entries[it] }.toTypedArray()
        pref.entryValues = allowedIndices.map { pref.entryValues[it] }.toTypedArray()
        if (pref.value in pipValues) pref.value = "0"
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        if (preference.key == "dan_pip_view_menu") {
            (parentFragment as LeanbackSettingsFragment).startPreferenceFragment(PreferencesPipView())
            return true
        }
        if (preference.key == "dan_pip_control_menu") {
            (parentFragment as LeanbackSettingsFragment).startPreferenceFragment(PreferencesPipControl())
            return true
        }
        return super.onPreferenceTreeClick(preference)
    }
}
