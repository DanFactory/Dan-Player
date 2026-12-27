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

package org.videolan.vlc.gui.view

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatTextView

/**
 * Dan (2026-11-23): textul de sub imaginea ferestrei PIP (popup_double_back_hint).
 *
 * Fereastra PIP e normal ne-focusabila (FLAG_NOT_FOCUSABLE), deci textul lung derula (marquee pornit
 * prin isSelected). La deschiderea meniului ferestrei, PopupLayout scoate temporar flag-ul ->
 * fereastra primeste focus; la inchiderea meniului il pierde, iar TextView opreste AUTOMAT marquee-ul
 * la pierderea focusului ferestrei (onWindowFocusChanged(false) -> stopMarquee) si nimic nu-l mai
 * pornea. Aici pierderea focusului (ferestrei sau al View-ului) e ignorata pentru marquee, iar textul
 * ramane mereu "selectat". Textul scurt (accesibilitatea activata) incape in banda si nu deruleaza,
 * exact ca inainte - TextView deruleaza doar ce nu incape.
 */
class DanMarqueeTextView @JvmOverloads constructor(
        context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = android.R.attr.textViewStyle
) : AppCompatTextView(context, attrs, defStyleAttr) {

    init {
        isSelected = true
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        // pierderea focusului ferestrei NU mai opreste derularea
        if (hasWindowFocus) super.onWindowFocusChanged(true)
    }

    override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        if (focused) super.onFocusChanged(true, direction, previouslyFocusedRect)
    }

    // Prima deschidere: toate pornirile (init, isSelected din PopupManager, atasarea ferestrei)
    // au loc inainte de asezare, cu latimea 0, iar cu inaltime fixa (25dp) TextView nu mai
    // reincearca dupa ce primeste latimea. Comutarea selectiei e "schimbarea" la care porneste.
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && w != oldw) {
            super.setSelected(false)
            super.setSelected(true)
        }
    }

    override fun setSelected(selected: Boolean) {
        // ramane mereu selectat (derularea porneste si fara focus)
        super.setSelected(true)
    }
}
