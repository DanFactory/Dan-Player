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

import android.content.Context
import android.os.Bundle
import android.widget.RadioButton
import androidx.preference.CheckBoxPreference
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import org.videolan.television.R
import org.videolan.tools.DAN_PIP_CONTROL_MUTE
import org.videolan.tools.DAN_PIP_CONTROL_HOME
import org.videolan.tools.DAN_PIP_CONTROL_VOLUME_1
import org.videolan.tools.DAN_PIP_CONTROL_VOLUME_2
import org.videolan.tools.DAN_PIP_CONTROL_VOLUME_OPPOSITE
import org.videolan.tools.KEY_DAN_PIP_BACKGROUND_BAR
import org.videolan.tools.KEY_DAN_PIP_CONTROL
import org.videolan.tools.KEY_DAN_PIP_EXIT_BACKGROUND
import org.videolan.tools.KEY_DAN_PIP_OUTSIDE
import org.videolan.tools.POPUP_FORCE_LEGACY
import org.videolan.tools.Settings

/**
 * Dan (2026-12-28): Mod fundal/PIP -> "Control PIP extern" - tasta care deschide si inchide meniul PIP in afara playerului,
 * fara accesibilitate (PopupManager.danStartHomeListening). Numele tastelor nu se traduc.
 */
class PreferencesPipControl : BasePreferenceFragment() {
    override fun getXml() = R.xml.preferences_pip_control
    override fun getTitleId() = org.videolan.resources.R.string.dan_pip_control_title

    private val radios = ArrayList<RadioPref>()

    override fun onCreatePreferences(bundle: Bundle?, s: String?) {
        super.onCreatePreferences(bundle, s)
        for (v in arrayOf(org.videolan.tools.DAN_PIP_CONTROL_CARD, DAN_PIP_CONTROL_VOLUME_2, DAN_PIP_CONTROL_VOLUME_OPPOSITE, DAN_PIP_CONTROL_VOLUME_1, DAN_PIP_CONTROL_MUTE, DAN_PIP_CONTROL_HOME))
            RadioPref(preferenceManager.context, v).let { radios.add(it); preferenceScreen.addPreference(it) }
        // Dan (2026-12-31): ca in fereastra de la prima deschidere - gri, nu se poate alege (nu intra in "radios", ramane mereu gri)
        preferenceScreen.addPreference(Preference(preferenceManager.context).apply {
            layoutResource = androidx.leanback.preference.R.layout.leanback_list_preference_item_single
            setTitle(org.videolan.resources.R.string.dan_pip_ask_store)
            isSingleLineTitle = false
            isPersistent = false
            isEnabled = false
        })
        // Dan (2026-12-29): bifa "PIP in afara playerului" - fara fereastra proprie nu are efect (gri, ca inainte); scoasa = tastele gri
        findPreference<CheckBoxPreference>(KEY_DAN_PIP_OUTSIDE)?.let { box ->
            box.isEnabled = Settings.getInstance(box.context).getBoolean(POPUP_FORCE_LEGACY, true)
            val exit = findPreference<CheckBoxPreference>(KEY_DAN_PIP_EXIT_BACKGROUND)   // Dan (2026-12-31)
            val bar = findPreference<CheckBoxPreference>(KEY_DAN_PIP_BACKGROUND_BAR)   // Dan (2026-12-31)
            bar?.apply {   // implicitul depinde de box; aratat fara sa fie scris, ca sa ramana "neatins" pana il schimba utilizatorul
                isPersistent = false
                isChecked = org.videolan.vlc.gui.video.DanBackgroundBar.enabled(context)
                isPersistent = true
            }
            fun update(on: Boolean) {
                radios.forEach { it.isEnabled = on || !box.isEnabled }
                exit?.isEnabled = on && box.isEnabled
                bar?.isEnabled = on && box.isEnabled
            }
            update(box.isChecked)
            box.setOnPreferenceChangeListener { _, v -> update(v as Boolean); true }
        }
    }

    private inner class RadioPref(ctx: Context, val value: String) : Preference(ctx) {
        init {
            layoutResource = androidx.leanback.preference.R.layout.leanback_list_preference_item_single
            title = label(ctx, value)
            isPersistent = false
        }

        override fun onBindViewHolder(holder: PreferenceViewHolder) {
            super.onBindViewHolder(holder)
            (holder.findViewById(androidx.leanback.preference.R.id.button) as? RadioButton)?.isChecked = current(context) == value
        }

        override fun onClick() {
            Settings.getInstance(context).edit().putString(KEY_DAN_PIP_CONTROL, value).apply()
            radios.forEach { it.notifyChanged() }
        }
    }

    companion object {
        fun current(ctx: Context): String = org.videolan.vlc.gui.video.DanBackgroundBar.pipControl(ctx)
        /** Randul din "Mod fundal/PIP": "PIP extern dezactivat" cu bifa scoasa, altfel tasta aleasa. */
        fun summary(ctx: Context): String = Settings.getInstance(ctx).let {
            if (it.getBoolean(POPUP_FORCE_LEGACY, true) && !it.getBoolean(KEY_DAN_PIP_OUTSIDE, true)) ctx.getString(org.videolan.resources.R.string.dan_pip_ask_off)
            else label(ctx, current(ctx))
        }
        fun label(ctx: Context, value: String): String = when (value) {
            org.videolan.tools.DAN_PIP_CONTROL_CARD -> ctx.getString(org.videolan.resources.R.string.dan_pip_system_card)   // Dan (2026-12-31)
            DAN_PIP_CONTROL_VOLUME_2 -> "VOLUME x2"
            DAN_PIP_CONTROL_VOLUME_OPPOSITE -> org.videolan.tools.DAN_PIP_LABEL_VOLUME_OPPOSITE   // Dan (2026-12-31)
            DAN_PIP_CONTROL_VOLUME_1 -> "VOLUME x1"
            DAN_PIP_CONTROL_MUTE -> "MUTE"
            else -> "HOME"   // Dan (2026-12-29): aceleasi nume ca in fereastra de la prima deschidere
        }
    }
}
