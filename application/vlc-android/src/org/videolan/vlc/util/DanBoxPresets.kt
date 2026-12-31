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

import android.content.Context
import android.os.Build
import android.util.Log
import org.json.JSONObject
import org.videolan.tools.Settings
import org.videolan.vlc.R

/**
 * Dan (2026-12-05): recunoasterea box-ului la PRIMA INSTALARE + setarile aplicate o singura data.
 *
 * - Lista box-urilor: res/raw/dan_box_list.json (model + nume intern + presetari).
 * - Presetarea unui box se aplica DOAR daca se potrivesc AMBELE, exact: Build.MODEL + Build.DEVICE.
 *   Altfel (doar unul sau niciunul) = setarile universale.
 * - Universal: pe BOX (DanHdrUi.isBox) PIP View = PIP SDR 2; pe televizor ramane oprit.
 * - Doar la instalare NOUA (nu la actualizare) si o singura data; apoi Dan schimba orice din Setari.
 */
object DanBoxPresets {
    private const val TAG = "VLC/DanBoxPresets"
    private const val KEY_DONE = "dan_box_presets_done"
    private const val KEY_TOUCH_GL_DONE = "dan_touch_gl_auto_done"
    const val KEY_RECOGNIZED = "dan_box_recognized"

    fun applyOnFirstInstall(context: Context) {
        val prefs = Settings.getInstance(context)
        // Dan (2026-12-29): telefon/tableta - OpenGL = "Automat"; o singura data si la instalarile existente, unde valoarea de
        // box ("Numai SDR") a fost pusa de program
        if (!org.videolan.resources.AndroidDevices.isTv && !prefs.getBoolean(KEY_TOUCH_GL_DONE, false)) {
            val e = prefs.edit().putBoolean(KEY_TOUCH_GL_DONE, true)
            if (prefs.getString(org.videolan.tools.KEY_OPENGL, null) == "2") e.putString(org.videolan.tools.KEY_OPENGL, "-1")
            e.commit()
        }
        if (prefs.getBoolean(KEY_DONE, false)) return
        val freshInstall = try {
            val pi = context.packageManager.getPackageInfo(context.packageName, 0)
            pi.firstInstallTime == pi.lastUpdateTime
        } catch (e: Exception) { false }
        if (!freshInstall) {
            // actualizare peste o instalare existenta: setarile utilizatorului raman neatinse
            prefs.edit().putBoolean(KEY_DONE, true).apply()
            Log.i(TAG, "actualizare (nu instalare noua) - nimic aplicat")
            return
        }
        applyNow(context)
    }

    /** Dan (2026-12-20): "Reset setari" - presetarile se pun din nou, ca la o instalare noua (fara verificarea instalarii). */
    fun applyAfterReset(context: Context) = applyNow(context)

    private fun applyNow(context: Context) {
        val prefs = Settings.getInstance(context)
        val editor = prefs.edit()
        // universal: pe box PIP View = PIP SDR 2 (televizor: oprit, implicit); box-ul care NU e in lista -> "Generic Box" (mai jos)
        val isBox = DanHdrUi.isBox
        // Dan (2026-12-06): universal, la instalare noua (Setari -> Carduri si miniaturi): "Miniaturi vectoriale" si
        // "Carduri History vectoriale" debifate, "Rezolutie miniaturi" 160 px
        if (!prefs.contains(org.videolan.tools.KEY_DAN_VECTOR_THUMBS)) editor.putBoolean(org.videolan.tools.KEY_DAN_VECTOR_THUMBS, false)
        if (!prefs.contains(org.videolan.tools.KEY_DAN_VECTOR_HISTORY_CARDS)) editor.putBoolean(org.videolan.tools.KEY_DAN_VECTOR_HISTORY_CARDS, false)
        if (!prefs.contains(org.videolan.tools.KEY_DAN_THUMB_WIDTH)) editor.putInt(org.videolan.tools.KEY_DAN_THUMB_WIDTH, 160)
        // Dan (2026-12-27): universal, la instalare noua si la Reset: OpenGL = "Numai SDR 1080p" ("2"). Instalarile existente raman cum sunt.
        // Dan (2026-12-29): pe telefon/tableta = "Automat"
        editor.putString(org.videolan.tools.KEY_OPENGL, if (org.videolan.resources.AndroidDevices.isTv) "2" else "-1")
        // per box: AMBELE exacte (model + nume intern)
        var recognized = ""
        try {
            val json = context.resources.openRawResource(R.raw.dan_box_list).bufferedReader().use { it.readText() }
            val boxes = JSONObject(json).getJSONArray("boxes")
            for (i in 0 until boxes.length()) {
                val b = boxes.getJSONObject(i)
                if (b.optString("model") == Build.MODEL && b.optString("device") == Build.DEVICE) {
                    recognized = b.optString("name")
                    val presets = b.optJSONObject("presets") ?: JSONObject()
                    for (key in presets.keys()) {
                        when (val v = presets.get(key)) {
                            is Boolean -> editor.putBoolean(key, v)
                            is Int -> editor.putInt(key, v)
                            is Long -> editor.putLong(key, v)
                            is Double -> editor.putFloat(key, v.toFloat())
                            else -> editor.putString(key, v.toString())
                        }
                    }
                    break
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "lista box-urilor nu a putut fi citita", e)
        }
        // Dan (2026-12-22): box din lista -> presetarile lui (fara PIP View in ele: PIP SDR 2, ca pana acum); box care NU e in
        // lista -> randul "Generic Box" din Dispozitive suportate: Open GL PIP (pip_sdr) + Subtitrari in PIP Da. Televizorul
        // ramane pe "Generic TV" (PIP View oprit, Subtitrari in PIP Da - implicitele). Se schimba apoi direct din acel rand.
        if (isBox && prefs.getString("dan_pip_view", null) == null) {
            val presetPip = try {
                if (recognized.isEmpty()) null else {
                    val boxes = JSONObject(context.resources.openRawResource(R.raw.dan_box_list).bufferedReader().use { it.readText() }).getJSONArray("boxes")
                    (0 until boxes.length()).map { boxes.getJSONObject(it) }.firstOrNull { it.optString("name") == recognized }
                            ?.optJSONObject("presets")?.optString("dan_pip_view", "")?.takeIf { it.isNotEmpty() }
                }
            } catch (e: Exception) { null }
            if (presetPip == null) editor.putString("dan_pip_view", if (recognized.isEmpty()) "pip_sdr" else "pip_sdr2")
        }
        if (isBox && recognized.isEmpty()) editor.putBoolean("dan_subs_in_pip", true)
        editor.putString(KEY_RECOGNIZED, recognized).putBoolean(KEY_DONE, true).apply()
        Log.i(TAG, "instalare noua: model='${Build.MODEL}' nume intern='${Build.DEVICE}' box=$isBox -> " +
                (if (recognized.isNotEmpty()) "recunoscut: $recognized" else "nerecunoscut - setari universale"))
    }

    /** Dan (2026-12-12): Setari -> "Dispozitive suportate" - un rand: nume, PIP View si "Subtitrari in PIP" RECOMANDATE
     *  (presetarea listei = ce primeste box-ul la instalare). here = box-ul pe care ruleaza aplicatia; pentru el se dau si
     *  valorile REALE de acum (cur*). Criteriile de recunoastere raman INTERNE (in lista), nu se afiseaza. */
    data class DeviceRow(val name: String, val here: Boolean,
                         val recPipKey: String, val recSubs: Boolean,
                         val curPipKey: String, val curSubs: Boolean)

    // Dan (2026-12-13): numele modurilor din textele traduse (aceleasi ca in PIP View), nu scrise in cod
    private val PIP_NAME_RES = mapOf("off" to org.videolan.resources.R.string.dan_pip_view_off,
            "pip_sdr" to org.videolan.resources.R.string.dan_pip_view_pip_sdr,
            "pip_sdr_sep" to org.videolan.resources.R.string.dan_pip_view_pip_sdr_sep,
            "tex_sdr" to org.videolan.resources.R.string.dan_pip_view_tex_sdr,
            "tex_sdr_sep" to org.videolan.resources.R.string.dan_pip_view_tex_sdr_sep,
            "pip_sdr2" to org.videolan.resources.R.string.dan_pip_view_pip_sdr2)
    fun pipName(context: Context, key: String): String =
            if (key.isEmpty()) "—" else PIP_NAME_RES[key]?.let { context.getString(it) } ?: key

    fun deviceRows(context: Context): List<DeviceRow> {
        val rows = ArrayList<DeviceRow>()
        try {
            val json = context.resources.openRawResource(R.raw.dan_box_list).bufferedReader().use { it.readText() }
            val boxes = JSONObject(json).getJSONArray("boxes")
            val prefs = Settings.getInstance(context)
            for (i in 0 until boxes.length()) {
                val b = boxes.getJSONObject(i)
                val p = b.optJSONObject("presets") ?: JSONObject()
                // Dan (2026-12-12): "rec" = recomandarea din tabel, cand difera de ce se pune la instalare ("presets")
                val r = b.optJSONObject("rec") ?: JSONObject()
                val recPip = r.optString("dan_pip_view", p.optString("dan_pip_view", ""))
                val recSubs = r.optBoolean("dan_subs_in_pip", p.optBoolean("dan_subs_in_pip", true))   // implicit: subtitrari in PIP
                val here = b.optString("model") == Build.MODEL && b.optString("device") == Build.DEVICE
                val curPip = if (here) prefs.getString("dan_pip_view", null) ?: recPip else recPip
                val curSubs = if (here) prefs.getBoolean("dan_subs_in_pip", true) else recSubs
                rows.add(DeviceRow(b.optString("name"), here, recPip, recSubs, curPip, curSubs))
            }
        } catch (e: Exception) {
            Log.w(TAG, "lista box-urilor nu a putut fi citita", e)
        }
        // Dan (2026-12-13): PRIMUL rand, mereu: "Generic TV", cu setarile universale de televizor din applyOnFirstInstall:
        // PIP View oprit (implicit), Subtitrari in PIP Da (implicit). E randul aparatului curent doar pe un televizor cu
        // Android (nu box) pe care niciun box din lista nu s-a potrivit.
        run {
            val prefs = Settings.getInstance(context)
            val here = !DanHdrUi.isBox && rows.none { it.here }
            val curPip = if (here) prefs.getString("dan_pip_view", null) ?: "off" else "off"
            val curSubs = if (here) prefs.getBoolean("dan_subs_in_pip", true) else true
            rows.add(0, DeviceRow("Generic TV", here, "off", true, curPip, curSubs))
        }
        // Dan (2026-12-22): al DOILEA rand, mereu: "Generic Box" - Open GL PIP (pip_sdr), Subtitrari in PIP Da. E randul
        // aparatului curent pe un box pe care niciun box din lista nu s-a potrivit.
        run {
            val prefs = Settings.getInstance(context)
            val here = DanHdrUi.isBox && rows.none { it.here }
            val curPip = if (here) prefs.getString("dan_pip_view", null) ?: "pip_sdr" else "pip_sdr"
            val curSubs = if (here) prefs.getBoolean("dan_subs_in_pip", true) else true
            rows.add(1, DeviceRow("Generic Box", here, "pip_sdr", true, curPip, curSubs))
        }
        return rows
    }

    fun tableRows(context: Context): List<Triple<String, String, String>> {
        val rows = ArrayList<Triple<String, String, String>>()
        try {
            val json = context.resources.openRawResource(R.raw.dan_box_list).bufferedReader().use { it.readText() }
            val boxes = JSONObject(json).getJSONArray("boxes")
            for (i in 0 until boxes.length()) {
                val b = boxes.getJSONObject(i)
                val p = b.optJSONObject("presets") ?: JSONObject()
                // Dan (2026-12-06): box-ul pe care rulam = setarile REALE (cum le-a lasat/schimbat utilizatorul);
                // celelalte = ce primesc la instalare (PIP View din lista, HDR din lista sau universal HDR)
                val here = b.optString("model") == Build.MODEL && b.optString("device") == Build.DEVICE
                val prefs = Settings.getInstance(context)
                val pipKey = if (here) prefs.getString("dan_pip_view", null) ?: p.optString("dan_pip_view", "")
                             else p.optString("dan_pip_view", "")
                val pip = pipName(context, pipKey)
                val rangeKey = if (here) prefs.getString("video_range_dummy", "") ?: ""
                               else p.optString("video_range_dummy", "")
                val hdr = when (rangeKey) { "sdr", "sdrd", "sdrd2", "709" -> "SDR"; else -> "HDR" }   // Dan 06.12: meniul HDR / SDR
                rows.add(Triple(b.optString("name"), pip, hdr))
            }
        } catch (e: Exception) {
            Log.w(TAG, "lista box-urilor nu a putut fi citita", e)
        }
        return rows
    }
}
