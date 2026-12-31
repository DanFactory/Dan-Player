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
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import org.videolan.television.R
import org.videolan.tools.KEY_DAN_BUTTON_COLOR
import org.videolan.tools.KEY_DAN_BUTTON_SHAPE
import org.videolan.tools.Settings
import org.videolan.tools.putSingle

// Sursa unica de adevar pentru tema activa (forma + culoare) a butoanelor-card din Home/Plus si
// a pop-up-urilor existente (HDR/PIP/Playlist/Carduri/Wallpaper/Stergere). Persistata prin
// SharedPreferences, la fel ca alte optiuni DUMMY deja existente (KEY_VIDEO_RANGE_DUMMY etc.).
//
// Model: Verde/Rosu/Albastru/Portocaliu inlocuiesc direct verde cu culoarea aleasa (aceeasi
// mecanica, Verde e cazul "neschimbat"). Alb e SINGURUL caz special/inversat (fundal alb
// transparent 50%, icon/text verde). La pop-up-uri se recoloreaza DOAR zona verde (fill) - zona
// alba (contur) si selectia (inelul de focus) raman mereu neatinse - vezi applyToPopupRow().
object DanButtonTheme {

    const val SHAPE_SQUARE_FILLED = "square_filled"
    const val SHAPE_SQUARE_OUTLINE = "square_outline"
    const val SHAPE_DISC_FILLED = "disc_filled"
    const val SHAPE_DISC_OUTLINE = "disc_outline"

    const val COLOR_GREEN = "green"
    const val COLOR_WHITE = "white"
    const val COLOR_RED = "red"
    const val COLOR_BLUE = "blue"
    const val COLOR_ORANGE = "orange"
    const val COLOR_SLATE = "slate"
    // Dan (2026-12-18): TEST tema albastra (Teme -> butonul "Teme") - culoarea butoanelor vine din tema, nu din cele 4
    const val COLOR_PALETTE_BLUE = "palette_blue"
    // Dan (2026-12-18): Teme -> butonul "Gradient": "0" = Dezactivat, "1" = Gradient 1 (diagonal: stanga-jos 5% spre negru ->
    // dreapta-sus 20% spre alb), "t" = Transparent. Implicit 1. Valorile vechi de test ("2".."4", sterse) se citesc ca "1".
    const val GRADIENT_NONE = "0"
    const val GRADIENT_1 = "1"
    const val GRADIENT_TRANSPARENT = "t" // nu e gradient - butoanele 25% transparente (culoare plina, alfa 75%)
    const val GRADIENT_TRANSPARENT_2 = "t2" // Dan (2026-12-18): Transparent 2 - 20% transparent (alfa 80%)
    const val GRADIENT_TRANSPARENT_3 = "t3" // Dan (2026-12-18): Transparent 3 - 15% transparent (alfa 85%)
    fun gradient(context: Context): String {
        // Dan (2026-12-20): tema implicita = patrate pline, verde, Transparent 2 (si la instalare noua, si la Default / Resetare setari)
        val g = Settings.getInstance(context).getString("dan_button_gradient", GRADIENT_TRANSPARENT_2) ?: GRADIENT_TRANSPARENT_2
        return if (g == GRADIENT_NONE || g == GRADIENT_TRANSPARENT || g == GRADIENT_TRANSPARENT_2 || g == GRADIENT_TRANSPARENT_3) g else GRADIENT_1
    }
    fun setGradient(context: Context, g: String) = Settings.getInstance(context).putSingle("dan_button_gradient", g)
    fun paletteBlue(context: Context): Boolean =
        Settings.getInstance(context).getString(org.videolan.tools.KEY_DAN_THEME_PALETTE, "") == "blue"
    fun setPaletteBlue(context: Context, on: Boolean) =   // on=false = Implicit (ce aveam initial)
        Settings.getInstance(context).putSingle(org.videolan.tools.KEY_DAN_THEME_PALETTE, if (on) "blue" else "")
    /** selectia (rama de focus) - bleu in tema albastra; altfel nu se atinge */
    fun tintFocus(context: Context, focusBorder: View) {
        if (!paletteBlue(context)) return
        focusBorder.background?.mutate()?.setTint(color(context, R.color.dan_theme_blue_focus, org.videolan.vlc.util.DanHdrUi.SELECTION))
    }
    /** Dan (2026-12-22): Teme -> "Focus": "default" = culoarea de focus de pana acum (verde deschis / bleu in tema albastra) */
    const val FOCUS_DEFAULT = "default"
    fun focusColor(context: Context): String {
        val saved = Settings.getInstance(context).getString(org.videolan.tools.KEY_DAN_FOCUS_COLOR, FOCUS_DEFAULT)
        return if (org.videolan.resources.util.DanThemeColors.isValid(saved)) saved!! else FOCUS_DEFAULT
    }
    fun setFocusColor(context: Context, key: String) = Settings.getInstance(context).putSingle(org.videolan.tools.KEY_DAN_FOCUS_COLOR, key)
    /** culoarea de focus implicita (bulina ei din pop-up) */
    fun defaultFocusColor(context: Context): Int =
        ContextCompat.getColor(context, if (paletteBlue(context)) R.color.dan_theme_blue_focus else R.color.dan_green_focus)
    /** Dan (2026-12-23): culoarea aleasa la "Focus" = EXACT culoarea butoanelor (fara inchiderea de 30%), cu efectul temei
     *  (Transparent 1/2/3 = alfa 75/80/85%; Gradient 1 / Dezactivat = plina - rama e o linie, nu are gradient); inchisa
     *  cat e HDR (ca selectia); null = implicit (selectia ramane ce era). */
    fun chosenFocusColor(context: Context): Int? {
        val key = focusColor(context)
        if (key == FOCUS_DEFAULT) return null
        val c = org.videolan.vlc.util.DanHdrUi.dim(org.videolan.resources.util.DanThemeColors.color(context, key), org.videolan.vlc.util.DanHdrUi.SELECTION)
        val a = when (gradient(context)) { GRADIENT_TRANSPARENT -> 191; GRADIENT_TRANSPARENT_2 -> 204; GRADIENT_TRANSPARENT_3 -> 217; else -> 255 }
        return android.graphics.Color.argb(a, android.graphics.Color.red(c), android.graphics.Color.green(c), android.graphics.Color.blue(c))
    }

    /** Dan (2026-12-23): Teme -> "Rama PIP": cheia salvata; lipsa / necunoscuta = culoarea butoanelor (ca pana acum). */
    fun pipFrameColor(context: Context): String {
        val saved = Settings.getInstance(context).getString(org.videolan.tools.KEY_DAN_PIP_FRAME_COLOR, null)
        return if (org.videolan.resources.util.DanThemeColors.isValid(saved)) saved!! else currentColor(context)
    }
    fun setPipFrameColor(context: Context, key: String) = Settings.getInstance(context).putSingle(org.videolan.tools.KEY_DAN_PIP_FRAME_COLOR, key)

    /** Dan (2026-12-22): rama de selectie a butoanelor si a cardurilor History: culoarea de la "Focus"; implicit = ce era
     *  (tintFocus). */
    fun tintButtonFocus(context: Context, focusBorder: View) {
        // Dan (2026-12-24): rama "Bicolor" pusa anterior - se reia de la rama simpla (fara a dubla linia alba)
        (focusBorder.background as? DanBicolorFocus)?.let { focusBorder.background = it.base }
        val c = chosenFocusColor(context)
        if (c == null) tintFocus(context, focusBorder) else focusBorder.background?.mutate()?.setTint(c)
        if (focusBicolor(context)) focusBorder.background?.let { b -> focusBorder.background = DanBicolorFocus(context, b) }
    }

    /** Dan (2026-12-24): Teme -> "Forma focus" / "Forma rama": Implicit (false) sau Bicolor (true, cu linia alba). */
    fun focusBicolor(context: Context): Boolean =
        Settings.getInstance(context).getString(org.videolan.tools.KEY_DAN_FOCUS_SHAPE, "") == org.videolan.tools.DAN_SHAPE_BICOLOR
    fun setFocusBicolor(context: Context, on: Boolean) =
        Settings.getInstance(context).putSingle(org.videolan.tools.KEY_DAN_FOCUS_SHAPE, if (on) org.videolan.tools.DAN_SHAPE_BICOLOR else "")
    /** "Forma rama": "" = Implicit, "bicolor", "tv" (Bicolor + antene). */
    fun frameShape(context: Context): String = (Settings.getInstance(context).getString(org.videolan.tools.KEY_DAN_FRAME_SHAPE, "") ?: "")
            .let { if (it == "tv2") "" else it }   // Dan (2026-12-26): forma "TV2" scoasa; cine o avea aleasa = Implicit
    fun setFrameShape(context: Context, key: String) = Settings.getInstance(context).putSingle(org.videolan.tools.KEY_DAN_FRAME_SHAPE, key)

    /** Dan (2026-12-24): focus "Bicolor" = rama de selectie (3dp) + o linie alba de 1dp lipita pe interiorul ei
     *  (ca dunga ramei PIP); aceeasi forma (dreptunghi rotunjit / cerc). */
    class DanBicolorFocus(context: Context, val base: android.graphics.drawable.Drawable) :
            android.graphics.drawable.LayerDrawable(arrayOf(base, innerLine(context, base))) {
        init {
            val inset = (3 * context.resources.displayMetrics.density).toInt()
            setLayerInset(1, inset, inset, inset, inset)
        }
        companion object {
            private fun innerLine(context: Context, base: android.graphics.drawable.Drawable): android.graphics.drawable.Drawable {
                val d = context.resources.displayMetrics.density
                val oval = (base as? android.graphics.drawable.GradientDrawable)?.shape == android.graphics.drawable.GradientDrawable.OVAL
                val line = android.graphics.drawable.GradientDrawable().apply {
                    shape = if (oval) android.graphics.drawable.GradientDrawable.OVAL else android.graphics.drawable.GradientDrawable.RECTANGLE
                    if (!oval) cornerRadius = 7f * d   // raza ramei (10dp) minus grosimea ei (3dp)
                    setColor(android.graphics.Color.TRANSPARENT)
                    setStroke(Math.max(1, d.toInt()), android.graphics.Color.WHITE)
                }
                return org.videolan.vlc.util.DanHdrUi.dim(line, org.videolan.vlc.util.DanHdrUi.SELECTION) ?: line
            }
        }
    }
    /** Dan (2026-12-18): fundalul ecranelor de continut (playlisturi, file manager) = fundalul Home al temei;
     *  implicit (fara tema) = ce era inainte (tv_bg). */
    fun contentBgColorRes(context: Context): Int =
        // Dan (2026-12-26): file manager-ul (local / retea) are griul din Setari
        if ((context as? org.videolan.television.ui.browser.VerticalGridActivity)?.danIsFileManager() == true) R.color.dan_file_manager_bg
        else R.color.tv_bg
    /** Dan (2026-12-18): fundalul pieselor din playlist = culoarea butoanelor temei; implicit = ce era (tv_card_content_dark). */
    fun rowBgColorRes(context: Context): Int = if (paletteBlue(context)) R.color.tv_card_content_dark else R.color.tv_card_content_dark
    /** fundalul ecranelor Home / Plus / Teme - albastrul deschis in tema albastra, altfel cel din XML (dan_bg) */
    fun applyScreenBackground(context: Context, root: View?) {
        root ?: return
        if (paletteBlue(context)) root.setBackgroundColor(org.videolan.vlc.util.DanHdrUi.dim(ContextCompat.getColor(context, R.color.tv_bg), org.videolan.vlc.util.DanHdrUi.BACKGROUND))
        else root.setBackgroundColor(ContextCompat.getColor(context, R.color.dan_bg))
    }

    fun currentShape(context: Context): String =
        Settings.getInstance(context).getString(KEY_DAN_BUTTON_SHAPE, SHAPE_SQUARE_FILLED) ?: SHAPE_SQUARE_FILLED

    fun currentColor(context: Context): String =
        if (paletteBlue(context)) COLOR_PALETTE_BLUE   // Dan (2026-12-18): TEST tema albastra - cele 4 nu rescriu culoarea temei
        // Dan (2026-12-22): o culoare scoasa din lista (alb, rosu, albastru, portocaliu, ardezie) sau necunoscuta = verdele implicit
        else org.videolan.resources.util.DanThemeColors.normalize(Settings.getInstance(context).getString(KEY_DAN_BUTTON_COLOR, COLOR_GREEN))

    // Semnatura curenta a temei (forma+culoare) - folosita de fragmente ca sa reaplice tema
    // (notifyDataSetChanged() etc.) DOAR cand chiar s-a schimbat ceva de la ultima verificare,
    // nu la fiecare onResume() (care se declanseaza foarte des - revenire din player, din
    // setari etc. - un rebind complet necondiționat pe fiecare revenire era cauza unei incetiniri
    // vizibile a interfetei).
    // Dan (2026-11-27): + starea "HDR psihovizual" (culori inchise cu 30%), ca ecranele sa reaplice tema si la ea.
    fun themeSignature(context: Context): String = "${currentShape(context)}|${currentColor(context)}|${org.videolan.vlc.util.DanHdrUi.isDark()}|${gradient(context)}|${focusColor(context)}|${focusBicolor(context)}"

    /** Dan (2026-11-27): culoarea unei resurse, inchisa cu 30% cat e HDR (HDR psihovizual). */
    fun color(context: Context, res: Int, factor: Float = org.videolan.vlc.util.DanHdrUi.BUTTON): Int =
            org.videolan.vlc.util.DanHdrUi.dim(ContextCompat.getColor(context, res), factor)

    /** Dan (2026-12-20): toata zona Teme la implicit - forma, culoarea, gradientul si paleta (butonul "Default" din Teme
     *  si "Resetare setari"). Cheile sterse = valorile implicite din cod (patrat plin, verde, Transparent 2, paleta implicita). */
    val THEME_KEYS = listOf(KEY_DAN_BUTTON_SHAPE, KEY_DAN_BUTTON_COLOR, "dan_button_gradient", org.videolan.tools.KEY_DAN_THEME_PALETTE,
            org.videolan.tools.KEY_DAN_MENU_COLOR, org.videolan.tools.KEY_DAN_FOCUS_COLOR, org.videolan.tools.KEY_DAN_PIP_FRAME_COLOR,
            org.videolan.tools.KEY_DAN_FRAME_SHAPE, org.videolan.tools.KEY_DAN_FOCUS_SHAPE)   // Dan (2026-12-24): + "Forma rama", "Forma focus"   // Dan (2026-12-23): + "Rama PIP"   // Dan (2026-12-22): + "Culoare meniuri", "Focus"
    fun resetToDefault(context: Context) {
        val e = Settings.getInstance(context).edit()
        THEME_KEYS.forEach { e.remove(it) }
        e.apply()
    }

    /** Dan (2026-12-29): "Implicit" (pop-up-ul Teme si Personalizat) = tema de la instalare, Karma: ca resetToDefault, dar cu rama
     *  bicolora si FARA culoarea playlistului ("Culoare meniuri"), care ramane cea aleasa. Wallpaper-ul nu se atinge. */
    fun applyInstallTheme(context: Context) {
        val e = Settings.getInstance(context).edit()
        THEME_KEYS.filter { it != org.videolan.tools.KEY_DAN_MENU_COLOR }.forEach { e.remove(it) }
        e.putString(org.videolan.tools.KEY_DAN_FRAME_SHAPE, org.videolan.tools.DAN_SHAPE_BICOLOR)
        e.apply()
    }

    /** Dan (2026-12-20): buton cu text (ex. "Inchide" la iesirea din program) in culoarea si setarile temei, ca butoanele
     *  din Home: dreptunghi cu colturi rotunjite 8dp (si la formele disc - un buton cu text nu poate fi cerc); plin / contur
     *  dupa forma temei; Gradient 1 / Transparent dupa Teme -> Gradient (Alb fara, ca la butoane); textul ca simbolul butonului. */
    fun applyToTextButton(context: Context, button: TextView) {
        val shape = currentShape(context)
        val color = currentColor(context)
        val isOutline = shape == SHAPE_SQUARE_OUTLINE || shape == SHAPE_DISC_OUTLINE
        val accent = accentColor(context, color)
        val base = org.videolan.vlc.util.DanHdrUi.dim(accent, org.videolan.vlc.util.DanHdrUi.BUTTON)
        val density = context.resources.displayMetrics.density
        val grad = gradient(context)
        button.background = android.graphics.drawable.GradientDrawable().apply {
            this.shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = 8f * density
            when {
                isOutline -> { setColor(android.graphics.Color.TRANSPARENT); setStroke((3 * density).toInt(), base) }
                color != COLOR_WHITE && grad == GRADIENT_1 -> {
                    orientation = android.graphics.drawable.GradientDrawable.Orientation.BL_TR
                    colors = intArrayOf(blend(base, android.graphics.Color.BLACK, 0.05f), blend(base, android.graphics.Color.WHITE, 0.20f))
                }
                color != COLOR_WHITE && (grad == GRADIENT_TRANSPARENT || grad == GRADIENT_TRANSPARENT_2 || grad == GRADIENT_TRANSPARENT_3) -> {
                    val a = when (grad) { GRADIENT_TRANSPARENT -> 191; GRADIENT_TRANSPARENT_2 -> 204; else -> 217 }
                    setColor(android.graphics.Color.argb(a, android.graphics.Color.red(base), android.graphics.Color.green(base), android.graphics.Color.blue(base)))
                }
                else -> setColor(base)
            }
        }
        button.clipToOutline = true   // griul de focus (foreground) taiat si el pe colturile rotunjite
        button.setTextColor(if (color == COLOR_WHITE) ContextCompat.getColor(context, R.color.dan_green) else if (isOutline) accent else android.graphics.Color.WHITE)
    }

    /** Dan (2026-12-21): fundal cu efectele temei (Teme -> Gradient), ca la butoane: Gradient 1 = diagonal 5% spre negru ->
     *  20% spre alb; Transparent 1/2/3 = alfa 75/80/85%; Dezactivat / Alb = plin. [outline] = forma de contur a temei ->
     *  doar conturul. Folosit la barele "Acum se reda" si la randurile pieselor din playlist. */
    fun themedFill(context: Context, base: Int, cornerDp: Float = 0f, outline: Boolean = false): android.graphics.drawable.Drawable {
        val density = context.resources.displayMetrics.density
        val grad = gradient(context)
        val white = currentColor(context) == COLOR_WHITE
        return android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = cornerDp * density
            when {
                outline -> { setColor(android.graphics.Color.TRANSPARENT); setStroke((2 * density).toInt(), base) }
                !white && grad == GRADIENT_1 -> {
                    orientation = android.graphics.drawable.GradientDrawable.Orientation.BL_TR
                    colors = intArrayOf(blend(base, android.graphics.Color.BLACK, 0.05f), blend(base, android.graphics.Color.WHITE, 0.20f))
                }
                !white && (grad == GRADIENT_TRANSPARENT || grad == GRADIENT_TRANSPARENT_2 || grad == GRADIENT_TRANSPARENT_3) -> {
                    val a = when (grad) { GRADIENT_TRANSPARENT -> 191; GRADIENT_TRANSPARENT_2 -> 204; else -> 217 }
                    setColor(android.graphics.Color.argb(a, android.graphics.Color.red(base), android.graphics.Color.green(base), android.graphics.Color.blue(base)))
                }
                else -> setColor(base)
            }
        }
    }

    /** Dan (2026-12-21): randul unei piese din playlist = griul inchis al ferestrei "Adaugare server", fara legatura cu
     *  culoarea butoanelor (deocamdata). Calculat ca Material pentru fereastra aceea: suprafata temei ei + umbrirea de
     *  inaltime a ferestrei de jos (16dp). HDR: inchis ca inainte. */
    private var serverGrey: Int? = null
    const val MENU_COLOR_GREY = org.videolan.resources.util.DanThemeColors.GREY

    /** Dan (2026-12-22): Teme -> "Culoare meniuri": cheia salvata (griul de pana acum sau una din DanThemeColors). */
    fun menuColor(context: Context): String {
        val saved = Settings.getInstance(context).getString(org.videolan.tools.KEY_DAN_MENU_COLOR, MENU_COLOR_GREY)
        return if (org.videolan.resources.util.DanThemeColors.isValid(saved)) saved!! else MENU_COLOR_GREY
    }

    fun setMenuColor(context: Context, key: String) = Settings.getInstance(context).putSingle(org.videolan.tools.KEY_DAN_MENU_COLOR, key)

    /** griul de pana acum al randurilor (fara HDR) - si bulina lui din pop-up */
    fun serverGreyColor(context: Context): Int = serverGrey ?: run {
            val themed = android.view.ContextThemeWrapper(context, org.videolan.vlc.R.style.VLCTransparentThemeDark)   // varianta intunecata, ca pe TV (VLCTransparentTheme simplu dadea alb)
            val elev = context.resources.getDimension(com.google.android.material.R.dimen.design_bottom_sheet_modal_elevation)
            com.google.android.material.elevation.ElevationOverlayProvider(themed).compositeOverlayWithThemeSurfaceColorIfNeeded(elev)
        }.also { serverGrey = it }

    /** randul unei piese din playlist: "Culoare meniuri" (implicit griul de pana acum) - efectele temei le pune themedFill
     *  la legare (Dan 2026-12-23); toate culorile in afara de gri cu 30% mai inchise (Dan, 23.12: era 50%); HDR: inchis ca inainte. */
    fun rowBgColor(context: Context): Int {
        val key = menuColor(context)
        val c = if (key == MENU_COLOR_GREY) serverGreyColor(context)
                else blend(org.videolan.resources.util.DanThemeColors.color(context, key), android.graphics.Color.BLACK, 0.3f)
        return org.videolan.vlc.util.DanHdrUi.dim(c, org.videolan.vlc.util.DanHdrUi.BACKGROUND)
    }

    /** Dan (2026-12-23): sagetile stanga/dreapta ale randurilor de butoane = culoarea butoanelor + transparenta temei
     *  (Transparent 1/2/3 = alfa 75/80/85%, ca la butoane; fara gradient). Alb = verde, ca sagetile de pana acum. */
    fun arrowColor(context: Context): Int {
        val base = accentOrGreen(context)
        if (currentColor(context) == COLOR_WHITE) return base
        val a = when (gradient(context)) { GRADIENT_TRANSPARENT -> 191; GRADIENT_TRANSPARENT_2 -> 204; GRADIENT_TRANSPARENT_3 -> 217; else -> 255 }
        return android.graphics.Color.argb(a, android.graphics.Color.red(base), android.graphics.Color.green(base), android.graphics.Color.blue(base))
    }
    fun tintArrows(context: Context, vararg arrows: android.widget.ImageView?) {
        val c = arrowColor(context)
        arrows.forEach { it?.setColorFilter(c, android.graphics.PorterDuff.Mode.SRC_IN) }   // SRC_IN: alfa temei se pastreaza
    }

    fun setTheme(context: Context, shape: String, color: String) {
        val settings = Settings.getInstance(context)
        settings.putSingle(KEY_DAN_BUTTON_SHAPE, shape)
        settings.putSingle(KEY_DAN_BUTTON_COLOR, color)
    }

    /** amesteca [c] cu [to] in proportia [t] (0..1), culoare plina */
    private fun blend(c: Int, to: Int, t: Float): Int = android.graphics.Color.rgb(
            (android.graphics.Color.red(c) + (android.graphics.Color.red(to) - android.graphics.Color.red(c)) * t).toInt(),
            (android.graphics.Color.green(c) + (android.graphics.Color.green(to) - android.graphics.Color.green(c)) * t).toInt(),
            (android.graphics.Color.blue(c) + (android.graphics.Color.blue(to) - android.graphics.Color.blue(c)) * t).toInt())

    // Culoarea care inlocuieste azi @color/dan_green (fill sau contur, dupa caz) - Alb e singurul
    // caz special (dan_white_50 in loc de o culoare plina), restul sunt substitutie directa.
    private fun accentColor(context: Context, color: String): Int = when (color) {
        COLOR_WHITE -> ContextCompat.getColor(context, R.color.dan_white_50)
        COLOR_RED -> ContextCompat.getColor(context, R.color.dan_red)
        COLOR_BLUE -> ContextCompat.getColor(context, R.color.dan_blue)
        COLOR_ORANGE -> ContextCompat.getColor(context, R.color.dan_orange)
        COLOR_SLATE -> ContextCompat.getColor(context, R.color.dan_slate)
        COLOR_PALETTE_BLUE -> ContextCompat.getColor(context, R.color.tv_card_content_dark)   // Dan (2026-12-18): albastrul inchis din playlisturi
        else -> org.videolan.resources.util.DanThemeColors.color(context, color)   // Dan (2026-12-22): verdele + cele 20 de culori noi
    }

    // Varianta "icon pe forma plina" a accentColor: urmeaza tema aleasa, EXCEPT Alb, unde
    // ramane verde (nu alb-transparent) - acelasi pattern deja folosit pentru iconul de pe
    // formele pline in applyToCard(), extras aici pentru reutilizare (ex. Now Playing).
    // Dan (2026-12-25): culoarea insasi, nu numarul resursei - culorile adaugate din paleta nu sunt resurse
    fun accentOrGreenRaw(context: Context): Int {
        val color = currentColor(context)
        return if (color == COLOR_WHITE) ContextCompat.getColor(context, R.color.dan_green) else accentColor(context, color)
    }
    /** la fel, inchisa cat e HDR (ca butoanele) */
    fun accentOrGreen(context: Context): Int =
            org.videolan.vlc.util.DanHdrUi.dim(accentOrGreenRaw(context), org.videolan.vlc.util.DanHdrUi.BUTTON)

    // Aplica tema curenta pe un card dan_card_browse.xml deja legat (card_bg/focus_border/card_icon
    // gasite deja de caller). iconOverrideColorRes pastreaza cazuri speciale existente (ex. gri
    // pentru incognito activ in Plus) peste culoarea de tema.
    fun applyToCard(context: Context, cardBg: View, focusBorder: View, icon: ImageView, iconOverrideColorRes: Int? = null) {
        val shape = currentShape(context)
        val color = currentColor(context)
        val isOutline = shape == SHAPE_SQUARE_OUTLINE || shape == SHAPE_DISC_OUTLINE

        val bgRes = when (shape) {
            SHAPE_SQUARE_OUTLINE -> R.drawable.dan_card_square_outline
            SHAPE_DISC_FILLED -> R.drawable.dan_card_disc_green
            SHAPE_DISC_OUTLINE -> R.drawable.dan_card_circle_outline
            else -> R.drawable.dan_card_rounded_green
        }
        val focusRes = when (shape) {
            SHAPE_DISC_FILLED, SHAPE_DISC_OUTLINE -> R.drawable.dan_card_focus_border_circle
            else -> R.drawable.dan_card_focus_border
        }
        val accent = accentColor(context, color)
        val accentDim = org.videolan.vlc.util.DanHdrUi.dim(accent, org.videolan.vlc.util.DanHdrUi.BUTTON)
        // Structural: alb pe forme pline, culoarea conturului pe forme cu contur - EXCEPT Alb,
        // unde iconul devine verde in ambele cazuri (singurul caz special).
        val iconColor = if (iconOverrideColorRes != null) ContextCompat.getColor(context, iconOverrideColorRes)
                else if (color == COLOR_WHITE) ContextCompat.getColor(context, R.color.dan_green) else if (isOutline) accent else android.graphics.Color.WHITE

        cardBg.background = ContextCompat.getDrawable(context, bgRes)
        // Dan (2026-11-27): culorile trec prin DanHdrUi cat e HDR: fondul butonului si selectia; simbolurile raman neschimbate
        cardBg.backgroundTintList = android.content.res.ColorStateList.valueOf(accentDim)
        // Dan (2026-12-18): formele PLINE cu Gradient 1 - diagonal, din stanga-jos 5% spre negru spre dreapta-sus 20% spre alb
        // (din culoarea temei; culori pline, fara transparenta). Alb (semi-transparent) ramane fara gradient.
        val grad = gradient(context)
        if (!isOutline && color != COLOR_WHITE && grad == GRADIENT_1) {
            val base = accentDim
            val isDisc = shape == SHAPE_DISC_FILLED
            cardBg.backgroundTintList = null
            cardBg.background = android.graphics.drawable.GradientDrawable().apply {
                this.shape = if (isDisc) android.graphics.drawable.GradientDrawable.OVAL else android.graphics.drawable.GradientDrawable.RECTANGLE
                if (!isDisc) cornerRadius = 8f * context.resources.displayMetrics.density   // ca dan_card_rounded_green
                gradientType = android.graphics.drawable.GradientDrawable.LINEAR_GRADIENT
                orientation = android.graphics.drawable.GradientDrawable.Orientation.BL_TR
                colors = intArrayOf(blend(base, android.graphics.Color.BLACK, 0.05f), blend(base, android.graphics.Color.WHITE, 0.20f))   // Dan: 5% spre negru -> 20% spre alb
            }
        }
        // Dan (2026-12-18): Teme -> Gradient -> "Transparent": fondul butoanelor PLINE 25% transparent (Alb e deja semi-transparent)
        val transparentAlpha = when (grad) {   // Dan (2026-12-18): Transparent 25% / Transparent 2 20% / Transparent 3 15%
            GRADIENT_TRANSPARENT -> 191
            GRADIENT_TRANSPARENT_2 -> 204
            GRADIENT_TRANSPARENT_3 -> 217
            else -> -1
        }
        if (!isOutline && color != COLOR_WHITE && transparentAlpha >= 0) {
            val c = accentDim
            cardBg.backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.argb(transparentAlpha, android.graphics.Color.red(c), android.graphics.Color.green(c), android.graphics.Color.blue(c)))
        }
        focusBorder.background = org.videolan.vlc.util.DanHdrUi.dim(ContextCompat.getDrawable(context, focusRes), org.videolan.vlc.util.DanHdrUi.SELECTION)
        tintButtonFocus(context, focusBorder)   // Dan (2026-12-22): + "Focus"; Dan (2026-12-18): TEST tema albastra - selectia bleu
        icon.imageTintList = android.content.res.ColorStateList.valueOf(iconColor)   // simbolurile NU se inchid (Dan)
    }

    // Recoloreaza DOAR zona verde (fill-ul) a unui rand de pop-up existent (dan_menu_item.xml /
    // dan_wallpaper_menu.xml) - zona albă (conturul 2dp) și selecția (inelul de focus
    // dan_green_focus, cu cei 4dp distanță) NU se ating niciodată, indiferent de temă.
    // textOverrideColorRes pastreaza cazuri speciale existente (ex. gri pentru optiunea activa
    // din showOptionsMenu()) peste culoarea de tema.
    //
    // Pe tema Verde background-ul NU se atinge deloc - ramane exact dan_menu_item_selector.xml
    // original, neschimbat. Pentru celelalte 4 culori se foloseste o CLONA XML LITERALA a
    // dan_menu_item_selector.xml (dan_menu_item_selector_<culoare>.xml) - identica byte cu byte,
    // doar valoarea "solid" a fill-ului difera; conturul alb, inelul de focus, insets-urile,
    // colturile raman garantat neschimbate (nu se reconstruieste nimic programatic, ca sa nu
    // riste vreo diferenta subtila de geometrie fata de layer-list-ul original). Padding-ul
    // rândului (deja corect din XML) e capturat ÎNAINTE și reaplicat explicit DUPĂ schimbarea
    // background-ului - neutralizează regresia confirmată (Android sincronizează automat
    // padding-ul unei View cu getPadding() al noului background la setBackgroundResource(), iar
    // un InsetDrawable raportează insetul lui ca padding, suprascriind padding-ul real al rândului).
    // Dan (2026-11-27): HDR psihovizual pe randul de meniu - umplerea colorata -> BUTTON, inelul de selectie
    // (contur fara umplere) -> SELECTION; conturul alb al cutiei NU se atinge.
    private fun danDimPopupRow(context: Context, d: android.graphics.drawable.Drawable) {
        when (d) {
            is android.graphics.drawable.DrawableContainer ->
                (d.constantState as? android.graphics.drawable.DrawableContainer.DrawableContainerState)
                        ?.children?.filterNotNull()?.forEach { danDimPopupRow(context, it) }
            is android.graphics.drawable.LayerDrawable ->
                for (i in 0 until d.numberOfLayers) d.getDrawable(i)?.let { danDimPopupRow(context, it) }
            is android.graphics.drawable.InsetDrawable -> d.drawable?.let { danDimPopupRow(context, it) }
            is android.graphics.drawable.GradientDrawable -> {
                val fill = d.color?.defaultColor ?: android.graphics.Color.TRANSPARENT
                if (android.graphics.Color.alpha(fill) > 0)
                    d.setColor(org.videolan.vlc.util.DanHdrUi.dim(fill, org.videolan.vlc.util.DanHdrUi.BUTTON))
                else d.setStroke((2 * context.resources.displayMetrics.density).toInt(),
                        color(context, R.color.dan_green_focus, org.videolan.vlc.util.DanHdrUi.SELECTION))
            }
        }
    }

    /** Dan (2026-12-22): inelul de selectie al randului de pop-up (forma fara umplere) in culoarea [ring]; cutia neatinsa. */
    private fun danFocusPopupRow(context: Context, d: android.graphics.drawable.Drawable, ring: Int) {
        when (d) {
            is android.graphics.drawable.DrawableContainer ->
                (d.constantState as? android.graphics.drawable.DrawableContainer.DrawableContainerState)
                        ?.children?.filterNotNull()?.forEach { danFocusPopupRow(context, it, ring) }
            is android.graphics.drawable.LayerDrawable ->
                for (i in 0 until d.numberOfLayers) d.getDrawable(i)?.let { danFocusPopupRow(context, it, ring) }
            is android.graphics.drawable.InsetDrawable -> d.drawable?.let { danFocusPopupRow(context, it, ring) }
            is android.graphics.drawable.GradientDrawable -> {
                val fill = d.color?.defaultColor ?: return   // fara culoare simpla = nu e inelul (inelul are umplere transparenta)
                if (android.graphics.Color.alpha(fill) == 0) d.setStroke((2 * context.resources.displayMetrics.density).toInt(), ring)
            }
        }
    }

    /** Dan (2026-12-22): umplerea randului de pop-up (zona colorata, nu conturul / inelul de selectie) in culoarea [fill]. */
    private fun danFillPopupRow(d: android.graphics.drawable.Drawable, fill: Int) {
        when (d) {
            is android.graphics.drawable.DrawableContainer ->
                (d.constantState as? android.graphics.drawable.DrawableContainer.DrawableContainerState)
                        ?.children?.filterNotNull()?.forEach { danFillPopupRow(it, fill) }
            is android.graphics.drawable.LayerDrawable ->
                for (i in 0 until d.numberOfLayers) d.getDrawable(i)?.let { danFillPopupRow(it, fill) }
            is android.graphics.drawable.InsetDrawable -> d.drawable?.let { danFillPopupRow(it, fill) }
            is android.graphics.drawable.GradientDrawable -> {
                val c = d.color?.defaultColor ?: return
                if (android.graphics.Color.alpha(c) > 0) d.setColor(fill)
            }
        }
    }

    /** Dan (2026-12-20): gradientul / transparenta temei pe umplerea randului de pop-up (aceleasi valori ca la butoane). */
    private fun danGradientPopupRow(d: android.graphics.drawable.Drawable, grad: String) {
        when (d) {
            is android.graphics.drawable.DrawableContainer ->
                (d.constantState as? android.graphics.drawable.DrawableContainer.DrawableContainerState)
                        ?.children?.filterNotNull()?.forEach { danGradientPopupRow(it, grad) }
            is android.graphics.drawable.LayerDrawable ->
                for (i in 0 until d.numberOfLayers) d.getDrawable(i)?.let { danGradientPopupRow(it, grad) }
            is android.graphics.drawable.InsetDrawable -> d.drawable?.let { danGradientPopupRow(it, grad) }
            is android.graphics.drawable.GradientDrawable -> {
                val fill = d.color?.defaultColor ?: return
                if (android.graphics.Color.alpha(fill) == 0) return   // contur / inel de selectie - neatinse
                when (grad) {
                    GRADIENT_1 -> {
                        d.orientation = android.graphics.drawable.GradientDrawable.Orientation.BL_TR
                        d.colors = intArrayOf(blend(fill, android.graphics.Color.BLACK, 0.05f), blend(fill, android.graphics.Color.WHITE, 0.20f))
                    }
                    else -> {
                        val a = when (grad) { GRADIENT_TRANSPARENT -> 191; GRADIENT_TRANSPARENT_2 -> 204; else -> 217 }
                        d.setColor(android.graphics.Color.argb(a, android.graphics.Color.red(fill), android.graphics.Color.green(fill), android.graphics.Color.blue(fill)))
                    }
                }
            }
        }
    }

    fun applyToPopupRow(context: Context, row: TextView, textOverrideColorRes: Int? = null) {
        val color = currentColor(context)
        val defaultTextColorRes = if (color == COLOR_WHITE) R.color.dan_green else android.R.color.white
        val textColorRes = textOverrideColorRes ?: defaultTextColorRes

        val bgRes = when (color) {
            COLOR_RED -> R.drawable.dan_menu_item_selector_red
            COLOR_BLUE -> R.drawable.dan_menu_item_selector_blue
            COLOR_ORANGE -> R.drawable.dan_menu_item_selector_orange
            COLOR_WHITE -> R.drawable.dan_menu_item_selector_white
            COLOR_SLATE -> R.drawable.dan_menu_item_selector_slate
            COLOR_GREEN, COLOR_PALETTE_BLUE -> null
            else -> R.drawable.dan_menu_item_selector   // Dan (2026-12-22): culorile noi = randul verde original, recolorat mai jos
        }
        if (bgRes != null) {
            val paddingStart = row.paddingStart
            val paddingTop = row.paddingTop
            val paddingEnd = row.paddingEnd
            val paddingBottom = row.paddingBottom

            row.setBackgroundResource(bgRes)

            row.setPaddingRelative(paddingStart, paddingTop, paddingEnd, paddingBottom)
            // Dan (2026-12-22): culorile noi - doar umplerea (cutia) ia culoarea; conturul alb si inelul de selectie neatinse
            if (bgRes == R.drawable.dan_menu_item_selector)
                row.background?.mutate()?.let { danFillPopupRow(it, accentColor(context, color)) }
        }
        // Dan (2026-11-27): HDR psihovizual - randul (umplere, contur, inel de focus) inchis cu 30%
        // Dan (2026-11-27): doar umplerea (verdele butonului) si inelul de selectie - conturul ALB ramane alb
        if (org.videolan.vlc.util.DanHdrUi.isDark()) row.background?.mutate()?.let { danDimPopupRow(context, it) }
        // Dan (2026-12-22): DOAR selectia (linia din jurul randului focusat) in culoarea de la "Focus"; implicit = neatinsa.
        // INAINTE de gradient: dupa Gradient 1 cutia nu mai are o culoare simpla si era luata drept selectie (conturul ei
        // alb se colora).
        chosenFocusColor(context)?.let { fc -> row.background?.mutate()?.let { danFocusPopupRow(context, it, fc) } }
        // Dan (2026-12-20): Teme -> Gradient si la pop-up-uri, ca la butoane: doar umplerea colorata (conturul alb si inelul
        // de selectie neatinse); Alb ramane fara (ca la butoane). Dezactivat = randul ca inainte.
        val grad = gradient(context)
        if (color != COLOR_WHITE && (grad == GRADIENT_1 || grad == GRADIENT_TRANSPARENT || grad == GRADIENT_TRANSPARENT_2 || grad == GRADIENT_TRANSPARENT_3))
            row.background?.mutate()?.let { danGradientPopupRow(it, grad) }
        row.setTextColor(ContextCompat.getColor(context, textColorRes))   // textul NU se inchide (Dan)
    }
}
