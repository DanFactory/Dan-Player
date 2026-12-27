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
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.leanback.preference.LeanbackSettingsFragment
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import org.videolan.television.R
import org.videolan.vlc.util.DanBoxPresets

/**
 * Dan (2026-12-06): Setari -> "Dispozitive suportate", din lista box-urilor (res/raw/dan_box_list.json).
 * Dan (2026-12-12): 3 coloane - Nume | PIP View recomandat | Subtitrari in PIP recomandat. Celulele 2 si 3 se pot selecta
 * pe orice rand; OK intra in setarea respectiva DOAR pe randul box-ului pe care ruleaza aplicatia (rand marcat alb
 * transparent). Pe randul lui valorile sunt cele de ACUM: portocaliu = recomandata (ca la instalare), alb = schimbata.
 * Criteriile de recunoastere raman interne.
 */
class PreferencesSupportedDevices : BasePreferenceFragment() {
    override fun getXml() = R.xml.preferences_supported_devices
    override fun getTitleId() = org.videolan.resources.R.string.dan_supported_devices_title

    private val rows = ArrayList<DanRowPref>()

    override fun onCreatePreferences(bundle: Bundle?, s: String?) {
        super.onCreatePreferences(bundle, s)
        val ctx = preferenceManager.context
        // setarea PIP View (aceeasi cheie ca in Setari) - NU e in lista (aparea sus ca rand "PIP View"); legata doar de
        // setari, ca alegerea ei sa se deschida de aici (findPreference de mai jos o da ferestrei de alegere)
        pipPref = DanPipViewPref(ctx).apply {
            key = "dan_pip_view"
            setTitle(org.videolan.resources.R.string.dan_pip_view_title)
            setEntries(org.videolan.resources.R.array.dan_pip_view_titles)
            setEntryValues(org.videolan.resources.R.array.dan_pip_view_values)
            danAttach(this@PreferencesSupportedDevices.preferenceManager)
        }
        preferenceScreen.addPreference(DanRowPref(ctx, null))
        DanBoxPresets.deviceRows(ctx).forEach { r ->
            val p = DanRowPref(ctx, r)
            rows.add(p)
            preferenceScreen.addPreference(p)
        }
    }

    override fun onResume() {
        super.onResume()
        // inapoi din PIP View / Subtitrari: valorile de acum ale box-ului, recitite
        val ctx = context ?: return
        val fresh = DanBoxPresets.deviceRows(ctx)
        rows.forEachIndexed { i, p -> fresh.getOrNull(i)?.let { p.refresh(it) } }
    }

    private var pipPref: DanPipViewPref? = null

    private class DanPipViewPref(ctx: Context) : ListPreference(ctx) {
        fun danAttach(pm: androidx.preference.PreferenceManager) = onAttachedToHierarchy(pm)
    }

    @Suppress("UNCHECKED_CAST")
    override fun <T : Preference?> findPreference(key: CharSequence): T? =
            if (key == "dan_pip_view") pipPref as T? else super.findPreference<T>(key)

    private fun openPipView() {
        if (pipPref == null) return
        val f = androidx.leanback.preference.LeanbackListPreferenceDialogFragment.newInstanceSingle("dan_pip_view")
        @Suppress("DEPRECATION") f.setTargetFragment(this, 0)
        (parentFragment as? LeanbackSettingsFragment)?.startPreferenceFragment(f)
    }

    private fun openSubtitles() {
        (parentFragment as? LeanbackSettingsFragment)?.startPreferenceFragment(PreferencesSubtitles())
    }

    private inner class DanRowPref(ctx: Context, var row: DanBoxPresets.DeviceRow?) : Preference(ctx) {
        init {
            layoutResource = R.layout.dan_table_row
            isPersistent = false
            isSelectable = false   // randul nu ia focus - doar celulele lui
        }

        fun refresh(r: DanBoxPresets.DeviceRow) { row = r; notifyChanged() }

        override fun onBindViewHolder(holder: PreferenceViewHolder) {
            super.onBindViewHolder(holder)
            val c1 = holder.findViewById(R.id.dan_col1) as TextView
            val cPip = holder.findViewById(R.id.dan_col_pip) as TextView
            val cSubs = holder.findViewById(R.id.dan_col_subs) as TextView
            val r = row
            val orange = ContextCompat.getColor(context, org.videolan.resources.R.color.orange500)
            holder.itemView.isFocusable = false
            if (r == null) {
                // antet
                c1.setText(org.videolan.resources.R.string.dan_devices_col_name); cPip.setText(org.videolan.resources.R.string.dan_devices_col_pip); cSubs.setText(org.videolan.resources.R.string.dan_devices_col_subs)
                listOf(c1, cPip, cSubs).forEach { it.setTypeface(null, Typeface.BOLD); it.isFocusable = false; it.setOnClickListener(null) }
                cPip.setTextColor(orange); cSubs.setTextColor(orange)
                holder.itemView.background = null
                return
            }
            listOf(c1, cPip, cSubs).forEach { it.setTypeface(null, Typeface.NORMAL) }
            c1.text = r.name
            // box-ul curent: valorile de ACUM; celelalte: recomandarea listei
            val pipKey = if (r.here) r.curPipKey else r.recPipKey
            val subs = if (r.here) r.curSubs else r.recSubs
            cPip.text = DanBoxPresets.pipName(context, pipKey)
            cSubs.setText(if (subs) org.videolan.resources.R.string.yes else org.videolan.resources.R.string.no)
            cPip.setTextColor(if (pipKey == r.recPipKey) orange else Color.WHITE)
            cSubs.setTextColor(if (subs == r.recSubs) orange else Color.WHITE)
            listOf(cPip, cSubs).forEach { it.isFocusable = true; it.isFocusableInTouchMode = false }
            // randul box-ului curent - marcat alb transparent (ca in player)
            holder.itemView.setBackgroundColor(if (r.here) 0x40FFFFFF else Color.TRANSPARENT)
            if (r.here) {
                cPip.setOnClickListener { openPipView() }
                cSubs.setOnClickListener { openSubtitles() }
            } else {
                cPip.setOnClickListener(null); cPip.isClickable = false
                cSubs.setOnClickListener(null); cSubs.isClickable = false
            }
        }
    }
}
