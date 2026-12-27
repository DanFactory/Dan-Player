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

import android.os.Bundle
import org.videolan.television.R
import org.videolan.television.ui.browser.BaseTvActivity

class ThemesActivity : BaseTvActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        // Orientarea e setata centralizat in BaseTvActivity.onCreate() - vezi acolo.
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_themes_tv)
    }

    override fun refresh() {
        // Handled by fragment
    }
}
