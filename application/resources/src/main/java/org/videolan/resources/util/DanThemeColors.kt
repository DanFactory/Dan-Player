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

package org.videolan.resources.util

import org.videolan.tools.KEY_DAN_BUTTON_COLOR
import org.videolan.tools.KEY_DAN_FOCUS_COLOR
import org.videolan.tools.KEY_DAN_MENU_COLOR
import org.videolan.tools.KEY_DAN_PIP_FRAME_COLOR
import org.videolan.tools.Settings
import org.videolan.resources.R

/**
 * Dan (2026-12-22): culorile butoanelor din Teme -> "Culoare" / "Culoare meniuri", in ordinea din pop-up: griul pieselor din
 * playlist, verdele original (implicit la butoane) + cele 20 alese de Dan. Valoarea salvata in KEY_DAN_BUTTON_COLOR = cheia de aici. Culorile vechi (alb, rosu, albastru, portocaliu,
 * ardezie) au fost scoase: o valoare salvata care nu mai e in lista inseamna verdele implicit (normalize).
 * Folosit si de Teme (modulul television) si de rama PIP (vlc-android), ca sa fie un singur loc.
 */
object DanThemeColors {
    const val GREEN = "green"

    /** cheie -> culoare -> nume (nume = pentru pop-up-urile de ajutor de mai tarziu; inca neafisate) */
    class Entry(val key: String, val colorRes: Int, val nameRes: Int)

    const val GREY = "grey"
    const val GREEN_FOCUS = "green_focus"

    val ALL: List<Entry> = listOf(
        Entry(GREY, R.color.dan_c_grey, 0),   // Dan (2026-12-22): griul pieselor din playlist - si la butoane (liste similare)
        Entry(GREEN, R.color.dan_green, 0),
        Entry(GREEN_FOCUS, R.color.dan_green_focus, 0),   // Dan (2026-12-25): verdele selectiei implicite - in toate listele de culori
        Entry("cyclamen", R.color.dan_c_cyclamen, R.string.dan_color_cyclamen),
        Entry("cyclamen_bright", R.color.dan_c_cyclamen_bright, R.string.dan_color_cyclamen_bright),
        Entry("cyclamen_orchid", R.color.dan_c_cyclamen_orchid, R.string.dan_color_cyclamen_orchid),
        Entry("cyclamen_amethyst", R.color.dan_c_cyclamen_amethyst, R.string.dan_color_cyclamen_amethyst),
        Entry("burgundy", R.color.dan_c_burgundy, R.string.dan_color_burgundy),
        Entry("pink_bright", R.color.dan_c_pink_bright, R.string.dan_color_pink_bright),
        Entry("pink_pastel", R.color.dan_c_pink_pastel, R.string.dan_color_pink_pastel),
        Entry("raspberry_pink_bright", R.color.dan_c_raspberry_pink_bright, R.string.dan_color_raspberry_pink_bright),
        Entry("ruby_red", R.color.dan_c_ruby_red, R.string.dan_color_ruby_red),
        Entry("red_intense", R.color.dan_c_red_intense, R.string.dan_color_red_intense),
        Entry("periwinkle_blue", R.color.dan_c_periwinkle_blue, R.string.dan_color_periwinkle_blue),
        Entry("royal_blue", R.color.dan_c_royal_blue, R.string.dan_color_royal_blue),
        Entry("emerald_green", R.color.dan_c_emerald_green, R.string.dan_color_emerald_green),
        Entry("emerald_green_deep", R.color.dan_c_emerald_green_deep, R.string.dan_color_emerald_green_deep),
        Entry("grass_green", R.color.dan_c_grass_green, R.string.dan_color_grass_green),
        Entry("kiwi_green", R.color.dan_c_kiwi_green, R.string.dan_color_kiwi_green),
        Entry("kiwi_leaf", R.color.dan_c_kiwi_leaf, 0),   // Dan (2026-12-25): verdele facut de Dan in paleta - butoanele temei Kiwi
        Entry("saffron_yellow", R.color.dan_c_saffron_yellow, R.string.dan_color_saffron_yellow),
        Entry("honey_yellow", R.color.dan_c_honey_yellow, R.string.dan_color_honey_yellow),
        Entry("cafe_au_lait_beige", R.color.dan_c_cafe_au_lait_beige, R.string.dan_color_cafe_au_lait_beige),
        Entry("cappuccino_brown", R.color.dan_c_cappuccino_brown, R.string.dan_color_cappuccino_brown)
    )
    private val BY_KEY = ALL.associateBy { it.key }

    /** valoarea salvata -> o cheie valida (o culoare scoasa din lista sau necunoscuta = verdele implicit) */
    fun normalize(saved: String?): String = if (isValid(saved)) saved!! else GREEN

    /** culoarea pentru valoarea salvata (scoasa / necunoscuta = verde); a utilizatorului = chiar cheia ei */
    fun color(context: android.content.Context, saved: String?): Int =
            if (isCustom(saved)) android.graphics.Color.parseColor(saved)
            else androidx.core.content.ContextCompat.getColor(context, BY_KEY[normalize(saved)]!!.colorRes)

    /* Dan (2026-12-25): culorile adaugate de utilizator din paleta ("Personalizat" in listele de culori). Cheia = "#RRGGBB",
     * deci merge oriunde merge o cheie din lista. Lista lor (cea mai noua prima) nu e atinsa de "Default" / "Resetare setari". */
    private const val KEY_CUSTOM = "dan_custom_colors"
    private val CUSTOM = Regex("#[0-9A-F]{6}")

    fun isCustom(key: String?): Boolean = key != null && CUSTOM.matches(key)
    fun isValid(key: String?): Boolean = key != null && (BY_KEY.containsKey(key) || isCustom(key))

    fun custom(context: android.content.Context): List<String> =
            (Settings.getInstance(context).getString(KEY_CUSTOM, "") ?: "").split(',').filter { isCustom(it) }

    /** adauga in fata listei; intoarce cheia */
    fun addCustom(context: android.content.Context, color: Int): String {
        val key = String.format(java.util.Locale.US, "#%06X", color and 0xFFFFFF)
        Settings.getInstance(context).edit().putString(KEY_CUSTOM, (listOf(key) + custom(context).filter { it != key }).joinToString(",")).apply()
        return key
    }

    /** sterge din lista; unde era folosita, revine culoarea implicita a locului */
    fun removeCustom(context: android.content.Context, key: String) {
        val prefs = Settings.getInstance(context)
        val editor = prefs.edit().putString(KEY_CUSTOM, custom(context).filter { it != key }.joinToString(","))
        for (k in arrayOf(KEY_DAN_BUTTON_COLOR, KEY_DAN_MENU_COLOR, KEY_DAN_FOCUS_COLOR, KEY_DAN_PIP_FRAME_COLOR))
            if (prefs.getString(k, null) == key) editor.remove(k)
        editor.apply()
    }
}
