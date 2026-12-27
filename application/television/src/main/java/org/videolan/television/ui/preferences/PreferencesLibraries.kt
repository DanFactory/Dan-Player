/*
 * Dan player
 * Copyright (C) 2026 Daniel Iorga
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 */
package org.videolan.television.ui.preferences

import android.os.Bundle
import androidx.leanback.preference.LeanbackSettingsFragment
import androidx.preference.Preference
import org.json.JSONObject
import org.videolan.television.R

/** Dan (2026-12-25): "Despre Dan player" -> "Biblioteci": programele altora incluse in player (res/raw/libraries.json) -
 *  nume, autor, licenta. OK pe un rand = textul licentei. */
class PreferencesLibraries : BasePreferenceFragment() {
    override fun getXml() = R.xml.preferences_about_dan
    override fun getTitleId() = org.videolan.resources.R.string.libraries

    override fun onCreatePreferences(bundle: Bundle?, s: String?) {
        super.onCreatePreferences(bundle, s)
        preferenceScreen.setTitle(org.videolan.resources.R.string.libraries)
        val ctx = preferenceManager.context
        val json = danLibraries(ctx)
        val names = json.getJSONArray("licenses").let { a -> (0 until a.length()).associate { a.getJSONObject(it).run { getString("id") to getString("name") } } }
        val libs = json.getJSONArray("libraries")
        for (i in 0 until libs.length()) {
            val lib = libs.getJSONObject(i)
            preferenceScreen.addPreference(Preference(ctx).apply {
                title = lib.getString("title")
                summary = names[lib.getString("license")] + "\n" + lib.getString("copyright")
                isPersistent = false
                isIconSpaceReserved = false
                setOnPreferenceClickListener {
                    (parentFragment as? LeanbackSettingsFragment)?.startPreferenceFragment(PreferencesLibraryLicense().apply {
                        arguments = Bundle().apply { putInt(PreferencesLibraryLicense.INDEX, i) }
                    })
                    true
                }
            })
        }
    }
}

/** Autorii (toti) si textul licentei unei biblioteci. */
class PreferencesLibraryLicense : BasePreferenceFragment() {
    override fun getXml() = R.xml.preferences_about_dan
    override fun getTitleId() = org.videolan.resources.R.string.libraries

    override fun onCreatePreferences(bundle: Bundle?, s: String?) {
        super.onCreatePreferences(bundle, s)
        val ctx = preferenceManager.context
        val json = danLibraries(ctx)
        val lib = json.getJSONArray("libraries").getJSONObject(arguments?.getInt(INDEX) ?: 0)
        preferenceScreen.title = lib.getString("title")
        val licenses = json.getJSONArray("licenses")
        val license = (0 until licenses.length()).map { licenses.getJSONObject(it) }.first { it.getString("id") == lib.getString("license") }
        fun add(title: String, summary: String?, start: Boolean = true) = preferenceScreen.addPreference(DanLicenseRow(ctx, start).apply {
            this.title = title
            this.summary = summary
            isPersistent = false
            isIconSpaceReserved = false
        })
        add(license.getString("name"), lib.getString("copyright"))
        // latimea benzii de setari din leanback, minus marginile randului (24dp stanga, 56dp dreapta)
        val res = ctx.resources
        val width = res.getDimensionPixelSize(androidx.leanback.preference.R.dimen.lb_settings_pane_width) - (80 * res.displayMetrics.density).toInt()
        danLicensePieces(license.getString("description"), danLicensePaint(res.displayMetrics), width).forEach { (piece, start) -> add("", piece, start) }
    }

    companion object { const val INDEX = "dan_library_index" }
}

private fun danLibraries(ctx: android.content.Context) =
        JSONObject(ctx.resources.openRawResource(org.videolan.vlc.R.raw.libraries).bufferedReader().use { it.readText() })
