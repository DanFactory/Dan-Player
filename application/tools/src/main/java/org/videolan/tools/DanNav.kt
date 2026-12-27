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

package org.videolan.tools

/**
 * Dan (2026-11-27): BACK lung -> pagina principala si din ecranele care NU sunt BaseTvActivity (ex.
 * egalizatorul, EqualizerSettingsActivity din vlc-android). Ecranul cere, se inchide, iar primul
 * BaseTvActivity care revine continua cascada spre Home (BaseTvActivity.onResume).
 */
object DanNav {
    @Volatile var closeToHomeRequested = false
}
