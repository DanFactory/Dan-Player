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
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.television.R
import org.videolan.television.ui.audioplayer.AudioPlayerActivity
import org.videolan.television.ui.browser.TVActivity
import org.videolan.television.ui.preferences.PreferencesActivity
import org.videolan.television.viewmodel.MainTvModel
import org.videolan.television.viewmodel.MainTvModel.Companion.getMainTvModel
import org.videolan.resources.AndroidDevices
import org.videolan.resources.VLCInstance
import org.videolan.tools.AppScope
import org.videolan.tools.KEY_HISTORY_MAX_ITEMS
import org.videolan.tools.KEY_PLAYLIST_MODE_DUMMY
import org.videolan.tools.KEY_VIDEO_APP_SWITCH
import org.videolan.tools.KEY_VIDEO_RANGE_DUMMY
import org.videolan.tools.POPUP_FORCE_LEGACY
import org.videolan.tools.Settings
import org.videolan.vlc.gui.helpers.restartMediaPlayer
import org.videolan.vlc.gui.helpers.setupDpadClickable
import org.videolan.tools.dp
import org.videolan.tools.putSingle
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.gui.DialogActivity
import org.videolan.vlc.gui.browser.FilePickerActivity
import org.videolan.vlc.gui.browser.KEY_PICKER_TYPE
import org.videolan.vlc.gui.video.VideoPlayerActivity
import org.videolan.vlc.gui.view.MiniVisualizer
import org.videolan.vlc.providers.PickerType
import org.videolan.vlc.reloadLibrary
import java.io.File
import java.io.FileOutputStream
import org.videolan.vlc.gui.browser.EXTRA_MRL
import org.videolan.libvlc.util.AndroidUtil

class PlusTvFragment : DanHistoryTvFragment() {


    private lateinit var row1Adapter: BrowseAdapter
    // Dan (2026-09-26): un singur rand de butoane (inainte erau doua), cu sageti ca in Home.
    private lateinit var browseList: FocusableRecyclerView
    private var browseVisibleCount = 1
    private var browseArrowLeft: ImageView? = null
    private var browseArrowRight: ImageView? = null
    private var browseItemWidthPx = 0
    private var wallpaperImage: ImageView? = null
    private var wallpaperCtl: DanWallpaperController? = null
    private var lastThemeSignature: String? = null
    // Dan (2026-11-17): butoanele si ce face fiecare - mutate in PlusMenuController, comun cu
    // modul Plus din Home (DanTvFragment.PLUS_IN_HOME).
    private val plusMenu by lazy { PlusMenuController(this, object : PlusMenuController.Host {
        override fun anchorFor(id: Int): View? {
            val focusedChild = browseList.focusedChild
            if (focusedChild != null) return focusedChild
            val lm = browseList.layoutManager as? LinearLayoutManager
            return lm?.findViewByPosition(row1Adapter.currentList.indexOfFirst { it.id == id })
        }
        override fun refreshPlusItems() {
            setupItems()
            row1Adapter.notifyDataSetChanged()
        }
        override fun launchWallpaperPicker(intent: Intent) = wallpaperLauncher.launch(intent)
        override fun reloadWallpaper() = loadCustomWallpaper()
        override fun onThemeChanged() = danApplyThemeIfChanged()   // Dan (2026-12-25): tema gata facuta
    }) }
    // Dan (2026-09-26): focusul initial pe Cautare se pune o singura data, la prima populare.
    private var initialButtonFocusApplied = false

    private val wallpaperLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val mrl = result.data?.getStringExtra(EXTRA_MRL)
            if (mrl != null) {
                // Dan (2026-12-14): verificat inainte (DanWallpaper.importFrom); nerecunoscut -> mesaj, ramane cel vechi
                val context = requireContext().applicationContext
                lifecycleScope.launch {
                    val ok = try { DanWallpaper.importFrom(context, AndroidUtil.LocationToUri(mrl)) } catch (e: Exception) { false }
                    if (ok) loadCustomWallpaper()
                    else android.widget.Toast.makeText(context, org.videolan.resources.R.string.dan_wallpaper_unsupported, android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        model = getMainTvModel()
    }

    /**
     * Dan (2026-09-26): la intrarea in Plus focusul cade pe primul buton, Cautare - nu pe primul
     * card din History, cum se intampla in Home. Randul de butoane se populeaza separat de
     * istoric, deci se incearca dupa asezarea lui, nu in momentul asta.
     */
    override fun applyInitialFocus(historyList: RecyclerView) {
        focusFirstButton()
    }

    /**
     * Dan (2026-11-16): Plus e un ecran nou la fiecare intrare, fara element focusat - Android da
     * focusul primului element selectabil, iar cand se reda ceva acela e Now Playing; abia dupa
     * se muta pe Cautare. De aceea Now Playing e neselectabil pana se aplica focusul initial.
     * Si cu istoric gol focusul merge tot pe Cautare (altfel Now Playing ar ramane blocat).
     */
    private var nowPlayingRestore: (() -> Unit)? = null

    override fun applyEmptyHistoryFallbackFocus() {
        if (initialHistoryFocusApplied) return
        initialHistoryFocusApplied = true
        focusFirstButton()
    }

    private fun focusFirstButton() {
        if (!::browseList.isInitialized) { restoreNowPlayingFocusable(); return }
        browseList.post {
            browseList.layoutManager?.findViewByPosition(0)?.requestFocus()
            restoreNowPlayingFocusable()
        }
    }

    private fun restoreNowPlayingFocusable() {
        nowPlayingRestore?.invoke()
        nowPlayingRestore = null
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        return inflater.inflate(R.layout.fragment_plus_tv_custom, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // Dan (2026-12-10): "Cautare" stanga-sus -> cautarea generala (aceeasi ca din Plus)
        view.findViewById<View>(R.id.dan_search_label)?.setOnClickListener {
            startActivity(android.content.Intent(requireContext(), SearchActivity::class.java))
        }

        wallpaperImage = view.findViewById(R.id.main_wallpaper)
        wallpaperCtl = wallpaperImage?.let { DanWallpaperController(this, it) }
        loadCustomWallpaper()

        // Dan (2026-09-26): randul History, acelasi cod ca in Home (DanHistoryTvFragment).
        setupHistoryRow(view)
        // Dan (2026-11-27): HDR psihovizual - culorile se inchid/redeschid INSTANT
        org.videolan.vlc.util.DanHdrUi.dark.observe(viewLifecycleOwner) { dark ->
            danApplyThemeIfChanged(); danRefreshFocusedHistoryBorder()
            // wallpaper-ul inchis cu 8% cat e HDR (filtru pe imagine - detaliile raman)
            wallpaperImage?.setColorFilter(org.videolan.vlc.util.DanHdrUi.multiplyColor(org.videolan.vlc.util.DanHdrUi.WALLPAPER), android.graphics.PorterDuff.Mode.MULTIPLY)
        }
        observeHistory()

        // Dan (2026-09-26): un singur rand, in locul celor doua. Latimea e limitata la 6 carduri,
        // ca randul sa fie centrat si sa nu se vada nimic taiat; restul se ajung prin derulare, iar
        // sagetile arata cand mai exista butoane in afara. Acelasi principiu ca in Home, unde
        // limita e 5.
        browseList = view.findViewById(R.id.row_1_list)
        browseList.layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        row1Adapter = BrowseAdapter { item -> onItemClicked(item) }
        browseList.adapter = row1Adapter
        browseList.itemAnimator = null

        // Dan (2026-09-26): navigare simetrica, un card deodata, exact ca in Home. Fara asta,
        // RecyclerView sare direct la butonul tinta si deruleaza lent si inegal, iar fereastra
        // vizibila ramane nealiniata - de acolo si butoanele care se vedeau pe sub sageti.
        browseList.offScreenScrollOverride = { _, forward ->
            val lm = browseList.layoutManager as? LinearLayoutManager
            val firstVisible = lm?.findFirstVisibleItemPosition()?.takeIf { it != RecyclerView.NO_POSITION } ?: 0
            val maxFirst = (row1Adapter.itemCount - browseVisibleCount).coerceAtLeast(0)
            val newFirst = (if (forward) firstVisible + 1 else firstVisible - 1).coerceIn(0, maxFirst)
            lm?.scrollToPositionWithOffset(newFirst, 0)
        }

        browseArrowLeft = view.findViewById(R.id.browse_arrow_left)
        browseArrowRight = view.findViewById(R.id.browse_arrow_right)
        DanButtonTheme.tintArrows(requireContext(), browseArrowLeft, browseArrowRight)
        browseList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                recyclerView.post { updateBrowseArrows() }
            }
        })
        row1Adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onChanged() { browseList.post { updateBrowseArrows() } }
        })
        // Latimea unui card, masurata o singura data pe un exemplar inflatat - aceeasi metoda ca in
        // Home, ca sa nu depinda de o cifra scrisa de mana care s-ar desincroniza de layout.
        val sample = LayoutInflater.from(requireContext()).inflate(R.layout.dan_card_browse, browseList, false)
        sample.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        browseItemWidthPx = sample.measuredWidth

        setupItems()

        // Now Playing Indicator (same data source/mechanism as DanTvFragment's home screen)
        DanCenterSearch.setup(view)
        val nowPlayingContainer = view.findViewById<View>(R.id.now_playing_container)
        val nowPlayingTitle = view.findViewById<TextView>(R.id.now_playing_title)
        val nowPlayingVisualizer = view.findViewById<MiniVisualizer>(R.id.now_playing_visualizer)
        danLimitNowPlayingWidth(nowPlayingTitle)
        // Dan (2026-11-27): in LANDSCAPE textul "Acum se reda" nu mai merge pana la marginile ecranului - zona
        // lui = latimea celor 3 carduri History centrate (marginea primului -> marginea celui de-al treilea).
        if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
            val ctx = requireContext()
            val span = 2 * HistoryRowMetrics.cellWidthPx(ctx) + HistoryRowMetrics.cardWidthPx(ctx)
            val used = resources.getDimensionPixelSize(R.dimen.dan_now_playing_visualizer_size) +
                    resources.getDimensionPixelSize(R.dimen.dan_now_playing_title_margin_start) +
                    2 * resources.getDimensionPixelSize(R.dimen.dan_now_playing_container_padding)
            if (span > used) nowPlayingTitle.maxWidth = span - used
        }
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
        // Vezi nowPlayingRestore: neselectabil pana la focusul initial pe Cautare, apoi revine
        // exact la ce a pus setupDpadClickable (pe telefon/tableta e oricum neselectabil).
        val nowPlayingWasFocusable = nowPlayingContainer.isFocusable
        nowPlayingContainer.isFocusable = false
        nowPlayingRestore = { nowPlayingContainer.isFocusable = nowPlayingWasFocusable }
    }

    override fun onResume() {
        super.onResume()
        DanCenterSearch.applyPosition(view)   // Dan (2026-12-18): "Pozitie cautare TV" schimbata din Setari se vede la revenire
        model.refresh()
        resumeHistoryRow()
        // Tema (formă+culoare) poate fi schimbată din Teme - se reaplică DOAR dacă chiar s-a
        // schimbat (vezi notă identică în DanTvFragment.onResume()).
        danApplyThemeIfChanged()
    }

    // Dan (2026-11-27): si INSTANT la HDR psihovizual (observat din onViewCreated)
    private fun danApplyThemeIfChanged() {
        val ctx = context ?: return
        val signature = DanButtonTheme.themeSignature(ctx)
        if (signature != lastThemeSignature) {
            lastThemeSignature = signature
            // Dan (2026-11-29): pe loc, nu complet - altfel butonul cu focus e scos din rand si focusul fuge pe Now playing
            row1Adapter.notifyItemRangeChanged(0, row1Adapter.itemCount)
            view?.findViewById<MiniVisualizer>(R.id.now_playing_visualizer)?.setBarBackgrounds {   // Dan (2026-12-21): barele cu efectele temei
                DanButtonTheme.themedFill(ctx, DanButtonTheme.accentOrGreen(ctx))
            }
            DanButtonTheme.tintArrows(ctx, browseArrowLeft, browseArrowRight)   // Dan (2026-12-23): sagetile butoanelor = culoarea + transparenta temei
            DanButtonTheme.applyScreenBackground(ctx, view)   // Dan (2026-12-18): TEST tema albastra - fundalul Plus
        }
    }

    // Dan (2026-12-14): wallpaper universal (poza / SVG / WebP-GIF animat) - DanWallpaper.kt
    private fun loadCustomWallpaper() {
        wallpaperCtl?.load()
    }

    private fun setupItems() {
        val visible = plusMenu.visibleItems()
        row1Adapter.submitList(visible) {
            browseList.post { updateBrowseArrows() }
            // Focusul initial pe Cautare - aici, fiindca abia acum exista butoanele. O singura
            // data, ca sa nu fure focusul la fiecare reconstruire a randului (ex. dupa incognito).
            if (!initialButtonFocusApplied) {
                initialButtonFocusApplied = true
                focusFirstButton()
            }
        }

        // Latimea randului: cel mult sase carduri, dar nu mai multe decat exista sau decat incap
        // fizic pe ecran (telefon/tableta au ecrane mai mici). Randul e deja centrat din layout,
        // deci o latime fixa ramane automat centrata.
        if (browseItemWidthPx > 0) {
            val fit = (resources.displayMetrics.widthPixels / browseItemWidthPx).coerceAtLeast(1)
            browseVisibleCount = minOf(MAX_VISIBLE_ITEMS, visible.size.coerceAtLeast(1), fit)
            val targetWidthPx = browseVisibleCount * browseItemWidthPx
            if (browseList.layoutParams.width != targetWidthPx) {
                browseList.layoutParams = browseList.layoutParams.apply { width = targetWidthPx }
            }
        }
    }

    // Arata/ascunde sagetile in functie de cat s-a derulat randul - identic cu Home. "Complet
    // vizibil", nu doar "vizibil": un card taiat la margine nu trebuie sa conteze ca vazut.
    private fun updateBrowseArrows() {
        val lm = browseList.layoutManager as? LinearLayoutManager ?: return
        val first = lm.findFirstCompletelyVisibleItemPosition()
        val last = lm.findLastCompletelyVisibleItemPosition()
        val count = row1Adapter.itemCount
        browseArrowLeft?.visibility =
                if (first != RecyclerView.NO_POSITION && first > 0) View.VISIBLE else View.GONE
        browseArrowRight?.visibility =
                if (last != RecyclerView.NO_POSITION && last < count - 1) View.VISIBLE else View.GONE
    }

    private fun onItemClicked(item: PlusMenuController.Item) = plusMenu.onItemClicked(item.id)

    inner class BrowseAdapter(private val onClick: (PlusMenuController.Item) -> Unit) : ListAdapter<PlusMenuController.Item, BrowseAdapter.ViewHolder>(BrowseDiffCallback()) {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.dan_card_browse, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = getItem(position)
            holder.title.text = if (item.titleRes != -1) getString(item.titleRes) else item.titleStr
            holder.icon.setImageResource(item.iconRes)
            val incognitoOverride = plusMenu.iconOverrideColorRes(item.id)
            DanButtonTheme.applyToCard(requireContext(), holder.cardBg, holder.focusBorder, holder.icon, iconOverrideColorRes = incognitoOverride)
            holder.itemView.setOnClickListenerDebounced { onClick(item) }

            holder.itemView.setupDpadClickable(onFocus = { hasFocus ->
                holder.title.isSelected = hasFocus
                holder.focusBorder.visibility = if (hasFocus) View.VISIBLE else View.INVISIBLE
                holder.itemView.z = if (hasFocus) 20f else 0f
            })
            if (!Settings.device.isTv) holder.focusBorder.visibility = View.INVISIBLE
        }

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val title: TextView = view.findViewById(R.id.card_title)
            val icon: ImageView = view.findViewById(R.id.card_icon)
            val focusBorder: View = view.findViewById(R.id.focus_border)
            val cardBg: View = view.findViewById(R.id.card_bg)
        }
    }

    class BrowseDiffCallback : DiffUtil.ItemCallback<PlusMenuController.Item>() {
        override fun areItemsTheSame(oldItem: PlusMenuController.Item, newItem: PlusMenuController.Item): Boolean = 
            oldItem.id == newItem.id && (oldItem.titleRes == newItem.titleRes || oldItem.titleStr == newItem.titleStr)
        override fun areContentsTheSame(oldItem: PlusMenuController.Item, newItem: PlusMenuController.Item): Boolean = oldItem == newItem
    }

    companion object {
        private const val MAX_VISIBLE_ITEMS = PlusMenuController.MAX_VISIBLE_ITEMS
    }
}
