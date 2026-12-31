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

import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.PopupWindow
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import org.videolan.television.R
import org.videolan.television.ui.audioplayer.AudioPlayerActivity
import org.videolan.television.viewmodel.MainTvModel
import org.videolan.television.viewmodel.MainTvModel.Companion.getMainTvModel
import org.videolan.tools.Settings
import org.videolan.vlc.gui.helpers.setupDpadClickable
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.gui.video.VideoPlayerActivity
import org.videolan.vlc.gui.view.MiniVisualizer
import java.io.File

class ThemesTvFragment : Fragment() {

    private lateinit var model: MainTvModel
    private var wallpaperImage: ImageView? = null
    private var wallpaperCtl: DanWallpaperController? = null
    private var lastThemeSignature: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        model = getMainTvModel()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        return inflater.inflate(R.layout.fragment_themes_tv, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        wallpaperImage = view.findViewById(R.id.main_wallpaper)
        wallpaperCtl = wallpaperImage?.let { DanWallpaperController(this, it) }
        loadCustomWallpaper()

        setupShapeButtons(view)
        // Dan (2026-12-25): ecranul se deschide DIRECT cu focusul pe primul buton din stanga - pus acum, inainte de primul desen
        // (fara post: altfel Android il pune intai pe "Acum se reda" si apoi se vede mutarea)
        if (savedInstanceState == null && Settings.device.isTv) view.findViewById<View>(R.id.theme_btn_1)?.requestFocus()

        // Now Playing Indicator (same data source/mechanism as PlusTvFragment/DanTvFragment)
        DanCenterSearch.setup(view)
        val nowPlayingContainer = view.findViewById<View>(R.id.now_playing_container)
        val nowPlayingTitle = view.findViewById<TextView>(R.id.now_playing_title)
        DanTouchGrid.limitNowPlayingPortrait(nowPlayingTitle)   // Dan (2026-12-29): telefon/tableta, portret
        val nowPlayingVisualizer = view.findViewById<MiniVisualizer>(R.id.now_playing_visualizer)
        nowPlayingVisualizer.setBarColor(DanButtonTheme.accentOrGreen(requireContext()))

        model.nowPlaying.observe(viewLifecycleOwner) { list ->
            if (list != null && list.isNotEmpty()) {
                val item = list[0]
                nowPlayingContainer.visibility = View.VISIBLE
                DanCenterSearch.onNowPlayingShown(view, true)
                nowPlayingTitle.text = item.title

                val service = PlaybackService.instance
                if (service != null && service.isPlaying) nowPlayingVisualizer.start() else nowPlayingVisualizer.stop()

                nowPlayingContainer.setOnClickListenerDebounced {
                    if (service != null && service.currentMediaWrapper != null) {
                        if (service.danResumeVideoFromBackground()) return@setOnClickListenerDebounced   // Dan (2026-12-11): film din Fundal -> playerul video
                        // Dan (2026-11-20): vezi PlaybackService.hasVideoToShow
                        val intent = if (service.hasVideoToShow) {
                            Intent(requireContext(), VideoPlayerActivity::class.java)
                        } else {
                            // Dan (2026-11-20): fereastra PIP se inchide, revine la iesirea din playerul audio
                            service.closePopupForAudioPlayer()
                            Intent(requireContext(), AudioPlayerActivity::class.java)
                        }
                        startActivity(intent)
                    }
                }
            } else {
                nowPlayingContainer.visibility = View.GONE
                DanCenterSearch.onNowPlayingShown(view, false)
                nowPlayingVisualizer.stop()
            }
        }

        PlaybackService.serviceFlow.onEach { service ->
            if (service != null && nowPlayingContainer.visibility == View.VISIBLE) {
                if (service.isPlaying) nowPlayingVisualizer.start() else nowPlayingVisualizer.stop()
            }
        }.launchIn(viewLifecycleOwner.lifecycleScope)

        nowPlayingContainer.setupDpadClickable(onFocus = { hasFocus ->
            nowPlayingContainer.z = if (hasFocus) 15f else 0f
            nowPlayingTitle.setTextColor(if (hasFocus) DanButtonTheme.accentOrGreen(requireContext()) else DanButtonTheme.color(requireContext(), R.color.dan_text_dark))
        })
    }

    override fun onResume() {
        super.onResume()
        DanCenterSearch.applyPosition(view)   // Dan (2026-12-18): "Pozitie cautare TV" schimbata din Setari se vede la revenire
        model.refresh()
        val signature = DanButtonTheme.themeSignature(requireContext())
        if (signature != lastThemeSignature) {
            lastThemeSignature = signature
            view?.findViewById<MiniVisualizer>(R.id.now_playing_visualizer)?.setBarBackgrounds {   // Dan (2026-12-21): barele cu efectele temei
                DanButtonTheme.themedFill(requireContext(), DanButtonTheme.accentOrGreen(requireContext()))
            }
            view?.let { refreshShapeButtonColors(it) }
            DanButtonTheme.applyScreenBackground(requireContext(), view)   // Dan (2026-12-18): TEST tema albastra
        }
    }

    // Dan (2026-12-14): wallpaper universal (poza / SVG / WebP-GIF animat) - DanWallpaper.kt
    private fun loadCustomWallpaper() {
        wallpaperCtl?.load()
    }

    // Cele 4 butoane fixe (formă pătrată/circulară, plină/contur) - reutilizează direct
    // dan_card_browse.xml (aceleași dimensiuni/padding ca în PLUS, card_title ascuns), doar
    // fundalul/focus ring-ul/tint-ul iconului diferă per buton. Aceeași logică de focus (toggle
    // focus_border + z) ca BrowseAdapter din PlusTvFragment.
    private data class ShapeButtonConfig(val rootId: Int, val bgRes: Int, val focusRes: Int, val iconTintColorRes: Int, val shapeKey: String)

    private fun setupShapeButtons(root: View) {
        val configs = listOf(
            ShapeButtonConfig(R.id.theme_btn_1, R.drawable.dan_card_rounded_green, R.drawable.dan_card_focus_border, android.R.color.white, DanButtonTheme.SHAPE_SQUARE_FILLED),
            ShapeButtonConfig(R.id.theme_btn_2, R.drawable.dan_card_square_outline, R.drawable.dan_card_focus_border, R.color.dan_green, DanButtonTheme.SHAPE_SQUARE_OUTLINE),
            ShapeButtonConfig(R.id.theme_btn_3, R.drawable.dan_card_disc_green, R.drawable.dan_card_focus_border_circle, android.R.color.white, DanButtonTheme.SHAPE_DISC_FILLED),
            ShapeButtonConfig(R.id.theme_btn_4, R.drawable.dan_card_circle_outline, R.drawable.dan_card_focus_border_circle, R.color.dan_green, DanButtonTheme.SHAPE_DISC_OUTLINE)
        )

        configs.forEach { config ->
            val buttonRoot = root.findViewById<ViewGroup>(config.rootId)
            val focusBorder = buttonRoot.findViewById<View>(R.id.focus_border)
            val cardBg = buttonRoot.findViewById<View>(R.id.card_bg)
            val icon = buttonRoot.findViewById<ImageView>(R.id.card_icon)
            buttonRoot.findViewById<View>(R.id.card_title).visibility = View.INVISIBLE   // Dan (2026-12-18): loc pastrat - cartile se aliniaza cu Teme / Focus (care au nume)

            cardBg.background = ContextCompat.getDrawable(requireContext(), config.bgRes)
            focusBorder.background = ContextCompat.getDrawable(requireContext(), config.focusRes)
            icon.setImageResource(R.drawable.ic_dan_x)
            icon.imageTintList = ContextCompat.getColorStateList(requireContext(), config.iconTintColorRes)

            // Dan (2026-12-22): primul = "Forma" (pop-up cu cele 4 forme, ia forma aleasa), al doilea = "Culoare" (pop-up cu
            // culorile, pastreaza forma); al treilea = "Culoare meniuri" (deocamdata fundalul pieselor din playlist);
            // al patrulea: X fara functie deocamdata
            when (config.rootId) {
                R.id.theme_btn_1 -> {
                    buttonRoot.findViewById<TextView>(R.id.card_title).apply { setText(org.videolan.resources.R.string.dan_theme_shape); visibility = View.VISIBLE }
                    buttonRoot.setOnClickListenerDebounced { showShapePopup(buttonRoot) }
                }
                R.id.theme_btn_2 -> {
                    buttonRoot.findViewById<TextView>(R.id.card_title).apply { setText(org.videolan.resources.R.string.dan_theme_color); visibility = View.VISIBLE }
                    buttonRoot.setOnClickListenerDebounced { showColorOptionsMenu(buttonRoot, DanButtonTheme.currentShape(requireContext())) }
                }
                R.id.theme_btn_3 -> {
                    buttonRoot.findViewById<TextView>(R.id.card_title).apply { setText(org.videolan.resources.R.string.dan_theme_menu_color); visibility = View.VISIBLE }
                    buttonRoot.setOnClickListenerDebounced { showMenuColorPopup(buttonRoot) }
                }
                // Dan (2026-12-24): "Forma rama" (rama PIP): Implicit / Bicolor
                R.id.theme_btn_4 -> {
                    buttonRoot.findViewById<TextView>(R.id.card_title).apply { setText(org.videolan.resources.R.string.dan_theme_frame_shape); visibility = View.VISIBLE }
                    buttonRoot.setOnClickListenerDebounced {
                        showShapeOptionsPopup(buttonRoot, listOf(org.videolan.resources.R.string.list_title_ellipsize_default to "",
                                org.videolan.resources.R.string.dan_theme_bicolor to org.videolan.tools.DAN_SHAPE_BICOLOR,
                                org.videolan.resources.R.string.dan_theme_frame_tv to org.videolan.tools.DAN_SHAPE_TV),   // Dan (2026-12-24): + TV
                                DanButtonTheme.frameShape(requireContext())) { DanButtonTheme.setFrameShape(requireContext(), it) }
                    }
                }
            }
            buttonRoot.setupDpadClickable(onFocus = { hasFocus ->
                focusBorder.visibility = if (hasFocus) View.VISIBLE else View.INVISIBLE
                buttonRoot.z = if (hasFocus) 20f else 0f
            })
            if (!Settings.device.isTv) focusBorder.visibility = View.INVISIBLE
        }

        refreshShapeButtonColors(root)
        setupNamedButtons(root)
    }

    /** Dan (2026-12-18): in dreapta celor 4, doua butoane NORMALE (forma si culoarea temei alese, ca butoanele din Home),
     *  cu nume, fara iconita: "Teme" si "Focus". Functia lor (temele presetate / culoarea focusului) vine ulterior. */
    private val namedButtonIds = listOf(R.id.theme_btn_themes to org.videolan.resources.R.string.dan_theme_focus_shape,   // Dan (2026-12-24): fostul "Teme"
            R.id.theme_btn_gradient to org.videolan.resources.R.string.dan_theme_effects,
            R.id.theme_btn_pip_frame to org.videolan.resources.R.string.dan_theme_pip_frame,
            R.id.theme_btn_focus to org.videolan.resources.R.string.dan_theme_focus,
            R.id.theme_btn_default to org.videolan.resources.R.string.list_title_ellipsize_default)   // Dan (2026-12-20)

    private fun setupNamedButtons(root: View) {
        namedButtonIds.forEach { (rootId, titleRes) ->
            val buttonRoot = root.findViewById<ViewGroup>(rootId) ?: return@forEach
            val focusBorder = buttonRoot.findViewById<View>(R.id.focus_border)
            val icon = buttonRoot.findViewById<ImageView>(R.id.card_icon)
            icon.visibility = View.GONE
            buttonRoot.findViewById<TextView>(R.id.card_title).setText(titleRes)
            // Dan (2026-12-18): TEST - "Teme" deschide pop-up-ul cu temele (deocamdata una: albastra); "Focus" inca fara functie
            // Dan (2026-12-24): "Forma focus" (butoane + carduri History): Implicit / Bicolor (fostul "Teme" - paleta albastra de test)
            if (rootId == R.id.theme_btn_themes) buttonRoot.setOnClickListenerDebounced {
                showShapeOptionsPopup(buttonRoot, listOf(org.videolan.resources.R.string.list_title_ellipsize_default to "",
                        org.videolan.resources.R.string.dan_theme_bicolor to org.videolan.tools.DAN_SHAPE_BICOLOR),
                        if (DanButtonTheme.focusBicolor(requireContext())) org.videolan.tools.DAN_SHAPE_BICOLOR else "") { key ->
                    DanButtonTheme.setFocusBicolor(requireContext(), key == org.videolan.tools.DAN_SHAPE_BICOLOR)
                    refreshShapeButtonColors(requireView())
                    lastThemeSignature = DanButtonTheme.themeSignature(requireContext())
                }
            }
            if (rootId == R.id.theme_btn_gradient) buttonRoot.setOnClickListenerDebounced { showGradientPopup(buttonRoot) }
            if (rootId == R.id.theme_btn_focus) buttonRoot.setOnClickListenerDebounced { showFocusColorPopup(buttonRoot) }   // Dan (2026-12-22)
            if (rootId == R.id.theme_btn_pip_frame) buttonRoot.setOnClickListenerDebounced { showPipFrameColorPopup(buttonRoot) }   // Dan (2026-12-23)
            // Dan (2026-12-20): "Default" - cu sageata circulara; toata zona Teme (forma, culoare, gradient, paleta) la implicit
            if (rootId == R.id.theme_btn_default) {
                icon.visibility = View.VISIBLE
                icon.setImageResource(R.drawable.ic_theme_default)
                buttonRoot.setOnClickListenerDebounced { resetThemesToDefault() }
            }
            DanButtonTheme.applyToCard(requireContext(), buttonRoot.findViewById(R.id.card_bg), focusBorder, icon)
            buttonRoot.setupDpadClickable(onFocus = { hasFocus ->
                focusBorder.visibility = if (hasFocus) View.VISIBLE else View.INVISIBLE
                buttonRoot.z = if (hasFocus) 20f else 0f
            })
            if (!Settings.device.isTv) focusBorder.visibility = View.INVISIBLE
        }
    }

    /** Dan (2026-12-20): butonul "Default" - tot ce se alege in Teme revine la implicit (ca la o instalare noua). */
    private fun resetThemesToDefault() {
        DanButtonTheme.applyInstallTheme(requireContext())
        refreshShapeButtonColors(requireView())
        DanButtonTheme.applyScreenBackground(requireContext(), view)
        lastThemeSignature = DanButtonTheme.themeSignature(requireContext())
    }

    // Cele 4 butoane rămân mereu fixe ca formă (referințele de selecție), dar verdele lor
    // urmează tema activă - EXCEPT Alb, unde rămân verzi (nu alb-transparent, ca să rămână
    // lizibile pe fundal deschis) - aceeași regulă ca DanButtonTheme.accentOrGreenRaw()
    // deja folosită la Now Playing. Butoanele 1/3 (pline) au iconul alb fix; butoanele 2/4
    // (contur) au iconul aliniat la aceeași culoare ca și conturul.
    private fun refreshShapeButtonColors(root: View) {
        val colorStateList = android.content.res.ColorStateList.valueOf(DanButtonTheme.accentOrGreenRaw(requireContext()))
        val outlineButtonIds = setOf(R.id.theme_btn_2, R.id.theme_btn_4)
        // Dan (2026-12-18): butoanele "Teme" / "Focus" urmeaza tema aleasa (forma + culoare), ca butoanele din Home
        namedButtonIds.forEach { (id, _) -> root.findViewById<ViewGroup>(id)?.let { b -> DanButtonTheme.applyToCard(requireContext(), b.findViewById(R.id.card_bg), b.findViewById(R.id.focus_border), b.findViewById(R.id.card_icon)) } }
        // Dan (2026-12-18): TEST tema albastra - rama de selectie a celor 4 (refacuta, apoi bleu daca e tema)
        mapOf(R.id.theme_btn_1 to R.drawable.dan_card_focus_border, R.id.theme_btn_2 to R.drawable.dan_card_focus_border,
                R.id.theme_btn_3 to R.drawable.dan_card_focus_border_circle, R.id.theme_btn_4 to R.drawable.dan_card_focus_border_circle).forEach { (id, res) ->
            root.findViewById<ViewGroup>(id)?.findViewById<View>(R.id.focus_border)?.let { fb ->
                fb.background = ContextCompat.getDrawable(requireContext(), res)
                DanButtonTheme.tintButtonFocus(requireContext(), fb)
            }
        }

        listOf(R.id.theme_btn_1, R.id.theme_btn_2, R.id.theme_btn_3, R.id.theme_btn_4).forEach { rootId ->
            val buttonRoot = root.findViewById<ViewGroup>(rootId)
            buttonRoot.findViewById<View>(R.id.card_bg).backgroundTintList = colorStateList
            if (rootId in outlineButtonIds) {
                buttonRoot.findViewById<ImageView>(R.id.card_icon).imageTintList = colorStateList
            }
        }
        // Dan (2026-12-22): butonul "Forma" arata ca butonul cu X de pana acum al formei alese (fundal, rama, X alb pe
        // formele pline / colorat pe cele goale)
        root.findViewById<ViewGroup>(R.id.theme_btn_1)?.let { b ->
            val shape = DanButtonTheme.currentShape(requireContext())
            val outline = shape == DanButtonTheme.SHAPE_SQUARE_OUTLINE || shape == DanButtonTheme.SHAPE_DISC_OUTLINE
            val disc = shape == DanButtonTheme.SHAPE_DISC_FILLED || shape == DanButtonTheme.SHAPE_DISC_OUTLINE
            b.findViewById<View>(R.id.card_bg).apply {
                background = ContextCompat.getDrawable(requireContext(), when (shape) {
                    DanButtonTheme.SHAPE_SQUARE_OUTLINE -> R.drawable.dan_card_square_outline
                    DanButtonTheme.SHAPE_DISC_FILLED -> R.drawable.dan_card_disc_green
                    DanButtonTheme.SHAPE_DISC_OUTLINE -> R.drawable.dan_card_circle_outline
                    else -> R.drawable.dan_card_rounded_green
                })
                backgroundTintList = colorStateList
            }
            b.findViewById<ImageView>(R.id.card_icon).imageTintList =
                    if (outline) colorStateList else ContextCompat.getColorStateList(requireContext(), android.R.color.white)
            b.findViewById<View>(R.id.focus_border)?.let { fb ->
                fb.background = ContextCompat.getDrawable(requireContext(),
                        if (disc) R.drawable.dan_card_focus_border_circle else R.drawable.dan_card_focus_border)
                DanButtonTheme.tintButtonFocus(requireContext(), fb)
            }
        }
    }

    /** Dan (2026-12-22): pop-up-ul butonului "Forma": Patrat, Cerc, Disc, Patrat gol. Schimba doar forma - culoarea aleasa
     *  ramane; combinatia forma + culoare = exact tema de pana acum. Gri = activ acum. */
    private fun showShapePopup(anchor: View) {
        if (activePopup?.isShowing == true) return
        val inflater = LayoutInflater.from(requireContext())
        val container = inflater.inflate(R.layout.dan_options_menu, null) as ViewGroup
        val popup = DanPopupLongBack.create(requireActivity(), container)
        popup.elevation = 10f
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        activePopup = popup
        popup.setOnDismissListener { if (activePopup === popup) activePopup = null }
        val current = DanButtonTheme.currentShape(requireContext())
        val rowSpacing = resources.getDimensionPixelSize(R.dimen.dan_popup_row_spacing)
        var first: View? = null
        listOf(DanButtonTheme.SHAPE_SQUARE_FILLED to org.videolan.resources.R.string.dan_shape_square,
                DanButtonTheme.SHAPE_DISC_OUTLINE to org.videolan.resources.R.string.dan_shape_circle,
                DanButtonTheme.SHAPE_DISC_FILLED to org.videolan.resources.R.string.dan_shape_disc,
                DanButtonTheme.SHAPE_SQUARE_OUTLINE to org.videolan.resources.R.string.dan_shape_square_outline).forEachIndexed { i, (value, label) ->
            val row = inflater.inflate(R.layout.dan_menu_item, container, false) as TextView
            row.layoutParams = (row.layoutParams as ViewGroup.MarginLayoutParams).apply {
                width = resources.getDimensionPixelSize(R.dimen.dan_popup_menu_width)
                if (i > 0) topMargin = rowSpacing
            }
            row.isSingleLine = false; row.ellipsize = null   // "Patrat gol" pe doua randuri
            row.setPaddingRelative(0, row.paddingTop, 0, row.paddingBottom)
            row.setText(label)
            DanButtonTheme.applyToPopupRow(requireContext(), row,
                    textOverrideColorRes = if (value == current) org.videolan.resources.R.color.dan_grey_selected else null)
            row.setupDpadClickable()
            row.setOnClickListener {
                // culoarea salvata ramane (cea aleasa cu "Culoare"); doar forma se schimba
                val color = Settings.getInstance(requireContext()).getString(org.videolan.tools.KEY_DAN_BUTTON_COLOR, DanButtonTheme.COLOR_GREEN) ?: DanButtonTheme.COLOR_GREEN
                DanButtonTheme.setTheme(requireContext(), value, color)
                refreshShapeButtonColors(requireView())
                lastThemeSignature = DanButtonTheme.themeSignature(requireContext())
                popup.dismiss()
            }
            container.addView(row)
            if (first == null) first = row
        }
        container.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val xOffset = (anchor.width - container.measuredWidth) / 2
        val deadZone = resources.getDimensionPixelSize(R.dimen.dan_popup_anchor_dead_zone)
        val gap = resources.getDimensionPixelSize(R.dimen.dan_popup_button_gap)
        val yOffset = -(anchor.height + container.measuredHeight + gap - deadZone)
        popup.showAsDropDown(anchor, xOffset, yOffset)
        if (Settings.device.isTv) first?.requestFocus()
    }

    private data class ColorOption(val color: Int, val themeColor: String)

    private var activePopup: PopupWindow? = null

    // Pop-up cu 5 opțiuni colorate (Alb/Verde/Roșu/Albastru/Portocaliu) - același schelet
    // PopupWindow/poziționare ca showOptionsMenu() din PlusTvFragment, doar rânduri cu cerc
    // colorat în loc de text. Toate cele 5 opțiuni setează tema (formă=shapeKey + culoarea
    // rândului). Punctul gri de "activ" apare doar dacă shapeKey e chiar forma temei active.
    private fun showColorOptionsMenu(anchor: View, shapeKey: String) {
        val activeShape = DanButtonTheme.currentShape(requireContext())
        val options = org.videolan.resources.util.DanThemeColors.ALL.map { ColorOption(ContextCompat.getColor(requireContext(), it.colorRes), it.key) }
        showColorList(anchor, options, { if (shapeKey == activeShape) DanButtonTheme.currentColor(requireContext()) else null }) { key ->
            DanButtonTheme.setTheme(requireContext(), shapeKey, key)
            refreshShapeButtonColors(requireView())
        }
    }

    /** Dan (2026-12-22): butonul "Culoare meniuri" - aceeasi lista de culori ca "Culoare" (primul griul de pana acum, implicit aici) al
     *  randurilor din playlist. Deocamdata coloreaza doar fundalul pieselor din playlist, plin (fara gradient / transparenta). */
    private fun showMenuColorPopup(anchor: View) {
        // bulina gri = exact griul randurilor de acum (calculat); celelalte = culoarea de baza (pe rand ies 50% mai inchise)
        val options = org.videolan.resources.util.DanThemeColors.ALL.map {
            ColorOption(if (it.key == DanButtonTheme.MENU_COLOR_GREY) DanButtonTheme.serverGreyColor(requireContext())
                        else ContextCompat.getColor(requireContext(), it.colorRes), it.key) }
        showColorList(anchor, options, { DanButtonTheme.menuColor(requireContext()) }) { key -> DanButtonTheme.setMenuColor(requireContext(), key) }
    }

    /** Dan (2026-12-22): butonul "Focus" - rama de selectie a butoanelor: primul culoarea de focus de pana acum (implicit,
     *  neschimbata, doar aici), apoi aceeasi lista ca la "Culoare" / "Culoare meniuri"; pe selectie ies 30% mai inchise (butoane, linia din pop-up-uri, History). */
    private fun showFocusColorPopup(anchor: View) {
        // Dan (2026-12-25): verdele selectiei e deja prima bulina (implicit) - nu se repeta
        val options = listOf(ColorOption(DanButtonTheme.defaultFocusColor(requireContext()), DanButtonTheme.FOCUS_DEFAULT)) +
                org.videolan.resources.util.DanThemeColors.ALL.filter { it.key != org.videolan.resources.util.DanThemeColors.GREEN_FOCUS }.map { ColorOption(ContextCompat.getColor(requireContext(), it.colorRes), it.key) }
        showColorList(anchor, options, { DanButtonTheme.focusColor(requireContext()) }) { key ->
            DanButtonTheme.setFocusColor(requireContext(), key)
            refreshShapeButtonColors(requireView())
            lastThemeSignature = DanButtonTheme.themeSignature(requireContext())
        }
    }

    /** Dan (2026-12-23): butonul "Rama PIP" - aceeasi lista de culori ca "Culoare"; implicit = culoarea butoanelor. */
    private fun showPipFrameColorPopup(anchor: View) {
        val options = org.videolan.resources.util.DanThemeColors.ALL.map { ColorOption(ContextCompat.getColor(requireContext(), it.colorRes), it.key) }
        showColorList(anchor, options, { DanButtonTheme.pipFrameColor(requireContext()) }) { key -> DanButtonTheme.setPipFrameColor(requireContext(), key) }   // Dan (2026-12-24): pe 3, intre ceas si buton
    }

    /** Dan (2026-12-25): lista de culori deschisa se reface la intoarcerea din paleta (inainte sa se vada), cu focusul pe culoarea noua. */
    private var colorListRefill: ((String) -> Unit)? = null
    private val paletteLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.getStringExtra(DanColorPaletteActivity.EXTRA_KEY)?.let { colorListRefill?.invoke(it) }
    }

    /** lista de buline colorate (comuna "Culoare" / "Culoare meniuri" / "Focus" / "Rama PIP"), pe 3 coloane, intre ceas si buton;
     *  bulina gri de "activ" pe [activeKey]. Dan (2026-12-25): sus, pe toata latimea, "Personalizat" (paleta); apoi culorile
     *  adaugate de utilizator (apasare lunga -> "Sterge", inca un OK o sterge; BACK / alta bulina = renuntare), apoi [options]. */
    private fun showColorList(anchor: View, options: List<ColorOption>, activeKey: () -> String?, onPick: (String) -> Unit) {
        if (activePopup?.isShowing == true) return
        val ctx = requireContext()
        val density = resources.displayMetrics.density
        val columns = 3
        val inflater = LayoutInflater.from(ctx)
        val container = inflater.inflate(R.layout.dan_options_menu, null) as ViewGroup
        val lines = android.widget.LinearLayout(ctx).apply { orientation = android.widget.LinearLayout.VERTICAL }
        val scroll = android.widget.ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            isFocusable = false
            addView(lines, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        // "Personalizat": pastila (lateralele semicerc) cat cele 3 buline, in culoarea si cu efectul butoanelor
        val customButton = TextView(ctx).apply {
            setText(org.videolan.resources.R.string.custom)
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = android.view.Gravity.CENTER
            isSingleLine = true
            isClickable = true
            if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
        }
        fun paintCustom() {
            val ring = if (!customButton.hasFocus()) Color.TRANSPARENT else DanButtonTheme.chosenFocusColor(ctx)
                    ?: DanButtonTheme.color(ctx, R.color.dan_green_focus, org.videolan.vlc.util.DanHdrUi.SELECTION)
            customButton.background = DanColorPaletteActivity.pill(DanButtonTheme.themedFill(ctx, DanButtonTheme.accentOrGreen(ctx), 16f), ring, density)
            customButton.setPadding(0, 0, 0, 0)
            customButton.setTextColor(Color.WHITE)
        }
        customButton.setupDpadClickable(onFocus = { paintCustom() })
        paintCustom()
        customButton.setOnClickListenerDebounced {
            val active = activeKey()
            val start = options.firstOrNull { it.themeColor == active }?.color ?: org.videolan.resources.util.DanThemeColors.color(ctx, active)
            paletteLauncher.launch(android.content.Intent(ctx, DanColorPaletteActivity::class.java).putExtra(DanColorPaletteActivity.EXTRA_START, start))
        }
        container.addView(customButton, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (44 * density).toInt()).apply {
            marginStart = (2 * density).toInt(); marginEnd = marginStart
            topMargin = (2 * density).toInt(); bottomMargin = topMargin
        })
        container.addView(scroll, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        var pendingDelete: View? = null   // eticheta "Sterge" afisata
        fun cancelDelete(): Boolean {
            val label = pendingDelete ?: return false
            label.visibility = View.INVISIBLE
            pendingDelete = null
            return true
        }

        val popup = DanPopupLongBack.create(requireActivity(), container, onBack = { cancelDelete() })   // Dan (2026-12-20): + BACK lung
        popup.elevation = 10f
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        activePopup = popup

        // Dan (2026-12-22): lista sta INTRE buton si ceas (nu coboara peste buton, nu iese din ecran), doar randuri INTREGI de buline
        fun place() {
            val unspecified = View.MeasureSpec.UNSPECIFIED
            scroll.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
            container.measure(unspecified, unspecified)
            val rowH = if (lines.childCount > 0) lines.measuredHeight / lines.childCount else 0
            val rest = container.measuredHeight - lines.measuredHeight   // "Personalizat" + marginile
            val deadZone = resources.getDimensionPixelSize(R.dimen.dan_popup_anchor_dead_zone)
            val gap = resources.getDimensionPixelSize(R.dimen.dan_popup_button_gap)
            val anchorLoc = IntArray(2).also { anchor.getLocationOnScreen(it) }
            var topMargin = (16 * density).toInt()
            view?.findViewById<View>(R.id.clock_container)?.let { c ->
                val loc = IntArray(2).also { c.getLocationOnScreen(it) }
                topMargin = loc[1] + c.height + (8 * density).toInt()
            }
            val available = anchorLoc[1] - gap + deadZone - topMargin - rest
            val shown = if (rowH > 0) (available / rowH).coerceIn(1, lines.childCount) else 0
            scroll.layoutParams.height = shown * rowH
            val height = rest + shown * rowH
            val width = container.measuredWidth
            val xOffset = (anchor.width - width) / 2
            val yOffset = -(anchor.height + height + gap - deadZone)
            popup.width = width
            popup.height = height
            if (popup.isShowing) popup.update(anchor, xOffset, yOffset, width, height) else popup.showAsDropDown(anchor, xOffset, yOffset)
        }

        fun fill(focusKey: String?, focusIndex: Int = 0) {
            pendingDelete = null
            lines.removeAllViews()
            val active = activeKey()
            val rows = ArrayList<View>()
            var focusRow: View? = null
            val customs = org.videolan.resources.util.DanThemeColors.custom(ctx).map { ColorOption(org.videolan.resources.util.DanThemeColors.color(ctx, it), it) }
            (customs + options).forEachIndexed { index, option ->
                val row = inflater.inflate(R.layout.dan_color_menu_item, lines, false) as ViewGroup
                val focusRing = row.findViewById<View>(R.id.color_focus_ring)
                row.findViewById<View>(R.id.color_swatch).backgroundTintList = android.content.res.ColorStateList.valueOf(option.color)
                row.findViewById<View>(R.id.color_active_dot).visibility = if (option.themeColor == active) View.VISIBLE else View.GONE
                val deleteLabel = if (index < customs.size) deleteLabel(ctx).also { row.addView(it) } else null
                row.setupDpadClickable(onFocus = { hasFocus ->
                    focusRing.visibility = if (hasFocus) View.VISIBLE else View.INVISIBLE
                    if (!hasFocus && deleteLabel != null && pendingDelete === deleteLabel) cancelDelete()
                })
                if (!Settings.device.isTv) focusRing.visibility = View.INVISIBLE
                row.setOnClickListener {
                    if (deleteLabel != null && pendingDelete === deleteLabel) {
                        org.videolan.resources.util.DanThemeColors.removeCustom(ctx, option.themeColor)
                        refreshShapeButtonColors(requireView())
                        lastThemeSignature = DanButtonTheme.themeSignature(ctx)
                        paintCustom()
                        fill(null, index)
                        place()
                    } else {
                        onPick(option.themeColor)
                        popup.dismiss()
                    }
                }
                if (deleteLabel != null) row.setOnLongClickListener {
                    cancelDelete()
                    deleteLabel.visibility = View.VISIBLE
                    pendingDelete = deleteLabel
                    true
                }
                val line = (lines.getChildAt(lines.childCount - 1) as? ViewGroup)?.takeIf { it.childCount < columns }
                        ?: android.widget.LinearLayout(ctx).apply { orientation = android.widget.LinearLayout.HORIZONTAL; lines.addView(this) }
                line.addView(row)
                rows.add(row)
                if (option.themeColor == focusKey) focusRow = row
            }
            if (Settings.device.isTv) (focusRow ?: rows.getOrNull(focusIndex.coerceAtMost(rows.size - 1)))?.requestFocus()
        }

        val refill: (String) -> Unit = { key -> if (popup.isShowing) { fill(key); place() } }
        colorListRefill = refill
        popup.setOnDismissListener {
            if (activePopup === popup) activePopup = null
            if (colorListRefill === refill) colorListRefill = null
        }
        fill(null)
        place()
        if (Settings.device.isTv) ((lines.getChildAt(0) as? ViewGroup)?.getChildAt(0))?.requestFocus()
    }

    /** "Sterge": text negru pe fundal alb, peste bulina. */
    private fun deleteLabel(ctx: android.content.Context): TextView = TextView(ctx).apply {
        val density = resources.displayMetrics.density
        setText(org.videolan.resources.R.string.delete)
        setTextColor(Color.BLACK)
        gravity = android.view.Gravity.CENTER
        maxLines = 1
        background = android.graphics.drawable.GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = 4 * density }
        setPadding(0, 0, 0, 0)
        // Dan (2026-12-25): scrisul ca la butoane (14, bold); un cuvant mai lat (alte limbi) se micsoreaza cat sa incapa
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
        val room = 56 * density
        val wide = paint.measureText(text.toString())
        if (wide > room) setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f * room / wide)
        // doar DEASUPRA bulinei: marginile negative ii anuleaza latimea la asezare (celula ramane exact cat bulina), iar INVISIBLE
        // (nu GONE) = la aparitie / disparitie nu se reaseaza nimic - culorile nu se misca
        layoutParams = android.widget.FrameLayout.LayoutParams((60 * density).toInt(), (24 * density).toInt(), android.view.Gravity.CENTER).apply {
            marginStart = -(30 * density).toInt(); marginEnd = marginStart
        }
        visibility = View.INVISIBLE
    }

    /** Dan (2026-12-24): "Forma rama" (Implicit / Bicolor / TV) / "Forma focus" (Implicit / Bicolor); gri = activ acum. */
    private fun showShapeOptionsPopup(anchor: View, options: List<Pair<Int, String>>, activeKey: String, onPick: (String) -> Unit) {
        if (activePopup?.isShowing == true) return
        val inflater = LayoutInflater.from(requireContext())
        val container = inflater.inflate(R.layout.dan_options_menu, null) as ViewGroup
        val popup = DanPopupLongBack.create(requireActivity(), container)
        popup.elevation = 10f
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        activePopup = popup
        popup.setOnDismissListener { if (activePopup === popup) activePopup = null }
        var first: View? = null
        for ((label, key) in options) {
            val row = inflater.inflate(R.layout.dan_menu_item, container, false) as TextView
            row.layoutParams = (row.layoutParams as ViewGroup.MarginLayoutParams).apply { width = resources.getDimensionPixelSize(R.dimen.dan_popup_menu_width) }
            row.isSingleLine = true; row.ellipsize = null
            row.setPaddingRelative(0, row.paddingTop, 0, row.paddingBottom)
            row.setText(label)
            DanButtonTheme.applyToPopupRow(requireContext(), row,
                    textOverrideColorRes = if (key == activeKey) org.videolan.resources.R.color.dan_grey_selected else null)
            row.setupDpadClickable()
            row.setOnClickListener { onPick(key); popup.dismiss() }
            container.addView(row)
            if (first == null) first = row
        }
        container.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val xOffset = (anchor.width - container.measuredWidth) / 2
        val deadZone = resources.getDimensionPixelSize(R.dimen.dan_popup_anchor_dead_zone)
        val gap = resources.getDimensionPixelSize(R.dimen.dan_popup_button_gap)
        popup.showAsDropDown(anchor, xOffset, -(anchor.height + container.measuredHeight + gap - deadZone))
        if (Settings.device.isTv) first?.requestFocus()
    }

    /** Dan (2026-12-18): TEST tema - pop-up-ul butonului "Teme": o bulina albastra (albastrul inchis din playlisturi).
     *  + primul rand "Implicit" (ce aveam initial). Bulina: tema albastra (butoane albastru inchis, fundal Home albastru deschis, rama PIP albastru inchis,
     *  selectia bleu). Formele raman cele alese din cele 4. */
    private fun showPalettePopup(anchor: View) {
        if (activePopup?.isShowing == true) return
        val inflater = LayoutInflater.from(requireContext())
        val container = inflater.inflate(R.layout.dan_options_menu, null) as ViewGroup
        val popup = DanPopupLongBack.create(requireActivity(), container)   // Dan (2026-12-20): + BACK lung
        popup.elevation = 10f
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        activePopup = popup
        popup.setOnDismissListener { if (activePopup === popup) activePopup = null }

        // Dan (2026-12-18): primul rand "Implicit" - revine la ce aveam initial (fara tema); gri = activ acum
        val applyPalette = { blue: Boolean ->
            DanButtonTheme.setPaletteBlue(requireContext(), blue)
            refreshShapeButtonColors(requireView())
            DanButtonTheme.applyScreenBackground(requireContext(), view)
            lastThemeSignature = DanButtonTheme.themeSignature(requireContext())
            popup.dismiss()
        }
        val defaultRow = inflater.inflate(R.layout.dan_menu_item, container, false) as TextView
        // Dan (2026-12-18): latime FIXA = randurile pop-up-ului Wallpaper (dan_popup_menu_width); ce nu incape nu se vede
        defaultRow.layoutParams = (defaultRow.layoutParams as ViewGroup.MarginLayoutParams).apply { width = resources.getDimensionPixelSize(R.dimen.dan_popup_menu_width) }
        defaultRow.isSingleLine = true; defaultRow.ellipsize = null
        defaultRow.setPaddingRelative(0, defaultRow.paddingTop, 0, defaultRow.paddingBottom)   // Dan: textul pana la marginile pop-up-ului
        defaultRow.setText(org.videolan.resources.R.string.list_title_ellipsize_default)
        DanButtonTheme.applyToPopupRow(requireContext(), defaultRow,
                textOverrideColorRes = if (!DanButtonTheme.paletteBlue(requireContext())) org.videolan.resources.R.color.dan_grey_selected else null)
        defaultRow.setupDpadClickable()
        defaultRow.setOnClickListener { applyPalette(false) }
        container.addView(defaultRow)

        val row = inflater.inflate(R.layout.dan_color_menu_item, container, false)
        val swatch = row.findViewById<View>(R.id.color_swatch)
        val focusRing = row.findViewById<View>(R.id.color_focus_ring)
        val activeDot = row.findViewById<View>(R.id.color_active_dot)
        swatch.backgroundTintList = ContextCompat.getColorStateList(requireContext(), R.color.tv_card_content_dark)
        activeDot.visibility = if (DanButtonTheme.paletteBlue(requireContext())) View.VISIBLE else View.GONE
        row.setupDpadClickable(onFocus = { hasFocus -> focusRing.visibility = if (hasFocus) View.VISIBLE else View.INVISIBLE })
        if (!Settings.device.isTv) focusRing.visibility = View.INVISIBLE
        row.setOnClickListener { applyPalette(true) }
        row.layoutParams = android.widget.LinearLayout.LayoutParams(row.layoutParams).apply { gravity = android.view.Gravity.CENTER_HORIZONTAL }   // Dan (2026-12-18): bulina centrata sub "Implicit"
        container.addView(row)

        container.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val xOffset = (anchor.width - container.measuredWidth) / 2
        val deadZone = resources.getDimensionPixelSize(R.dimen.dan_popup_anchor_dead_zone)
        val gap = resources.getDimensionPixelSize(R.dimen.dan_popup_button_gap)
        val yOffset = -(anchor.height + container.measuredHeight + gap - deadZone)
        popup.showAsDropDown(anchor, xOffset, yOffset)
        if (Settings.device.isTv) defaultRow.requestFocus()
    }

    /** Dan (2026-12-18): pop-up-ul butonului "Gradient": "Dezactivat" (butoane pline, fara gradient) si "Gradient 1"
     *  (lumina din coltul stanga-sus). Gri = activ acum. */
    private fun showGradientPopup(anchor: View) {
        if (activePopup?.isShowing == true) return
        val inflater = LayoutInflater.from(requireContext())
        val container = inflater.inflate(R.layout.dan_options_menu, null) as ViewGroup
        val popup = DanPopupLongBack.create(requireActivity(), container)   // Dan (2026-12-20): + BACK lung
        popup.elevation = 10f
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        activePopup = popup
        popup.setOnDismissListener { if (activePopup === popup) activePopup = null }
        val current = DanButtonTheme.gradient(requireContext())
        val rowSpacing = resources.getDimensionPixelSize(R.dimen.dan_popup_row_spacing)
        var first: View? = null
        listOf(DanButtonTheme.GRADIENT_NONE to getString(org.videolan.resources.R.string.disabled),
                DanButtonTheme.GRADIENT_1 to getString(org.videolan.resources.R.string.dan_theme_gradient) + " 1",
                DanButtonTheme.GRADIENT_TRANSPARENT to getString(org.videolan.resources.R.string.dan_theme_transparent),
                DanButtonTheme.GRADIENT_TRANSPARENT_2 to getString(org.videolan.resources.R.string.dan_theme_transparent) + " 2",
                DanButtonTheme.GRADIENT_TRANSPARENT_3 to getString(org.videolan.resources.R.string.dan_theme_transparent) + " 3").forEachIndexed { i, (value, label) ->
            val row = inflater.inflate(R.layout.dan_menu_item, container, false) as TextView
            // Dan (2026-12-18): latime FIXA = randurile pop-up-ului Wallpaper (dan_popup_menu_width), toate egale; ce nu incape nu se vede
            row.layoutParams = (row.layoutParams as ViewGroup.MarginLayoutParams).apply {
                width = resources.getDimensionPixelSize(R.dimen.dan_popup_menu_width)
                if (i > 0) topMargin = rowSpacing
            }
            row.isSingleLine = true; row.ellipsize = null
            row.setPaddingRelative(0, row.paddingTop, 0, row.paddingBottom)   // Dan: textul pana la marginile pop-up-ului
            row.text = label
            DanButtonTheme.applyToPopupRow(requireContext(), row,
                    textOverrideColorRes = if (value == current) org.videolan.resources.R.color.dan_grey_selected else null)
            row.setupDpadClickable()
            row.setOnClickListener {
                DanButtonTheme.setGradient(requireContext(), value)
                refreshShapeButtonColors(requireView())
                lastThemeSignature = DanButtonTheme.themeSignature(requireContext())
                popup.dismiss()
            }
            container.addView(row)
            if (first == null) first = row
        }
        container.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val xOffset = (anchor.width - container.measuredWidth) / 2
        val deadZone = resources.getDimensionPixelSize(R.dimen.dan_popup_anchor_dead_zone)
        val gap = resources.getDimensionPixelSize(R.dimen.dan_popup_button_gap)
        val yOffset = -(anchor.height + container.measuredHeight + gap - deadZone)
        popup.showAsDropDown(anchor, xOffset, yOffset)
        if (Settings.device.isTv) first?.requestFocus()
    }
}
