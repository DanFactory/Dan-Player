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

package org.videolan.television.ui

import android.content.Context
import android.text.format.DateFormat
import android.util.AttributeSet
import android.widget.TextClock

/**
 * Dan (2026-12-13): data din colțul paginilor (Home, Setări, Teme) cu așezarea corectă pentru limba aplicației
 * (ex. chineză 2026年12月13日, germană 13. Dez. 2026, română 13 dec. 2026), în locul ordinii fixe "d MMM yyyy".
 * Ordinea o dă sistemul (getBestDateTimePattern) pentru limba aleasă în aplicație.
 */
class DanDateClock @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : TextClock(context, attrs) {
    init {
        val locale = androidx.core.os.ConfigurationCompat.getLocales(context.resources.configuration)[0] ?: java.util.Locale.getDefault()
        val pattern = DateFormat.getBestDateTimePattern(locale, "dMMMyyyy")
        format12Hour = pattern
        format24Hour = pattern
    }
}
