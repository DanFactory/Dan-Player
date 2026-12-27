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
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import org.videolan.television.R
import org.videolan.television.ui.browser.BaseTvActivity
import org.videolan.vlc.PlaybackService
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

/**
 * Dan (2026-12-25): paleta pe tot ecranul, deschisa din butonul "Personalizat" al listelor de culori din Teme.
 * Cerc (nuanta + saturatie; sagetile misca punctul), OK -> bara de luminozitate, OK / jos -> butonul OK (are culoarea aleasa),
 * care salveaza culoarea in lista (DanThemeColors.addCustom). BACK = iesire fara salvare. Telefon / tableta: cu degetul.
 * PIP-ul e ascuns cat e deschisa (ca la "Fluxuri"); reapare la iesire (BaseTvActivity.onResume).
 */
class DanColorPaletteActivity : BaseTvActivity() {

    private lateinit var wheel: DanColorWheel
    private lateinit var bar: DanBrightnessBar
    private lateinit var ok: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val ring = DanButtonTheme.chosenFocusColor(this) ?: DanButtonTheme.color(this, R.color.dan_green_focus, org.videolan.vlc.util.DanHdrUi.SELECTION)
        wheel = DanColorWheel(this, ring)
        bar = DanBrightnessBar(this, ring)
        ok = TextView(this).apply {
            setText(org.videolan.resources.R.string.ok)
            textSize = 18f
            gravity = Gravity.CENTER
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            isFocusable = true
            isClickable = true
            defaultFocusHighlightOff(this)
        }
        // Dan (2026-12-25): porneste de la culoarea activa in lista din care a fost deschisa
        if (intent.hasExtra(EXTRA_START)) {
            val hsv = FloatArray(3).also { Color.colorToHSV(intent.getIntExtra(EXTRA_START, Color.WHITE), it) }
            val a = Math.toRadians(hsv[0].toDouble())
            wheel.px = (kotlin.math.cos(a) * hsv[1]).toFloat()
            wheel.py = (kotlin.math.sin(a) * hsv[1]).toFloat()
            bar.value = hsv[2]
        }
        savedInstanceState?.getFloatArray(STATE)?.let { wheel.px = it[0]; wheel.py = it[1]; bar.value = it[2] }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
            setBackgroundColor(getColor(R.color.dan_bg))
            addView(wheel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(bar, LinearLayout.LayoutParams(dp(300), dp(44)).apply { topMargin = dp(12) })
            addView(ok, LinearLayout.LayoutParams(dp(300), dp(56)).apply { topMargin = dp(12) })
        }
        fun refreshColor() {
            bar.hueSat = wheel.colorAt(1f)
            wheel.brightness = bar.value
            val c = wheel.colorAt(bar.value)
            ok.background = pill(c, if (ok.hasFocus()) ring else Color.TRANSPARENT, d)
            // text negru pe culorile deschise, alb pe cele inchise
            val lum = (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) / 255
            ok.setTextColor(if (lum > 0.6) Color.BLACK else Color.WHITE)
        }
        wheel.onChanged = { refreshColor() }
        bar.onChanged = { refreshColor() }
        wheel.onOk = { bar.requestFocus() }
        bar.onUp = { wheel.requestFocus() }
        bar.onOk = { ok.requestFocus() }
        ok.setOnFocusChangeListener { _, _ -> refreshColor() }
        ok.setOnKeyListener { _, keyCode, event ->
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> { if (event.action == KeyEvent.ACTION_DOWN) bar.requestFocus(); true }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN -> true
                // OK tinut apasat de pe bara nu salveaza singur
                else -> DanColorPaletteActivity.isOk(keyCode) && event.action == KeyEvent.ACTION_DOWN && event.repeatCount > 0
            }
        }
        ok.setOnClickListener {
            val key = org.videolan.resources.util.DanThemeColors.addCustom(this, wheel.colorAt(bar.value))
            setResult(RESULT_OK, Intent().putExtra(EXTRA_KEY, key))
            finish()
        }
        setContentView(root)
        refreshColor()
        wheel.requestFocus()   // direct pe cerc, inainte de primul desen
    }

    private fun defaultFocusHighlightOff(v: View) {
        if (android.os.Build.VERSION.SDK_INT >= 26) v.defaultFocusHighlightEnabled = false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putFloatArray(STATE, floatArrayOf(wheel.px, wheel.py, bar.value))
    }

    // PIP ascuns abia dupa ce ecranul a aparut, ca la "Fluxuri" (TVActivity)
    override fun onEnterAnimationComplete() {
        super.onEnterAnimationComplete()
        if (!isFinishing) PlaybackService.instance?.let { if (it.isPlayingPopup) it.setPopupHiddenForMenu(true) }
    }

    override fun applyPopupAnchor() { }

    override fun refresh() { }

    companion object {
        const val EXTRA_KEY = "dan_color_key"
        const val EXTRA_START = "dan_color_start"
        private const val STATE = "dan_palette_state"

        /** Pastila (lateralele semicerc) cu inelul de selectie in jur, la 3dp distanta - ca inelul bulinelor. */
        fun pill(fill: Int, ring: Int, density: Float): android.graphics.drawable.Drawable =
                pill(GradientDrawable().apply { cornerRadius = 100 * density; setColor(fill) }, ring, density)

        fun pill(fill: android.graphics.drawable.Drawable, ring: Int, density: Float): android.graphics.drawable.Drawable {
            val r = GradientDrawable().apply {
                cornerRadius = 100 * density
                setColor(Color.TRANSPARENT)
                setStroke((3 * density).toInt(), ring)
            }
            val inset = (6 * density).toInt()
            return android.graphics.drawable.LayerDrawable(arrayOf(r, fill)).apply { setLayerInset(1, inset, inset, inset, inset) }
        }

        fun isOk(keyCode: Int) = keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER

        /** pasul la o apasare; tinut apasat creste treptat */
        fun step(event: KeyEvent): Float = 0.012f + min(event.repeatCount, 15) * 0.0022f
    }
}

/** Cercul: unghiul = nuanta, distanta de centru = saturatia; punctul (px, py) in cercul de raza 1. */
class DanColorWheel(context: Context, private val ring: Int) : View(context) {
    var px = 0f
    var py = 0f
    var brightness = 1f
        set(value) { field = value; invalidate() }
    var onChanged: (() -> Unit)? = null
    var onOk: (() -> Unit)? = null

    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var disc: Bitmap? = null

    init {
        isFocusable = true
        if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
    }

    fun colorAt(value: Float): Int {
        var hue = Math.toDegrees(atan2(py, px).toDouble()).toFloat()
        if (hue < 0) hue += 360f
        return Color.HSVToColor(floatArrayOf(hue, hypot(px, py).coerceAtMost(1f), value))
    }

    private fun radius() = min(width, height) / 2f - 12 * d

    // desenul cercului se face o singura data; la miscarea punctului se pune doar poza lui
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        disc = null
        val r = radius()
        if (r < 1) return
        val size = (2 * r).toInt().coerceAtLeast(1)
        val c = size / 2f
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        p.shader = SweepGradient(c, c, intArrayOf(Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA, Color.RED), null)
        canvas.drawCircle(c, c, c, p)
        p.shader = RadialGradient(c, c, c, Color.WHITE, 0x00FFFFFF, Shader.TileMode.CLAMP)
        canvas.drawCircle(c, c, c, p)
        disc = b
    }

    override fun onDraw(canvas: Canvas) {
        val r = radius()
        val cx = width / 2f
        val cy = height / 2f
        val b = disc ?: return
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        canvas.drawBitmap(b, cx - b.width / 2f, cy - b.height / 2f, paint)
        if (brightness < 1f) {
            paint.color = Color.argb(((1f - brightness) * 255).toInt(), 0, 0, 0)
            canvas.drawCircle(cx, cy, r, paint)
        }
        if (isFocused) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3 * d
            paint.color = ring
            canvas.drawCircle(cx, cy, r + 7 * d, paint)
        }
        val x = cx + px * r
        val y = cy + py * r
        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        canvas.drawCircle(x, y, 12 * d, paint)
        paint.color = Color.WHITE
        canvas.drawCircle(x, y, 11 * d, paint)
        paint.color = colorAt(brightness)
        canvas.drawCircle(x, y, 8 * d, paint)
    }

    private fun moveTo(x: Float, y: Float) {
        val dist = hypot(x, y)
        px = if (dist > 1f) x / dist else x
        py = if (dist > 1f) y / dist else y
        invalidate()
        onChanged?.invoke()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val s = DanColorPaletteActivity.step(event)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> moveTo(px - s, py)
            KeyEvent.KEYCODE_DPAD_RIGHT -> moveTo(px + s, py)
            KeyEvent.KEYCODE_DPAD_UP -> moveTo(px, py - s)
            KeyEvent.KEYCODE_DPAD_DOWN -> moveTo(px, py + s)
            else -> {
                if (!DanColorPaletteActivity.isOk(keyCode)) return super.onKeyDown(keyCode, event)
                if (event.repeatCount == 0) onOk?.invoke()
            }
        }
        return true
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        invalidate()
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_DOWN || event.action == MotionEvent.ACTION_MOVE) {
            val r = radius()
            if (r > 0) moveTo((event.x - width / 2f) / r, (event.y - height / 2f) / r)
        }
        return true
    }
}

/** Bara de luminozitate: stanga = negru, dreapta = culoarea plina din cerc. */
class DanBrightnessBar(context: Context, private val ring: Int) : View(context) {
    var value = 1f
    var hueSat = Color.WHITE
        set(c) { if (field != c || shader == null) { field = c; makeShader() }; invalidate() }
    var onChanged: (() -> Unit)? = null
    var onUp: (() -> Unit)? = null
    var onOk: (() -> Unit)? = null

    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var shader: Shader? = null

    init {
        isFocusable = true
        if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
    }

    private fun start() = height / 2f
    private fun end() = width - height / 2f

    private fun makeShader() {
        shader = if (width > 0) LinearGradient(start(), 0f, end(), 0f, Color.BLACK, hueSat, Shader.TileMode.CLAMP) else null
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        makeShader()
    }

    override fun onDraw(canvas: Canvas) {
        val inset = 6 * d
        val h = height.toFloat()
        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        paint.shader = shader
        canvas.drawRoundRect(inset, inset, width - inset, h - inset, h / 2, h / 2, paint)
        paint.shader = null
        if (isFocused) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3 * d
            paint.color = ring
            canvas.drawRoundRect(1.5f * d, 1.5f * d, width - 1.5f * d, h - 1.5f * d, h / 2, h / 2, paint)
        }
        val x = start() + (end() - start()) * value
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 5 * d
        paint.color = Color.BLACK
        canvas.drawCircle(x, h / 2, 12 * d, paint)
        paint.strokeWidth = 3 * d
        paint.color = Color.WHITE
        canvas.drawCircle(x, h / 2, 12 * d, paint)
    }

    private fun set(v: Float) {
        value = v.coerceIn(0f, 1f)
        invalidate()
        onChanged?.invoke()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> set(value - DanColorPaletteActivity.step(event))
            KeyEvent.KEYCODE_DPAD_RIGHT -> set(value + DanColorPaletteActivity.step(event))
            KeyEvent.KEYCODE_DPAD_UP -> onUp?.invoke()
            KeyEvent.KEYCODE_DPAD_DOWN -> onOk?.invoke()
            else -> {
                if (!DanColorPaletteActivity.isOk(keyCode)) return super.onKeyDown(keyCode, event)
                if (event.repeatCount == 0) onOk?.invoke()
            }
        }
        return true
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        invalidate()
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_DOWN || event.action == MotionEvent.ACTION_MOVE)
            if (end() > start()) set((event.x - start()) / (end() - start()))
        return true
    }
}
