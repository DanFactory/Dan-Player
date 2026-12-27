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
import androidx.preference.Preference
import org.videolan.television.R

/**
 * Dan (2026-12-07): Setari -> "Despre Dan player": versiunea, originea (VLC pentru Android, VideoLAN) si licenta GPL v2
 * (textul complet, pe randuri, se citeste cu sus/jos). Linkul spre codul sursa se adauga cand Dan publica depozitul.
 */
class PreferencesAboutDan : BasePreferenceFragment() {
    override fun getXml() = R.xml.preferences_about_dan
    override fun getTitleId() = org.videolan.resources.R.string.dan_about_title

    override fun onCreatePreferences(bundle: Bundle?, s: String?) {
        super.onCreatePreferences(bundle, s)
        val ctx = preferenceManager.context
        val version = org.videolan.vlc.BuildConfig.VLC_VERSION_NAME   // versiunea VLC de baza (3.7.1), nu a programului (V1)
        fun row(title: String, summary: String?) = preferenceScreen.addPreference(Preference(ctx).apply {
            this.title = title
            this.summary = summary
            isPersistent = false
            isIconSpaceReserved = false
        })
        // Dan (2026-12-20): doar numarul lui Dan; versiunea VLC (3.7.1) e la "Bazat pe"
        row(getString(org.videolan.resources.R.string.dan_about_version), org.videolan.tools.DanBuild.NUMBER)
        row(getString(org.videolan.resources.R.string.dan_about_based), getString(org.videolan.resources.R.string.dan_about_based_desc, version))   // versiunea VLC pe care e construit (3.7.1)
        // Dan (2026-12-25): bibliotecile altora din program, fiecare cu autorul si licenta ei (OK = textul licentei)
        preferenceScreen.addPreference(Preference(ctx).apply {
            setTitle(org.videolan.resources.R.string.libraries)
            isPersistent = false
            isIconSpaceReserved = false
            setOnPreferenceClickListener {
                (parentFragment as? androidx.leanback.preference.LeanbackSettingsFragment)?.startPreferenceFragment(PreferencesLibraries())
                true
            }
        })
        row(getString(org.videolan.resources.R.string.dan_about_license), getString(org.videolan.resources.R.string.dan_about_license_desc))
        // textul complet al licentei, cate un paragraf pe rand
        // Dan (2026-12-22): textele licentelor se pun dupa ce lista are latime (danAddLicenses) - impartite in bucati
        // selectabile de cel mult 5 randuri; titlurile raman randuri separate. Inainte: un paragraf pe rand, iar
        // setarile TV arata descrierea pe cel mult 4 randuri (leanback maxLines="4") -> paragrafele lungi aparau taiate.
    }

    private var danLicensesAdded = false

    override fun onViewCreated(view: android.view.View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val list = listView ?: return
        list.post { danAddLicenses(list) }
    }

    private fun danAddLicenses(list: androidx.recyclerview.widget.RecyclerView) {
        if (danLicensesAdded || !isAdded) return
        val ctx = preferenceManager.context
        val dm = ctx.resources.displayMetrics
        // latimea textului = lista - marginile randului de setari (leanback: 24dp stanga, 56dp dreapta, fara iconita)
        val width = list.width - list.paddingLeft - list.paddingRight - ((24 + 56) * dm.density).toInt()
        if (width <= 0) { list.post { danAddLicenses(list) }; return }
        danLicensesAdded = true
        val paint = danLicensePaint(dm)
        fun add(title: String, summary: String?, paragraphStart: Boolean = true) = preferenceScreen.addPreference(DanLicenseRow(ctx, paragraphStart).apply {
            this.title = title
            this.summary = summary
            isPersistent = false
            isIconSpaceReserved = false
        })
        fun licenseText(res: Int) {
            val text = try { resources.openRawResource(res).bufferedReader().use { it.readText() } } catch (e: Exception) { "" }
            danLicensePieces(text, paint, width).forEach { (piece, start) -> add("", piece, paragraphStart = start) }
        }
        licenseText(R.raw.dan_gpl2)
        // Dan (2026-12-13): GPL v3 - aplicatia se distribuie practic sub v3 (README VLC: bibliotecile Android Apache 2.0)
        add(getString(org.videolan.resources.R.string.dan_about_gpl3), null)
        licenseText(R.raw.dan_gpl3)
        // Dan (2026-12-13): si textul complet LGPL 2.1 - licenta libVLC (obligatoriu la distribuire, ca GPL-ul de mai sus)
        add(getString(org.videolan.resources.R.string.dan_about_lgpl), null)
        licenseText(R.raw.dan_lgpl21)
    }
}
