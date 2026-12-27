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
import org.xmlpull.v1.XmlPullParser
import org.videolan.tools.Settings

/**
 * Dan (2026-12-20): Setari -> "Resetare setari" - DOAR setarile programului revin la implicit:
 *  - toate cheile din ecranele de setari (fisierele XML de mai jos, VLC + ecranele TV ale lui Dan);
 *  - setarile tinute doar in cod: PIP View si comutatoarele lui;
 *  - apoi presetarile box-ului, ca la o instalare noua (DanBoxPresets).
 * NU se ating datele: History, playlisturi izolate, filme DVD memorate, reluari, biblioteca, wallpaper-ul (fisierul si tipul) si, din 27.12, TEMA (forme, culori, efect,
 * paleta - DanButtonTheme.THEME_KEYS): ea revine la implicit doar din Teme -> "Implicit".
 */
object DanSettingsReset {

    private val XMLS = intArrayOf(
            org.videolan.vlc.R.xml.preferences, org.videolan.vlc.R.xml.preferences_adv, org.videolan.vlc.R.xml.preferences_android_auto,
            org.videolan.vlc.R.xml.preferences_audio, org.videolan.vlc.R.xml.preferences_audio_controls, org.videolan.vlc.R.xml.preferences_casting,
            org.videolan.vlc.R.xml.preferences_dev, org.videolan.vlc.R.xml.preferences_optional, org.videolan.vlc.R.xml.preferences_parental_control,
            org.videolan.vlc.R.xml.preferences_remote_access, org.videolan.vlc.R.xml.preferences_subtitles, org.videolan.vlc.R.xml.preferences_ui,
            org.videolan.vlc.R.xml.preferences_video, org.videolan.vlc.R.xml.preferences_video_controls,
            org.videolan.television.R.xml.preferences_aspect_ratio, org.videolan.television.R.xml.preferences_audio_output,
            org.videolan.television.R.xml.preferences_background_pip, org.videolan.television.R.xml.preferences_cards_count,
            org.videolan.television.R.xml.preferences_cards_count_other, org.videolan.television.R.xml.preferences_cards_thumbs,
            org.videolan.television.R.xml.preferences_codec_control, org.videolan.television.R.xml.preferences_image,
            org.videolan.television.R.xml.preferences_image_hw, org.videolan.television.R.xml.preferences_gles_quality, org.videolan.television.R.xml.preferences_incognito,
            org.videolan.television.R.xml.preferences_thumb_reset, org.videolan.television.R.xml.preferences_thumb_width)

    /** Setari fara ecran XML (tinute in cod). */
    private val CODE_KEYS = listOf("dan_pip_view", "dan_pip_sdr_gles", "dan_pip_no_transition", "dan_texture_hdr", "dan_playlist_folder_depth")

    private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"

    private fun xmlKeys(ctx: Context): Set<String> {
        val keys = HashSet<String>()
        for (id in XMLS) {
            try {
                val p = ctx.resources.getXml(id)
                while (p.next() != XmlPullParser.END_DOCUMENT) {
                    if (p.eventType != XmlPullParser.START_TAG) continue
                    p.getAttributeValue(ANDROID_NS, "key")?.let { keys.add(it) }
                }
                p.close()
            } catch (e: Exception) { }
        }
        return keys
    }

    fun reset(ctx: Context) {
        val prefs = Settings.getInstance(ctx)
        val editor = prefs.edit()
        (xmlKeys(ctx) + CODE_KEYS).forEach { editor.remove(it) }
        editor.commit()
        // Dan (2026-12-20): apoi exact ce face PRIMA INSTALARE, in aceeasi ordine:
        // 1) setul general de instalare (PIP = PIP, wallpaper animat cu PIP, DNO, playlisturi izolate, HDR, Setari imagine oprite, subtitrari...)
        org.videolan.vlc.util.ImageSettingsPresets.applyInstallPresets(prefs)
        // HDR psihovizual: la instalare se scrie explicit oprit (DanHdrUi)
        prefs.edit().putBoolean(org.videolan.tools.KEY_DAN_HDR_PSIHOVIZUAL, false).commit()
        // 2) pragurile de pixeli (la pornire se scriu o data din ecranul lor)
        androidx.preference.PreferenceManager.setDefaultValues(ctx, org.videolan.television.R.xml.preferences_codec_control, true)
        // 3) presetarile per box (lista box-urilor) - fiecare box isi primeste iar presetarile lui
        org.videolan.vlc.util.DanBoxPresets.applyAfterReset(ctx)
    }
}
