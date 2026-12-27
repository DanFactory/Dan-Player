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
import android.content.SharedPreferences
import android.os.Build
import org.videolan.resources.util.CodecHardwareManager
import org.videolan.television.R
import org.videolan.vlc.gui.video.VideoPlayerActivity

@TargetApi(Build.VERSION_CODES.JELLY_BEAN_MR1)
class PreferencesCodecControl : BasePreferenceFragment(), SharedPreferences.OnSharedPreferenceChangeListener {

    override fun getXml() = R.xml.preferences_codec_control

    override fun getTitleId() = R.string.hardware_acceleration

    override fun onCreatePreferences(bundle: android.os.Bundle?, s: String?) {
        super.onCreatePreferences(bundle, s)
        // Dan (2026-12-07): "Doar software" = "hardware_acceleration" 0 (bifata) / -1 (debifata, Auto)
        findPreference<androidx.preference.CheckBoxPreference>("dan_sw_only")?.apply {
            isChecked = org.videolan.tools.Settings.getInstance(preferenceManager.context)
                    .getString(org.videolan.tools.KEY_HARDWARE_ACCELERATION, "-1") == "0"
            setOnPreferenceChangeListener { _, v ->
                org.videolan.tools.Settings.getInstance(preferenceManager.context).edit()
                        .putString(org.videolan.tools.KEY_HARDWARE_ACCELERATION, if (v == true) "0" else "-1").apply()
                true
            }
        }
    }

    override fun onStart() {
        super.onStart()
        preferenceScreen.sharedPreferences!!.registerOnSharedPreferenceChangeListener(this)
    }

    override fun onStop() {
        super.onStop()
        preferenceScreen.sharedPreferences!!.unregisterOnSharedPreferenceChangeListener(this)
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        // Pixel-threshold settings are applied per-media at playback initialization.
        // Deinterlace SW e aplicat live pe player-ul care ruleaza (daca ecranul e deschis din el).
        when (key) {
            CodecHardwareManager.PREF_DEINTERLACE_MPEG2, CodecHardwareManager.PREF_DEINTERLACE_MODE_MPEG2 ->
                (activity as? VideoPlayerActivity)?.applyDeinterlaceSetting()
        }
    }
}
