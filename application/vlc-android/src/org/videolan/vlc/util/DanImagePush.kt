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

package org.videolan.vlc.util

import android.content.SharedPreferences
import org.videolan.libvlc.MediaPlayer
import org.videolan.tools.*

/**
 * Dan (2026-12-23): Setari imagine / claritate - trimiterea reglajelor catre motor din fereastra PIP (PopupManager).
 * Inainte le trimitea doar ecranul intreg -> filmul pornit direct in PIP rula cu motorul de imagine neutru. COPIE a logicii
 * din VideoPlayerActivity (ecranul intreg ramane neatins) - o schimbare acolo se face si aici.
 */
object DanImagePush {
    const val SW_SHARPEN_STEP = 0.03f
    const val SW_SHARPEN_STEP_MILLI = 30   // = SW_SHARPEN_STEP * 1000, pt string locale-safe
    const val HW_SHARPEN_STEP = 0.3f
    const val UNSHARP_STEP = 0.20f
    const val UNSHARP_STEP_MILLI = 200     // = UNSHARP_STEP * 1000, pt string locale-safe

    /** grupul de claritate al codecului (slider propriu); null = generic. */
    fun sharpenGroup(codec: String): String? =
        when (org.videolan.resources.util.CodecHardwareManager.normalizeCodec(codec)) {
            "mpeg2video" -> "mpeg2"
            "mpeg4" -> "mpeg4"
            "h264" -> "h264"
            "hevc" -> "hevc"
            "av1" -> "av1"
            "vp9" -> "vp9"
            else -> null
        }

    /** Dan (2026-12-27): claritatea se opreste la 1080p, la orice codec (SW si HW). */
    const val SHARPEN_CAP_PX = 1920L * 1080L

    /** pixelii ramei 16:9 cu [p] linii: 1080 = 2.073.600, 1300 = 3.004.444, 2160 = 8.294.400 */
    fun framePx(p: Int): Long = p.toLong() * p * 16 / 9

    /** limita claritatii: 1080p; cu bifa "Activeaza pana la 4K" (separata la SW si HW) = treapta glisorului. [key] = cheia sau prefixul ("hw_..." = HW). */
    fun sharpenCap(settings: SharedPreferences, key: String): Long = framePx(danMaxRes(settings, key.startsWith("hw_")))

    /** Dan (2026-12-27): film peste limita SW - functiile de imagine SW nu se aplica. Limita = 1080p; cu bifa "Activeaza pana la 4K",
     *  rama 16:9 a glisorului (1300 = 2311x1300), pe fiecare latura. Aceeasi formula ca in motor: opengl/dan_hdr.h, dan_over_frame. */
    fun overImageLimit(settings: SharedPreferences, w: Int, h: Int): Boolean {
        val px = w.toLong() * h
        if (px <= SHARPEN_CAP_PX * 102 / 100) return false
        val p = danMaxRes(settings, false).toLong()
        return when {
            p <= 1080L && !settings.getBoolean(KEY_SW_FORCE_4K, false) -> true
            p >= 2160L -> px > 4096L * 2160L * 102 / 100
            else -> maxOf(w, h) * 900L > p * 1600L * 102 / 100 || minOf(w, h) * 100L > p * 102
        }
    }

    /** "Maxim <rezolutie>" - filmul are cel mult atatia pixeli? "-1" = Dezactivat. Nesetat sau o valoare veche peste
     *  1080p ("Fara limita", 1440p, 2160p) = 1080p. Dimensiune necunoscuta inca (px <= 0) = da. */
    fun sharpenUnderMax(settings: SharedPreferences, key: String, px: Long?): Boolean {
        val saved = (settings.getString(key, "0") ?: "0").toLongOrNull() ?: 0L
        if (saved < 0L) return false
        if (px == null || px <= 0L) return true
        // la 1080p: 2% in plus, pentru filmele declarate 1920x1088
        val max = if (saved == 0L) SHARPEN_CAP_PX else minOf(saved, sharpenCap(settings, key))
        return px <= (if (max >= SHARPEN_CAP_PX) max * 102 / 100 else max)
    }

    /** Claritate HW pentru codec: zecimi 0..20, sau null daca codecul nu e inca cunoscut. */
    fun resolveHwSharpen(settings: SharedPreferences, codec: String?, px: Long?): Int? {
        if (codec.isNullOrBlank()) return null
        if (!settings.getBoolean(KEY_HW_VIDEO_FILTER_SHARPEN, false)) return 0
        val group = sharpenGroup(codec)
        val generic = settings.getInt(KEY_HW_IMAGE_SHARPEN, 10).coerceIn(0, 20)
        if (!sharpenUnderMax(settings, "hw_sharpen_${group ?: "generic"}_max", px)) return 0
        return when (group) {
            null -> generic
            "mpeg2", "mpeg4" -> settings.getInt("hw_sharpen_${group}_sigma", 5).coerceIn(0, 20)
            else -> settings.getInt("hw_sharpen_${group}_sigma", generic).coerceIn(0, 20)
        }
    }

    /** Claritate SW pentru codec: (activat, zecimi 0..20), sau null daca codecul nu e inca cunoscut.
     *  [inChain] = filtrul sharpen e deja in lant (peste prag ramane, cu tarie 0). */
    fun resolveSwSharpen(settings: SharedPreferences, codec: String?, px: Long?, inChain: Boolean): Pair<Boolean, Int>? {
        if (codec.isNullOrBlank()) return null
        if (!settings.getBoolean(KEY_VIDEO_FILTER_SHARPEN, false)) return false to 0
        val group = sharpenGroup(codec)
        val generic = settings.getInt(KEY_IMAGE_SHARPEN_SIGMA, 10).coerceIn(0, 20)
        if (!sharpenUnderMax(settings, "sharpen_${group ?: "generic"}_max", px)) return inChain to 0
        val t = when (group) {
            null -> generic
            "mpeg2", "mpeg4" -> settings.getInt("sharpen_${group}_sigma", 5).coerceIn(0, 20)
            else -> settings.getInt("sharpen_${group}_sigma", generic).coerceIn(0, 20)
        }
        return (t > 0) to t
    }

    /** Lantul SW complet (cu parametri) pentru setVideoFilters. */
    fun swChain(adjustOn: Boolean, gradfunOn: Boolean, postprocOn: Boolean, sharpenOn: Boolean, unsharp: Boolean, sharpenTenths: Int): String =
        buildList {
            if (adjustOn) add("adjust")
            if (gradfunOn) add("gradfun")
            if (postprocOn) add("postproc")
            if (sharpenOn) {
                if (unsharp) {
                    val milli = sharpenTenths * UNSHARP_STEP_MILLI   // 0..4000
                    add("sharpen{ls=${milli / 1000}.${(milli % 1000).toString().padStart(3, '0')},mode=1}")
                } else {
                    val swSigmaMilli = sharpenTenths * SW_SHARPEN_STEP_MILLI   // 0..600
                    add("sharpen{sigma=0.${swSigmaMilli.toString().padStart(3, '0')}}")
                }
            }
        }.joinToString(":")

    /** "Setari imagine HW" + claritatea HW -> variabilele --dan-hw-* ale modulului dan_adjust (aplicare live). */
    fun pushHw(settings: SharedPreferences, mp: MediaPlayer, codec: String?, px: Long?) {
        if (settings.getBoolean(KEY_HW_IMAGE_ENGINE, false)) {
            mp.setVideoFilterFloat("dan-hw-brightness", settings.getInt(KEY_HW_IMAGE_BRIGHTNESS, 100) / 100f)
            mp.setVideoFilterFloat("dan-hw-contrast",   settings.getInt(KEY_HW_IMAGE_CONTRAST, 100) / 100f)
            mp.setVideoFilterFloat("dan-hw-saturation", settings.getInt(KEY_HW_IMAGE_SATURATION, 100) / 100f)
            mp.setVideoFilterFloat("dan-hw-gamma", (settings.getInt(KEY_HW_IMAGE_GAMMA, 100) / 100f).coerceAtLeast(0.01f))
            val hueRaw = settings.getInt(KEY_HW_IMAGE_HUE, 0)
            mp.setVideoFilterFloat("dan-hw-hue", (if (hueRaw > 180) hueRaw - 360 else hueRaw).toFloat())
        }
        val hwUnsharp = (settings.getString(KEY_HW_SHARPEN_ALGO, "sigma") ?: "sigma") == "unsharp"
        mp.setVideoFilterFloat("dan-hw-sharpen-mode", if (hwUnsharp) 1f else 0f)
        val hwSharpenTenths = resolveHwSharpen(settings, codec, px)
        if (hwSharpenTenths != null) {
            if (hwUnsharp) {
                mp.setVideoFilterFloat("dan-hw-sharpen-ls", hwSharpenTenths * UNSHARP_STEP)
                mp.setVideoFilterFloat("dan-hw-sharpen-sigma", 0f)
            } else {
                mp.setVideoFilterFloat("dan-hw-sharpen-sigma", hwSharpenTenths * HW_SHARPEN_STEP)
                mp.setVideoFilterFloat("dan-hw-sharpen-ls", 0f)
            }
        }
    }
}

/** Ultimul lant SW trimis pe un MediaPlayer (de ecranul intreg sau de PIP) - ca PIP sa nu refaca un lant deja pus
 *  (refacerea lantului = sacadare scurta). Cheia = identitatea MediaPlayer-ului + filmul. */
object DanSwChainState {
    @Volatile var key: String? = null
    @Volatile var chain: String? = null
    fun note(k: String, c: String) { key = k; chain = c }
    fun get(k: String): String? = if (k == key) chain else null
}
