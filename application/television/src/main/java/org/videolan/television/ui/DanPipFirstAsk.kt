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
import android.app.Dialog
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ImageSpan
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.widget.LinearLayout
import android.widget.TextView
import org.videolan.resources.AndroidDevices
import org.videolan.television.ui.preferences.PreferencesPipControl
import org.videolan.tools.DAN_PIP_CONTROL_MUTE
import org.videolan.tools.DAN_PIP_CONTROL_HOME
import org.videolan.tools.DAN_PIP_CONTROL_VOLUME_2
import org.videolan.tools.DAN_PIP_CONTROL_VOLUME_OPPOSITE
import org.videolan.tools.DAN_PIP_LABEL_VOLUME_OPPOSITE
import org.videolan.tools.KEY_DAN_PIP_ASK_PENDING
import org.videolan.tools.KEY_DAN_PIP_CONTROL
import org.videolan.tools.KEY_DAN_PIP_EXIT_BACKGROUND
import org.videolan.tools.KEY_DAN_PIP_OUTSIDE
import org.videolan.tools.Settings

/**
 * Dan (2026-12-29): prima deschidere dupa o instalare noua (doar Android TV) - fereastra alba cu alegerea pentru PIP in afara
 * programului: PIP extern dezactivat / VOLUME+VOLUME- / VOLUME x2 / MUTE / HOME. Focusul e din prima pe varianta implicita a aparatului (televizor =
 * VOLUME+VOLUME-, box = HOME). Fiecare alegere se salveaza pe loc. Aceleasi chei ca "Control PIP extern".
 * V1.21: fereastra ingustata cu 40%, plus "Dublu BACK - versiunea Google Store", gri si neselectabil.
 * Dan (2026-12-31): o singura fereastra, direct cu optiunile (fara pasul cu text): "PIP extern dezactivat", "PIP extern in fundal",
 * apoi titlul "Controleaza Picture in Picture extern:" si comenzile, cu VOLUME x2 dupa VOLUME+VOLUME-. Toate semnele sunt patrate; alegerile NU inchid fereastra - se inchide cu OK (sau BACK).
 */
object DanPipFirstAsk {
    private const val OFF = "off"

    fun showIfNeeded(activity: Activity): Dialog? {
        val sp = Settings.getInstance(activity)
        if (!AndroidDevices.isAndroidTv || !sp.getBoolean(KEY_DAN_PIP_ASK_PENDING, false)) return null

        val d = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun text(size: Float, color: Int) = TextView(activity).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, size); setTextColor(color) }

        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(16), dp(28), dp(14))   // stransa pe inaltime: OK incape pe ecran
            background = GradientDrawable().apply { setColor(0xBFFFFFFF.toInt()); cornerRadius = 18 * d }
        }
        val start = PreferencesPipControl.current(activity)
        val focusFill = GradientDrawable().apply { setColor(DanButtonTheme.accentOrGreen(activity)); cornerRadius = 10 * d }
        val rows = ArrayList<Pair<String, TextView>>()
        /** patratul (bifat sau nu) + numele optiunii */
        fun option(row: TextView, on: Boolean, name: String): SpannableStringBuilder {
            val size = (row.textSize * 0.85f).toInt()
            val s = SpannableStringBuilder("x   ").append(name)
            s.setSpan(ImageSpan(CheckSquare(if (row.isFocused) Color.WHITE else DARK, on, d).apply { setBounds(0, 0, size, size) }, ImageSpan.ALIGN_BASELINE),
                    0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            return s
        }
        fun paint(row: TextView, value: String, checked: String) {
            val color = if (row.isFocused) Color.WHITE else DARK
            val name = when (value) {
                OFF -> activity.getString(org.videolan.resources.R.string.dan_pip_ask_off)
                DAN_PIP_CONTROL_VOLUME_OPPOSITE -> DAN_PIP_LABEL_VOLUME_OPPOSITE
                DAN_PIP_CONTROL_VOLUME_2 -> "VOLUME x2"   // ca in "Control PIP extern"
                DAN_PIP_CONTROL_MUTE -> "MUTE"
                else -> "HOME"
            }
            val s = option(row, value == checked, name)
            if (value == DAN_PIP_CONTROL_VOLUME_OPPOSITE) {
                val from = s.length
                s.append("  ").append(activity.getString(org.videolan.resources.R.string.dan_pip_ask_volume_note))
                s.setSpan(RelativeSizeSpan(0.8f), from, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            row.text = s
            row.setTextColor(color)
            row.background = if (row.isFocused) focusFill else null
        }
        var checked = start
        var inBackground = sp.getBoolean(KEY_DAN_PIP_EXIT_BACKGROUND, false)
        val fundal = text(17f, DARK)
        fun paintBackground() {
            fundal.text = option(fundal, inBackground, activity.getString(org.videolan.resources.R.string.dan_pip_ask_background))
            fundal.setTextColor(if (fundal.isFocused) Color.WHITE else DARK)
            fundal.background = if (fundal.isFocused) focusFill else null
        }
        /** [chosen] = o comanda apasata chiar acum; comanda implicita, neatinsa, nu se scrie (banda PIP: vezi PopupManager.danBaseHint) */
        fun save(chosen: Boolean) {
            val e = sp.edit().putBoolean(KEY_DAN_PIP_OUTSIDE, checked != OFF).putBoolean(KEY_DAN_PIP_EXIT_BACKGROUND, inBackground)
            if (checked != OFF && (chosen || sp.contains(KEY_DAN_PIP_CONTROL))) e.putString(KEY_DAN_PIP_CONTROL, checked)
            e.apply()
            rows.forEach { (v, r) -> paint(r, v, checked) }
            paintBackground()
        }
        fundal.apply {
            isFocusable = true
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(34)
            setPadding(dp(14), dp(4), dp(14), dp(4))
            setOnFocusChangeListener { _, _ -> paintBackground() }
            setOnClickListener {
                inBackground = !inBackground
                if (inBackground && checked == OFF) checked = if (start != OFF) start else DAN_PIP_CONTROL_VOLUME_OPPOSITE
                save(false)
            }
        }
        paintBackground()
        for (value in arrayOf(OFF, DAN_PIP_CONTROL_VOLUME_OPPOSITE, DAN_PIP_CONTROL_VOLUME_2, DAN_PIP_CONTROL_MUTE, DAN_PIP_CONTROL_HOME)) {
            val row = text(17f, DARK).apply {
                isFocusable = true
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(34)
                setPadding(dp(14), dp(4), dp(14), dp(4))
            }
            row.setOnFocusChangeListener { _, _ -> paint(row, value, checked) }
            row.setOnClickListener {
                // "dezactivat" apasat a doua oara = debifat
                checked = if (value == OFF && checked == OFF) (if (start != OFF) start else DAN_PIP_CONTROL_VOLUME_OPPOSITE) else value
                if (checked == OFF) inBackground = false
                save(value != OFF)
            }
            rows.add(value to row)
            paint(row, value, checked)
        }

        val ok = text(17f, Color.WHITE).apply {
            setText(android.R.string.ok)
            isFocusable = true
            gravity = Gravity.CENTER
            minHeight = dp(42)
            val idle = GradientDrawable().apply { setColor(GRAY); cornerRadius = 10 * d }
            background = idle
            setOnFocusChangeListener { v, on -> v.background = if (on) focusFill else idle }
            setOnClickListener { dialog.dismiss() }
        }

        box.addView(text(20f, DARK).apply { setText(org.videolan.resources.R.string.dan_pip_ask_title); typeface = Typeface.DEFAULT_BOLD }, params(dp(8)))
        rows.forEach { (value, row) ->
            box.addView(row, params(dp(2)))
            if (value == OFF) {
                box.addView(fundal, params(dp(8)))
                box.addView(text(17f, DARK).apply { setText(org.videolan.resources.R.string.dan_pip_ask_command); typeface = Typeface.DEFAULT_BOLD }, params(dp(4)))
            }
        }
        box.addView(text(17f, GRAY).apply {
            val size = (textSize * 0.85f).toInt()
            text = SpannableStringBuilder("x   ").append(activity.getString(org.videolan.resources.R.string.dan_pip_ask_store)).apply {
                setSpan(ImageSpan(CheckSquare(GRAY, false, d).apply { setBounds(0, 0, size, size) }, ImageSpan.ALIGN_BASELINE), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(34)
            setPadding(dp(14), dp(4), dp(14), dp(4))
        }, params(dp(10)))
        box.addView(ok, params(0))

        // texte lungi (alte limbi): fereastra se poate derula, OK ramane mereu la indemana
        dialog.setContentView(android.widget.ScrollView(activity).apply { isFocusable = false; isVerticalScrollBarEnabled = false; addView(box) })
        dialog.setCanceledOnTouchOutside(false)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.setLayout(minOf(dp(372), activity.resources.displayMetrics.widthPixels - dp(40)), WRAP_CONTENT)
        // intrebarea e "facuta" abia cand utilizatorul alege sau apasa BACK (nu la inchiderea ecranului de catre sistem)
        dialog.setOnCancelListener { done(activity) }
        dialog.setOnDismissListener { if (!activity.isFinishing && !activity.isDestroyed) done(activity) }
        (rows.firstOrNull { it.first == start }?.second ?: ok).requestFocus()   // pe varianta aparatului; ecranul clasic ("Card sistem", nimic bifat) = pe OK
        dialog.show()
        return dialog
    }

    private fun done(activity: Activity) = Settings.getInstance(activity).edit().remove(KEY_DAN_PIP_ASK_PENDING).apply()

    private fun params(bottom: Int) = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = bottom }

    /** Patratul bifei, desenat (semnul din font poate lipsi sau aparea ca emoji pe unele box-uri). */
    private class CheckSquare(color: Int, private val on: Boolean, density: Float) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.STROKE; strokeWidth = 1.6f * density; strokeCap = Paint.Cap.ROUND }
        override fun draw(canvas: Canvas) {
            val w = bounds.width().toFloat()
            val m = paint.strokeWidth / 2f
            canvas.drawRoundRect(m, m, w - m, w - m, w * 0.15f, w * 0.15f, paint)
            if (on) {
                canvas.drawLine(w * 0.25f, w * 0.52f, w * 0.43f, w * 0.70f, paint)
                canvas.drawLine(w * 0.43f, w * 0.70f, w * 0.76f, w * 0.30f, paint)
            }
        }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
        @Deprecated("cerut de Drawable") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    private val DARK = 0xFF202020.toInt()
    private val GRAY = 0xFFA0A0A0.toInt()
}
