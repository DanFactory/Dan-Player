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

package org.videolan.vlc.gui.helpers

import android.view.View
import org.videolan.tools.Settings

/**
 * Punctul UNIC prin care un view devine "element pe care se poate da click", indiferent daca
 * input-ul e D-pad (TV) sau touch (telefon/tableta).
 *
 * TV: view-ul e focusabil; daca [onFocus] e dat, se instaleaza listener-ul de
 * evidentiere/animatie, exact ca inainte.
 *
 * Telefon/tableta: view-ul nu e NICIODATA focusabil, deci View.onTouchEvent (ACTION_UP) nu mai
 * consuma prima atingere ca cerere de focus, iar performClick() se executa de la prima atingere.
 * [revealOnFocus] sunt view-uri care pe TV apar doar cand acest view are focus (alpha 0 -> 1): pe
 * touch raman vizibile permanent, altfel functia lor s-ar pierde (focusul real nu mai vine).
 *
 * NU inlocuieste click-ul: click-ul ramane un View.OnClickListener / android:onClick normal.
 */
fun View.setupDpadClickable(
        vararg revealOnFocus: View,
        onFocus: ((hasFocus: Boolean) -> Unit)? = null
) {
    if (Settings.device.isTv) {
        isFocusable = true
        if (onFocus != null) setOnFocusChangeListener { _, hasFocus -> onFocus(hasFocus) }
    } else {
        isFocusable = false
        isFocusableInTouchMode = false
        onFocusChangeListener = null
        revealOnFocus.forEach {
            it.alpha = 1f
            it.isFocusable = false
            it.isFocusableInTouchMode = false
            it.onFocusChangeListener = null
        }
    }
}

/**
 * Pentru cardurile din grid-urile Leanback (ImageCardView si echivalente).
 *
 * isFocusable ramane true si pe touch: GridLayoutManager-ul Leanback foloseste focusul copiilor
 * pentru aliniere si derulare orizontala/verticala a randurilor - daca l-am scoate complet, s-ar
 * strica derularea. Se scoate DOAR focusableInTouchMode (conditia exacta din regula
 * View.onTouchEvent ACTION_UP care inghite prima atingere ca cerere de focus).
 */
fun View.setupLeanbackCardFocus() {
    isFocusable = true
    isFocusableInTouchMode = Settings.device.isTv
}
