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
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceViewHolder
import androidx.preference.SwitchPreference
import org.videolan.television.R
import org.videolan.tools.Settings

/**
 * Dan (2026-12-12): meniul PIP View - modurile (Oprit / Open GL PIP / SDR PIP; 13.12: PIP SDR 3 sters) ca butoane radio, aceeasi
 * infatisare ca lista de pana acum, iar sub ele comutatorul "Fara tranzitie (PIP SDR)". Aceeasi setare "dan_pip_view".
 */
class PreferencesPipView : BasePreferenceFragment() {
    override fun getXml() = R.xml.preferences_pip_view
    override fun getTitleId() = org.videolan.resources.R.string.dan_pip_view_title

    private val radios = ArrayList<DanRadioPref>()

    override fun onCreatePreferences(bundle: Bundle?, s: String?) {
        super.onCreatePreferences(bundle, s)
        val ctx = preferenceManager.context
        val titles = ctx.resources.getStringArray(org.videolan.resources.R.array.dan_pip_view_titles)
        val values = ctx.resources.getStringArray(org.videolan.resources.R.array.dan_pip_view_values)
        values.forEachIndexed { i, v ->
            val p = DanRadioPref(ctx, v, titles.getOrNull(i) ?: v)
            radios.add(p)
            preferenceScreen.addPreference(p)
        }
        val cat = PreferenceCategory(ctx).apply { isIconSpaceReserved = false }
        preferenceScreen.addPreference(cat)
        cat.addPreference(SwitchPreference(ctx).apply {
            key = "dan_pip_no_transition"
            title = context.getString(org.videolan.resources.R.string.dan_pip_no_transition_title)   // Dan (2026-12-13): text tradus
            setDefaultValue(true)   // Dan (2026-12-26): implicit pornita
            isIconSpaceReserved = false
        })
    }

    private inner class DanRadioPref(ctx: Context, val value: String, label: String) : Preference(ctx) {
        init {
            layoutResource = androidx.leanback.preference.R.layout.leanback_list_preference_item_single
            title = label
            isPersistent = false
        }

        override fun onBindViewHolder(holder: PreferenceViewHolder) {
            super.onBindViewHolder(holder)
            (holder.findViewById(androidx.leanback.preference.R.id.button) as? RadioButton)?.isChecked =
                    org.videolan.vlc.gui.video.PopupManager.pipView(context) == value
        }

        override fun onClick() {
            Settings.getInstance(context).edit().putString("dan_pip_view", value).apply()
            radios.forEach { it.notifyChanged() }
        }
    }
}
