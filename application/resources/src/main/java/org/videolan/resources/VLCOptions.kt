/*****************************************************************************
 * VLCOptions.java
 *
 * Copyright © 2015 VLC authors and VideoLAN
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston MA 02110-1301, USA.
 * ***************************************************************************/

package org.videolan.resources

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.media.AudioManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.AndroidUtil
import org.videolan.libvlc.util.VLCUtil
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.resources.util.CodecHardwareManager
import org.videolan.tools.KEY_AOUT
import org.videolan.tools.KEY_AUDIO_DIGITAL_OUTPUT
import org.videolan.tools.KEY_AUDIO_REPLAY_GAIN_DEFAULT
import org.videolan.tools.KEY_AUDIO_REPLAY_GAIN_ENABLE
import org.videolan.tools.KEY_AUDIO_REPLAY_GAIN_MODE
import org.videolan.tools.KEY_AUDIO_REPLAY_GAIN_PEAK_PROTECTION
import org.videolan.tools.KEY_AUDIO_REPLAY_GAIN_PREAMP
import org.videolan.tools.KEY_CHROMA
import org.videolan.tools.KEY_CASTING_AUDIO_ONLY
import org.videolan.tools.KEY_CASTING_PASSTHROUGH
import org.videolan.tools.KEY_CASTING_QUALITY
import org.videolan.tools.KEY_CUSTOM_LIBVLC_OPTIONS
import org.videolan.tools.KEY_DEBLOCKING
import org.videolan.tools.KEY_ENABLE_FRAME_SKIP
import org.videolan.tools.KEY_ENABLE_TIME_STRETCHING_AUDIO
import org.videolan.tools.KEY_ENABLE_VERBOSE_MODE
import org.videolan.tools.KEY_HARDWARE_ACCELERATION
import org.videolan.tools.KEY_HW_IMAGE_ENGINE
import org.videolan.tools.KEY_NETWORK_CACHING_VALUE
import org.videolan.tools.KEY_OPENGL
import org.videolan.tools.KEY_PREFERRED_RESOLUTION
import org.videolan.tools.KEY_PREFER_SMBV1
import org.videolan.tools.KEY_SUBTITLES_AUTOLOAD
import org.videolan.tools.KEY_SUBTITLES_BACKGROUND
import org.videolan.tools.KEY_SUBTITLES_BACKGROUND_COLOR
import org.videolan.tools.KEY_SUBTITLES_BACKGROUND_COLOR_OPACITY
import org.videolan.tools.KEY_SUBTITLES_BOLD
import org.videolan.tools.KEY_SUBTITLES_COLOR
import org.videolan.tools.KEY_SUBTITLES_COLOR_OPACITY
import org.videolan.tools.KEY_SUBTITLES_OUTLINE
import org.videolan.tools.KEY_SUBTITLES_OUTLINE_COLOR
import org.videolan.tools.KEY_SUBTITLES_OUTLINE_COLOR_OPACITY
import org.videolan.tools.KEY_SUBTITLES_OUTLINE_SIZE
import org.videolan.tools.KEY_SUBTITLES_SHADOW
import org.videolan.tools.KEY_SUBTITLES_SHADOW_COLOR
import org.videolan.tools.KEY_SUBTITLES_SHADOW_COLOR_OPACITY
import org.videolan.tools.KEY_SUBTITLES_SIZE
import org.videolan.tools.KEY_SUBTITLE_TEXT_ENCODING
import org.videolan.tools.KEY_SWSCALE_MODE
import org.videolan.tools.KEY_VIDEO_RANGE_DUMMY
import org.videolan.tools.KEY_AR_MODE
import org.videolan.tools.Preferences
import org.videolan.tools.Settings
import org.videolan.tools.putSingle
import org.videolan.vlc.isVLC4
import java.io.File
import java.util.Collections
import java.util.Locale

object VLCOptions {
    private const val TAG = "VLC/VLCConfig"

    /** Dan (2026-12-27): Shield compune imaginea finala la 3840x2160 (masurat), deci GLES desenat la 4K ajunge 4K la TV;
     *  celelalte box-uri masurate compun la 1080p. Folosit doar cu bifa "Forteaza pe 4K" (SW / HW). */
    val danIsShield: Boolean = android.os.Build.MODEL.contains("SHIELD Android TV", true)

    private const val AOUT_AUDIOTRACK = 1
    private const val AOUT_OPENSLES = 2

    private const val HW_ACCELERATION_AUTOMATIC = -1
    private const val HW_ACCELERATION_DISABLED = 0
    private const val HW_ACCELERATION_DECODING = 1
    private const val HW_ACCELERATION_FULL = 2

    var audiotrackSessionId = 0
        private set

    val libOptions: ArrayList<String>
        get() {
            val context = AppContextProvider.appContext
            val pref = Settings.getInstance(context)
            if (audiotrackSessionId == 0) {
                val audioManager = context.getSystemService<AudioManager>()!!
                audiotrackSessionId = audioManager.generateAudioSessionId()
            }

            val options = ArrayList<String>(50)

            val timeStrechingDefault = context.resources.getBoolean(R.bool.time_stretching_default)
            val timeStreching = pref.getBoolean(KEY_ENABLE_TIME_STRETCHING_AUDIO, timeStrechingDefault)
            val subtitlesEncoding = getSubtitleEncoding(pref)
            val frameSkip = pref.getBoolean(KEY_ENABLE_FRAME_SKIP, false)
            val verboseMode = pref.getBoolean(KEY_ENABLE_VERBOSE_MODE, false)   // Dan (2026-12-17): implicit oprit
            val castingAudioOnly = pref.getBoolean(KEY_CASTING_AUDIO_ONLY, false)

            var deblocking = -1
            try {
                deblocking = getDeblocking(Integer.parseInt(pref.getString(KEY_DEBLOCKING, "-1")!!))
            } catch (ignored: NumberFormatException) {
            }

            val networkCaching = pref.getInt(KEY_NETWORK_CACHING_VALUE, 0).coerceIn(0, 60000)
            val freetypeRelFontsize = pref.getString(KEY_SUBTITLES_SIZE, "18")   // Dan (2026-11-29): Normala 18 (era 17, inainte 16)
            val freetypeBold = pref.getBoolean(KEY_SUBTITLES_BOLD, false)

            val freetypeColor = try {
                Integer.decode(String.format("0x%06X", (0xFFFFFF and pref.getInt(KEY_SUBTITLES_COLOR, 16777215))))
            } catch (e: ClassCastException) {
                Log.w(TAG, "Forced migration of subtitles color")
                var color = 16777215
                pref.getString(KEY_SUBTITLES_COLOR, "16777215")?.let {oldSetting ->
                    try {
                        val oldColor = oldSetting.toInt()
                        val newColor = Color.argb(255, Color.red(oldColor), Color.green(oldColor), Color.blue(oldColor))
                        pref.putSingle(KEY_SUBTITLES_COLOR, newColor)
                        color = newColor
                    } catch (e: Exception) {
                        pref.edit().remove(KEY_SUBTITLES_COLOR).apply()
                    }
                }

                color
            }
            val freetypeColorOpacity = pref.getInt(KEY_SUBTITLES_COLOR_OPACITY, 255)

            val freetypeBackgroundColor = Integer.decode(String.format("0x%06X", (0xFFFFFF and pref.getInt(KEY_SUBTITLES_BACKGROUND_COLOR, 16777215))))
            val freetypeBackgroundColorOpacity = pref.getInt(KEY_SUBTITLES_BACKGROUND_COLOR_OPACITY, 255)
            val freetypeBackgroundEnabled = pref.getBoolean(KEY_SUBTITLES_BACKGROUND, false)

            val freetypeOutlineEnabled = pref.getBoolean(KEY_SUBTITLES_OUTLINE, true)
            val freetypeOutlineSize = pref.getString(KEY_SUBTITLES_OUTLINE_SIZE, "4")
            val freetypeOutlineColor = Integer.decode(String.format("0x%06X", (0xFFFFFF and pref.getInt(KEY_SUBTITLES_OUTLINE_COLOR, 0))))
            val freetypeOutlineOpacity = pref.getInt(KEY_SUBTITLES_OUTLINE_COLOR_OPACITY, 255)


            val freetypeShadowEnabled = pref.getBoolean(KEY_SUBTITLES_SHADOW, true)
            val freetypeShadowColor = Integer.decode(String.format("0x%06X", (0xFFFFFF and pref.getInt(KEY_SUBTITLES_SHADOW_COLOR, ContextCompat.getColor(context, R.color.black)))))
            val freetypeShadowOpacity = pref.getInt(KEY_SUBTITLES_SHADOW_COLOR_OPACITY, 128)


            val opengl = Integer.parseInt(pref.getString(KEY_OPENGL, "-1")!!)
            if (castingAudioOnly) options.add("--no-sout-chromecast-video")
            options.add(if (timeStreching) "--audio-time-stretch" else "--no-audio-time-stretch")
            options.add("--avcodec-skiploopfilter")
            options.add("" + deblocking)
            options.add("--avcodec-skip-frame")
            options.add(if (frameSkip) "2" else "0")
            options.add("--avcodec-skip-idct")
            options.add(if (frameSkip) "2" else "0")
            options.add("--subsdec-encoding")
            options.add(subtitlesEncoding)
            // Dan (2026-11-25): Setari -> Subtitrari -> "Subtitrari alternative" (motor nou pe HW, display.c)
            if (pref.getBoolean("dan_alternative_subs", false)) options.add("--dan-alternative-subs")
            // Dan (2026-11-28): "Subtitrari uniforme" - toate subtitrarile text la marimea aleasa
            if (pref.getBoolean("dan_uniform_subs", true)) options.add("--dan-uniform-subs")   // implicit PORNITA (Dan 2026-11-28)
            // Dan (2026-12-05): bifa "GLES 3" din Setari / Video - context GLES 3 in locul GLES 2 (egl.c), cale separata
            if (pref.getBoolean("dan_gles3", true) && danHasGles3(context)) options.add("--dan-gles3")   // Dan (2026-12-12): doar cu GLES 3.0+ in sistem; 2026-12-17: implicit pornita
            // Dan (2026-12-26): Setari / Video -> "Calitate GLES": bifa "Incarcare usoara GLES" (GLES tinut
            // conectat, si la 100%) + PIP si Full Screen = procent din fereastra - amandoua doar cu bifa
            if (pref.getBoolean("dan_gles_light", true)) {
                options.add("--dan-gles-light")
                danGlesPipPercent(pref).let { if (it in 10..99) options.add("--dan-gles-pip=$it") }
                pref.getInt("dan_gles_pip_low_pct", 90).let { if (it in 10..99) options.add("--dan-gles-pip-low=$it") }   // Dan (2026-12-27): filmele de pana la 1080p
                options.add("--dan-gles-pip-min=1080")   // procentul de mai sus: doar filmele peste 1080p (Dan 2026-12-27: pragul ales din lista a fost scos)
                danGlesFullPercent(context, pref).let { if (it in 50..99) options.add("--dan-gles-full-pct=$it") }
            }
            // Dan (2026-12-27): bifa "Activeaza pana la 4K" - limita functiilor HW urca de la 1080p la rezolutia glisorului de sub ea
            if (pref.getBoolean(org.videolan.tools.KEY_HW_FORCE_4K, false)) {
                options.add("--dan-hw-force4k")
                options.add("--dan-hw-max-p=${org.videolan.tools.danMaxRes(pref, true)}")
            }
            // Dan (2026-12-27): bifa "Activeaza pana la 4K" pe Shield - filmele peste 1080p desenate de GLES la 4K pe ecran intreg (1 = HW, 2 = SW)
            if (danIsShield) {
                val dan4k = (if (pref.getBoolean(org.videolan.tools.KEY_HW_FORCE_4K, false)) 1 else 0) +
                        (if (pref.getBoolean(org.videolan.tools.KEY_SW_FORCE_4K, false)) 2 else 0)
                if (dan4k != 0) options.add("--dan-gles-4k=$dan4k")
                if (dan4k and 2 != 0) options.add("--dan-sw-max-p=${org.videolan.tools.danMaxRes(pref, false)}")
            }
            options.add("--stats")
            if (networkCaching > 0) options.add("--network-caching=$networkCaching")
            // Dan (2026-09-27), MASURATOARE: deschiderea unui film de pe SMB dura 11,1 s, din care
            // doua intervale de ~5 s in care nu se logheaza nimic, fiecare langa cate o memorie
            // tampon de pre-citire de 16 MB (~3,2 MB/s prin retea = exact 5 s).
            // Implicit prefetch-buffer-size e 16384 KiB si prefetch-read-size 16777216 octeti -
            // amandoua 16 MB. Trebuie coborate IMPREUNA: prefetch.c:460-461 ridica buffer_size
            // inapoi la read_size daca il lasi mai mic.
            // Daca deschiderea scade, teoria e confirmata si se regleaza valoarea; daca nu scade,
            // cauza e altundeva si nu s-a stricat nimic - sunt doar optiuni.
            options.add("--prefetch-buffer-size=4096")
            // Dan (2026-12-13): 1 MB -> 128 KB. La fiecare salt prefetch-ul arunca ce avea si citea 1 MB din nou; cautarea
            // prin injumatatire (OGG) face zeci de salturi -> zeci de MB cititi degeaba, 16,6 s un salt pe SMB (jurnal .253
            // 07:46:58-07:47:14). Cititorul SMB (libsmb2, o cerere pe rand) e lent, nu reteaua (1 Gb/s).
            options.add("--prefetch-read-size=131072")
            options.add("--audio-resampler")
            options.add("soxr")
            options.add("--audiotrack-session-id=$audiotrackSessionId")

            try {
                val wm = context.getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager
                val display = wm?.defaultDisplay
                if (display != null) {
                    val dm = android.util.DisplayMetrics()
                    display.getRealMetrics(dm)
                    if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                        options.add(":dan-screen-width=${dm.widthPixels}")
                        options.add(":dan-screen-height=${dm.heightPixels}")
                    } else {
                        // Safe Fallback for early startup
                        options.add(":dan-screen-width=1920")
                        options.add(":dan-screen-height=1080")
                    }
                } else {
                    options.add(":dan-screen-width=1920")
                    options.add(":dan-screen-height=1080")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to get screen metrics, using defaults", e)
                options.add("--dan-screen-width=1920")
                options.add("--dan-screen-height=1080")
            }

            if (isVLC4()) options.add("--sub-text-scale=" + (1600 / freetypeRelFontsize!!.toFloat()).toString()) else options.add("--freetype-rel-fontsize=" + freetypeRelFontsize!!)
            if (freetypeBold) options.add("--freetype-bold")
            options.add("--freetype-color=$freetypeColor")
            options.add("--freetype-opacity=$freetypeColorOpacity")
            if (freetypeBackgroundEnabled) {
                options.add("--freetype-background-color=$freetypeBackgroundColor")
                options.add("--freetype-background-opacity=$freetypeBackgroundColorOpacity")
            } else options.add("--freetype-background-opacity=0")

            if (freetypeShadowEnabled) {
                options.add("--freetype-shadow-color=$freetypeShadowColor")
                options.add("--freetype-shadow-opacity=$freetypeShadowOpacity")
            } else options.add("--freetype-shadow-opacity=0")

            if (freetypeOutlineEnabled) {
                options.add("--freetype-outline-thickness=$freetypeOutlineSize")
                    options.add("--freetype-outline-color=$freetypeOutlineColor")
                    options.add("--freetype-outline-opacity=$freetypeOutlineOpacity")
            } else options.add("--freetype-outline-opacity=0")


            // "Setari imagine HW": motorul de procesare a imaginii pe calea HW opaca = vout gles2
            // + modulul glconv separat "dan_adjust". Fallback SIGUR: daca gles2 esueaza,
            // "android_display" (submodulul android-opaque, scor 280) preia -> HW ramane HW,
            // NU se cade pe software. Nu atinge decizia HW/SW, decoderul sau ":codec=".
            //
            // "PLUS -> HDR -> SDR": conversie reala HDR->SDR pe calea HW opaca. Trece prin acelasi
            // vout gles2 + "dan_adjust", dar activeaza si tone-map-ul in shader (--dan-tonemap=1
            // PQ, mecanismul explicit - pe calea HW `tc->fmt` nu are info HDR, sonda 2026-08-30).
            // Calea software isi face tone-map singura (libplacebo, cand sursa e etichetata HDR).
            val hwImageEngine = pref.getBoolean(KEY_HW_IMAGE_ENGINE, false)
            // Dan (2026-12-13, ZONA PROTEJATA): CLARITATEA HW E INDEPENDENTA de motorul de imagine. Bifa "Claritate" (HW) porneste
            // singura acelasi drum ca motorul (gles2 + modulul dan_adjust); reglajele motorului raman neutre cand motorul e oprit.
            val hwSharpen = pref.getBoolean(org.videolan.tools.KEY_HW_VIDEO_FILTER_SHARPEN, false)
            // Dan (2026-12-23): "Utilizare OpenGL ES2" = "Numai SDR" porneste EXACT ce porneste bifa Setari imagine HW (afisajul
            // OpenGL + modulul de imagine cu reglaje neutre, fara filtre + protectia HDR). Regula separata din Nr.222 nu mai e folosita.
            val danNumaiSdr = opengl == 2 && !hwImageEngine && !hwSharpen
            val hwModule = hwImageEngine || hwSharpen || danNumaiSdr
            var videoRange = pref.getString(KEY_VIDEO_RANGE_DUMMY, "")
            // Dan (2026-12-06): meniul HDR = HDR / SDR (fostul SDRD2) / 709. SDR-ul vechi si SDRD sunt ascunse (codul
            // ramane) - cine le avea salvate trece O DATA pe SDRD2 (afisat "SDR").
            if (videoRange == "sdr" || videoRange == "sdrd" || videoRange == "709") {   // Dan (2026-12-27): + "709", stearsa din meniu
                pref.edit().putString(KEY_VIDEO_RANGE_DUMMY, "sdrd2").apply()
                videoRange = "sdrd2"
            }
            // "SDRD" = copie mai luminoasa a SDR (multiplicator liniar final +40%, vezi
            // --dan-sdrd-boost in converter_android_adjust.c) - foloseste ACELASI tonemap ca SDR
            // (sursa HDR tot se converteste), NU atinge deloc optiunile "SDR"/"HDR" existente.
            // "SDRD2" = copie completa si independenta a SDRD (--dan-sdrd2-boost/-knee, mecanism
            // native identic in converter_android_adjust.c), separat activabila din meniu, pentru
            // teste fara sa atinga SDRD (2026-09-13).
            val sdrTonemap = videoRange == "sdr" || videoRange == "sdrd" || videoRange == "sdrd2"
            // Dan (2026-11-28): "Compozitor video pe placa grafica" - TOATE filmele pe vout gles2 (motor separat;
            // fallback android_display). Shield: compozitorul NVIDIA facea negru in jurul PIP-ului cand primea
            // formatul propriu al decodorului (0x146); pe gles2 primeste RGB. Oprita = programul identic.
            val danGpuCompositor = pref.getBoolean(org.videolan.tools.KEY_DAN_GPU_COMPOSITOR, false)
            // ISTORIC (depasit 2026-12-13, vezi hwModule): "Claritate HW" fusese legata de motor dupa ce 8a89eb90c rupea butonul
            // HW/SW pe tranzitia SW->HW (EGL_BAD_ALLOC). Acum claritatea foloseste EXACT drumul motorului (acelasi --vout).
            if (hwModule || sdrTonemap) {
                options.add("--vout=gles2,android_display,none")
                options.add("--dan-hw-adjust")
                // Dan (2026-12-27): functiile de imagine merg doar pana la 1080p - gles2 cerut NUMAI de ele => filmele mai mari
                // raman pe afisajul original. OpenGL pornit / compozitorul suprascriu (filmul mare ramane pe gles2).
                if (hwModule && opengl != 1 && !danGpuCompositor) options.add("--dan-hw-max1080")   // + "Numai SDR 1080p" (Dan 2026-12-27)
                if (sdrTonemap) options.add("--dan-tonemap=1")
                // Dan (2026-11-22, 1B): gles2 cerut DOAR pentru conversie (motorul HW oprit) ->
                // filmele sigur SDR merg pe calea directa, ca pe setarea HDR (opengl/display.c).
                if (sdrTonemap && !hwModule && !danGpuCompositor) options.add("--dan-tonemap-only")
                // Dan (2026-11-28): cu "Compozitor video pe placa grafica" filmul sigur SDR ramane pe gles2
                // (fara negrul de pe Shield), dar ocoleste modulul de imagine dan_adjust (converter_android_adjust.c)
                // -> SDR/SDRD/SDRD2 tot nu ating filmele normale (pe Sony dan_adjust pe 4K SDR = sacadare).
                if (sdrTonemap && !hwModule && danGpuCompositor) options.add("--dan-adjust-sdr-skip")
                if (videoRange == "sdrd") {
                    options.add("--dan-sdrd-boost=1.3")
                    // TEST (analiza 2026-09-13, Tema/PLANURI/SDRD-highlight-rolloff-analiza-
                    // 2026-09-13.md): knee de protectie highlight-uri, DUPA boost, in acelasi
                    // mecanism de tonemap. 1.0 = dezactivat (identic fara knee). Prima valoare de
                    // test: 0.80. Schimbare la 0.70 = doar aceasta linie, fara recompilare nativa.
                    options.add("--dan-sdrd-knee=0.60")
                }
                if (videoRange == "sdrd2") {
                    // Copie completa a SDRD, cu propriile chei de instanta - pentru teste
                    // independente. TEST: boost=1.25, fara knee (1.0 = dezactivat).
                    options.add("--dan-sdrd2-boost=1.25")
                }
            } else if (danGpuCompositor) options.add("--vout=gles2,android_display,none")
            // Dan (2026-12-23): "Numai SDR" - filmul sigur SDR pe gles2 (ecran intreg si PIP), HDR pe afisajul original /
            // motorul PIP OpenGL (decizia in opengl/display.c, --dan-gles-sdr-only)
            else if (opengl == 2) { options.add("--vout=gles2,android_display,none"); options.add("--dan-gles-sdr-only") }
            else if (opengl == 1) options.add("--vout=gles2,none")
            else if (opengl == 0) options.add("--vout=android_display,none")

            // "Setari imagine" -> Format Culoare / Scalare Video. Trimise ca optiuni de INSTANTA
            // (nu per-media, care mor pe input_thread si nu ajung la vout_display). Se aplica DOAR
            // pe calea software / non-opaque a modulului "android_display"; "android-opaque"
            // (HW + direct rendering) le ignora complet (blocul din display.c:674 e gardat de
            // `if i_chroma != ANDROID_OPAQUE`) -> fara impact pe traseul HW. Ascunse din UI via
            // PreferenceVisibilityManager; codul si valorile raman, se pot reactiva.
            val chroma = pref.getString(KEY_CHROMA, "")
            if (!chroma.isNullOrEmpty()) options.add("--android-display-chroma=$chroma")
            val swscaleMode = pref.getString(KEY_SWSCALE_MODE, "2")
            if (swscaleMode != "2") options.add("--swscale-mode=$swscaleMode")

            options.add("--keystore")
            options.add(if (AndroidUtil.isMarshMallowOrLater) "file_crypt,none" else "file_plaintext,none")
            options.add("--keystore-file")
            options.add(File(context.getDir("keystore", Context.MODE_PRIVATE), "file").absolutePath)
            // Dan (2026-12-06): logul motorului VLC sub comutatorul DanDiag.VLC_LOG (oprit = --quiet: motorul nu scrie nimic,
            // fara incarcarea procesorului); diagnosticul nativ al clipirilor sub DanDiag.CLIP (--dan-diag-clip)
            options.add(if (org.videolan.tools.DanDiag.VLC_LOG) (if (verboseMode) "-vv" else "-v") else "--quiet")
            if (org.videolan.tools.DanDiag.CLIP) options.add("--dan-diag-clip")
            options.add("--sout-keep")

            val customOptions = pref.getString(KEY_CUSTOM_LIBVLC_OPTIONS, null)
            if (!customOptions.isNullOrEmpty()) {
                val optionsArray = customOptions.split("\\r?\\n".toRegex()).toTypedArray()
                if (optionsArray.isNotEmpty()) Collections.addAll(options, *optionsArray)
            }
            if (pref.getBoolean(KEY_PREFER_SMBV1, false))
                options.add("--smb-force-v1")
            if (!Settings.showTvUi) {
                val hstfDir = context.getDir("vlc", Context.MODE_PRIVATE)
                val hstfPath = "${hstfDir.absolutePath}/.share/hrtfs/dodeca_and_7channel_3DSL_HRTF.sofa"
                options.add("--hrtf-file")
                options.add(hstfPath)
            }
            if (pref.getBoolean(KEY_AUDIO_REPLAY_GAIN_ENABLE, false)) {
                options.add("--audio-replay-gain-mode=${pref.getString(KEY_AUDIO_REPLAY_GAIN_MODE, "track")}")
                options.add("--audio-replay-gain-preamp=${pref.getString(KEY_AUDIO_REPLAY_GAIN_PREAMP, "0.0")}")
                options.add("--audio-replay-gain-default=${pref.getString(KEY_AUDIO_REPLAY_GAIN_DEFAULT, "-7.0")}")
                if (pref.getBoolean(KEY_AUDIO_REPLAY_GAIN_PEAK_PROTECTION, true))
                    options.add("--audio-replay-gain-peak-protection")
                else
                    options.add("--no-audio-replay-gain-peak-protection")
            }
            val soundFontFile = getSoundFontFile(context)
            if (soundFontFile.exists()) {
                options.add("--soundfont=${soundFontFile.path}")
            }
            options.add("--preferred-resolution=${pref.getString(KEY_PREFERRED_RESOLUTION, "-1")!!}")
            if (BuildConfig.DEBUG) Log.d(this::class.java.simpleName, "VLC Options: ${options.joinToString(" ")}")
            return options
        }

    fun getSubtitleEncoding(pref: SharedPreferences): String {
        val encoding = pref.getString(KEY_SUBTITLE_TEXT_ENCODING, "") ?: ""
        if (encoding.isNotEmpty()) return encoding

        return when (java.util.Locale.getDefault().language) {
            "ro", "hu", "pl", "cs", "sk", "sl", "hr" -> "WINDOWS-1250"
            "ru", "be", "bg", "sr", "uk" -> "WINDOWS-1251"
            "el" -> "WINDOWS-1253"
            "tr" -> "WINDOWS-1254"
            "he" -> "WINDOWS-1255"
            "ar" -> "WINDOWS-1256"
            "lt", "lv", "et" -> "WINDOWS-1257"
            "vi" -> "WINDOWS-1258"
            else -> "" // Fallback to VLC default
        }
    }

    // Dan (2026-11-24): "Iesire audio" - o singura alegere din trei. Passthrough-ul vechi (bifa
    // audio_digital_output) e acum doar varianta "passthrough" si ramane in sincron cu ea.
    const val DAN_AUDIO_AUTO = "auto"
    const val DAN_AUDIO_STEREO = "stereo"
    const val DAN_AUDIO_PASSTHROUGH = "passthrough"

    /** Fara alegere salvata: cine avea bifa passthrough ramane pe passthrough, restul pe stereo
     *  (Dan, 2026-11-25: implicit Stereo, de siguranta - Automat doar ales explicit). */
    fun getDanAudioOutput(pref: SharedPreferences): String =
            pref.getString(org.videolan.tools.KEY_DAN_AUDIO_OUTPUT, null)
                    ?.takeIf { it == DAN_AUDIO_AUTO || it == DAN_AUDIO_STEREO || it == DAN_AUDIO_PASSTHROUGH }
                    ?: if (pref.getBoolean(KEY_AUDIO_DIGITAL_OUTPUT, false)) DAN_AUDIO_PASSTHROUGH else DAN_AUDIO_STEREO

    fun setDanAudioOutput(pref: SharedPreferences, mode: String) {
        pref.putSingle(org.videolan.tools.KEY_DAN_AUDIO_OUTPUT, mode)
        pref.putSingle(KEY_AUDIO_DIGITAL_OUTPUT, mode == DAN_AUDIO_PASSTHROUGH)
    }

    fun isAudioDigitalOutputEnabled(pref: SharedPreferences) = getDanAudioOutput(pref) == DAN_AUDIO_PASSTHROUGH

    fun setAudioDigitalOutputEnabled(pref: SharedPreferences, enabled: Boolean) {
        setDanAudioOutput(pref, if (enabled) DAN_AUDIO_PASSTHROUGH else DAN_AUDIO_STEREO)
    }

    fun getAout(pref: SharedPreferences): String? {
        var aout = -1
        try {
            aout = Integer.parseInt(pref.getString(KEY_AOUT, "-1")!!)
        } catch (ignored: NumberFormatException) {
        }

        val hwaout = org.videolan.vlc.VlcMigrationHelper.getAudioOutputFromDevice()
        if (hwaout == org.videolan.vlc.VlcMigrationHelper.AudioOutput.OPENSLES)
            aout = AOUT_OPENSLES

        return if (aout == AOUT_OPENSLES) "opensles" else if (aout == AOUT_AUDIOTRACK) "audiotrack" else null /* aaudio is the default */
    }

    private fun getDeblocking(deblocking: Int): Int {
        var ret = deblocking
        if (deblocking < 0) {
            val m = VLCUtil.getMachineSpecs() ?: return ret
            if (m.hasArmV6 && !m.hasArmV7 || m.hasMips)
                ret = 4
            else if (m.frequency >= 1200 && m.processors > 2)
                ret = 1
            else if (m.bogoMIPS >= 1200 && m.processors > 2) {
                ret = 1
                Log.d(TAG, "Used bogoMIPS due to lack of frequency info")
            } else
                ret = 3
        } else if (deblocking > 4) { // sanity check
            ret = 3
        }
        return ret
    }

    fun setMediaOptions(media: IMedia, context: Context, flags: Int, hasRenderer: Boolean, mw: MediaWrapper? = null) {
        val noHardwareAcceleration = (flags and MediaWrapper.MEDIA_NO_HWACCEL) != 0
        val forceHwOverride = (flags and 0x800) != 0
        val noVideo = (flags and MediaWrapper.MEDIA_VIDEO) == 0
        val paused = (flags and MediaWrapper.MEDIA_PAUSED) != 0
        var hardwareAcceleration = HW_ACCELERATION_DISABLED
        val prefs = Settings.getInstance(context)

        // Dan (2026-12-13): antetul video tinut minte (sesiune / biblioteca) - motorul il foloseste DOAR daca pista n-are altul
        org.videolan.resources.util.DanVideoHdrMemory.get(mw)?.let { media.addOption(":dan-video-hdr-in=$it") }

        // Dan Player Universal: Force a fast software parse to get REAL metadata (Independent of HW)
        if (!media.isParsed) {
            media.parse(IMedia.Parse.ParseLocal or IMedia.Parse.FetchLocal)
        }

        if (!noHardwareAcceleration) {
            try {
                hardwareAcceleration = Integer.parseInt(prefs.getString(KEY_HARDWARE_ACCELERATION, "-1")!!)
                // Dan (2026-12-07): "Accelerare hardware" scoasa din Setari - raman doar Auto (-1) si "Doar software" (0).
                // "Decodare" (1) / "Full" (2) salvate trec O DATA pe Auto (Full = Auto in codul nostru).
                if (hardwareAcceleration == HW_ACCELERATION_DECODING || hardwareAcceleration == HW_ACCELERATION_FULL) {
                    prefs.edit().putString(KEY_HARDWARE_ACCELERATION, "-1").apply()
                    hardwareAcceleration = HW_ACCELERATION_AUTOMATIC
                }
            } catch (ignored: NumberFormatException) {}
        }

        // Step 1: Initial decision based on global setting or existing flag
        var effectiveHW = (hardwareAcceleration != HW_ACCELERATION_DISABLED) && !noHardwareAcceleration

        // Step 2: Criterii redare pe pixeli. Dan (2026-11-22): decizia pe pixeli NU se mai ia aici
        // (cu dimensiunile din MediaLibrary, uneori 0x0 -> HW provizoriu -> "Vout TRAP" -> restart),
        // ci in decodor (mediacodec.c DanCriteriaWantsSW), la deschidere, cu codecul si dimensiunile
        // reale: daca regula spune SW, MediaCodec refuza si VLC alege imediat avcodec. Pragurile si
        // regulile sunt aceleasi (CodecHardwareManager.buildNativeThresholds). Aici raman doar
        // alegerile utilizatorului: setarea globala, SW manual / retry protection (noHardwareAcceleration).
        val codec = mw?.getMetaString(MediaWrapper.META_VIDEOTRACK)
        if (CodecHardwareManager.IS_SURGICAL_HW_CONTROL_ENABLED)
            media.addOption(":dan-hw-thresholds=" + CodecHardwareManager.buildNativeThresholds(context))
        // Dan (2026-11-25): bifa "Daca HW nu suporta rezolutia -> SW" (prima optiune a criteriilor).
        // Motorul (mediacodec.c) intreaba decodorul HW ales daca suporta rezolutia; daca nu -> SW.
        if (Settings.getInstance(context).getBoolean("dan_hw_size_check", true))
            media.addOption(":dan-hw-size-check")
        // Dan (2026-11-30): bifa "PIP SDR" - decodorul HW porneste de la cadrul-cheie (mediacodec.c DanBlockIsKey);
        // la trecerile PIP gles2 <-> ecran intreg nu mai cade pe SW. Bifa oprita = nimic adaugat.
        // Dan (2026-12-01): Setari -> "PIP View" - motoarele pe gles2 (PIP SDR / PIP SDR separat); la prima pornire si bifa veche.
        val danPipView = Settings.getInstance(context).getString("dan_pip_view", null)
                ?: if (Settings.getInstance(context).getBoolean("dan_pip_sdr_gles", false)) "pip_sdr" else "off"
        // Dan (2026-12-03): si "PIP SDR 2" - decodorul repornit (cu/fara cererea SDR) porneste de la cadrul-cheie
        if (danPipView == "pip_sdr" || danPipView == "pip_sdr_sep" || danPipView == "pip_sdr2")
            media.addOption(":dan-kf-wait")

        // Step 3: Apply Button Override (Absolute priority)
        if (forceHwOverride) {
            effectiveHW = true
            media.addOption(":dan-hw-override")   // motorul nu aplica pragurile
            Log.d("SurgicalCheck", "Button OVERRIDE detected. Forcing Hardware.")
        }

        // Dan Player Universal (mod "4", singurul mod cu formulă SAR rămas în meniu):
        // suprascrie SAR-ul de la decodor cu cel din fișier/container, și trimite
        // rezoluția reală a ecranului pentru canvas-ul de subtitrări (display.c
        // FixSubtitleFormat) - independent de ce raportează hardware-ul/boxul.
        val arModeForOptions = prefs.getString(KEY_AR_MODE, "4")
        if (arModeForOptions == "4") {
            media.addOption(":dan-universal-ar")
            try {
                val wm = context.getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager
                val display = wm?.defaultDisplay
                if (display != null) {
                    val dm = android.util.DisplayMetrics()
                    display.getRealMetrics(dm)
                    if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                        media.addOption(":dan-screen-width=${dm.widthPixels}")
                        media.addOption(":dan-screen-height=${dm.heightPixels}")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Dan Universal AR: failed to get screen metrics", e)
            }
        }

        // Apply final decision to media and wrapper
        val filters = mutableListOf<String>()
        // NOTE: the "adjust" (brightness/contrast/saturation/gamma/hue), "gradfun", "postproc"
        // and "sharpen" filters are intentionally NOT added here. They are applied live at runtime
        // via MediaPlayer.setVideoAdjust* / setVideoFilterEnabled / setVideoFilterFloat, so that
        // toggling an image filter never changes the playback path (it must not force
        // :no-mediacodec-dr or affect HW/SW selection). Per-media :video-filter options never
        // reached the vout anyway.

        if (filters.isNotEmpty()) {
            media.addOption(String.format(Locale.US, ":video-filter=%s", filters.joinToString(":")))
        }

        if (effectiveHW) {
            media.setHWDecoderEnabled(true, true)
            mw?.removeFlags(MediaWrapper.MEDIA_NO_HWACCEL)
            if (filters.isNotEmpty() || (hardwareAcceleration == HW_ACCELERATION_DECODING && !forceHwOverride)) {
                media.addOption(":no-mediacodec-dr")
                media.addOption(":no-omxil-dr")
            }
        } else {
            media.setHWDecoderEnabled(false, false)
            mw?.addFlags(MediaWrapper.MEDIA_NO_HWACCEL)

            // Step 4: Special Software filters (Deinterlace for MPEG-1/2)
            val normalizedCodec = codec?.let { CodecHardwareManager.normalizeCodec(it) }
            if (normalizedCodec == "mpeg2video") {
                val deinterlace = prefs.getBoolean(CodecHardwareManager.PREF_DEINTERLACE_MPEG2, false)
                if (deinterlace) {
                    filters.add("deinterlace")
                    val mode = prefs.getString(CodecHardwareManager.PREF_DEINTERLACE_MODE_MPEG2, "bob")
                    media.addOption(":deinterlace-mode=$mode")
                    Log.d("SurgicalCheck", "Deinterlace ENABLED (Software) for MPEG-2. Mode: $mode")
                }
            }
        }

        // Image adjust (brightness/contrast/saturation/gamma/hue) + sharpen-sigma are applied live
        // via MediaPlayer.setVideoAdjust* / setVideoFilterFloat from VideoPlayerActivity, not as
        // per-media options here (per-media options die on the input_thread object).

        // postproc quality: the module already defaults to PP_QUALITY_MAX, and postproc is now
        // enabled live via MediaPlayer.setVideoFilterEnabled, not as a per-media option.

        val deblocking = prefs.getString(KEY_DEBLOCKING, "-1")
        if (deblocking != "-1") media.addOption(":avcodec-skiploopfilter=$deblocking")

        // swscale-mode / chroma (android-display-chroma): NU se trimit per-media - mureau pe
        // input_thread fara sa ajunga la vout_display. Acum sunt optiuni de instanta LibVLC in
        // libOptions (vezi mai sus), aplicate la crearea/recrearea instantei. Nota ARM: pentru
        // I420->RGB32 convertoarele NEON (prioritate 250) sunt de obicei alese in locul lui
        // swscale (150), deci swscale-mode poate avea efect mic/nul pe aceasta platforma.

        Log.d("SurgicalCheck", "Final decision for ${mw?.title}: HW=$effectiveHW")

        if (noVideo) media.addOption(":no-video")
        if (paused) media.addOption(":start-paused")
        if (!prefs.getBoolean(KEY_SUBTITLES_AUTOLOAD, true)) media.addOption(":sub-language=none")

        if (hasRenderer) {
            media.addOption(":sout-chromecast-audio-passthrough=" + prefs.getBoolean(KEY_CASTING_PASSTHROUGH, true))
            media.addOption(":sout-chromecast-conversion-quality=" + prefs.getString(KEY_CASTING_QUALITY, "2")!!)
        }
    }

    fun getEqualizerEnabledState(context: Context): Boolean {
        return Settings.getInstance(context).getBoolean("equalizer_enabled", false)
    }

    /** Dan (2026-12-12 / 2026-12-17): bifa "GLES 3" se poate folosi doar daca GLES 3 MERGE pe aparat - nu doar declarat.
     *  O singura data (prima pornire a motorului, inainte de primul film): se creeaza de proba un context GLES 3, ca in
     *  motor (egl.c), si se verifica versiunea raspunsa. Rezultatul se tine minte; nu se mai schimba intre filme.
     *  Daca proba blocheaza / inchide aplicatia, la pornirea urmatoare se considera refuzat (nu se mai incearca). */
    @Volatile private var danGles3Rez: Boolean? = null
    @JvmStatic @Synchronized fun danHasGles3(context: Context): Boolean {
        danGles3Rez?.let { return it }
        val prefs = Settings.getInstance(context)
        val stare = prefs.getInt(DAN_GLES3_TEST, 0)
        if (org.videolan.tools.DanDiag.ENABLED) android.util.Log.d("DAN_GLES3", "stare salvata=$stare")
        when (stare) {
            1 -> { danGles3Rez = true; return true }
            2, 3 -> { danGles3Rez = false; return false }   // 3 = proba a inceput si nu s-a terminat (aplicatia a cazut) -> refuzat
        }
        prefs.edit().putInt(DAN_GLES3_TEST, 3).commit()
        val ok = try {
            (context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).deviceConfigurationInfo.reqGlEsVersion >= 0x30000
                    && danGles3Proba()
        } catch (e: Throwable) { false }
        prefs.edit().putInt(DAN_GLES3_TEST, if (ok) 1 else 2).commit()
        if (org.videolan.tools.DanDiag.ENABLED) android.util.Log.d("DAN_GLES3", "proba GLES 3: ${if (ok) "MERGE" else "REFUZAT"}")
        danGles3Rez = ok
        return ok
    }

    /** Dan (2026-12-26): "Calitate GLES" / PIP = glisor 10-100 %, implicit 99 % (Dan 2026-12-29; din 27.12 era 70); pana la prima miscare preia alegerea din lista veche */
    fun danGlesPipPercent(pref: android.content.SharedPreferences): Int =
            if (pref.contains("dan_gles_pip_pct")) pref.getInt("dan_gles_pip_pct", 99)
            else pref.getString("dan_gles_pip", "99")?.toIntOrNull() ?: 99

    /** "Calitate GLES" / Full Screen = glisor 50-100 %; pana la prima miscare preia limita din lista veche (720p pe 1080 = 67 %) */
    fun danGlesFullPercent(context: Context, pref: android.content.SharedPreferences): Int {
        if (pref.contains("dan_gles_full_pct")) return pref.getInt("dan_gles_full_pct", 100)
        val old = pref.getString("dan_gles_full", null)?.toIntOrNull() ?: return 100
        val short = context.resources.displayMetrics.let { minOf(it.widthPixels, it.heightPixels) }.coerceAtLeast(1)
        return ((old * 100 + short / 2) / short).coerceIn(50, 100)
    }

    private const val DAN_GLES3_TEST = "dan_gles3_test"   // 0 netestat, 1 merge, 2 refuzat, 3 proba neterminata

    private fun danGles3Proba(): Boolean {
        val dpy = android.opengl.EGL14.eglGetDisplay(android.opengl.EGL14.EGL_DEFAULT_DISPLAY)
        if (dpy == android.opengl.EGL14.EGL_NO_DISPLAY) return false
        val ver = IntArray(2)
        if (!android.opengl.EGL14.eglInitialize(dpy, ver, 0, ver, 1)) return false
        var ctx = android.opengl.EGL14.EGL_NO_CONTEXT
        var surf = android.opengl.EGL14.EGL_NO_SURFACE
        // contextul care era activ pe acest fir inainte de proba (de obicei niciunul) - se pune la loc dupa
        val prevCtx = android.opengl.EGL14.eglGetCurrentContext()
        val prevDraw = android.opengl.EGL14.eglGetCurrentSurface(android.opengl.EGL14.EGL_DRAW)
        val prevRead = android.opengl.EGL14.eglGetCurrentSurface(android.opengl.EGL14.EGL_READ)
        try {
            val cfgAttr = intArrayOf(
                android.opengl.EGL14.EGL_RED_SIZE, 5, android.opengl.EGL14.EGL_GREEN_SIZE, 5, android.opengl.EGL14.EGL_BLUE_SIZE, 5,
                android.opengl.EGL14.EGL_RENDERABLE_TYPE, 0x0040 /* EGL_OPENGL_ES3_BIT_KHR */,
                android.opengl.EGL14.EGL_SURFACE_TYPE, android.opengl.EGL14.EGL_PBUFFER_BIT,
                android.opengl.EGL14.EGL_NONE)
            val cfgs = arrayOfNulls<android.opengl.EGLConfig>(1)
            val n = IntArray(1)
            if (!android.opengl.EGL14.eglChooseConfig(dpy, cfgAttr, 0, cfgs, 0, 1, n, 0) || n[0] < 1 || cfgs[0] == null) return false
            ctx = android.opengl.EGL14.eglCreateContext(dpy, cfgs[0], android.opengl.EGL14.EGL_NO_CONTEXT,
                    intArrayOf(android.opengl.EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, android.opengl.EGL14.EGL_NONE), 0)
            if (ctx == android.opengl.EGL14.EGL_NO_CONTEXT) return false
            surf = android.opengl.EGL14.eglCreatePbufferSurface(dpy, cfgs[0],
                    intArrayOf(android.opengl.EGL14.EGL_WIDTH, 1, android.opengl.EGL14.EGL_HEIGHT, 1, android.opengl.EGL14.EGL_NONE), 0)
            if (surf == android.opengl.EGL14.EGL_NO_SURFACE) return false
            if (!android.opengl.EGL14.eglMakeCurrent(dpy, surf, surf, ctx)) return false
            val glVer = android.opengl.GLES20.glGetString(android.opengl.GLES20.GL_VERSION) ?: ""
            if (org.videolan.tools.DanDiag.ENABLED) android.util.Log.d("DAN_GLES3", "GL_VERSION=$glVer")
            return glVer.startsWith("OpenGL ES 3")
        } finally {
            if (prevCtx != android.opengl.EGL14.EGL_NO_CONTEXT) android.opengl.EGL14.eglMakeCurrent(dpy, prevDraw, prevRead, prevCtx)
            else android.opengl.EGL14.eglMakeCurrent(dpy, android.opengl.EGL14.EGL_NO_SURFACE, android.opengl.EGL14.EGL_NO_SURFACE, android.opengl.EGL14.EGL_NO_CONTEXT)
            if (surf != android.opengl.EGL14.EGL_NO_SURFACE) android.opengl.EGL14.eglDestroySurface(dpy, surf)
            if (ctx != android.opengl.EGL14.EGL_NO_CONTEXT) android.opengl.EGL14.eglDestroyContext(dpy, ctx)
        }
    }

    fun getSoundFontFile(context: Context)= File( context.getDir("soundfont", Context.MODE_PRIVATE)!!.path+"/soundfont.sf2")
}
