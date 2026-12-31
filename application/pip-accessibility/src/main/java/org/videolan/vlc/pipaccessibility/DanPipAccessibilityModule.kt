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

package org.videolan.vlc.pipaccessibility

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewStub
import android.widget.TextView
import org.videolan.vlc.DanPipAccessibilityService
import org.videolan.vlc.gui.video.DanPipAccessibility

/**
 * Dan (2026-12-28): partea vizibila a modulului de accesibilitate, mutata neschimbata din PopupManager: randul
 * "accesibilitate" din meniul PIP si mesajul "activeaza Dan player PIP in accesibilitate".
 * Creata prin numele clasei (DanPipAccessibility.module) - nu redenumi si nu muta clasa.
 */
class DanPipAccessibilityModule : DanPipAccessibility {

    private var observer: android.database.ContentObserver? = null

    override fun startObserving(context: Context, changed: () -> Unit) {
        stopObserving(context)
        observer = object : android.database.ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = changed()
        }.also {
            context.contentResolver.registerContentObserver(
                    android.provider.Settings.Secure.getUriFor(android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
                    false, it)
        }
    }

    override fun stopObserving(context: Context) {
        observer?.let { context.contentResolver.unregisterContentObserver(it) }
        observer = null
    }

    override fun createMenuRow(stub: ViewStub, beforeOpen: () -> Unit): View? {
        // Eticheta vine chiar de la sistem (deci e deja tradusa in limba device-ului), scrisa cu litere mici. Daca
        // device-ul nu are ecranul respectiv, randul nu apare deloc.
        val label = systemLabel(stub.context) ?: return null
        stub.layoutResource = R.layout.dan_pip_accessibility_row
        return (stub.inflate() as TextView).apply {
            text = label
            visibility = View.GONE
            setOnClickListener {
                beforeOpen()
                openSettings(context.applicationContext)
            }
        }
    }

    // Randul exista doar daca ecranul exista, dar pastram try/catch - pe unele device-uri TV intentia poate fi respinsa oricum.
    private fun openSettings(service: Context) {
        try {
            // Dan (2026-12-27): Shield nu are activitate de accesibilitate - cererea ajunge la un ecran gol al sistemului
            // (frameworkpackagestubs). Atunci: mesaj + ecranul principal de Setari.
            val access = Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
            val stub = service.packageManager.resolveActivity(access, 0)?.activityInfo?.packageName?.endsWith("frameworkpackagestubs") == true
            if (stub) android.widget.Toast.makeText(service, org.videolan.vlc.R.string.dan_no_direct_open, android.widget.Toast.LENGTH_LONG).show()
            service.startActivity((if (stub) Intent(android.provider.Settings.ACTION_SETTINGS) else access)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Log.w("VLC/PipAccessibility", "Nu s-a putut deschide ecranul de accesibilitate", e)
        }
    }

    // Dan (2026-09-20): eticheta ecranului de Accesibilitate, luata de la sistem (tradusa
    // automat), cu litere mici. null = device-ul nu are acel ecran, deci randul nu se afiseaza.
    private fun systemLabel(service: Context): String? {
        val pm = service.packageManager
        val info = pm.resolveActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS), 0)
                ?: return null
        // Dan (2026-09-20, corectie): loadLabel() da eticheta ACTIVITATII, adica "Setari" - gresit.
        // Textul corect e chiar sirul sectiunii de Accesibilitate din pachetul de Setari al
        // sistemului, deci apare exact ca in meniul Android, tradus.
        val pkg = info.activityInfo?.packageName
        if (pkg != null) runCatching {
            val res = pm.getResourcesForApplication(pkg)
            for (name in arrayOf("accessibility_settings", "accessibility_settings_title",
                    "accessibility_menu_title", "accessibility_category_title")) {
                val id = res.getIdentifier(name, "string", pkg)
                if (id != 0) {
                    val s = res.getString(id)
                    if (s.isNotBlank()) return s.lowercase()
                }
            }
        }
        // Dan (2026-09-20, corectie): rezerva NU mai e eticheta activitatii. Pe unele ROM-uri de
        // TV (confirmat pe Xiaomi MiTV) pachetul com.android.tv.settings nu are niciunul dintre
        // sirurile de mai sus, iar eticheta activitatii e literal "Setari" - cuvant gresit si
        // derutant in meniul ferestrei. Cand sistemul nu ne da cuvantul lui, folosim propriul
        // text tradus. Acolo unde sirul sistemului exista (ex. Google TV Streamer), nu se
        // schimba nimic - acela are prioritate.
        return service.getString(R.string.dan_pip_accessibility_fallback).lowercase()
    }

    // Dan (2026-11-21): serviciul "Dan player PIP" e activat in Setari -> Accesibilitate?
    override fun isEnabled(service: Context): Boolean {
        val enabled = android.provider.Settings.Secure.getString(service.contentResolver,
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return enabled.split(':').any {
            val cn = android.content.ComponentName.unflattenFromString(it)
            cn != null && cn.packageName == service.packageName &&
                    cn.className == DanPipAccessibilityService::class.java.name
        }
    }

    override fun enableHint(service: Context): CharSequence {
        val acc = systemLabel(service)
                ?: service.getString(R.string.dan_pip_accessibility_fallback).lowercase()
        val full = service.getString(R.string.dan_pip_enable_hint,
                service.getString(R.string.dan_pip_accessibility_label), acc)
        val text = android.text.SpannableString(full)
        val start = full.lastIndexOf(acc)
        if (start >= 0) text.setSpan(android.text.style.ForegroundColorSpan(0xFF1565C0.toInt()),
                start, start + acc.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return text
    }
}
