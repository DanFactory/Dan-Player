/*
 * *************************************************************************
 *  PreferencesImageHw.kt
 * **************************************************************************
 *  Copyright © 2026 VLC authors and VideoLAN
 *
 *  This program is free software; you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation; either version 2 of the License, or
 *  (at your option) any later version.
 *
 *  This program is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *  ***************************************************************************
 */

package org.videolan.television.ui.preferences

import android.content.SharedPreferences
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.leanback.widget.BaseGridView
import androidx.leanback.widget.VerticalGridView
import androidx.preference.CheckBoxPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.SeekBarPreference
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.launch
import org.videolan.vlc.util.ImageSettingsPresets
import org.videolan.resources.VLCInstance
import org.videolan.television.R
import org.videolan.tools.AppScope
import org.videolan.tools.KEY_HW_IMAGE_BRIGHTNESS
import org.videolan.tools.KEY_HW_IMAGE_CONTRAST
import org.videolan.tools.KEY_HW_IMAGE_ENGINE
import org.videolan.tools.KEY_HW_IMAGE_GAMMA
import org.videolan.tools.KEY_HW_IMAGE_HUE
import org.videolan.tools.KEY_HW_IMAGE_SATURATION
import org.videolan.tools.KEY_HW_IMAGE_SHARPEN
import org.videolan.tools.KEY_HW_SHARPEN_ALGO
import org.videolan.tools.KEY_HW_VIDEO_FILTER_SHARPEN
import org.videolan.vlc.gui.helpers.restartMediaPlayer
import org.videolan.vlc.gui.video.VideoPlayerActivity

/**
 * "Setari imagine HW" - copie a "Setari imagine SW" (PreferencesImage + preferences_image.xml),
 * cu chei hw_*, legata la motorul HW (modulul glconv "dan_adjust", calea gles2). Interfata
 * identica: checkbox + 5 slidere + Claritate inline (generic + grupuri per-codec DUMMY).
 */
class PreferencesImageHw : BasePreferenceFragment(), SharedPreferences.OnSharedPreferenceChangeListener {

    override fun getXml() = R.xml.preferences_image_hw

    override fun getTitleId() = R.string.setari_imagine_hw

    // Vezi nota din PreferencesImage: lista lunga + randuri de inaltimi diferite -> focus stabil.
    override fun onCreateRecyclerView(inflater: LayoutInflater, parent: ViewGroup, savedInstanceState: Bundle?): RecyclerView {
        val rv = super.onCreateRecyclerView(inflater, parent, savedInstanceState)
        rv.itemAnimator = null
        (rv as? VerticalGridView)?.apply {
            // Focusul se ancoreaza la ~1/3 din inaltime si lista se opreste la marginea de sus
            // -> navigarea scroll-eaza constant, nu mai "sare sus/jos" pe randuri de inaltimi diferite.
            windowAlignment = BaseGridView.WINDOW_ALIGN_LOW_EDGE
            windowAlignmentOffsetPercent = 33f
        }
        danOnSliderLeft(rv, org.videolan.tools.KEY_HW_MAX_RES) { danApplyMaxRes() }
        return rv
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Dan (2026-12-13): sliderele noi (H.264 / H.265 / AV1 / VP9) pornesc cu valoarea generica - INAINTE de meniu.
        ImageSettingsPresets.seedNewCodecSliders(org.videolan.tools.Settings.getInstance(activity), "hw_")
        ImageSettingsPresets.capSharpenMax(org.videolan.tools.Settings.getInstance(activity), "hw_")   // Dan (2026-12-27)
        super.onCreate(savedInstanceState)
    }

    override fun onStart() {
        super.onStart()
        preferenceScreen.sharedPreferences!!.registerOnSharedPreferenceChangeListener(this)
        danAppliedRes = org.videolan.tools.danMaxRes(preferenceScreen.sharedPreferences!!, true)
        danRefreshMaxTitles()
    }

    /** rezolutia cu care merge acum motorul (glisorul "Rezolutia maxima") */
    private var danAppliedRes = 0

    private fun danApplyMaxRes() {
        val sp = preferenceScreen?.sharedPreferences ?: return
        val res = org.videolan.tools.danMaxRes(sp, true)
        if (danAppliedRes == 0 || res == danAppliedRes) return
        danAppliedRes = res
        danRefreshMaxTitles()
        danForce4kChanged(sp)
    }

    /** alt drum pentru filmele peste 1080p -> instanta refacuta, doar daca o functie HW sau "Numai SDR" (= Imagine HW neutra) e pornita */
    private fun danForce4kChanged(sp: SharedPreferences) {
        if (sp.getBoolean(KEY_HW_IMAGE_ENGINE, false) || sp.getBoolean(KEY_HW_VIDEO_FILTER_SHARPEN, false)
                || sp.getString(org.videolan.tools.KEY_OPENGL, "-1") == "2" || org.videolan.resources.VLCOptions.danIsShield)
            AppScope.launch { VLCInstance.restart(); restartMediaPlayer() }
    }

    /** Dan (2026-12-13): randul "Maxim <rezolutie>" pe O SINGURA linie (titlul contine alegerea; fara al doilea rand). */
    private fun danRefreshMaxTitles() {
        danForce4kNote("hw_force_4k", R.string.dan_needs_gpu, true)
        for (g in ImageSettingsPresets.SHARPEN_GROUPS) findPreference<ListPreference>("hw_sharpen_${g}_max")?.let { danFillSharpenMax(it, true) }
    }

    override fun onStop() {
        super.onStop()
        danApplyMaxRes()   // iesire din ecran direct de pe glisor
        preferenceScreen.sharedPreferences!!.unregisterOnSharedPreferenceChangeListener(this)
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        if (sharedPreferences == null || key == null) return
        // Dan (2026-12-13): sliderele per codec noi + "Maxim <rezolutie>" - live, ca sliderele existente.
        if (key.startsWith("hw_sharpen_") && (key.endsWith("_sigma") || key.endsWith("_max"))) {
            if (key.endsWith("_max")) danRefreshMaxTitles()
            (activity as? VideoPlayerActivity)?.applyHwImageSettings()
            return
        }
        when (key) {
            org.videolan.tools.KEY_HW_FORCE_4K -> { danApplyMaxRes(); danRefreshMaxTitles() }
            org.videolan.tools.KEY_HW_MAX_RES -> danForce4kNote("hw_force_4k", R.string.dan_needs_gpu, true)   // motorul si listele "Maxim": cand cursorul pleaca de pe glisor
            // Dan (2026-12-13): + bifa "Claritate" HW - porneste singura drumul gles2 + dan_adjust (independenta de motor) -> restart
            KEY_HW_IMAGE_ENGINE, KEY_HW_VIDEO_FILTER_SHARPEN -> {
                // Pornirea motorului HW schimba selectia de vout (gles2 <-> android-opaque),
                // care se face la crearea instantei -> rebuild libOptions + restart player.
                AppScope.launch {
                    VLCInstance.restart()
                    restartMediaPlayer()
                }
            }
            KEY_HW_IMAGE_BRIGHTNESS, KEY_HW_IMAGE_CONTRAST, KEY_HW_IMAGE_SATURATION,
            KEY_HW_IMAGE_GAMMA, KEY_HW_IMAGE_HUE,
            // Claritate HW (mutata inline din fostul sub-ecran PreferencesSharpenHw): master +
            // algoritm + slidere generic/per-codec. Toate live pe modulul dan_adjust, fara restart.
            KEY_HW_IMAGE_SHARPEN, KEY_HW_SHARPEN_ALGO,
            "hw_sharpen_mpeg2_sigma", "hw_sharpen_mpeg4_sigma" -> {
                // Variabile ISCOMMAND pe modul -> live pe player-ul care ruleaza (la revenirea
                // in player, ca la "Setari imagine SW").
                (activity as? VideoPlayerActivity)?.applyHwImageSettings()
            }
        }
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        if (preference.key == "image_reset_hw") {
            resetToPreset()
            return true
        }
        return super.onPreferenceTreeClick(preference)
    }

    /** Duce "Setari imagine HW" la presetul de instalare (ImageSettingsPresets.resetHwImage).
     *  Daca motorul HW era pornit, oprirea lui schimba selectia de vout -> restart instanta +
     *  player (ca in onSharedPreferenceChanged pt KEY_HW_IMAGE_ENGINE); altfel doar re-apply live. */
    private fun resetToPreset() {
        val sp = preferenceScreen.sharedPreferences ?: return
        val engineWasOn = sp.getBoolean(KEY_HW_IMAGE_ENGINE, false) || sp.getBoolean(KEY_HW_VIDEO_FILTER_SHARPEN, false)   // Dan (2026-12-13): + claritatea HW (acelasi drum)
                || (sp.getBoolean(org.videolan.tools.KEY_HW_FORCE_4K, false) && sp.getString(org.videolan.tools.KEY_OPENGL, "-1") == "2")
                || (org.videolan.resources.VLCOptions.danIsShield && sp.getBoolean(org.videolan.tools.KEY_HW_FORCE_4K, false))
        sp.unregisterOnSharedPreferenceChangeListener(this)
        ImageSettingsPresets.resetHwImage(sp)
        findPreference<CheckBoxPreference>("hw_image_engine")?.isChecked = false
        findPreference<CheckBoxPreference>("hw_force_4k")?.isChecked = false
        findPreference<SeekBarPreference>("hw_max_res")?.value = org.videolan.tools.DAN_MAX_RES.lastIndex
        danAppliedRes = 1080
        findPreference<SeekBarPreference>("hw_image_brightness")?.value = 100
        findPreference<SeekBarPreference>("hw_image_contrast")?.value = 100
        findPreference<SeekBarPreference>("hw_image_saturation")?.value = 100
        findPreference<SeekBarPreference>("hw_image_gamma")?.value = 100
        findPreference<SeekBarPreference>("hw_image_hue")?.value = 0
        findPreference<CheckBoxPreference>("hw_video_filter_sharpen")?.isChecked = false
        findPreference<ListPreference>("hw_sharpen_algo")?.value = "sigma"   // Dan (2026-12-18): implicit Sigma
        findPreference<SeekBarPreference>("hw_image_sharpen")?.value = 0
        findPreference<SeekBarPreference>("hw_sharpen_mpeg2_sigma")?.value = 0
        findPreference<SeekBarPreference>("hw_sharpen_mpeg4_sigma")?.value = 0
        for (g in ImageSettingsPresets.SHARPEN_NEW_CODECS) findPreference<SeekBarPreference>("hw_sharpen_${g}_sigma")?.value = 0
        for (g in ImageSettingsPresets.SHARPEN_GROUPS) findPreference<ListPreference>("hw_sharpen_${g}_max")?.value = "-1"
        danRefreshMaxTitles()
        sp.registerOnSharedPreferenceChangeListener(this)
        if (engineWasOn) AppScope.launch { VLCInstance.restart(); restartMediaPlayer() }
        else (activity as? VideoPlayerActivity)?.applyHwImageSettings()
    }
}
