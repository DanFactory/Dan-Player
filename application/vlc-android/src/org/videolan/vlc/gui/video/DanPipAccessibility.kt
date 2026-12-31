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

package org.videolan.vlc.gui.video

import android.content.Context
import android.view.View
import android.view.ViewStub

/**
 * Dan (2026-12-28): priza pentru modulul OPTIONAL de accesibilitate al ferestrei PIP (application/pip-accessibility).
 *
 * Implicit modulul NU e in pachet: [module] = null si PopupManager merge fara accesibilitate (tastele din
 * "Control PIP extern"). Cum se reactiveaza: application/pip-accessibility/README.md
 */
interface DanPipAccessibility {
    /** Serviciul "Dan player PIP" e activat de utilizator in Setari -> Accesibilitate? */
    fun isEnabled(context: Context): Boolean

    /** Randul "accesibilitate" din meniul PIP (ascuns la inceput). null = device-ul nu are ecranul de Accesibilitate. */
    fun createMenuRow(stub: ViewStub, beforeOpen: () -> Unit): View?

    /** Mesajul "activeaza Dan player PIP in accesibilitate" de sub fereastra PIP. */
    fun enableHint(context: Context): CharSequence

    fun startObserving(context: Context, changed: () -> Unit)
    fun stopObserving(context: Context)

    companion object {
        private const val MODULE_CLASS = "org.videolan.vlc.pipaccessibility.DanPipAccessibilityModule"

        /** Cautat dupa nume: programul nu depinde de modul la compilare. */
        val module: DanPipAccessibility? by lazy {
            try {
                Class.forName(MODULE_CLASS).getDeclaredConstructor().newInstance() as DanPipAccessibility
            } catch (e: ClassNotFoundException) {
                null
            }
        }
    }
}
