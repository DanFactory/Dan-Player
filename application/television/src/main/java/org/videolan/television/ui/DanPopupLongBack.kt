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

import android.app.Activity
import android.content.Context
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.PopupWindow
import org.videolan.television.ui.browser.BaseTvActivity

/**
 * Dan (2026-12-20): BACK tinut apasat cu un pop-up de la butoane deschis. Pop-up-ul e o fereastra separata: tastele
 * ajung la el, ecranul din spate nu afla de apasarea lunga. Aici: la prima repetare a lui BACK pop-up-ul se inchide si
 * se face exact BACK-ul lung al ecranului din spate (BaseTvActivity.danLongBack). BACK scurt neschimbat (inchide
 * pop-up-ul - il face fereastra pop-up-ului, apasarea scurta nu ajunge aici).
 */
object DanPopupLongBack {
    /** Acelasi pop-up ca PopupWindow(content, WRAP_CONTENT, WRAP_CONTENT, true), cu BACK lung. [onBack] (optional) = true ->
     *  BACK-ul e folosit de continut (ex. renuntarea la "Sterge"), pop-up-ul ramane deschis. */
    fun create(activity: Activity, content: View, onBack: (() -> Boolean)? = null): PopupWindow {
        val frame = LongBackFrame(activity)
        frame.onBack = onBack
        frame.addView(content)
        val popup = PopupWindow(frame, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true)
        frame.onLongBack = {
            popup.dismiss()
            (activity as? BaseTvActivity)?.takeIf { !it.isFinishing }?.danLongBack()
        }
        return popup
    }

    private class LongBackFrame(context: Context) : FrameLayout(context) {
        var onLongBack: (() -> Unit)? = null
        private var fired = false
        var onBack: (() -> Boolean)? = null
        private var swallow = false

        // inainte ca fereastra pop-up-ului sa vada BACK (ea il ia pentru inchidere)
        override fun dispatchKeyEventPreIme(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) swallow = onBack?.invoke() == true
                if (swallow) return true
            }
            return super.dispatchKeyEventPreIme(event)
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                // Apasarea (repetarea 0) o tine fereastra pop-up-ului; aici ajung doar repetarile (tasta tinuta)
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount > 0) {
                    if (!fired) { fired = true; onLongBack?.invoke() }
                    return true
                }
                if (fired) return true
            }
            return super.dispatchKeyEvent(event)
        }
    }
}
