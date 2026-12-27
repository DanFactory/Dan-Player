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

package org.videolan.resources.util

import android.content.Context
import android.util.Log
import org.videolan.tools.Settings

/**
 * CODEC HARDWARE ACCELERATION MANAGER
 * 
 * Logic: Chosen resolution is SOFTWARE INCLUSIVE. 
 * Any video with resolution > chosen threshold will use Hardware.
 * 
 * Example: If 1080p is chosen, then 1080p and below is Software. 4K is Hardware.
 */
object CodecHardwareManager {
    const val IS_SURGICAL_HW_CONTROL_ENABLED = true

    const val THRESHOLD_SW_ONLY = Int.MAX_VALUE // Force software for everything
    const val THRESHOLD_ANY_HW = -1             // Hardware for everything (including 0 pixels)
    
    const val THRESHOLD_240P = 102240
    const val THRESHOLD_480P = 409920
    const val THRESHOLD_720P = 921600
    const val THRESHOLD_1080P = 2073600
    const val THRESHOLD_1440P = 3686400
    const val THRESHOLD_4K = 8294400

    private const val PREF_PREFIX = "codec_threshold_"
    const val PREF_DEINTERLACE_MPEG2 = "deinterlace_mpeg2"
    const val PREF_DEINTERLACE_MODE_MPEG2 = "deinterlace_mode_mpeg2"
    // LISTA 3 - un singur selector de grup pentru toate codecurile care nu sunt in whitelist
    // (legacy / rest of world). Default = SW_ONLY (comportamentul dinainte).
    const val PREF_LEGACY_ALL = "codec_threshold_legacy_all"

    // LIST 1 - Codecs allowed to use Hardware (Pixel Criterion applies)
    private val whitelist = listOf(
        "mpeg2video", "mpeg4", "divx", "xvid", "h264", "hevc", "av1",
        "vp8", "vp9", "wmv1", "wmv2", "wmv3", "vc1", "mjpeg", "jpeg2000",
        "prores", "dnxhd", "dnxhr", "ffv1", "theora", "dirac"
    )

    fun getThreshold(context: Context, codec: String?, uri: android.net.Uri? = null): Int {
        if (!IS_SURGICAL_HW_CONTROL_ENABLED) return THRESHOLD_ANY_HW
        
        var cleanCodec = codec?.let { normalizeCodec(it) }
        
        // Hinting logic: if VLC doesn't know the codec yet, guess from extension to avoid blinking
        if (cleanCodec == null && uri != null) {
            val path = uri.path?.lowercase() ?: ""
            cleanCodec = when {
                path.endsWith(".vob") || path.endsWith(".mpg") || path.endsWith(".mpeg") -> "mpeg2video"
                path.endsWith(".avi") || path.endsWith(".divx") || path.endsWith(".xvid") -> "mpeg4"
                else -> null
            }
            if (cleanCodec != null) Log.d("CodecHW", "Guessed codec from extension: $cleanCodec for $path")
        }

        if (cleanCodec == null) return THRESHOLD_ANY_HW
        
        val isWhitelisted = whitelist.contains(cleanCodec)
        
        // Log for debugging
        Log.d("CodecHW", "Input: $codec -> Clean: $cleanCodec -> Whitelisted: $isWhitelisted")

        val prefs = Settings.getInstance(context)

        // IF it's NOT in the whitelist -> LISTA 3 (legacy / rest of world). Un singur selector
        // de grup pentru toata lista. Default SW_ONLY = exact comportamentul dinainte.
        if (!isWhitelisted) {
            return prefs.getString(PREF_LEGACY_ALL, THRESHOLD_SW_ONLY.toString())?.toIntOrNull()
                ?: THRESHOLD_SW_ONLY
        }

        // For Whitelisted codecs (List 1 & 2), read the user preference
        val stringValue = prefs.getString(PREF_PREFIX + cleanCodec, THRESHOLD_ANY_HW.toString())
        return stringValue?.toIntOrNull() ?: THRESHOLD_ANY_HW
    }

    /**
     * Dan (2026-11-22): pragurile pentru decizia NATIVA (mediacodec.c DanCriteriaWantsSW), din
     * ACELEASI chei si cu ACELEASI implicite ca getThreshold(): fiecare codec din whitelist cu pragul
     * lui (implicit -1 = HW), plus "legacy" = selectorul Listei 3 (implicit SW_ONLY). Format:
     * "h264=2073600;hevc=-1;...;legacy=2147483647".
     */
    fun buildNativeThresholds(context: Context): String {
        val prefs = Settings.getInstance(context)
        val sb = StringBuilder()
        for (c in whitelist) {
            val v = prefs.getString(PREF_PREFIX + c, THRESHOLD_ANY_HW.toString())?.toIntOrNull() ?: THRESHOLD_ANY_HW
            sb.append(c).append('=').append(v).append(';')
        }
        val legacy = prefs.getString(PREF_LEGACY_ALL, THRESHOLD_SW_ONLY.toString())?.toIntOrNull() ?: THRESHOLD_SW_ONLY
        sb.append("legacy=").append(legacy)
        return sb.toString()
    }

    fun normalizeCodec(codec: String): String {
        val c = codec.lowercase().trim()
        return when {
            c.contains("h264") || c == "avc" || c == "avc1" -> "h264"
            c.contains("hevc") || c == "h265" || c == "hev1" || c == "hvc1" -> "hevc"
            c.contains("av1") || c == "av01" -> "av1"
            c.contains("vp9") -> "vp9"
            
            // MPEG-4 ASP (Robust detection)
            c.contains("mp4v") || c.contains("mpeg4") || c.contains("mpeg-4") || 
            c.contains("mp4") || c.contains("xvid") || c.contains("divx") || 
            c == "dx50" || c == "fmp4" || c == "blz0" || c == "3iv2" || 
            c == "3ivx" || c == "div4" || c == "div5" || c == "div6" || 
            c == "ap41" || c == "col1" || c == "mp43" || c == "mp42" || c == "mp41" -> "mpeg4"
            
            // MPEG-1/2 (DVD/VOB - Grouped together as requested)
            c.contains("mpeg-1/2") || c.contains("mpgv") || c.contains("mpeg2") || 
            c.contains("mpeg-2") || c.contains("mp2v") || c.contains("mpg2") || 
            c.contains("h262") || c == "m2v" || c.contains("mpeg1") || 
            c.contains("mpg1") || c.contains("mp1v") || c.contains("mpeg-1") -> "mpeg2video"
            
            c.contains("vc1") || c == "vc-1" || c == "wvc1" -> "vc1"
            c.contains("wmv3") -> "wmv3"

            // JPEG 2000
            c.contains("jpeg 2000") || c.contains("jpeg2000") || c == "mjp2" || c == "mjpx" ||
            c == "j2k" || c == "jp2k" || c == "jpc" || c == "jp2" -> "jpeg2000"
            c.contains("rv40") -> "rv40"
            c.contains("prores") -> "prores"
            c.contains("mjpeg") -> "mjpeg"
            c.contains("theora") -> "theora"
            c.contains("dnxhd") -> "dnxhd"
            c.contains("flv1") || c.contains("flash") || c == "flv" -> "flv1"
            c.contains("vp6") -> "vp6f"
            else -> c
        }
    }
}
