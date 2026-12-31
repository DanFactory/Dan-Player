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
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.fragment.app.Fragment
import kotlinx.coroutines.launch
import androidx.lifecycle.lifecycleScope
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.resources.AndroidDevices
import org.videolan.resources.VLCInstance
import org.videolan.television.R
import org.videolan.television.ui.browser.TVActivity
import org.videolan.television.ui.preferences.PreferencesActivity
import org.videolan.tools.AppScope
import org.videolan.tools.KEY_DAN_PIP_EXIT_BACKGROUND
import org.videolan.tools.KEY_DAN_PIP_OUTSIDE
import org.videolan.tools.KEY_HISTORY_MAX_ITEMS
import org.videolan.tools.KEY_PLAYLIST_MODE_DUMMY
import org.videolan.tools.KEY_VIDEO_APP_SWITCH
import org.videolan.tools.KEY_VIDEO_RANGE_DUMMY
import org.videolan.tools.POPUP_FORCE_LEGACY
import org.videolan.tools.Settings
import org.videolan.tools.putSingle
import org.videolan.vlc.gui.DialogActivity
import org.videolan.vlc.gui.browser.FilePickerActivity
import org.videolan.vlc.gui.browser.KEY_PICKER_TYPE
import org.videolan.vlc.gui.helpers.restartMediaPlayer
import org.videolan.vlc.gui.helpers.setupDpadClickable
import org.videolan.vlc.providers.PickerType
import org.videolan.vlc.reloadLibrary
import java.io.File

/**
 * Dan (2026-11-17): butoanele din Plus si ce face fiecare, intr-un singur loc. Codul e MUTAT ca
 * atare din PlusTvFragment (ordine, iconite, meniuri, texte - neschimbate). Il folosesc doua
 * locuri: ecranul separat Plus (PlusTvFragment, pastrat ca varianta de rezerva) si modul Plus
 * din Home (DanTvFragment, randul de jos isi schimba butoanele). Comutarea intre ele:
 * DanTvFragment.PLUS_IN_HOME.
 */
class PlusMenuController(private val fragment: Fragment, private val host: Host) {

    /** Ce trebuie sa ofere ecranul care arata butoanele. */
    interface Host {
        /** View-ul butonului cu id-ul dat, ca ancora pentru meniuri (focusat, altfel dupa pozitie). */
        fun anchorFor(id: Int): View?
        /** Reconstruieste randul (textul/culoarea butonului Incognito s-au schimbat). */
        fun refreshPlusItems()
        fun launchWallpaperPicker(intent: Intent)
        fun reloadWallpaper()
        /** Dan (2026-12-25): o tema gata facuta s-a aplicat - ecranul isi reaplica tema (culori, forme, rama). */
        fun onThemeChanged() {}
    }

    /** Dan (2026-12-30): DOAR Android TV - ecranul [intent] sta peste Home / Plus, care isi ascunde tot in afara de wallpaper si ceas
     *  (DanScreenBehind). Transparenta, nu vizibilitate: focusul si asezarea raman neatinse. false = nu se poate, ca inainte. */
    private fun danOverHome(intent: Intent): Boolean {
        val root = fragment.view as? android.view.ViewGroup ?: return false
        if (!Settings.device.isTv) return false
        val hidden = HashMap<View, Float>()
        val content = { hide: Boolean ->
            if (hide) for (i in 0 until root.childCount) root.getChildAt(i).let { v ->
                if (v.id != R.id.main_wallpaper && v.id != R.id.clock_container && v !in hidden) { hidden[v] = v.alpha; v.alpha = 0f }
            } else { hidden.forEach { (v, a) -> v.alpha = a }; hidden.clear() }
        }
        // rezerva: ecranul din fata inchis de sistem, fara finish(). Observatorul e chemat o data si la adaugare (Home e activ)
        // -> [content] se pune dupa el
        var armed = false
        fragment.viewLifecycleOwner.lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onResume(owner: androidx.lifecycle.LifecycleOwner) {
                if (!armed) return
                if (org.videolan.vlc.util.DanScreenBehind.content === content) org.videolan.vlc.util.DanScreenBehind.show()
                owner.lifecycle.removeObserver(this)
            }
        })
        armed = true
        org.videolan.vlc.util.DanScreenBehind.content = content
        intent.putExtra(org.videolan.vlc.util.DanScreenBehind.EXTRA, true)
        return true
    }

    data class Item(val id: Int, val titleRes: Int, val iconRes: Int, val titleStr: String? = null)

    // Un rând din popup-ul generic showOptionsMenu(): eticheta, dacă e alegerea curentă
    // (afișată gri + primește focusul la deschidere) și acțiunea la click.
    data class OptionMenuItem(val label: String, val isActive: Boolean, val action: () -> Unit)

    private var activePopup: android.widget.PopupWindow? = null

    /** Dan (2026-12-25): temele gata facute (pop-up-ul Teme, deasupra lui Custom). Fiecare porneste de la tema implicita
     *  (ca butonul Default: patrat plin, verde, Transparent 2, focus / rama Implicit, culoarea ramei = a butoanelor,
     *  playlist gri standard) si schimba doar ce are ea:
     *  Karma = implicita + rama bicolora + wallpaper Karma;
     *  Cuburi (2026-12-27) = Karma cu wallpaper-ul Cuburi;
     *  Kiwi = butoane verde frunza (kiwi_leaf), Transparent 2, rama bicolora verde iarba, selectia (forma implicita) verde kiwi, wallpaper Kiwi;
     *  Cirese = butoane visiniu, Transparent, rama bicolora, selectia si rama siclam orhidee, wallpaper Cirese. */
    private fun danApplyPreset(preset: Int) {
        val ctx = requireContext().applicationContext
        DanButtonTheme.resetToDefault(ctx)
        val asset = when (preset) {
            PRESET_KIWI -> {
                DanButtonTheme.setTheme(ctx, DanButtonTheme.SHAPE_SQUARE_FILLED, "kiwi_leaf")
                DanButtonTheme.setGradient(ctx, DanButtonTheme.GRADIENT_TRANSPARENT_2)
                DanButtonTheme.setFrameShape(ctx, org.videolan.tools.DAN_SHAPE_BICOLOR)
                DanButtonTheme.setPipFrameColor(ctx, "grass_green")
                DanButtonTheme.setFocusColor(ctx, "kiwi_green")
                DanWallpaper.ASSET_KIWI
            }
            PRESET_CHERRIES -> {
                DanButtonTheme.setTheme(ctx, DanButtonTheme.SHAPE_SQUARE_FILLED, "burgundy")
                DanButtonTheme.setGradient(ctx, DanButtonTheme.GRADIENT_TRANSPARENT)
                DanButtonTheme.setFrameShape(ctx, org.videolan.tools.DAN_SHAPE_BICOLOR)   // Dan (2026-12-25): bicolora la toate 3
                DanButtonTheme.setFocusColor(ctx, "cyclamen_orchid")
                DanButtonTheme.setPipFrameColor(ctx, "cyclamen_orchid")
                DanWallpaper.ASSET_JUICE
            }
            else -> {
                DanButtonTheme.setFrameShape(ctx, org.videolan.tools.DAN_SHAPE_BICOLOR)
                if (preset == PRESET_CUBES) DanWallpaper.ASSET_CUBES else DanWallpaper.ASSET_KARMA
            }
        }
        host.onThemeChanged()
        fragment.lifecycleScope.launch { if (DanWallpaper.importFromAssets(ctx, asset)) host.reloadWallpaper() }
    }

    private fun requireContext() = fragment.requireContext()
    private fun getString(res: Int) = fragment.getString(res)
    private val resources get() = fragment.resources

    fun visibleItems(): List<Item> {
        val incognitoActive = Settings.incognitoMode ||
            Settings.getInstance(requireContext()).getBoolean(org.videolan.tools.KEY_INCOGNITO_DNO, false)
        val incognitoTitle = if (incognitoActive)
            "${getString(org.videolan.vlc.R.string.incognito_mode)} (${getString(org.videolan.resources.R.string.dan_state_on)})"   // Dan (2026-12-13): ON tradus
            else getString(org.videolan.vlc.R.string.incognito_mode)

        // Dan (2026-09-26): ordinea ceruta de Dan, intr-un SINGUR rand. Primele sase sunt cele care
        // se vad la intrare; restul se ajung deruland. Reimprospatare si Mod playlist raman
        // ascunse (HIDDEN_MENU_ITEMS), ca pana acum.
        val items = listOf(
            Item(MENU_SEARCH, org.videolan.vlc.R.string.search, R.drawable.ic_search),
            Item(MENU_STREAMS, org.videolan.vlc.R.string.streams, R.drawable.ic_network_big),
            Item(MENU_ADD_SERVER, org.videolan.vlc.R.string.server_add_title, R.drawable.ic_network_add_big),
            Item(MENU_WALLPAPER, org.videolan.resources.R.string.wallpaper, R.drawable.ic_wallpaper_tv),   // Dan (2026-12-18): chenar cu munti
            Item(MENU_THEMES, org.videolan.resources.R.string.themes, R.drawable.ic_themes_mask),   // Dan (2026-12-18): masca de teatru
            Item(MENU_SHARPNESS, org.videolan.resources.R.string.setari_imagine, R.drawable.ic_image_tv),   // Dan (2026-12-18): dupa Teme, apoi Accelerare HW; iconita televizor
            Item(MENU_HW_ACCEL, org.videolan.vlc.R.string.hardware_acceleration, R.drawable.ic_gpu_sketch),
            Item(MENU_INCOGNITO, -1, R.drawable.ic_incognito_dan, incognitoTitle),
            Item(MENU_CARDS, org.videolan.resources.R.string.cards_title, R.drawable.ic_history),
            Item(MENU_HDR, org.videolan.resources.R.string.video_range_hdr, R.drawable.ic_hdr),
            Item(MENU_PIP_EXTERNAL, org.videolan.resources.R.string.dan_pip_ext_title, R.drawable.ic_pip_external),   // Dan (2026-12-31): inainte de PIP
            Item(MENU_PIP, org.videolan.resources.R.string.pip_short_title, R.drawable.ic_pip),
            Item(MENU_SETTINGS, org.videolan.resources.R.string.dan_settings_advanced, R.drawable.ic_settings_gear_tv),   // Dan (2026-12-13): "Setari avansate"; 18.12: rotita ca linie
            // Ascunse - vezi HIDDEN_MENU_ITEMS. Raman aici ca sa se poata readuce stergand id-ul.
            Item(MENU_REFRESH, org.videolan.vlc.R.string.refresh, R.drawable.ic_scan_big),
            Item(MENU_PLAYLIST_MODE, org.videolan.vlc.R.string.playlists, R.drawable.ic_playlist_big)
        )
        // Dan (2026-12-18): pe Android TV "Cautare" nu mai e in rand (e lupa de langa ceas / din centru); pe telefon/tableta ramane
        return items.filterNot { it.id in HIDDEN_MENU_ITEMS || (it.id == MENU_SEARCH && Settings.device.isTv)
                || (it.id == MENU_PIP_EXTERNAL && !AndroidDevices.isTv) }
    }

    /** Iconita gri la Incognito cand e pornit - acelasi override ca in BrowseAdapter din Plus. */
    fun iconOverrideColorRes(id: Int): Int? =
        if (id == MENU_INCOGNITO && (Settings.incognitoMode || Settings.getInstance(requireContext()).getBoolean(org.videolan.tools.KEY_INCOGNITO_DNO, false))) org.videolan.resources.R.color.dan_grey_selected else null

    fun dismissPopup() {
        activePopup?.dismiss()
        activePopup = null
    }

    fun showWallpaperMenu(anchor: View) {
        if (activePopup?.isShowing == true) return
        val inflater = LayoutInflater.from(requireContext())
        val menuView = inflater.inflate(R.layout.dan_wallpaper_menu, null)

        val popup = DanPopupLongBack.create(fragment.requireActivity(), menuView)   // Dan (2026-12-20): + BACK lung
        popup.elevation = 10f
        popup.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        activePopup = popup
        popup.setOnDismissListener { if (activePopup === popup) activePopup = null }

        DanButtonTheme.applyToPopupRow(requireContext(), menuView.findViewById(R.id.option_wallpaper_change))
        DanButtonTheme.applyToPopupRow(requireContext(), menuView.findViewById(R.id.option_wallpaper_juice))
        DanButtonTheme.applyToPopupRow(requireContext(), menuView.findViewById(R.id.option_wallpaper_kiwi))
        DanButtonTheme.applyToPopupRow(requireContext(), menuView.findViewById(R.id.option_wallpaper_cubes))
        DanButtonTheme.applyToPopupRow(requireContext(), menuView.findViewById(R.id.option_wallpaper_karma))
        DanButtonTheme.applyToPopupRow(requireContext(), menuView.findViewById(R.id.option_wallpaper_remove))

        menuView.findViewById<View>(R.id.option_wallpaper_change).setupDpadClickable()
        menuView.findViewById<View>(R.id.option_wallpaper_juice).setupDpadClickable()
        menuView.findViewById<View>(R.id.option_wallpaper_kiwi).setupDpadClickable()
        menuView.findViewById<View>(R.id.option_wallpaper_cubes).setupDpadClickable()
        menuView.findViewById<View>(R.id.option_wallpaper_karma).setupDpadClickable()
        menuView.findViewById<View>(R.id.option_wallpaper_remove).setupDpadClickable()

        menuView.findViewById<View>(R.id.option_wallpaper_change).setOnClickListener {
            val intent = Intent(requireContext(), FilePickerActivity::class.java)
            intent.putExtra(KEY_PICKER_TYPE, PickerType.WALLPAPER.ordinal)
            danOverHome(intent)
            host.launchWallpaperPicker(intent)
            if (Settings.device.isTv) fragment.activity?.overridePendingTransition(0, 0)   // Dan (2026-12-30): fara efectul de aparitie, ca la "Fluxuri"
            popup.dismiss()
        }

        // Dan (2026-12-20): wallpaper-urile proprii ale programului (Suc / Cuburi / Karma, din assets/dan_wallpaper/)
        for ((id, asset) in listOf(R.id.option_wallpaper_juice to DanWallpaper.ASSET_JUICE,
                R.id.option_wallpaper_kiwi to DanWallpaper.ASSET_KIWI,   // Dan (2026-12-24)
                R.id.option_wallpaper_cubes to DanWallpaper.ASSET_CUBES, R.id.option_wallpaper_karma to DanWallpaper.ASSET_KARMA)) {
            menuView.findViewById<View>(id).setOnClickListener {
                val ctx = requireContext().applicationContext
                popup.dismiss()
                fragment.lifecycleScope.launch {
                    if (DanWallpaper.importFromAssets(ctx, asset)) host.reloadWallpaper()   // fara fisier: nimic (fara mesaj)
                }
            }
        }

        menuView.findViewById<View>(R.id.option_wallpaper_remove).setOnClickListener {
            val wallpaperFile = File(requireContext().filesDir, "dan_wallpaper.jpg")
            if (wallpaperFile.exists()) {
                wallpaperFile.delete()
            }
            host.reloadWallpaper()
            popup.dismiss()
        }

        // Position immediately above the button
        menuView.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val xOffset = (anchor.width - menuView.measuredWidth) / 2
        val deadZone = resources.getDimensionPixelSize(R.dimen.dan_popup_anchor_dead_zone)
        val gap = resources.getDimensionPixelSize(R.dimen.dan_popup_button_gap)
        val yOffset = -(anchor.height + menuView.measuredHeight + gap - deadZone)

        popup.showAsDropDown(anchor, xOffset, yOffset)
        if (Settings.device.isTv) {
            menuView.findViewById<View>(R.id.option_wallpaper_juice).requestFocus()   // Dan (2026-12-20): randul de sus
        }
    }

    // Meniu generic cu N opțiuni (HDR, Carduri, PIP, Playlist) - același stil vizual ca
    // showWallpaperMenu(), generalizat: fiecare opțiune e un (etichetă, e activă acum?, acțiune
    // la click). Opțiunea activă are text gri și primește focusul la deschidere, ca să se vadă
    // mereu ce e selectat momentan.
    private fun showOptionsMenu(anchor: View, options: List<OptionMenuItem>) {
        if (activePopup?.isShowing == true) return
        val inflater = LayoutInflater.from(requireContext())
        val container = inflater.inflate(R.layout.dan_options_menu, null) as ViewGroup

        val popup = DanPopupLongBack.create(fragment.requireActivity(), container)   // Dan (2026-12-20): + BACK lung
        popup.elevation = 10f
        popup.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        activePopup = popup
        popup.setOnDismissListener { if (activePopup === popup) activePopup = null }

        var firstRow: View? = null
        var activeRow: View? = null
        val minRowWidth = resources.getDimensionPixelSize(R.dimen.dan_popup_menu_width)
        val rowSpacing = resources.getDimensionPixelSize(R.dimen.dan_popup_row_spacing)
        val rows = ArrayList<TextView>(options.size)
        options.forEachIndexed { index, option ->
            val row = inflater.inflate(R.layout.dan_menu_item, container, false) as TextView
            // Spațiu real (nu doar vizual) între rânduri, ca să nu fie lipite.
            row.layoutParams = (row.layoutParams as ViewGroup.MarginLayoutParams).apply {
                width = ViewGroup.LayoutParams.WRAP_CONTENT
                if (index > 0) topMargin = rowSpacing
            }
            row.text = option.label
            val activeOverride = if (option.isActive) org.videolan.resources.R.color.dan_grey_selected else null
            DanButtonTheme.applyToPopupRow(requireContext(), row, textOverrideColorRes = activeOverride)
            row.setupDpadClickable()
            row.setOnClickListener {
                option.action()
                popup.dismiss()
            }
            rows.add(row)
            if (firstRow == null) firstRow = row
            if (option.isActive && activeRow == null) activeRow = row
        }

        // Toate rândurile din popup au ACEEAȘI lățime = max(lățimea standard, cel mai lat text).
        // Popup-urile scurte rămân la lățimea standard (dan_popup_menu_width); unul cu text mai
        // lung (ex. "Imagine SW") se lățește uniform, fără să rupă textul pe 2 rânduri.
        var rowWidth = minRowWidth
        for (row in rows) {
            row.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            if (row.measuredWidth > rowWidth) rowWidth = row.measuredWidth
        }
        for (row in rows) {
            (row.layoutParams as ViewGroup.MarginLayoutParams).width = rowWidth
            container.addView(row)
        }

        container.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val xOffset = (anchor.width - container.measuredWidth) / 2
        val deadZone = resources.getDimensionPixelSize(R.dimen.dan_popup_anchor_dead_zone)
        val gap = resources.getDimensionPixelSize(R.dimen.dan_popup_button_gap)
        val yOffset = -(anchor.height + container.measuredHeight + gap - deadZone)

        popup.showAsDropDown(anchor, xOffset, yOffset)
        if (Settings.device.isTv) {
            (activeRow ?: firstRow)?.requestFocus()
        }
    }

    // Introducere manuală a limitei de carduri din History - android.app.AlertDialog (nu
    // androidx.appcompat), la fel ca dialogul "Close" de pe Home, pentru că Theme.VLC.TV
    // moștenește Theme.Leanback, nu un descendent AppCompat (AppCompat crapă altfel).
    // Fără niciun string nou: titlul reutilizează @string/history_max_cards (deja tradus),
    // OK/Anulează sunt @string/ok / @string/cancel (oficiale VLC).
    private fun showCardsCustomInput(settings: android.content.SharedPreferences) {
        val editText = android.widget.EditText(requireContext())
        editText.inputType = android.text.InputType.TYPE_CLASS_NUMBER
        val current = settings.getInt(KEY_HISTORY_MAX_ITEMS, HISTORY_MAX_ITEMS_DEFAULT)
        editText.setText(current.toString())
        editText.setSelection(editText.text.length)

        android.app.AlertDialog.Builder(requireContext())
            .setTitle(org.videolan.resources.R.string.history_max_cards)
            .setView(editText)
            .setPositiveButton(org.videolan.vlc.R.string.ok) { _, _ ->
                val value = editText.text.toString().toIntOrNull()
                if (value != null && value > 0) {
                    settings.putSingle(KEY_HISTORY_MAX_ITEMS, value.coerceAtMost(100))
                }
            }
            .setNegativeButton(org.videolan.vlc.R.string.cancel, null)
            .show()
    }

    fun onItemClicked(id: Int) {
        val activity = fragment.requireActivity()
        when (id) {
            MENU_SEARCH -> fragment.startActivity(DanCenterSearch.searchIntent(requireContext()))
            MENU_STREAMS -> {
                // Dan (2026-12-20): PIP deschis -> ASCUNS (filmul merge cu sunet), reapare la iesire (BaseTvActivity.onResume).
                // Inainte (18.12) se inchidea - fereastra PIP e mereu deasupra oricarui ecran.
                // Dan (2026-12-21): ascuns abia dupa ce ecranul nou s-a desenat (TVActivity.onResume)
                val intent = Intent(activity, TVActivity::class.java)
                if (danOverHome(intent)) intent.setClass(activity, org.videolan.television.ui.browser.DanStreamsOverHomeActivity::class.java)
                intent.putExtra(TVActivity.EXTRA_HIDE_PIP, true)
                intent.putExtra(MainTvActivity.BROWSER_TYPE, org.videolan.resources.HEADER_STREAM)
                activity.startActivity(intent)
                activity.overridePendingTransition(0, 0)   // Dan (2026-12-29): apare dintr-o data, ca PIP-ul sa se ascunda in acelasi timp
            }
            MENU_ADD_SERVER -> {
                // Dan (2026-12-21): fundalul din Home in "Adaugare server" - legatura data si aici, sigur inainte de deschidere
                DialogActivity.homeBackground = { a, root -> danAttachHomeBackground(a, root) }
                // Dan (2026-12-20): ca la Fluxuri; 21.12: ascuns abia dupa ce fereastra s-a desenat (DialogActivity)
                activity.startActivity(Intent(activity, DialogActivity::class.java)
                    .setAction(DialogActivity.KEY_SERVER).putExtra(DialogActivity.EXTRA_HIDE_PIP, true).also { danOverHome(it) })
            }
            MENU_REFRESH -> {
                if (!Medialibrary.getInstance().isWorking) {
                    activity.reloadLibrary()
                }
            }
            MENU_INCOGNITO -> {
                val anchor = host.anchorFor(id)
                if (anchor != null) {
                    // 3 moduri de confidentialitate exclusive. NU ating functia DNO
                    // (direct_network_open) - aia se comuta DOAR din Setari -> Retea.
                    //  Stop      = fara confidentialitate
                    //  Incognito = incognito global, tot fara istoric (KEY_INCOGNITO)
                    //  DNO       = doar filmele deschise extern prin DNO nu ajung in istoric
                    //              (KEY_INCOGNITO_DNO); inert daca DNO e oprit
                    val settings = Settings.getInstance(activity)
                    val incognito = settings.getBoolean(org.videolan.tools.KEY_INCOGNITO, false)
                    val dnoPriv = settings.getBoolean(org.videolan.tools.KEY_INCOGNITO_DNO, false)
                    fun setMode(inc: Boolean, dno: Boolean) {
                        settings.putSingle(org.videolan.tools.KEY_INCOGNITO, inc)
                        settings.putSingle(org.videolan.tools.KEY_INCOGNITO_DNO, dno)
                        Settings.incognitoMode = inc
                        host.refreshPlusItems()
                    }
                    showOptionsMenu(anchor, listOf(
                        OptionMenuItem(getString(org.videolan.resources.R.string.dan_privacy_stop), !incognito && !dnoPriv) { setMode(false, false) },
                        OptionMenuItem("Incognito", incognito) { setMode(true, false) },
                        OptionMenuItem("DNO", dnoPriv) { setMode(false, true) }
                    ))
                }
            }
            MENU_HW_ACCEL -> {
                val intent = Intent(activity, PreferencesActivity::class.java)
                intent.putExtra("extra_pref_end_point", "codec_hw_control")
                activity.startActivity(intent)
            }
            MENU_WALLPAPER -> {
                val anchor = host.anchorFor(id)
                if (anchor != null) showWallpaperMenu(anchor)
            }
            MENU_THEMES -> {
                // Dan (2026-12-24): pop-up - "Custom" intra in ecranul Teme; temele gata facute vor fi randuri aici
                val anchor = host.anchorFor(id)
                // Dan (2026-12-25): deasupra lui Custom, temele gata facute: Karma, Kiwi, Cirese
                if (anchor != null) showOptionsMenu(anchor, listOf(
                    // Dan (2026-12-27): ca butonul "Implicit" din Personalizat - forme, culori, efect ca la instalare; wallpaper-ul ramane
                    OptionMenuItem(getString(org.videolan.resources.R.string.list_title_ellipsize_default), false) { DanButtonTheme.applyInstallTheme(requireContext().applicationContext); host.onThemeChanged() },
                    OptionMenuItem(getString(org.videolan.resources.R.string.dan_wallpaper_karma), false) { danApplyPreset(PRESET_KARMA) },
                    OptionMenuItem(getString(org.videolan.resources.R.string.dan_wallpaper_cubes), false) { danApplyPreset(PRESET_CUBES) },
                    OptionMenuItem(getString(org.videolan.resources.R.string.dan_wallpaper_kiwi), false) { danApplyPreset(PRESET_KIWI) },
                    OptionMenuItem(getString(org.videolan.resources.R.string.dan_wallpaper_juice), false) { danApplyPreset(PRESET_CHERRIES) },
                    OptionMenuItem(getString(org.videolan.resources.R.string.custom), false) { activity.startActivity(Intent(activity, ThemesActivity::class.java)) }
                )) else activity.startActivity(Intent(activity, ThemesActivity::class.java))
            }
            MENU_SHARPNESS -> {
                // "Imagine" -> popup (ca HDR/PIP) cu "Setari imagine SW" / "Setari imagine HW",
                // care deschid ecranele respective din Setari (acelasi end-point ca butoanele
                // native din preferences.xml).
                val anchor = host.anchorFor(id)
                if (anchor != null) {
                    fun openPrefs(endPoint: String) {
                        val intent = Intent(activity, PreferencesActivity::class.java)
                        intent.putExtra("extra_pref_end_point", endPoint)
                        activity.startActivity(intent)
                    }
                    showOptionsMenu(anchor, listOf(
                        OptionMenuItem(getString(org.videolan.resources.R.string.imagine_sw), false) { openPrefs("image_category") },
                        OptionMenuItem(getString(org.videolan.resources.R.string.imagine_hw), false) { openPrefs("image_category_hw") }
                    ))
                }
            }
            MENU_SETTINGS -> activity.startActivity(Intent(activity, PreferencesActivity::class.java))
            MENU_HDR -> {
                val anchor = host.anchorFor(id)
                if (anchor != null) {
                    // "SDR" activeaza motorul de conversie HDR->SDR pe calea HW (glconv "dan_adjust"
                    // + tone-map in shader), via --dan-tonemap=1 in VLCOptions. "HDR" = passthrough
                    // (comportamentul implicit, fara conversie). "SDRD" = copie mai luminoasa a SDR
                    // (acelasi tonemap + --dan-sdrd-boost=1.4, independenta - nu atinge SDR/HDR).
                    // Alegerea reface instanta LibVLC.
                    val settings = Settings.getInstance(activity)
                    val current = settings.getString(KEY_VIDEO_RANGE_DUMMY, "")
                    fun applyRange(value: String) {
                        settings.putSingle(KEY_VIDEO_RANGE_DUMMY, value)
                        AppScope.launch { VLCInstance.restart(); restartMediaPlayer() }
                    }
                    // Dan (2026-12-06): SDR (= sdrd2, fostul SDRD2) / HDR ("709" stearsa 27.12). SDR-ul vechi si SDRD ascunse (codul ramane).
                    showOptionsMenu(anchor, listOf(
                        OptionMenuItem(getString(org.videolan.resources.R.string.dan_range_sdr_down), current == "sdrd2") { applyRange("sdrd2") },
                        OptionMenuItem(getString(org.videolan.resources.R.string.video_range_hdr), current != "sdrd2") { applyRange("hdr") }
                    ))
                }
            }
            MENU_CARDS -> {
                val anchor = host.anchorFor(id)
                if (anchor != null) {
                    val settings = Settings.getInstance(activity)
                    val current = settings.getInt(KEY_HISTORY_MAX_ITEMS, HISTORY_MAX_ITEMS_DEFAULT)
                    // Un singur presetat (30, la cererea explicită - și valoarea implicită
                    // încărcată, vezi HISTORY_MAX_ITEMS_DEFAULT). "Altul" (string oficial VLC,
                    // deja tradus în toate limbile) deschide un dialog cu introducere manuală,
                    // fără niciun string nou de tradus.
                    val presets = listOf(HISTORY_MAX_ITEMS_DEFAULT).map { max ->
                        OptionMenuItem(max.toString(), current == max) { settings.putSingle(KEY_HISTORY_MAX_ITEMS, max) }
                    }
                    val custom = OptionMenuItem(getString(org.videolan.vlc.R.string.other), current != HISTORY_MAX_ITEMS_DEFAULT) { showCardsCustomInput(settings) }
                    showOptionsMenu(anchor, presets + custom)
                }
            }
            MENU_PIP_EXTERNAL -> {
                // Dan (2026-12-31): PIP in afara programului, aceleasi chei ca in "Control PIP extern": Fundal = bifa "Iesire extern in
                // fundal", Complet = fereastra PIP intreaga; oricare porneste PIP-ul extern. Control = direct pagina de setari
                val anchor = host.anchorFor(id)
                if (anchor != null) {
                    val settings = Settings.getInstance(activity)
                    val outside = settings.getBoolean(KEY_DAN_PIP_OUTSIDE, true)
                    // Dan (2026-12-31): butonul PIP pe "Fundal" castiga - si aici e Fundal, iar "Complet" nu se mai arata
                    val pipBackground = settings.getString(KEY_VIDEO_APP_SWITCH, "0") == "1"
                    if (pipBackground) settings.edit().putBoolean(KEY_DAN_PIP_EXIT_BACKGROUND, true).apply()
                    val background = settings.getBoolean(KEY_DAN_PIP_EXIT_BACKGROUND, false)
                    fun choose(inBackground: Boolean) = settings.edit().putBoolean(KEY_DAN_PIP_OUTSIDE, true)
                            .putBoolean(KEY_DAN_PIP_EXIT_BACKGROUND, inBackground).apply()
                    showOptionsMenu(anchor, listOfNotNull(
                        OptionMenuItem(getString(org.videolan.resources.R.string.widget_background), outside && background) { choose(true) },
                        if (pipBackground) null else OptionMenuItem(getString(org.videolan.resources.R.string.dan_pip_ext_full), outside && !background) { choose(false) },
                        OptionMenuItem(getString(org.videolan.resources.R.string.dan_pip_ext_control), false) {
                            activity.startActivity(Intent(activity, PreferencesActivity::class.java).putExtra("extra_pref_end_point", "dan_pip_control_menu"))
                        }
                    ))
                }
            }
            MENU_PIP -> {
                val anchor = host.anchorFor(id)
                if (anchor != null) {
                    // Reutilizează exact mecanismul existent din Settings (video_action_switch) -
                    // doar 5 din cele 6 valori existente sunt oferite aici (fara "Audio", la
                    // cererea explicită originală). "PIP2" ("4") si "Auto" ("5") sunt optiuni noi,
                    // separate de "PIP" ("2") - nu ii modifica deloc comportamentul. "Auto" declanseaza
                    // auto-intrarea in PIP DOAR la deschidere din Playlist (shouldAutoPiP in
                    // MediaListActivity) - nu la BACK/HOME ca "PIP"/"PIP2" (neatinse in VideoPlayerActivity).
                    val settings = Settings.getInstance(activity)
                    var current = settings.getString(KEY_VIDEO_APP_SWITCH, "0")
                    // PIP/PIP2/Auto raman selectabile fara suport PIP nativ daca motorul propriu
                    // (popup_force_legacy) e activ - vezi acelasi rationament in PreferencesFragment.
                    val forceLegacy = settings.getBoolean(POPUP_FORCE_LEGACY, true)
                    val pipUsable = AndroidDevices.hasPiP || forceLegacy
                    if (!pipUsable && current in setOf("2", "4", "5", "6")) {
                        current = "0"
                        settings.putSingle(KEY_VIDEO_APP_SWITCH, "0")
                    }
                    val options = mutableListOf(
                        OptionMenuItem(getString(org.videolan.vlc.R.string.stop), current == "0") { settings.putSingle(KEY_VIDEO_APP_SWITCH, "0") },
                        OptionMenuItem(getString(org.videolan.resources.R.string.widget_background), current == "1") {
                            settings.edit().putString(KEY_VIDEO_APP_SWITCH, "1").putBoolean(KEY_DAN_PIP_EXIT_BACKGROUND, true).apply()   // Dan (2026-12-31): si PIP extern trece pe Fundal
                        }
                    )
                    if (pipUsable) {
                        // Dan (2026-12-21): "Total" ("6") - orice deschidere direct in PIP; chiar deasupra lui "PIP"
                        options += OptionMenuItem(getString(org.videolan.resources.R.string.pip_total_short_title), current == "6") { settings.putSingle(KEY_VIDEO_APP_SWITCH, "6") }
                        options += OptionMenuItem(getString(org.videolan.resources.R.string.pip2_short_title), current == "4") { settings.putSingle(KEY_VIDEO_APP_SWITCH, "4") }
                        options += OptionMenuItem(getString(org.videolan.resources.R.string.pip_auto_short_title), current == "5") { settings.putSingle(KEY_VIDEO_APP_SWITCH, "5") }
                    }
                    showOptionsMenu(anchor, options)
                }
            }
            MENU_PLAYLIST_MODE -> {
                val anchor = host.anchorFor(id)
                if (anchor != null) {
                    // DUMMY: nu schimbă efectiv comportamentul playlistului, doar reține alegerea.
                    val settings = Settings.getInstance(activity)
                    val current = settings.getString(KEY_PLAYLIST_MODE_DUMMY, "")
                    showOptionsMenu(anchor, listOf(
                        OptionMenuItem(getString(org.videolan.resources.R.string.playlist_mode_isolated), current == "isolated") { settings.putSingle(KEY_PLAYLIST_MODE_DUMMY, "isolated") },
                        OptionMenuItem(getString(org.videolan.resources.R.string.subtitles_size_normal), current == "normal") { settings.putSingle(KEY_PLAYLIST_MODE_DUMMY, "normal") }
                    ))
                }
            }
        }
    }

    companion object {
        private const val PRESET_KARMA = 1
        private const val PRESET_KIWI = 2
        private const val PRESET_CHERRIES = 3
        private const val PRESET_CUBES = 4
        const val MENU_SEARCH = 1 // public: DanTvFragment pune focusul pe Cautare la intrarea in modul Plus
        private const val MENU_STREAMS = 2
        private const val MENU_ADD_SERVER = 3
        private const val MENU_REFRESH = 4
        private const val MENU_INCOGNITO = 5
        private const val MENU_HW_ACCEL = 6
        private const val MENU_WALLPAPER = 7
        private const val MENU_THEMES = 8
        private const val MENU_SHARPNESS = 9
        private const val MENU_SETTINGS = 10

        // Dan (2026-09-26): cate butoane se vad odata in rand. Home are 5; aici Dan a cerut 6.
        const val MAX_VISIBLE_ITEMS = 6
        private const val MENU_HDR = 11
        private const val MENU_CARDS = 12
        private const val MENU_PIP = 13
        private const val MENU_PLAYLIST_MODE = 14
        private const val MENU_PIP_EXTERNAL = 15

        // Butoane PLUS ascunse din interfata (cerere utilizator), dar pastrate in cod ca sa
        // poata fi readuse: "Reimprospatare" (MENU_REFRESH) si "Liste de redare"
        // (MENU_PLAYLIST_MODE). Randurile devin 6 + 6, centrate ca inainte. Reactivare:
        // scoate id-ul din acest set.
        // Dan (2026-12-13): + Carduri (mutat in Setari avansate -> Carduri si miniaturi -> "Numar carduri") si Imagine
        // Dan (2026-12-16): "Imagine" (MENU_SHARPNESS) readus in rand - la locul lui, intre PIP si Accelerare HW.
        private val HIDDEN_MENU_ITEMS = setOf(MENU_REFRESH, MENU_PLAYLIST_MODE, MENU_CARDS, MENU_HDR)   // Dan (2026-12-27): + HDR (ramane in Setari avansate)

        // Valoare implicită + singurul presetat din meniul Carduri (restul se introduc manual
        // prin "Altul") - ținută în sincron cu MainTvModel.updateHistory().
        const val HISTORY_MAX_ITEMS_DEFAULT = 50   // Dan (2026-12-12): 30 -> 50
    }
}
