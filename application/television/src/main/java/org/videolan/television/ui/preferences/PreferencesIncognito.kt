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

import android.annotation.TargetApi
import android.os.Build
import android.os.Bundle
import androidx.preference.CheckBoxPreference
import androidx.preference.Preference
import org.videolan.television.R
import org.videolan.tools.KEY_INCOGNITO
import org.videolan.tools.KEY_INCOGNITO_DNO
import org.videolan.tools.Settings
import org.videolan.tools.putSingle

/**
 * Sub-ecran cu 3 moduri de confidentialitate EXCLUSIVE - oglinda butonului Incognito din PLUS.
 * Scrie DOAR incognito_mode + incognito_dno. NU citeste si NU scrie NICIODATA
 * direct_network_open (activarea functiei DNO = doar din Setari -> Retea).
 *  Stop      : nici incognito, nici DNO
 *  Incognito : incognito global (tot fara istoric)
 *  DNO       : doar filmele deschise extern prin DNO nu ajung in istoric
 */
@TargetApi(Build.VERSION_CODES.JELLY_BEAN_MR1)
class PreferencesIncognito : BasePreferenceFragment() {

    override fun getXml() = R.xml.preferences_incognito

    override fun getTitleId() = R.string.incognito_mode

    override fun onCreatePreferences(bundle: Bundle?, s: String?) {
        super.onCreatePreferences(bundle, s)
        refreshChecks()
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        when (preference.key) {
            KEY_CHOICE_STOP -> apply(incognito = false, dno = false)
            KEY_CHOICE_INCOGNITO -> apply(incognito = true, dno = false)
            KEY_CHOICE_DNO -> apply(incognito = false, dno = true)
            else -> return super.onPreferenceTreeClick(preference)
        }
        return true
    }

    private fun apply(incognito: Boolean, dno: Boolean) {
        val settings = Settings.getInstance(activity)
        settings.putSingle(KEY_INCOGNITO, incognito)
        settings.putSingle(KEY_INCOGNITO_DNO, dno)
        Settings.incognitoMode = incognito
        refreshChecks()
    }

    private fun refreshChecks() {
        val settings = Settings.getInstance(activity)
        val incognito = settings.getBoolean(KEY_INCOGNITO, false)
        val dno = settings.getBoolean(KEY_INCOGNITO_DNO, false)
        findPreference<CheckBoxPreference>(KEY_CHOICE_STOP)?.isChecked = !incognito && !dno
        findPreference<CheckBoxPreference>(KEY_CHOICE_INCOGNITO)?.isChecked = incognito
        findPreference<CheckBoxPreference>(KEY_CHOICE_DNO)?.isChecked = dno
    }

    companion object {
        private const val KEY_CHOICE_STOP = "incognito_choice_stop"
        private const val KEY_CHOICE_INCOGNITO = "incognito_choice_incognito"
        private const val KEY_CHOICE_DNO = "incognito_choice_dno"
    }
}
