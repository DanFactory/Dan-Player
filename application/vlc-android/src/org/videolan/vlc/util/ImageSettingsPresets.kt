/*
 * ************************************************************************
 *  ImageSettingsPresets.kt
 * *************************************************************************
 * Copyright © 2026 VLC authors and VideoLAN
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 * **************************************************************************
 */

package org.videolan.vlc.util

import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * Dan - presetul unic de imagine, folosit in doua locuri:
 *  - [applyInstallPresets] : la prima instalare (VersionMigration), o singura data.
 *  - [resetSwImage] / [resetHwImage] : butonul "Reset" din "Setari imagine SW" / "HW".
 *
 * Cheile oglindesc EXACT preferences_image.xml / preferences_image_hw.xml (television).
 * "Reset" duce meniul respectiv la ACEST preset (nu la default-ul XML gol).
 */
object ImageSettingsPresets {

    /** "Setari imagine SW" -> presetul cerut (Dan 2026-12-13): TOT dezactivat - bifele debifate, claritate 0, "Maxim" = Dezactivat.
     *  tarie generala 0, MPEG-4 = 2, MPEG-1/2 = 2, algoritm "sigma". */
    fun resetSwImage(sp: SharedPreferences) = sp.edit {
        putBoolean("sw_force_4k", false)
        putInt("sw_max_res", org.videolan.tools.DAN_MAX_RES.lastIndex)
        putBoolean("video_filter_adjust", false)
        putInt("image_adjust_brightness", 100)
        putInt("image_adjust_contrast", 100)
        putInt("image_adjust_saturation", 100)
        putInt("image_adjust_gamma", 100)
        putInt("image_adjust_hue", 0)
        putBoolean("video_filter_gradfun", false)
        putBoolean("video_filter_postproc", false)
        putBoolean("video_filter_sharpen", false)   // Dan (2026-12-13): implicit TOT dezactivat (prima instalare + Reset)
        putString("sharpen_algo", "sigma")
        putInt("image_sharpen_sigma", 0)
        putInt("sharpen_mpeg2_sigma", 0)
        putInt("sharpen_mpeg4_sigma", 0)
        // Dan (2026-12-13): implicit TOT dezactivat - sliderele 0, "Maxim" = Dezactivat la toate codecurile.
        for (g in SHARPEN_NEW_CODECS) putInt("sharpen_${g}_sigma", 0)
        for (g in SHARPEN_GROUPS) putString("sharpen_${g}_max", "-1")
    }

    /** Dan (2026-12-13): grupurile de claritate cu "Maxim <rezolutie>" (generic = toate celelalte codecuri). */
    val SHARPEN_GROUPS = listOf("generic", "mpeg2", "mpeg4", "h264", "hevc", "av1", "vp9")
    /** Codecurile cu slider propriu adaugate pe 13.12 (inainte foloseau sliderul generic). */
    val SHARPEN_NEW_CODECS = listOf("h264", "hevc", "av1", "vp9")

    /** Dan (2026-12-13): sliderele noi (H.264 / H.265 / AV1 / VP9) pornesc cu valoarea sliderului generic, ca filmele
     *  sa arate EXACT ca inainte dupa actualizare. Se cheama inainte sa se creeze meniul (altfel meniul ar scrie 0).
     *  @param prefix "" = Setari imagine SW, "hw_" = Setari imagine HW. */
    fun seedNewCodecSliders(sp: SharedPreferences, prefix: String) {
        val generic = sp.getInt(if (prefix.isEmpty()) "image_sharpen_sigma" else "hw_image_sharpen", 10)
        sp.edit { for (g in SHARPEN_NEW_CODECS) if (!sp.contains("${prefix}sharpen_${g}_sigma")) putInt("${prefix}sharpen_${g}_sigma", generic) }
    }

    /** Dan (2026-12-27): "Maxim" se opreste la 1080p - alegerile vechi ("Fara limita", 1440p, 2160p) devin 1080p.
     *  "Dezactivat" si pragurile mai mici raman. Se cheama inainte sa se creeze meniul. */
    fun capSharpenMax(sp: SharedPreferences, prefix: String) = sp.edit {
        val cap = DanImagePush.sharpenCap(sp, prefix)
        for (g in SHARPEN_GROUPS) {
            val key = "${prefix}sharpen_${g}_max"
            val v = sp.getString(key, null)?.toLongOrNull() ?: continue
            if (v == 0L) putString(key, DanImagePush.SHARPEN_CAP_PX.toString())
            else if (v > cap) putString(key, cap.toString())
        }
    }

    /** "Setari imagine HW" -> presetul cerut (Dan 2026-12-13): TOT dezactivat - bifele debifate, claritate 0, "Maxim" = Dezactivat.
     *  LumaSharpen ("unsharp"), tarie 2 pe toate (generic + MPEG-4 + MPEG-1/2). */
    fun resetHwImage(sp: SharedPreferences) = sp.edit {
        putBoolean("hw_image_engine", false)
        putBoolean("hw_force_4k", false)
        putInt("hw_max_res", org.videolan.tools.DAN_MAX_RES.lastIndex)
        putInt("hw_image_brightness", 100)
        putInt("hw_image_contrast", 100)
        putInt("hw_image_saturation", 100)
        putInt("hw_image_gamma", 100)
        putInt("hw_image_hue", 0)
        putBoolean("hw_video_filter_sharpen", false)   // Dan (2026-12-13): implicit TOT dezactivat
        putString("hw_sharpen_algo", "sigma")   // Dan (2026-12-18): implicit Sigma (prima instalare + Reset)
        putInt("hw_image_sharpen", 0)
        putInt("hw_sharpen_mpeg2_sigma", 0)
        putInt("hw_sharpen_mpeg4_sigma", 0)
        // Dan (2026-12-13): implicit TOT dezactivat - sliderele 0, "Maxim" = Dezactivat la toate codecurile.
        for (g in SHARPEN_NEW_CODECS) putInt("hw_sharpen_${g}_sigma", 0)
        for (g in SHARPEN_GROUPS) putString("hw_sharpen_${g}_max", "-1")
    }

    /** Presetari standard la prima instalare (doar valori, nu modifica functionalitati).
     *  = resetSwImage + resetHwImage + cateva chei de interfata/redare. */
    fun applyInstallPresets(sp: SharedPreferences) {
        resetSwImage(sp)
        resetHwImage(sp)
        sp.edit {
            putString("playlist_duration_mode", "a")   // mod A calcul timp playlist
            putString("playlist_mode_dummy", "isolated") // Liste de redare: mod "izolat"
            putBoolean("direct_network_open", true)     // Deschidere directa din retea (DNO)
            putString("video_action_switch", "4")       // Dan (2026-12-26): PIP (orice film); inainte "5" = Lista
            putBoolean("dan_wallpaper_anim_with_pip", true) // Dan (2026-12-26): "Wallpaper animat cu PIP deschis" bifat
            putString("video_range_dummy", "hdr")       // HDR = mod HDR (Dan 2026-11-27: era "sdr")
            putBoolean("incognito_mode", false)         // confidentialitate: nu global
            putBoolean("incognito_dno", true)           // ...ci modul "DNO" (deschiderile prin DNO nu ajung in istoric)
            // Dan (2026-11-28): la PRIMA instalare claritatea (sharpen) SW si HW OPRITA si subtitrarile
            // alternative PORNITE. Doar aici - butoanele "Reset" din Setari imagine raman neschimbate.
            putBoolean("video_filter_sharpen", false)    // Setari imagine SW: sharpen oprit
            putBoolean("hw_video_filter_sharpen", false) // Setari imagine HW: sharpen oprit
            putBoolean("dan_alternative_subs", true)     // Subtitrari alternative pornite
            // Dan (2026-11-28): la PRIMA instalare "Subtitrari uniforme" pornite; "Compozitor video pe placa grafica" OPRIT
            // (pe placa grafica HDR-ul se pierde; negrul din PIP pe Shield e reparat altfel - 634d5e67c)
            putBoolean("dan_uniform_subs", true)         // Subtitrari uniforme pornite
            putBoolean("dan_gpu_compositor", false)      // Compozitor video pe placa grafica (vout gles2) oprit
            putString("subtitles_size", "19")            // Dan (2026-11-29): marimea subtitrarilor "Mic" la prima instalare
        }
    }
}
