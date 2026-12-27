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
import org.videolan.resources.VLCOptions
import org.videolan.television.R
import org.videolan.tools.Settings
import org.videolan.vlc.PlaybackService

/**
 * Dan (2026-11-24): Setari -> Audio -> "Iesire audio" - Automat / Stereo / Passthrough, se exclud.
 * Ecran in banda de setari (ca Rezolutie miniaturi). Alegerea se aplica imediat si pe filmul curent.
 */
class PreferencesAudioOutput : BasePreferenceFragment() {

    override fun getXml() = R.xml.preferences_audio_output

    override fun getTitleId() = org.videolan.vlc.R.string.dan_audio_output_title

    override fun onCreatePreferences(bundle: Bundle?, s: String?) {
        super.onCreatePreferences(bundle, s)
        preferenceScreen.title = getString(getTitleId())
        MODES.forEach { (key, mode) ->
            findPreference<CheckBoxPreference>(key)?.onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, _ ->
                choose(mode)
                false // starea afisata vine din applyToChecks()
            }
        }
        applyToChecks()
    }

    private fun choose(mode: String) {
        val settings = Settings.getInstance(activity)
        if (mode != VLCOptions.getDanAudioOutput(settings)) {
            VLCOptions.setDanAudioOutput(settings, mode)
            PlaybackService.instance?.applyAudioOutputMode()
        }
        applyToChecks()
    }

    private fun applyToChecks() {
        val current = VLCOptions.getDanAudioOutput(Settings.getInstance(activity))
        MODES.forEach { (key, mode) -> findPreference<CheckBoxPreference>(key)?.isChecked = mode == current }
    }

    companion object {
        private val MODES = listOf(
                "dan_audio_output_auto" to VLCOptions.DAN_AUDIO_AUTO,
                "dan_audio_output_stereo" to VLCOptions.DAN_AUDIO_STEREO,
                "dan_audio_output_passthrough" to VLCOptions.DAN_AUDIO_PASSTHROUGH)
    }
}
