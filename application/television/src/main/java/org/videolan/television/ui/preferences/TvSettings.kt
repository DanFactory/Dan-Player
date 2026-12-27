package org.videolan.television.ui.preferences

import androidx.leanback.preference.LeanbackSettingsFragment
import androidx.preference.Preference
import androidx.preference.PreferenceDialogFragment
import androidx.preference.PreferenceFragment
import androidx.preference.PreferenceScreen


class TvSettings : LeanbackSettingsFragment() {

    override fun onPreferenceStartInitialScreen() {
        // Dan (2026-11-24): butonul "240PX" din playlist deschide direct "Rezolutie miniaturi";
        // BACK de acolo inchide Setarile si te intoarce in playlist.
        if (activity?.intent?.getBooleanExtra(EXTRA_OPEN_THUMB_WIDTH, false) == true) {
            startPreferenceFragment(PreferencesThumbWidth.newInstance(false))
            return
        }
        startPreferenceFragment(PreferencesFragment())
    }

    companion object {
        const val EXTRA_OPEN_THUMB_WIDTH = "dan_open_thumb_width"
    }

    override fun onPreferenceStartScreen(caller: PreferenceFragment, pref: PreferenceScreen) = false

    override fun onPreferenceStartFragment(caller: PreferenceFragment, pref: Preference): Boolean {
        val f = instantiate(activity, pref.fragment, pref.extras)
        f.setTargetFragment(caller, 0)
        if (f is PreferenceFragment || f is PreferenceDialogFragment) startPreferenceFragment(f)
        else startImmersiveFragment(f)
        return true
    }
}