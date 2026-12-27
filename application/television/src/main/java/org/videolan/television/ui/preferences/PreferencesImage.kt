/*
 * *************************************************************************
 *  PreferencesImage.kt
 * **************************************************************************
 *  Copyright © 2024 VLC authors and VideoLAN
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
 *
 *  You should have received a copy of the GNU General Public License
 *  along with this program; if not, write to the Free Software
 *  Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston MA 02110-1301, USA.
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
import org.videolan.tools.AppScope
import org.videolan.tools.KEY_CHROMA
import org.videolan.tools.KEY_IMAGE_ADJUST_BRIGHTNESS
import org.videolan.tools.KEY_IMAGE_ADJUST_CONTRAST
import org.videolan.tools.KEY_IMAGE_ADJUST_GAMMA
import org.videolan.tools.KEY_IMAGE_ADJUST_HUE
import org.videolan.tools.KEY_IMAGE_ADJUST_SATURATION
import org.videolan.tools.KEY_IMAGE_SHARPEN_SIGMA
import org.videolan.tools.KEY_SHARPEN_ALGO
import org.videolan.tools.KEY_SWSCALE_MODE
import org.videolan.tools.KEY_VIDEO_FILTER_ADJUST
import org.videolan.tools.KEY_VIDEO_FILTER_GRADFUN
import org.videolan.tools.KEY_VIDEO_FILTER_POSTPROC
import org.videolan.tools.KEY_VIDEO_FILTER_SHARPEN
import org.videolan.vlc.R
import org.videolan.vlc.gui.helpers.restartMediaPlayer
import org.videolan.vlc.gui.video.VideoPlayerActivity

class PreferencesImage : BasePreferenceFragment(), SharedPreferences.OnSharedPreferenceChangeListener {

    override fun getXml() = R.xml.preferences_image

    override fun getTitleId() = R.string.setari_imagine

    // Lista e lunga (reglaje imagine + Claritate inline + grupuri per-codec) si are randuri de
    // inaltimi diferite (SeekBar inalt, header categorie scurt). Fara asta, VerticalGridView-ul
    // leanback re-centreaza brusc focusul la fiecare mutare ("sare sus/jos"), iar animatia de
    // schimbare pierde focusul cand bifezi o optiune cu dependinte. Vezi si [[PreferencesImageHw]].
    override fun onCreateRecyclerView(inflater: LayoutInflater, parent: ViewGroup, savedInstanceState: Bundle?): RecyclerView {
        val rv = super.onCreateRecyclerView(inflater, parent, savedInstanceState)
        rv.itemAnimator = null
        (rv as? VerticalGridView)?.apply {
            // Focusul se ancoreaza la ~1/3 din inaltime si lista se opreste la marginea de sus
            // -> navigarea scroll-eaza constant, nu mai "sare sus/jos" pe randuri de inaltimi diferite.
            windowAlignment = BaseGridView.WINDOW_ALIGN_LOW_EDGE
            windowAlignmentOffsetPercent = 33f
        }
        danOnSliderLeft(rv, org.videolan.tools.KEY_SW_MAX_RES) { danApplyMaxRes() }
        return rv
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Dan (2026-12-13): sliderele noi (H.264 / H.265 / AV1 / VP9) pornesc cu valoarea generica - INAINTE de meniu.
        ImageSettingsPresets.seedNewCodecSliders(org.videolan.tools.Settings.getInstance(activity), "")
        ImageSettingsPresets.capSharpenMax(org.videolan.tools.Settings.getInstance(activity), "")   // Dan (2026-12-27)
        super.onCreate(savedInstanceState)
    }

    override fun onStart() {
        super.onStart()
        preferenceScreen.sharedPreferences!!.registerOnSharedPreferenceChangeListener(this)
        danAppliedRes = org.videolan.tools.danMaxRes(preferenceScreen.sharedPreferences!!, false)
        danRefreshMaxTitles()
    }

    /** rezolutia cu care merge acum motorul (glisorul "Rezolutia maxima") */
    private var danAppliedRes = 0

    private fun danApplyMaxRes() {
        val sp = preferenceScreen?.sharedPreferences ?: return
        val res = org.videolan.tools.danMaxRes(sp, false)
        if (danAppliedRes == 0 || res == danAppliedRes) return
        danAppliedRes = res
        danRefreshMaxTitles()
        danForce4kChanged(sp)
    }

    /** Shield: desenul la 4K e optiune de instanta -> restart; in rest filtrele se pun / se scot live */
    private fun danForce4kChanged(sp: SharedPreferences) {
        if (org.videolan.resources.VLCOptions.danIsShield) AppScope.launch { VLCInstance.restart(); restartMediaPlayer() }
        else (activity as? VideoPlayerActivity)?.applyImageSettings()
    }

    /** Dan (2026-12-13): randul "Maxim <rezolutie>" pe O SINGURA linie (titlul contine alegerea; fara al doilea rand). */
    private fun danRefreshMaxTitles() {
        danForce4kNote("sw_force_4k", R.string.dan_needs_cpu, false)
        for (g in ImageSettingsPresets.SHARPEN_GROUPS) findPreference<ListPreference>("sharpen_${g}_max")?.let { danFillSharpenMax(it, false) }
    }

    override fun onStop() {
        super.onStop()
        danApplyMaxRes()   // iesire din ecran direct de pe glisor
        preferenceScreen.sharedPreferences!!.unregisterOnSharedPreferenceChangeListener(this)
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        if (sharedPreferences == null || key == null) return
        // Dan (2026-12-13): sliderele per codec noi + "Maxim <rezolutie>" - live, ca sliderele existente.
        if (key.startsWith("sharpen_") && (key.endsWith("_sigma") || key.endsWith("_max"))) {
            if (key.endsWith("_max")) danRefreshMaxTitles()
            (activity as? VideoPlayerActivity)?.applyImageSetting(key)
            return
        }
        when (key) {
            org.videolan.tools.KEY_SW_FORCE_4K -> { danApplyMaxRes(); danRefreshMaxTitles() }
            org.videolan.tools.KEY_SW_MAX_RES -> danForce4kNote("sw_force_4k", R.string.dan_needs_cpu, false)   // motorul si listele "Maxim": cand cursorul pleaca de pe glisor
            KEY_VIDEO_FILTER_ADJUST, KEY_IMAGE_ADJUST_BRIGHTNESS, KEY_IMAGE_ADJUST_CONTRAST,
            KEY_IMAGE_ADJUST_SATURATION, KEY_IMAGE_ADJUST_GAMMA, KEY_IMAGE_ADJUST_HUE,
            KEY_VIDEO_FILTER_GRADFUN, KEY_VIDEO_FILTER_POSTPROC,
            KEY_VIDEO_FILTER_SHARPEN, KEY_IMAGE_SHARPEN_SIGMA, KEY_SHARPEN_ALGO,
            "sharpen_mpeg2_sigma", "sharpen_mpeg4_sigma" -> {
                // Image filters: applied live on the running video output, no player restart.
                (activity as? VideoPlayerActivity)?.applyImageSetting(key)
            }
            KEY_CHROMA, KEY_SWSCALE_MODE -> {
                // Optiuni de instanta LibVLC (--android-display-chroma / --swscale-mode):
                // trebuie reconstruit libOptions, deci restart de instanta + de player.
                AppScope.launch {
                    VLCInstance.restart()
                    restartMediaPlayer()
                }
            }
            "deblocking" -> {
                // Dan: singura cheie reala din acest ecran care mai necesita restart de player
                // (optiune de decodare aplicata la deschiderea mediei, nu live). Era pe ramura
                // "else" inainte - captura ORICE cheie schimbata in SharedPreferences-ul global al
                // aplicatiei (ex. position_in_media, scris periodic de PlaylistManager.savePosition()
                // in timpul oricarei redari) -> restart in bucla cat timp ecranul era deschis in
                // timpul unei redari active. Vezi Tema/PLANURI, investigatie "PIP restarteaza mereu".
                (activity as? VideoPlayerActivity)?.onChangedControlSetting(key)
                AppScope.launch { restartMediaPlayer() }
            }
            else -> {
                // Orice alta cheie (inclusiv scrieri complet neinrudite, ex. pozitia de redare) -
                // nu inseamna o schimbare de setare de imagine, deci NU se reporneste playerul.
            }
        }
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        if (preference.key == "image_reset") {
            resetToPreset()
            return true
        }
        return super.onPreferenceTreeClick(preference)
    }

    /** Duce "Setari imagine SW" la presetul de instalare (ImageSettingsPresets.resetSwImage) si
     *  reflecta valorile in widget-uri fara redeschidere. Listenerul e scos cat timp scriem in
     *  bloc, apoi un singur re-apply live pe player. */
    private fun resetToPreset() {
        val sp = preferenceScreen.sharedPreferences ?: return
        val danRestart = org.videolan.resources.VLCOptions.danIsShield && sp.getBoolean(org.videolan.tools.KEY_SW_FORCE_4K, false)
        sp.unregisterOnSharedPreferenceChangeListener(this)
        ImageSettingsPresets.resetSwImage(sp)
        findPreference<CheckBoxPreference>("sw_force_4k")?.isChecked = false
        findPreference<SeekBarPreference>("sw_max_res")?.value = org.videolan.tools.DAN_MAX_RES.lastIndex
        danAppliedRes = 1080
        findPreference<CheckBoxPreference>("video_filter_adjust")?.isChecked = false
        findPreference<SeekBarPreference>("image_adjust_brightness")?.value = 100
        findPreference<SeekBarPreference>("image_adjust_contrast")?.value = 100
        findPreference<SeekBarPreference>("image_adjust_saturation")?.value = 100
        findPreference<SeekBarPreference>("image_adjust_gamma")?.value = 100
        findPreference<SeekBarPreference>("image_adjust_hue")?.value = 0
        findPreference<CheckBoxPreference>("video_filter_gradfun")?.isChecked = false
        findPreference<CheckBoxPreference>("video_filter_postproc")?.isChecked = false
        findPreference<CheckBoxPreference>("video_filter_sharpen")?.isChecked = false
        findPreference<ListPreference>("sharpen_algo")?.value = "sigma"
        findPreference<SeekBarPreference>("image_sharpen_sigma")?.value = 0
        findPreference<SeekBarPreference>("sharpen_mpeg2_sigma")?.value = 0
        findPreference<SeekBarPreference>("sharpen_mpeg4_sigma")?.value = 0
        for (g in ImageSettingsPresets.SHARPEN_NEW_CODECS) findPreference<SeekBarPreference>("sharpen_${g}_sigma")?.value = 0
        for (g in ImageSettingsPresets.SHARPEN_GROUPS) findPreference<ListPreference>("sharpen_${g}_max")?.value = "-1"
        danRefreshMaxTitles()
        sp.registerOnSharedPreferenceChangeListener(this)
        if (danRestart) AppScope.launch { VLCInstance.restart(); restartMediaPlayer() }
        else (activity as? VideoPlayerActivity)?.applyImageSettings()
    }
}
