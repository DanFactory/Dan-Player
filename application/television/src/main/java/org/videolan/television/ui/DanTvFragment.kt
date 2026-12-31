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
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.PopupWindow
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.core.graphics.drawable.toDrawable
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.medialibrary.interfaces.media.Playlist
import org.videolan.medialibrary.media.DummyItem
import org.videolan.medialibrary.media.MediaLibraryItem
import org.videolan.television.R
import org.videolan.television.ui.browser.TVActivity
import org.videolan.television.ui.browser.VerticalGridActivity
import org.videolan.television.ui.preferences.PreferencesActivity
import org.videolan.television.viewmodel.MainTvModel
import org.videolan.television.viewmodel.MainTvModel.Companion.getMainTvModel
import org.videolan.tools.BitmapCache
import org.videolan.tools.Settings
import org.videolan.tools.dp
import org.videolan.tools.putSingle
import org.videolan.vlc.gui.DialogActivity
import org.videolan.vlc.gui.browser.FilePickerActivity
import org.videolan.vlc.gui.browser.KEY_PICKER_TYPE
import org.videolan.vlc.providers.PickerType
import org.videolan.vlc.gui.helpers.loadImage
import org.videolan.vlc.gui.helpers.setupDpadClickable
import org.videolan.vlc.media.MediaUtils
import org.videolan.vlc.media.PlaylistManager
import org.videolan.vlc.reloadLibrary
import org.videolan.vlc.util.FileUtils
import java.io.File
import java.io.FileOutputStream

import org.videolan.vlc.gui.browser.EXTRA_MRL
import org.videolan.libvlc.util.AndroidUtil
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.gui.view.MiniVisualizer
import org.videolan.television.ui.audioplayer.AudioPlayerActivity
import org.videolan.vlc.gui.video.VideoPlayerActivity

class DanTvFragment : DanHistoryTvFragment() {

    private lateinit var browseAdapter: BrowseAdapter
    private var wallpaperImage: ImageView? = null
    private var wallpaperCtl: DanWallpaperController? = null
    private var lastThemeSignature: String? = null
    private lateinit var browseList: FocusableRecyclerView
    // Lățimea reală, măsurată, a unui card dan_card_browse (focus_border e 108dp INVISIBLE, nu
    // GONE - tot se măsoară - + 12dp+12dp padding = 132dp azi, dar măsurat programatic, nu
    // hardcodat, ca să rămână corect dacă vreodată se schimbă dan_card_browse.xml). Calculat o
    // singură dată în onViewCreated().
    private var browseItemWidthPx = 0
    // Câte carduri sunt vizibile ACUM în browse_list (max 5, clamp la câte itemi/ecran) -
    // actualizat de fiecare dată în updateDynamicBrowseItems(), citit din closure-ul de
    // offScreenScrollOverride (vezi onViewCreated) ca să știe cu cât să deplaseze fereastra.
    private var browseVisibleCount = 1
    private var browseArrowLeft: ImageView? = null
    private var browseArrowRight: ImageView? = null
    // Poziționare inițială spre dreapta a browse_list - o singură dată, doar după stabilizarea
    // surselor async. Independent de focusul din History (mai jos).
    private var initialBrowseGateOpened = false
    // Dan (2026-12-30): telefon/tableta in LANDSCAPE - 6 butoane pe rand in prima pagina (cate incap); portret si TV raman 5
    private val maxVisibleBrowse get() = if (!Settings.device.isTv &&
            resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) 6 else MAX_VISIBLE_BROWSE_ITEMS

    // Dan (2026-09-26): true cat timp randul de butoane arata listele de redare in loc de
    // butoanele obisnuite. Nu e alt ecran - restul din Home (ceas, data, History) ramane.
    private var playlistsMode = false

    // Dan (2026-11-17): modul Plus - un al doilea rand de butoane (PlusRow), in acelasi loc cu
    // browse_list, ascuns pana se apasa Plus. Randul Home nu se schimba deloc; comutarea e doar
    // vizibilitate + focus, fara asteptare. Vezi PLUS_IN_HOME.
    private var plusMode = false
    private var plusRow: PlusRow? = null

    // Dan (2026-11-17): "Liste de redare" ca la Plus - un rand separat (playlists_row_list), in
    // acelasi loc, ascuns si mereu incarcat. Back revine cu focusul pe butonul "Liste de redare".
    // Cat timp exista randul, playlistsMode (randul Home schimbat in playlisturi) ramane false.
    // Vezi PLAYLISTS_ROW_IN_HOME.
    private var playlistsRowMode = false
    private var playlistsList: FocusableRecyclerView? = null
    private var playlistsAdapter: BrowseAdapter? = null
    private var playlistsArrowLeft: ImageView? = null
    private var playlistsArrowRight: ImageView? = null
    private var playlistsVisibleCount = 1

    /* Dan (2026-09-26): chemat de MainTvActivity la BACK, INAINTE de dialogul "iesi din program".
     * Intrebare directa, nu un callback in plus pe dispecer: acolo ordinea depinde de cine s-a
     * inregistrat ultimul (MainTvActivity in onCreate, BaseTvActivity in onResume, la fiecare
     * revenire), deci al nostru putea fi ocolit - exact ce s-a si intamplat.
     * Intoarce true daca a consumat apasarea. */
    fun consumeBackFromPlaylists(): Boolean {
        // Dan (2026-11-17): Back din modul Plus readuce randul Home, focus pe butonul Plus.
        if (plusMode) {
            setPlusMode(false)
            return true
        }
        if (!playlistsMode && !playlistsRowMode) return false
        setPlaylistsMode(false)
        return true
    }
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
        browseAdapter = BrowseAdapter { item -> onItemClicked(item) }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        return inflater.inflate(R.layout.fragment_main_tv_custom, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // Dan (2026-12-10): "Cautare" stanga-sus -> cautarea generala (aceeasi ca din Plus)
        view.findViewById<View>(R.id.dan_search_label)?.setOnClickListener {
            startActivity(DanCenterSearch.searchIntent(requireContext()))
        }

        wallpaperImage = view.findViewById(R.id.main_wallpaper)
        wallpaperCtl = wallpaperImage?.let { DanWallpaperController(this, it) }
        // Dan (2026-11-27): log TEMPORAR - fiecare mutare de focus in Home, cu cine a cerut-o (lantul de apeluri:
        // ascultatorul ruleaza chiar in interiorul requestFocus, deci se vede apelantul)
        if (org.videolan.tools.DanDiag.HOME_FOCUS) view.viewTreeObserver.addOnGlobalFocusChangeListener { old, new ->
            fun d(v: View?): String {
                if (v == null) return "null"
                val id = if (v.id != View.NO_ID) try { v.resources.getResourceEntryName(v.id) } catch (e: Exception) { "?" } else "-"
                val txt = (v as? TextView)?.text?.toString()?.take(30)
                    ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).asSequence().mapNotNull { (g.getChildAt(it) as? TextView)?.text?.toString() }.firstOrNull()?.take(30) }
                return "${v.javaClass.simpleName}#$id '${txt ?: ""}'"
            }
            android.util.Log.i("DIAG_HOMEFOCUS", "focus ${d(old)} -> ${d(new)} resumed=$isResumed", Throwable("cine muta focusul"))
        }
        loadCustomWallpaper()

        // Dan (2026-09-26): cand aplicatia pleaca de tot in fundal (Home de sistem), randul revine
        // la butoanele obisnuite - la reintrarea in program ajungi in Home, nu in lista de
        // playlisturi unde ramasesesi. ProcessLifecycleOwner, nu onStop-ul fragmentului: al doilea
        // se declanseaza si cand doar intri intr-un alt ecran al programului (un playlist), unde
        // modul TREBUIE pastrat, ca la intoarcere sa fii tot in lista.
        androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(
                androidx.lifecycle.LifecycleEventObserver { _, event ->
                    if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) setPlaylistsMode(false)
                }.also { observer ->
                    viewLifecycleOwner.lifecycle.addObserver(androidx.lifecycle.LifecycleEventObserver { _, e ->
                        if (e == androidx.lifecycle.Lifecycle.Event.ON_DESTROY)
                            androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.removeObserver(observer)
                    })
                })

        setupHistoryRow(view)

        browseList = view.findViewById(R.id.browse_list)
        browseList.layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        browseList.adapter = browseAdapter
        // Dan (2026-09-26): fara animatii de lista pe randul de butoane. La intrarea si iesirea
        // din "Liste de redare" se schimba TOT continutul randului (butoanele fixe ies,
        // playlisturile intra, si invers), iar RecyclerView anima fiecare element in parte -
        // pe Streamer efectul arata exact ca o incarcare, desi datele erau deja acolo (masurat:
        // nicio recreare a ecranului, niciun moment fara date, doar animatia). Acelasi motiv
        // pentru care randul History are deja animatiile de "change" oprite.
        browseList.itemAnimator = null
        // Dezactivează strict animația de "change" (cross-fade la conținut modificat pe un item
        // deja vizibil, ex. tranziția placeholder->obiect real la playlisturi) - elimină flicker-ul
        // fără să atingă rebind-ul/listenerele (rămân corecte, fix-ul isPending neschimbat).
        // Adaugă/șterge/mută rămân animate normal (proprietate separată în SimpleItemAnimator).
        (browseList.itemAnimator as? androidx.recyclerview.widget.SimpleItemAnimator)?.supportsChangeAnimations = false

        // Măsoară o singură dată lățimea reală a unui card (fără să-l adauge în ierarhie) -
        // folosită mai jos în updateDynamicBrowseItems() ca să limiteze browse_list la exact
        // "maxim 5 carduri vizibile, centrate, fără nimic tăiat".
        // UNSPECIFIED - identic cu spec-ul pe care RecyclerView.LayoutManager.getChildMeasureSpec()
        // îl dă intern unui copil WRAP_CONTENT pe axa de scroll (verificat în sursele RecyclerView
        // 1.3.2). NU măsurarea era cauza "trebuie 2 carduri în afară, nu 1" (analiză detaliată,
        // vezi git log) - cauza reală era că săgețile erau recalculate înainte ca submitList()
        // asincron să-și termine commit-ul; fix-ul e la callback-ul submitList() de mai jos.
        val probeCard = LayoutInflater.from(requireContext()).inflate(R.layout.dan_card_browse, browseList, false)
        probeCard.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        browseItemWidthPx = probeCard.measuredWidth

        // Navigare simetrică, un card deodată, în ambele direcții (stânga ȘI dreapta), în loc de
        // sări-direct-la-țintă (care ar deplasa fereastra vizibilă cu mai mult de un card când
        // ținta e la mai multe carduri distanță de marginea vizibilă). Se declanșează DOAR când
        // ținta nu e deja atașată (vezi FocusableRecyclerView.focusSearch()), deci targetPos e deja
        // garantat valid (0..itemCount) - deplasarea ferestrei cu exact 1 card e sigură.
        browseList.offScreenScrollOverride = { _, forward ->
            val lm = browseList.layoutManager as? LinearLayoutManager
            val firstVisible = lm?.findFirstVisibleItemPosition()?.takeIf { it != RecyclerView.NO_POSITION } ?: 0
            val itemCount = browseAdapter.itemCount
            val maxFirst = (itemCount - browseVisibleCount).coerceAtLeast(0)
            val newFirst = (if (forward) firstVisible + 1 else firstVisible - 1).coerceIn(0, maxFirst)
            lm?.scrollToPositionWithOffset(newFirst, 0)
        }

        // Săgeți indicator "mai sunt carduri în afara ecranului" - arătate/ascunse pe baza
        // poziției curente de scroll a browse_list. OnScrollListener acoperă orice sursă de
        // scroll (gate-ul inițial, offScreenScrollOverride de mai sus, glisare tactilă prin
        // LinearSnapHelper) - un singur loc, mereu sincron cu poziția reală.
        browseArrowLeft = view.findViewById(R.id.browse_arrow_left)
        browseArrowRight = view.findViewById(R.id.browse_arrow_right)
        DanButtonTheme.tintArrows(requireContext(), browseArrowLeft, browseArrowRight, view.findViewById(R.id.plus_arrow_left), view.findViewById(R.id.plus_arrow_right))
        browseList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                // post{} - NU apela direct aici. onScrolled() rulează SINCRON, imbricat în
                // interiorul propriului pas de layout al RecyclerView-ului (dispatchLayoutStep3),
                // la rândul lui imbricat în traversarea de layout a ConstraintLayout-ului părinte.
                // Setarea vizibilității unei săgeți-frate ÎN ACEL MOMENT nu apuca să fie inclusă în
                // layout-ul curent - rămânea "agățată" (x=0,y=0,w=0,h=0, deci invizibilă efectiv)
                // până apărea O ALTĂ schimbare de vizibilitate care forța un layout nou (de-asta
                // "trebuiau" 2 carduri în afară ca să apară o săgeată - a doua tranziție era cea
                // care în sfârșit forța layout-ul real). post{} rulează într-un mesaj proaspăt, în
                // afara traversării curente, unde requestLayout() se aplică normal.
                recyclerView.post { updateBrowseArrows() }
            }
        })
        // Plasă de siguranță: submitList() e ASINCRON după primul apel (AsyncListDiffer difuzează
        // diff-ul pe un thread de fundal), iar când o inserare/ștergere umple exact fereastra
        // vizibilă (ex. 5 carduri -> 6, tot 5 rămân atașate), RecyclerView NU declanșează
        // onScrolled() (didChildRangeChange() == false), deci OnScrollListener-ul de mai sus nu
        // acoperă acest caz. post{} aici rulează după ce lista nouă e deja latch-uită în adapter.
        browseAdapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onChanged() { browseList.post { updateBrowseArrows() } }
            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) { browseList.post { updateBrowseArrows() } }
            override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) { browseList.post { updateBrowseArrows() } }
            override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) { browseList.post { updateBrowseArrows() } }
        })

        // telefon/tableta: butoanele se taie inaintea sagetilor (pe TV nu face nimic)
        DanTouchGrid.setupButtonRow(browseList, browseArrowLeft, browseArrowRight)
        DanTouchGrid.setupButtonRow(view.findViewById(R.id.plus_row_list), view.findViewById(R.id.plus_arrow_left), view.findViewById(R.id.plus_arrow_right))
        DanTouchGrid.setupButtonRow(view.findViewById(R.id.playlists_row_list), view.findViewById(R.id.playlists_arrow_left), view.findViewById(R.id.playlists_arrow_right))
        // Dan (2026-11-17): randul Plus, construit acum, ascuns (vezi PlusRow).
        plusMode = false
        plusRow = if (PLUS_IN_HOME) PlusRow(this, view.findViewById(R.id.plus_row_list),
                view.findViewById(R.id.plus_arrow_left), view.findViewById(R.id.plus_arrow_right),
                launchWallpaperPicker = { wallpaperLauncher.launch(it) },
                reloadWallpaper = { loadCustomWallpaper() }) else null
        // Dan (2026-11-17): randul de playlisturi, construit acum, ascuns.
        playlistsRowMode = false
        if (PLAYLISTS_ROW_IN_HOME) setupPlaylistsRow(view)

        // SnapHelper-ul (glisare tactilă) se atașează abia după ce poziționarea inițială s-a
        // așezat - vezi updateDynamicBrowseItems() - ca să nu participe/interfereze cu ea.
        // Comportamentul lui de snap, o dată atașat, rămâne complet neschimbat.

        // 2. Setup History - Observer. Focus explicit pe primul card, o singură dată, la prima
        // listă nevidă - independent de poziționarea browse_list (cerință separată a userului).
        observeHistory()

        // 3. Setup Dynamic Bottom Bar - Unified Observer
        model.browsers.observe(viewLifecycleOwner) { updateDynamicBrowseItems() }
        model.favoritesList.observe(viewLifecycleOwner) { updateDynamicBrowseItems() }
        model.playlist.observe(viewLifecycleOwner) { updateDynamicBrowseItems() }
        model.playlistPlaceholders.observe(viewLifecycleOwner) { updateDynamicBrowseItems() }
        
        // 4. Setup Now Playing Indicator (Interactive & Robust)
        DanCenterSearch.setup(view, home = true)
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
                // Dan (2026-12-25): cat porneste ce s-a ales din cautare, titlul ramane al lui (nu al piesei de dinainte)
                val waiting = searchTitle?.takeIf { android.os.SystemClock.uptimeMillis() - searchAt < SEARCH_WAIT_MS && it != item.title }
                if (waiting == null) searchTitle = null
                nowPlayingTitle.text = waiting ?: item.title
                
                // Get service instance for animation state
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
            } else if (searchTitle == null || android.os.SystemClock.uptimeMillis() - searchAt >= SEARCH_WAIT_MS) {
                searchTitle = null
                nowPlayingContainer.visibility = View.GONE
                DanCenterSearch.onNowPlayingShown(view, false)
                nowPlayingVisualizer.stop()
            }
        }

        // Also observe service flow strictly for play/pause animation updates
        PlaybackService.serviceFlow.onEach { service ->
            if (service != null && nowPlayingContainer.visibility == View.VISIBLE) {
                if (service.isPlaying) nowPlayingVisualizer.start() else nowPlayingVisualizer.stop()
            }
            // Dan (2026-09-26): reasezarea randului la deschiderea/inchiderea ferestrei s-a mutat
            // in codul comun (DanHistoryTvFragment.observePipForHistoryRow), ca sa se aplice si
            // pe Plus - acolo lipsea, si de aceea randul nu primea nici golul din stanga, nici
            // taierea: erau aplicate o data, inainte ca serviciul sa fie legat, si nimeni nu le
            // mai relua.
        }.launchIn(viewLifecycleOwner.lifecycleScope)

        if (org.videolan.tools.Settings.device.isTv) {
            val opened: (String) -> Unit = { danOpenedFromSearch(it) }
            DanCenterSearch.onOpenedFromHome = opened
            viewLifecycleOwner.lifecycle.addObserver(androidx.lifecycle.LifecycleEventObserver { _, e ->
                if (e == androidx.lifecycle.Lifecycle.Event.ON_DESTROY && DanCenterSearch.onOpenedFromHome === opened) DanCenterSearch.onOpenedFromHome = null
            })
        }
        nowPlayingContainer.setupDpadClickable(onFocus = { hasFocus ->
            nowPlayingContainer.z = if (hasFocus) 15f else 0f
            nowPlayingTitle.setTextColor(if (hasFocus) DanButtonTheme.accentOrGreen(requireContext()) else DanButtonTheme.color(requireContext(), R.color.dan_text_dark))
        })

        // LEFT/RIGHT must never move focus away from Now Playing to another zone (History/browse_list) -
        // consume the key before it reaches focusSearch, everything else (UP/DOWN, OK, etc.) passes through.
        nowPlayingContainer.setOnKeyListener { _, keyCode, event ->
            event.action == KeyEvent.ACTION_DOWN && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
        }

        // Dan (2026-11-27): HDR psihovizual - culorile se inchid/redeschid INSTANT, si cu ecranul vizibil
        org.videolan.vlc.util.DanHdrUi.dark.observe(viewLifecycleOwner) { dark ->
            danApplyThemeIfChanged(); danRefreshFocusedHistoryBorder()
            // wallpaper-ul inchis cu 8% cat e HDR (filtru pe imagine - detaliile raman)
            wallpaperImage?.setColorFilter(org.videolan.vlc.util.DanHdrUi.multiplyColor(org.videolan.vlc.util.DanHdrUi.WALLPAPER), android.graphics.PorterDuff.Mode.MULTIPLY)
        }

        model.refresh()
    }

    /* Dan (2026-12-25): ales ceva din cautarea pornita din Home. Home e inca in spate: "Acum se reda" apare cu titlul ales si
     * primeste focusul ACUM, deci ecranul se vede direct asa. Pana porneste redarea (cel mult SEARCH_WAIT_MS), lista goala a
     * modelului nu-l ascunde; daca nu porneste nimic, revine la starea reala. */
    private var searchTitle: String? = null
    private var searchAt = 0L
    private fun danOpenedFromSearch(title: String) {
        val root = view ?: return
        val container = root.findViewById<View>(R.id.now_playing_container) ?: return
        searchTitle = title
        searchAt = android.os.SystemClock.uptimeMillis()
        root.findViewById<TextView>(R.id.now_playing_title)?.text = title
        container.visibility = View.VISIBLE
        DanCenterSearch.onNowPlayingShown(root, true)
        container.requestFocus()
        root.postDelayed({ if (searchTitle != null && view != null) model.updateNowPlaying() }, SEARCH_WAIT_MS + 100)
    }

    override fun onResume() {
        super.onResume()
        DanCenterSearch.applyPosition(view)   // Dan (2026-12-18): "Pozitie cautare TV" schimbata din Setari se vede la revenire
        model.refresh()
        loadCustomWallpaper()
        // Dan (2026-09-20): bifa "Sageti" (Setari -> Istoric) se aplica INSTANT, la revenirea pe
        // Home - inainte, taierea marginilor si sagetile se citeau o singura data, la crearea
        // ecranului, deci cereau repornirea aplicatiei.
        resumeHistoryRow()
        // Tema (formă+culoare) poate fi schimbată din Teme, într-o altă Activity - DiffUtil nu
        // re-leagă itemi ale căror date rămân neschimbate, deci ar trebui reaplicată la revenire.
        // Dar notifyDataSetChanged() e costisitor (re-leagă TOATE cardurile) - se aplică DOAR
        // dacă tema chiar s-a schimbat de la ultima verificare, nu la fiecare onResume() (care se
        // declanșează foarte des - revenire din player, din setări etc.).
        danApplyThemeIfChanged()
    }

    // Dan (2026-11-27): reaplicarea temei - si la revenire (onResume), si INSTANT cand HDR psihovizual
    // inchide/deschide culorile cat ecranul e vizibil (fereastra PIP peste Home).
    /** Dan (2026-12-25): tema gata facuta aleasa din pop-up-ul Teme (randul Plus din Home). */
    fun danThemeChangedFromMenu() = danApplyThemeIfChanged()

    private fun danApplyThemeIfChanged() {
        val ctx = context ?: return
        val signature = DanButtonTheme.themeSignature(ctx)
        if (signature != lastThemeSignature) {
            lastThemeSignature = signature
            // Dan (2026-11-29, cauza furtului de focus): reimprospatarea COMPLETA (notifyDataSetChanged) scotea toate
            // cardurile din rand - si pe cel cu focus - iar focusul cadea pe "Now playing" (la fiecare piesa noua in
            // PIP, HDR psihovizual schimba culorile). Cardurile se redeseneaza PE LOC: focusul ramane unde e.
            browseAdapter.notifyItemRangeChanged(0, browseAdapter.itemCount)
            plusRow?.onThemeChanged()
            playlistsAdapter?.let { it.notifyItemRangeChanged(0, it.itemCount) }
            view?.findViewById<MiniVisualizer>(R.id.now_playing_visualizer)?.setBarBackgrounds {   // Dan (2026-12-21): barele cu efectele temei
                DanButtonTheme.themedFill(ctx, DanButtonTheme.accentOrGreen(ctx))
            }
            danTintButtonArrows()   // Dan (2026-12-23): sagetile butoanelor = culoarea + transparenta temei
            DanButtonTheme.applyScreenBackground(ctx, view)   // Dan (2026-12-18): TEST tema albastra - fundalul Home
        }
    }

    // Dan (2026-12-14): wallpaper universal (poza / SVG / WebP-GIF animat) - DanWallpaper.kt
    private fun loadCustomWallpaper() {
        // Dan (2026-12-20): instalare noua -> intai wallpaper-ul "Dan Player", apoi afisat
        context?.let { ctx ->
            if (DanWallpaper.installPending(ctx)) {
                val app = ctx.applicationContext
                lifecycleScope.launch { if (DanWallpaper.applyInstallDefault(app)) loadCustomWallpaper() }
            }
        }
        wallpaperCtl?.load()
        DanCenterSearch.refreshHome(view)   // Dan (2026-12-18): "Cautare" gri inchis cand e pus un wallpaper
    }

    /* Dan (2026-09-26): playlisturile, așa cum apar ÎNĂUNTRUL butonului "Liste de redare".
     * Înainte ca Medialibrary să confirme (playlistsLoaded == false), arată placeholder-e din
     * cache (PlaylistSnapshot, fără obiect Playlist real în spate) - vezi onItemClicked(). */
    private fun addPlaylistItems(items: MutableList<DanBrowseItem>) {
        // Dan (2026-09-26): "media" - lista care nu e facuta de utilizator, aduna tot ce e pe
        // memoria interna (video + audio), din biblioteca deja indexata. Se poate sterge, prin
        // acelasi meniu de apasare lunga ca un playlist, si RAMANE stearsa - de aceea starea sta
        // intr-o setare, nu intr-un camp din memorie.
        if (model.playlistsLoaded) {
            model.playlist.value?.filterIsInstance<Playlist>()?.forEach { item ->
                items.add(DanBrowseItem(item.id.toInt(), -1, R.drawable.ic_playlist_big, item.title, item))
            }
        } else {
            model.playlistPlaceholders.value?.forEach { snapshot ->
                items.add(DanBrowseItem(snapshot.id.toInt(), -1, R.drawable.ic_playlist_big, snapshot.title, snapshot, isPending = true))
            }
        }
        // Dan (2026-11-17): "media" mereu ULTIMUL - primul din dreapta, unde cade focusul la intrare.
        // Dan (2026-12-29): pe telefon/tableta nu se poate sterge, deci e mereu aici
        if (!Settings.device.isTv || !Settings.getInstance(requireContext()).getBoolean(KEY_MEDIA_ITEM_HIDDEN, false)) {
            items.add(DanBrowseItem(ID_MEDIA_AUTO, -1, R.drawable.ic_playlist_big, MEDIA_ITEM_TITLE,
                    DanInternalMediaItem(MEDIA_ITEM_TITLE)))
        }
    }

    /* Dan (2026-09-26): intră în lista de playlisturi, FĂRĂ să părăsească Home - ceasul, data și
     * rândul History rămân neatinse, se schimbă doar conținutul rândului de butoane. Back
     * (vezi playlistsBackCallback) readuce butoanele obișnuite. */
    private fun setPlaylistsMode(on: Boolean) {
        if (playlistsList != null) { setPlaylistsRowMode(on); return }
        if (playlistsMode == on) return
        playlistsMode = on
        // Dan (2026-12-13): iesire cu focusul pe un card History -> focusul ramane pe card (calea veche, fara rand separat)
        val keepOnCard = !on && historyList?.hasFocus() == true
        updateDynamicBrowseItems()
        if (keepOnCard) return
        // Focusul trece pe card abia după ce lista nouă e chiar comisă în adapter - submitList()
        // e asincron, deci un requestFocus() imediat ar cădea pe lista veche.
        // Dan (2026-09-26): la intrarea in "Liste de redare", focusul cade pe cardul de la
        // CAPATUL DIN DREAPTA al randului - prima lista dinspre dreapta, nu dinspre stanga.
        browseList.post {
            val lm = browseList.layoutManager
            val last = (browseAdapter.itemCount - 1).coerceAtLeast(0)
            if (on && last > 0) browseList.scrollToPosition(last)
            browseList.post {
                (lm?.findViewByPosition(if (on) last else 0)
                        ?: lm?.findViewByPosition(0))?.requestFocus()
            }
        }
    }

    /* Dan (2026-11-17): comutarea Home <-> Plus. Ambele randuri sunt deja asezate, deci totul se
     * face in acelasi moment: intai apare randul nou si primeste focusul, abia apoi se ascunde
     * cel vechi - focusul nu ramane nicio clipa fara buton. */
    private fun setPlusMode(on: Boolean) {
        val row = plusRow ?: return
        if (plusMode == on) return
        plusMode = on
        if (on) {
            row.show()
            browseList.visibility = View.INVISIBLE
            updateBrowseArrows()
        } else {
            // Dan (2026-12-13): BACK cu focusul pe un card History -> focusul RAMANE pe card (randul History e acelasi);
            // pe un buton -> butonul "Setari", ca inainte. Citit INAINTE de schimbarea randului.
            val keepOnCard = historyList?.hasFocus() == true
            browseList.visibility = View.VISIBLE
            if (!keepOnCard) {
                val lm = browseList.layoutManager
                val idx = browseAdapter.currentList.indexOfFirst { it.id == ID_OTHER }
                (lm?.findViewByPosition(idx) ?: browseList.getChildAt(0))?.requestFocus()
            }
            row.hide()
            updateBrowseArrows()
            // Ce facea Home.onResume() la intoarcerea din ecranul Plus separat (ex. numarul de
            // carduri schimbat din Plus -> Carduri se vede in History).
            model.refresh()
            resumeHistoryRow()
        }
    }

    /* Dan (2026-11-17): randul de playlisturi separat. Se construieste o data, in acelasi loc cu
     * browse_list, ascuns; aceleasi butoane si acelasi adapter ca inainte (BrowseAdapter, cu
     * deschiderea si meniul "Sterge"), 5 vizibile, sageti proprii, glisare tactila. */
    private fun setupPlaylistsRow(view: View) {
        val list = view.findViewById<FocusableRecyclerView>(R.id.playlists_row_list) ?: return
        val adapter = BrowseAdapter { item -> onItemClicked(item) }
        playlistsList = list
        playlistsAdapter = adapter
        playlistsArrowLeft = view.findViewById(R.id.playlists_arrow_left)
        playlistsArrowRight = view.findViewById(R.id.playlists_arrow_right)
        DanButtonTheme.tintArrows(requireContext(), playlistsArrowLeft, playlistsArrowRight)
        list.layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        list.adapter = adapter
        list.itemAnimator = null
        list.offScreenScrollOverride = { _, forward ->
            val lm = list.layoutManager as? LinearLayoutManager
            val firstVisible = lm?.findFirstVisibleItemPosition()?.takeIf { it != RecyclerView.NO_POSITION } ?: 0
            val maxFirst = (adapter.itemCount - playlistsVisibleCount).coerceAtLeast(0)
            val newFirst = (if (forward) firstVisible + 1 else firstVisible - 1).coerceIn(0, maxFirst)
            lm?.scrollToPositionWithOffset(newFirst, 0)
        }
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                recyclerView.post { updatePlaylistsArrows() }
            }
        })
        danRowSnap().attachToRecyclerView(list)
        updatePlaylistsRow()
    }

    /** Reface continutul randului de playlisturi (chemat la fiecare schimbare de playlisturi). */
    private fun updatePlaylistsRow() {
        val list = playlistsList ?: return
        val adapter = playlistsAdapter ?: return
        val items = mutableListOf<DanBrowseItem>()
        addPlaylistItems(items)
        if (browseItemWidthPx > 0) {
            val fit = (resources.displayMetrics.widthPixels / browseItemWidthPx).coerceAtLeast(1)
            playlistsVisibleCount = minOf(maxVisibleBrowse, items.size.coerceAtLeast(1), fit)
            val targetWidthPx = playlistsVisibleCount * browseItemWidthPx
            if (list.layoutParams.width != targetWidthPx) list.layoutParams = list.layoutParams.apply { width = targetWidthPx }
        }
        // Rand gol (nicio lista): randul insusi tine focusul, ca sa se poata iesi cu Back.
        list.isFocusable = items.isEmpty()
        adapter.submitList(items) {
            // Cat e ascuns, ramane derulat la capatul din dreapta - acolo cade focusul la intrare.
            if (!playlistsRowMode) list.scrollToPosition((adapter.itemCount - 1).coerceAtLeast(0))
            list.post { updatePlaylistsArrows() }
        }
    }

    private fun updatePlaylistsArrows() {
        val list = playlistsList ?: return
        if (!playlistsRowMode) {
            playlistsArrowLeft?.visibility = View.GONE
            playlistsArrowRight?.visibility = View.GONE
            return
        }
        val lm = list.layoutManager as? LinearLayoutManager ?: return
        val first = lm.findFirstCompletelyVisibleItemPosition()
        val last = lm.findLastCompletelyVisibleItemPosition()
        val count = playlistsAdapter?.itemCount ?: 0
        playlistsArrowLeft?.visibility = if (first != RecyclerView.NO_POSITION && first > 0) View.VISIBLE else View.GONE
        playlistsArrowRight?.visibility = if (last != RecyclerView.NO_POSITION && last < count - 1) View.VISIBLE else View.GONE
    }

    /* Dan (2026-11-17): comutarea Home <-> "Liste de redare", ca la Plus: intai apare randul nou si
     * primeste focusul (ultima lista din dreapta), abia apoi se ascunde cel vechi. La iesire,
     * focusul revine pe butonul "Liste de redare". */
    private fun setPlaylistsRowMode(on: Boolean) {
        val list = playlistsList ?: return
        if (playlistsRowMode == on) return
        playlistsRowMode = on
        if (on) {
            list.visibility = View.VISIBLE
            val lm = list.layoutManager
            val last = ((playlistsAdapter?.itemCount ?: 0) - 1)
            ((if (last >= 0) lm?.findViewByPosition(last) else null) ?: list.getChildAt(list.childCount - 1) ?: list).requestFocus()
            browseList.visibility = View.INVISIBLE
            updateBrowseArrows()
            updatePlaylistsArrows()
        } else {
            // Dan (2026-12-13): BACK cu focusul pe un card History -> focusul RAMANE pe card; pe un buton -> "Liste de redare".
            val keepOnCard = historyList?.hasFocus() == true
            browseList.visibility = View.VISIBLE
            if (!keepOnCard) {
                val idx = browseAdapter.currentList.indexOfFirst { it.id == ID_PLAYLISTS }
                (browseList.layoutManager?.findViewByPosition(idx) ?: browseList.getChildAt(0))?.requestFocus()
            }
            list.visibility = View.INVISIBLE
            list.scrollToPosition(((playlistsAdapter?.itemCount ?: 0) - 1).coerceAtLeast(0))
            updatePlaylistsArrows()
            updateBrowseArrows()
        }
    }

    private fun updateDynamicBrowseItems() {
        // Dan (2026-11-17): randul separat de playlisturi se tine la zi din aceleasi surse.
        updatePlaylistsRow()
        val items = mutableListOf<DanBrowseItem>()

        // Dan (2026-09-26): înăuntrul butonului "Liste de redare" se văd DOAR playlisturile.
        // Rândul poate rămâne și gol (niciun playlist) - atunci se iese tot cu Back.
        if (playlistsMode) {
            addPlaylistItems(items)
            submitBrowseItems(items)
            return
        }

        // 1. EXTERNAL FIRST: USB Storages & SD Cards (Dynamic/Hardware). DOAR pe TV real -
        // pe telefon/tabletă (Settings.device.isTv == false), DirectoryRepository publică și
        // subfoldere ale stocării interne (WhatsApp/Movies/Music/Download/Podcast etc., adăugate
        // fie automat, fie din Setări -> Directoarele bibliotecii media), pe care acest filtru pe
        // text ("/storage/emulated/0") nu le prinde mereu (calea reală diferă pe unele device-uri
        // non-TV) - rezultat: shortcuturi în plus pe ecranul principal. Pe telefon/tabletă vrem un
        // singur folder ("Memorie internă", din secțiunea 4 mai jos), deci secțiunea asta se sare
        // complet acolo.
        if (Settings.device.isTv) {
            model.browsers.value?.forEach { item ->
                if (item is MediaWrapper && item.type == MediaWrapper.TYPE_DIR) {
                    val location = item.uri.toString()
                    if (!location.contains("/sdcard") && !location.contains("/storage/emulated/0")) {
                        items.add(DanBrowseItem(item.id.toInt(), -1, R.drawable.ic_folder_big, item.title, item, isExternal = true))
                    }
                }
            }
        }

        // 2. SHORTCUTS SECOND: Favorite Folders/Servers (Treated as STATIC part of UI)
        model.favoritesList.value?.forEach { item ->
            items.add(DanBrowseItem(item.id.toInt(), -1, R.drawable.ic_browser, item.title, item, isFavorite = true))
        }

        // 3. PLAYLISTS THIRD: un SINGUR buton "Liste de redare", care nu se poate șterge; toate
        // playlisturile stau înăuntru (vezi playlistsMode / addPlaylistItems). Înainte, fiecare
        // playlist ocupa un buton propriu pe rândul principal, iar cu mai multe playlisturi
        // împingea Memorie internă/Rețea/Plus dincolo de cele 5 carduri vizibile.
        items.add(DanBrowseItem(ID_PLAYLISTS, org.videolan.resources.R.string.playlists, R.drawable.ic_playlist_big))

        // Dan (2026-12-29): telefon/tableta - "media", singurul playlist cu buton propriu pe prima pagina; nu se poate sterge
        if (!Settings.device.isTv) items.add(DanBrowseItem(ID_MEDIA_AUTO, -1, R.drawable.ic_playlist_big, MEDIA_ITEM_TITLE,
                DanInternalMediaItem(MEDIA_ITEM_TITLE)))

        // 4. Static Base Items
        items.add(DanBrowseItem(ID_INTERNAL, org.videolan.resources.R.string.internal_memory, R.drawable.ic_folder_big))
        items.add(DanBrowseItem(ID_NETWORK, org.videolan.resources.R.string.network_browsing, R.drawable.ic_network_big))
        
        // 5. Static End Items: Plus
        items.add(DanBrowseItem(ID_OTHER, -1, R.drawable.ic_more, getString(org.videolan.resources.R.string.dan_settings_main)))   // Dan (2026-12-13): "Plus" -> "Setari"

        submitBrowseItems(items)
    }

    /* Dan (2026-09-26): partea comuna a randului de butoane - latime, poarta de pozitionare
     * initiala si trimiterea listei catre adapter. Extrasa ca sa fie IDENTICA si pentru randul
     * normal, si pentru cel din interiorul butonului "Liste de redare". */
    private fun submitBrowseItems(items: MutableList<DanBrowseItem>) {
        // Limitează browse_list la exact "maxim 5 carduri vizibile, centrate, fără nimic tăiat"
        // (cerință explicită) - cap dur la 5, clamp la câți itemi există și câți încap fizic pe
        // ecran (telefon/tabletă, ecrane mai mici). Rulează la FIECARE actualizare (nu doar în
        // gate-ul de mai jos), ca să rămână corect când se adaugă/șterge un favorit/playlist/stick
        // USB. browse_list e deja centrat orizontal în XML (start+end constrained la parent) - o
        // lățime fixă aplicată aici rămâne automat centrată.
        if (browseItemWidthPx > 0) {
            val availableWidthPx = resources.displayMetrics.widthPixels
            val fit = (availableWidthPx / browseItemWidthPx).coerceAtLeast(1)
            browseVisibleCount = minOf(maxVisibleBrowse, items.size.coerceAtLeast(1), fit)
            val targetWidthPx = browseVisibleCount * browseItemWidthPx
            if (browseList.layoutParams.width != targetWidthPx) {
                browseList.layoutParams = browseList.layoutParams.apply { width = targetWidthPx }
            }
            // NU recalcula săgețile aici - submitList() de mai jos e ASINCRON după primul apel
            // (AsyncListDiffer difuzează diff-ul pe un thread de fundal), deci un post{} programat
            // ÎNAINTE de submitList() ajunge mereu în coada de mesaje înaintea commit-ului listei
            // noi și vede itemCount-ul VECHI din adapter (asta cauza "trebuie 2 carduri în afară,
            // nu 1" - nu era o problemă de măsurare). Refresh-ul corect e în callback-ul de commit
            // al submitList() de mai jos + în AdapterDataObserver (belt-and-braces, vezi mai sus).
        }

        // Poziționare inițială spre dreapta - o SINGURĂ dată, doar după stabilizarea surselor
        // async relevante. favoritesLoaded acoperă ȘI Favorite/servere salvate ȘI foldere externe
        // (ambele publicate împreună în MainTvModel.updateBrowsers(), gatate de același flag) -
        // rămâne compatibil cu încărcarea instant din cache (favoritesLoaded devine true și din
        // cache, nu doar din Room real). Pentru playlisturi, acceptă fie cache-ul instant
        // (playlistPlaceholders emis), fie confirmarea reală (playlistsLoaded) - oricare vine
        // primul, ca să nu blocheze afișarea instant existentă.
        // Până se deschide gate-ul, submitList() e suprimat intenționat: RecyclerView-ul rămâne
        // complet gol, deci nu există niciun cadru la poziția 0 de la care să sară vizibil.
        if (!initialBrowseGateOpened) {
            // Dan (2026-09-26): randul PRINCIPAL nu mai contine playlisturi - are un singur buton
            // static in locul lor - deci nu mai are de ce sa astepte semnalul lor. Asteptarea a
            // ramas doar pentru randul din interiorul butonului, singurul care chiar arata
            // playlisturi si care foloseste mai departe cache-ul persistent (placeholder-ele din
            // PersistentRowCache, vezi MainTvModel) ca sa apara instant, exact ca inainte.
            // Fara conditia asta, butoanele fixe ramaneau blocate dupa un semnal care nu le mai
            // priveste.
            val playlistsReady = !playlistsMode || model.playlistPlaceholders.value != null || model.playlistsLoaded
            // Dan (2026-09-26): citirea cache-ului e de ajuns ca sa desenam - vezi initialCacheRead
            // in MainTvModel. favoritesLoaded singur tinea randul blocat 400 ms la un utilizator
            // fara favorite, fiindca la cache gol nu se aprindea niciodata din cache.
            if (!(model.favoritesLoaded || model.initialCacheRead) || !playlistsReady) return
            initialBrowseGateOpened = true

            // Blochează strict în fereastra critică (până poziția inițială se așează)
            // posibilitatea ca vreun descendent din browse_list să primească focus - fără asta,
            // apărea o corecție nesolicitată de poziție. Restaurat la valoarea implicită mai jos,
            // în post{}, imediat ce layout-ul curent s-a așezat - nu rămâne activ permanent,
            // butoanele își recapătă capacitatea normală de focus.
            browseList.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS

            if (items.isNotEmpty()) {
                // Alinierea la stânga (offset 0) a acelui index garantează că și primul buton
                // vizibil e întreg, nu doar ultimul - fără nicio bucată tăiată la niciuna dintre
                // margini. Folosește EXACT același browseVisibleCount ca setarea de lățime de mai
                // sus - altfel fereastra vizibilă și offset-ul inițial ies din sincron.
                val targetStartIndex = (items.size - browseVisibleCount).coerceAtLeast(0)
                (browseList.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(targetStartIndex, 0)
            }
            // SnapHelper-ul de glisare tactilă se atașează abia ACUM, după ce poziția inițială a
            // fost aplicată - post{} așteaptă ca layout-ul curent să se așeze (poziția să devină
            // stabilă) înainte ca SnapHelper să înceapă să participe. Comportamentul lui de snap
            // (centrare pe glisare tactilă) rămâne complet neschimbat, doar momentul atașării diferă.
            // LinearSnapHelper centrează itemul cel mai apropiat de mijlocul ferestrei - cu
            // MAX_VISIBLE_BROWSE_ITEMS IMPAR (5), mijlocul cade exact pe itemul din centru, deci
            // distanța de snap e 0 (no-op, nu poate intra în conflict cu alinierea). Dacă
            // MAX_VISIBLE_BROWSE_ITEMS devine vreodată PAR, LinearSnapHelper ar deplasa cu jumătate
            // de card și ar introduce tăieri la ambele margini - de schimbat cu un SnapHelper
            // aliniat-la-start în acel caz.
            browseList.post {
                // Restaurează focusabilitatea normală a descendenților din browse_list, imediat
                // ce poziția s-a așezat.
                browseList.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
                danRowSnap().attachToRecyclerView(browseList)
                updateBrowseArrows()
            }
        }

        browseAdapter.submitList(items) {
            // Vezi applyEmptyHistoryFallbackFocus(): acopera cazul in care history a fost deja
            // confirmata goala inainte ca browse_list sa aiba itemi de focalizat.
            applyEmptyHistoryFallbackFocus()
            // Abia AICI itemCount-ul adapterului e cel nou (vezi comentariul de mai sus, la
            // setarea lățimii) - post{} ca layout-ul declanșat de notifyItem*() să se așeze întâi.
            browseList.post { updateBrowseArrows() }
        }
    }

    /** Dan (2026-12-29): telefon/tableta - randul se opreste cu primul buton intreg la stanga (centrarea il tragea inapoi de la
     *  capat cand incap un numar par de butoane, ex. 4 in portret). TV: neschimbat. */
    private fun danRowSnap(): androidx.recyclerview.widget.LinearSnapHelper =
            if (Settings.device.isTv) androidx.recyclerview.widget.LinearSnapHelper()
            else DanStartSnap()

    // Arată/ascunde săgețile indicator de lângă browse_list, în funcție de poziția curentă de
    // scroll - stânga vizibilă dacă mai există carduri înainte de fereastra vizibilă, dreapta
    // dacă mai există după.
    private fun updateBrowseArrows() {
        // Dan (2026-11-17): cat se vede randul Plus / de playlisturi, sagetile randului Home raman ascunse.
        if (plusMode || playlistsRowMode) {
            browseArrowLeft?.visibility = View.GONE
            browseArrowRight?.visibility = View.GONE
            return
        }
        val lm = browseList.layoutManager as? LinearLayoutManager ?: return
        // "Completely" (nu doar "Visible") - un card doar parțial vizibil (o firimitură la
        // margine) nu trebuie să numere ca "vizibil", altfel săgeata apare abia după ce AL DOILEA
        // card iese complet din cadru, nu la primul.
        val firstVisible = lm.findFirstCompletelyVisibleItemPosition()
        val lastVisible = lm.findLastCompletelyVisibleItemPosition()
        val itemCount = browseAdapter.itemCount
        browseArrowLeft?.visibility = if (firstVisible != RecyclerView.NO_POSITION && firstVisible > 0) View.VISIBLE else View.GONE
        browseArrowRight?.visibility = if (lastVisible != RecyclerView.NO_POSITION && lastVisible < itemCount - 1) View.VISIBLE else View.GONE
    }

    // Cand nu exista niciun card (history confirmata goala), focusul initial trebuie sa ajunga
    // pe primul buton disponibil din browse_list (Memorie internă/Rețea/Plus, mereu prezente),
    // nu sa ramana neatribuit. Sigur de apelat de mai multe ori/din ambele observere - se aplica
    // o singura data (acelasi flag ca la focusul pe carduri) si doar cand ambele conditii sunt
    // reale: history chiar confirmata goala (nu doar neincarcata inca) SI browse_list are itemi.
    override fun applyEmptyHistoryFallbackFocus() {
        if (initialHistoryFocusApplied) return
        val historyValue = model.history.value
        if (historyValue != null && historyValue.isEmpty() && browseAdapter.itemCount > 0) {
            initialHistoryFocusApplied = true
            browseList.post {
                // Dan (2026-12-19): pe butonul "Memorie interna" (dupa ID, ca in 22.08 cand era primul). Pozitia 0 a
                // ajuns alt buton (stocari externe / favorite / "Liste de redare"), in afara ecranului -> focus pierdut.
                val idx = browseAdapter.currentList.indexOfFirst { it.id == ID_INTERNAL }.coerceAtLeast(0)
                browseList.layoutManager?.findViewByPosition(idx)?.requestFocus()
            }
        }
    }

    private fun onItemClicked(item: DanBrowseItem) {
        val activity = requireActivity()
        val itemData = item.item
        if (itemData is org.videolan.television.viewmodel.PlaylistSnapshot) {
            // Placeholder încă neconfirmat de Medialibrary - amână deschiderea în loc să n-o facă.
            model.requestOpenPlaylist(itemData.id, activity as FragmentActivity)
            return
        }
        // Dan (2026-09-26): "media" nu e un obiect din biblioteca, deci nu trece prin model.open()
        // (care rezolva itemi reali) - se deschide direct ecranul de Playlist, care stie sa ia
        // continutul din item.tracks pentru orice MediaLibraryItem, nu doar pentru Playlist.
        if (itemData is DanInternalMediaItem) {
            activity.startActivity(Intent(activity, org.videolan.television.ui.details.MediaListActivity::class.java)
                    .putExtra(org.videolan.resources.ITEM, itemData as android.os.Parcelable))
            return
        }
        if (itemData != null) {
            model.open(activity as FragmentActivity, itemData)
            return
        }
        
        when (item.id) {
            ID_INTERNAL -> {
                val intent = Intent(activity, VerticalGridActivity::class.java)
                intent.putExtra(MainTvActivity.BROWSER_TYPE, org.videolan.resources.HEADER_NETWORK)
                intent.data = Uri.parse("file:///sdcard")
                activity.startActivity(intent)
            }
            ID_NETWORK -> {
                val intent = Intent(activity, VerticalGridActivity::class.java)
                intent.putExtra(MainTvActivity.BROWSER_TYPE, org.videolan.resources.HEADER_NETWORK)
                activity.startActivity(intent)
            }
            ID_PLAYLISTS -> setPlaylistsMode(true)
            ID_OTHER -> if (plusRow != null) setPlusMode(true)
                        else activity.startActivity(Intent(activity, PlusActivity::class.java))
        }
    }

    data class DanBrowseItem(val id: Int, val titleRes: Int, val iconRes: Int, val titleStr: String? = null, val item: Any? = null, val isFavorite: Boolean = false, val isExternal: Boolean = false, val isPending: Boolean = false)

    /** Dan (2026-12-24): "Salveaza" din meniul playlistului - piesele (adresa, titlu, durata) in
     *  <radacina memoriei interne>/<nume>.m3u, fisierul cu acelasi nume se inlocuieste; mesaj ca la Export setari. */
    private fun danSavePlaylistFile(pl: Playlist) {
        val act = activity as? FragmentActivity ?: return
        val app = act.applicationContext
        lifecycleScope.launch {
            val name = (pl.title ?: "").replace(Regex("[\\\\/:*?\"<>|\\r\\n]"), "_").trim().ifEmpty { "playlist" }
            val dst = java.io.File(org.videolan.resources.AndroidDevices.EXTERNAL_PUBLIC_DIRECTORY, "$name.m3u")
            val ok = try {
                with(org.videolan.vlc.gui.helpers.hf.StoragePermissionsDelegate) { act.getWritePermission(Uri.fromFile(dst)) } &&
                        withContext(Dispatchers.IO) {
                            val tracks = pl.getTracks(true, false) ?: emptyArray()
                            val sb = StringBuilder("#EXTM3U\n")
                            for (t in tracks) {
                                val loc = t.location ?: continue
                                val sec = if (t.length > 0L) t.length / 1000L else -1L
                                sb.append("#EXTINF:").append(sec).append(',').append((t.title ?: "").replace('\n', ' ')).append('\n').append(loc).append('\n')
                            }
                            dst.writeText(sb.toString())
                            true
                        }
            } catch (e: Exception) { false }
            // mesajul: textul "Salvat %s" deja tradus peste tot, cu adresa fisierului
            android.widget.Toast.makeText(app, if (ok) app.getString(org.videolan.vlc.R.string.saved, dst.path) else app.getString(org.videolan.vlc.R.string.dan_playlist_save_failure),
                    android.widget.Toast.LENGTH_LONG).show()
        }
    }

    inner class BrowseAdapter(private val onClick: (DanBrowseItem) -> Unit) : ListAdapter<DanBrowseItem, BrowseAdapter.ViewHolder>(BrowseDiffCallback()) {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.dan_card_browse, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = getItem(position)
            holder.title.text = if (item.titleRes != -1) getString(item.titleRes) else item.titleStr
            // Dan (2026-11-17): butonul fix "media" din Liste de redare are fundalul numelui roz,
            // ca numele cardurilor de playlist din History. Restul - fundalul obisnuit (cel din
            // dan_card_browse.xml), pus explicit fiindca View-urile se refolosesc.
            holder.title.setBackgroundResource(if (item.item is DanInternalMediaItem) R.drawable.dan_text_bg_rounded_media
                                               else R.drawable.dan_text_bg_rounded)
            holder.icon.setImageResource(item.iconRes)
            DanButtonTheme.applyToCard(requireContext(), holder.cardBg, holder.focusBorder, holder.icon)
            holder.itemView.setOnClickListenerDebounced { onClick(item) }

            // Fade-in animation for external storages (independent of Android settings)
            if (item.isExternal && holder.itemView.alpha == 1.0f) {
                holder.itemView.alpha = 0f
                holder.itemView.animate().alpha(1.0f).setDuration(300).start()
            } else if (!item.isExternal) {
                holder.itemView.alpha = 1.0f
            }
            
            holder.itemView.setOnLongClickListener { v ->
                val itemData = item.item
                if (item.isFavorite || itemData is Playlist || (itemData is DanInternalMediaItem && Settings.device.isTv)) {
                    val inflater = LayoutInflater.from(v.context)
                    // Container real (la fel ca showOptionsMenu() din PLUS) - un TextView "gol",
                    // fără părinte, dat direct la PopupWindow, își pierde lățimea cerută la
                    // afișare (Android îi resetează layoutParams la MATCH_PARENT în decor-ul
                    // intern), indiferent ce setăm noi în cod. Cu un container real, lățimea
                    // fixă chiar se păstrează.
                    val container = inflater.inflate(R.layout.dan_options_menu, null) as ViewGroup
                    val menuView = inflater.inflate(R.layout.dan_menu_item, container, false) as TextView
                    menuView.text = getString(org.videolan.vlc.R.string.delete)
                    menuView.layoutParams = (menuView.layoutParams as ViewGroup.MarginLayoutParams).apply {
                        width = resources.getDimensionPixelSize(R.dimen.dan_popup_menu_width)
                    }
                    DanButtonTheme.applyToPopupRow(v.context, menuView)
                    menuView.setupDpadClickable()
                    // Dan (2026-12-24): la playlist, deasupra lui "Sterge" - "Salveaza" (playlistul ca .m3u in radacina
                    // memoriei interne)
                    val saveView = if (itemData is Playlist) (inflater.inflate(R.layout.dan_menu_item, container, false) as TextView).also { sv ->
                        sv.text = getString(org.videolan.vlc.R.string.save)
                        sv.layoutParams = (sv.layoutParams as ViewGroup.MarginLayoutParams).apply {
                            width = resources.getDimensionPixelSize(R.dimen.dan_popup_menu_width)
                        }
                        DanButtonTheme.applyToPopupRow(v.context, sv)
                        sv.setupDpadClickable()
                        container.addView(sv)
                    } else null
                    container.addView(menuView)

                    val popup = DanPopupLongBack.create(requireActivity(), container)   // Dan (2026-12-20): + BACK lung
                    popup.elevation = 10f
                    popup.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())

                    saveView?.setOnClickListener {
                        popup.dismiss()
                        if (itemData is Playlist) danSavePlaylistFile(itemData)
                    }
                    menuView.setOnClickListener {
                        if (item.isFavorite) {
                            val uri = (item.item as? MediaWrapper)?.uri
                            if (uri != null) model.deleteFavorite(uri)
                        } else if (itemData is DanInternalMediaItem) {
                            // Nu exista ce sterge din biblioteca - se retine doar ca nu mai vrei
                            // intrarea, si ramane asa si dupa repornire.
                            Settings.getInstance(v.context).putSingle(KEY_MEDIA_ITEM_HIDDEN, true)
                            updateDynamicBrowseItems()
                        } else if (itemData is Playlist) {
                            model.deletePlaylist(itemData)
                        }
                        popup.dismiss()
                    }

                    container.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
                    val xOffset = (v.width - container.measuredWidth) / 2
                    val deadZone = resources.getDimensionPixelSize(R.dimen.dan_popup_anchor_dead_zone)
                    val gap = resources.getDimensionPixelSize(R.dimen.dan_popup_button_gap)
                    val yOffset = -(v.height + container.measuredHeight + gap - deadZone)

                    popup.showAsDropDown(v, xOffset, yOffset)
                    if (Settings.device.isTv) {
                        (saveView ?: menuView).requestFocus()   // Dan (2026-12-24): la playlist focusul pe "Salveaza" (primul rand)
                    }
                    true
                } else false
            }
            
            holder.itemView.setupDpadClickable(onFocus = { hasFocus ->
                holder.title.isSelected = hasFocus
                holder.focusBorder.visibility = if (hasFocus) View.VISIBLE else View.INVISIBLE
                holder.itemView.z = if (hasFocus) 20f else 0f
            })
            // Pe telefon/tabletă: fără focus D-pad - deschiderea e directă la atingere
            // (setOnClickListener de mai sus face asta deja), conturul de focus n-are sens
            // pe touch, deci rămâne mereu ascuns.
            if (!Settings.device.isTv) holder.focusBorder.visibility = View.INVISIBLE
        }

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val title: TextView = view.findViewById(R.id.card_title)
            val icon: ImageView = view.findViewById(R.id.card_icon)
            val focusBorder: View = view.findViewById(R.id.focus_border)
            val cardBg: View = view.findViewById(R.id.card_bg)
        }
    }

    class BrowseDiffCallback : DiffUtil.ItemCallback<DanBrowseItem>() {
        override fun areItemsTheSame(oldItem: DanBrowseItem, newItem: DanBrowseItem): Boolean = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: DanBrowseItem, newItem: DanBrowseItem): Boolean =
            oldItem.titleStr == newItem.titleStr && oldItem.isFavorite == newItem.isFavorite && oldItem.isPending == newItem.isPending
    }

    // Dan: mod "izolat" Liste de redare - snapshot per card. playlistId>0 => card de playlist
    // (marker "<playlistId>|<nume>"), citit din MainTvModel.historyPlaylistMarkers pe firul ML,
    // nu din adapter. Diff-ul compara valorile din snapshot => rebind cand apare/dispare markerul.

    companion object {


        private const val SEARCH_WAIT_MS = 15_000L
        private const val ID_INTERNAL = 1
        private const val ID_NETWORK = 2
        private const val ID_OTHER = 4
        // Dan (2026-09-26): butonul care tine toate listele de redare. Static, ca Memorie
        // interna/Retea/Plus - nu are meniu de stergere la apasare lunga.
        private const val ID_PLAYLISTS = 5
        // Dan (2026-09-26): intrarea "media" dinauntrul butonului de mai sus.
        private const val ID_MEDIA_AUTO = 6
        private const val MEDIA_ITEM_TITLE = "media"
        private const val KEY_MEDIA_ITEM_HIDDEN = "dan_media_item_hidden"
        // Trebuie sa ramana IMPAR - vezi comentariul de langa LinearSnapHelper in
        // updateDynamicBrowseItems().
        private const val MAX_VISIBLE_BROWSE_ITEMS = 5

        // Dan (2026-11-17): COMUTATORUL reversibil. true = butonul Plus arata randul Plus in Home
        // (PlusRow). false = vechiul ecran separat PlusActivity, pastrat intact.
        private const val PLUS_IN_HOME = true
        // Dan (2026-11-17): COMUTATORUL reversibil pentru "Liste de redare". true = rand separat
        // (focus instant, Back pe butonul propriu). false = vechiul mod, in care randul Home isi
        // schimba butoanele in playlisturi.
        private const val PLAYLISTS_ROW_IN_HOME = true
    }

    /** Dan (2026-12-23): sagetile stanga/dreapta ale randurilor de butoane (navigare, Plus, playlisturi) in culoarea
     *  butoanelor, cu transparenta temei. */
    private fun danTintButtonArrows() {
        val ctx = context ?: return
        DanButtonTheme.tintArrows(ctx, browseArrowLeft, browseArrowRight, playlistsArrowLeft, playlistsArrowRight,
                view?.findViewById(R.id.plus_arrow_left), view?.findViewById(R.id.plus_arrow_right))
    }
}

/**
 * Dan (2026-09-20): metricile randului History, intr-un singur loc - folosite de DanTvFragment
 * (paddingul care centreaza cardul din mijloc) SI de BaseTvActivity (pozitia si marimea ferestrei
 * PIP, care trebuie sa acopere exact un card). Fara asta, aceeasi formula ar fi scrisa de doua ori.
 */
internal object HistoryRowMetrics {

    /** latimea unei CELULE din lista (include rama de focus, care e mai lata decat cardul) */
    fun cellWidthPx(context: Context): Int {
        if (DanTouchGrid.isGrid(context)) return DanTouchGrid.cellWidthPx(context)
        val probe = LayoutInflater.from(context).inflate(R.layout.dan_card_history, null, false)
        probe.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        return probe.measuredWidth
    }

    /** Dan (2026-12-29): in PORTRET pe telefon/tableta marimile vin din DanTouchGrid; pe TV isGrid = false */
    fun cardWidthPx(context: Context) = if (DanTouchGrid.isGrid(context)) DanTouchGrid.cardWidthPx(context)
            else context.resources.getDimensionPixelSize(R.dimen.dan_history_card_width)

    fun cardHeightPx(context: Context) = if (DanTouchGrid.isGrid(context)) DanTouchGrid.cardHeightPx(context)
            else context.resources.getDimensionPixelSize(R.dimen.dan_history_card_height)

    /** decalajul cardului fata de marginea din stanga a celulei (padding + margine) */
    fun cardOffsetXPx(context: Context) =
            context.resources.getDimensionPixelSize(R.dimen.dan_history_card_padding_start) +
                    context.resources.getDimensionPixelSize(R.dimen.dan_history_card_margin_start)

    /**
     * paddingul din stanga al listei, calculat astfel incat CARDUL din mijloc (nu celula) sa aiba
     * centrul exact in centrul ecranului. Vezi comentariul lung din DanTvFragment.onViewCreated().
     */
    fun listStartPaddingPx(context: Context): Int {
        val cellWidth = cellWidthPx(context)
        val cardWidth = cardWidthPx(context)
        if (cellWidth <= 0 || cardWidth <= 0) return 0
        val screenWidth = context.resources.displayMetrics.widthPixels
        if (DanTouchGrid.isGrid(context)) return DanTouchGrid.listStartPaddingPx(context)
        var visibleCards = screenWidth / cellWidth
        if (visibleCards % 2 == 0) visibleCards -= 1
        if (visibleCards < 1) return 0
        val middleIndex = (visibleCards - 1) / 2
        return (screenWidth / 2 - cardWidth / 2 - cardOffsetXPx(context) - middleIndex * cellWidth)
                .coerceAtLeast(0)
    }

    /** marginea STANGA a selectiei primului card (rama de focus incepe cu paddingul celulei) */
    fun firstCardSelectionLeftPx(context: Context) = listStartPaddingPx(context) +
            context.resources.getDimensionPixelSize(R.dimen.dan_history_card_padding_start)

    /**
     * Dan (2026-09-20): coltul stanga-sus al IMAGINII primului card (nu al selectiei). Fereastra
     * PIP se aliniaza dupa el, ca imaginea ei sa cada exact peste imaginea cardului.
     */
    fun firstCardImageLeftPx(context: Context) = listStartPaddingPx(context) + cardOffsetXPx(context)

    fun cardImageTopPx(context: Context) = selectionTopPx(context) +
            context.resources.getDimensionPixelSize(R.dimen.dan_history_card_margin_top)

    /** marginea de SUS a selectiei cardurilor (masurat pe TV: 200 + 16 = 216px) */
    fun selectionTopPx(context: Context) =
            (if (DanTouchGrid.isGrid(context)) DanTouchGrid.gridTopPx(context) else context.resources.getDimensionPixelSize(R.dimen.dan_home_history_margin_top)) +
                    context.resources.getDimensionPixelSize(R.dimen.dan_history_card_padding_top)
}

/**
 * Dan (2026-09-20): cutia pe care trebuie s-o acopere fereastra PIP pe TV - latimea SELECTIEI
 * cardului (rama de focus, mai lata decat cardul) si inaltimea de la marginea de sus a selectiei
 * pana sub textul cardului. Fereastra isi pastreaza raportul video, deci se incadreaza in cutie.
 */
internal object HistoryCoverBox {
    fun widthPx(context: Context) =
            context.resources.getDimensionPixelSize(R.dimen.dan_history_focus_border_width)

    fun heightPx(context: Context): Int {
        val probe = LayoutInflater.from(context).inflate(R.layout.dan_card_history, null, false)
        probe.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val cellHeight = probe.measuredHeight
        val padTop = context.resources.getDimensionPixelSize(R.dimen.dan_history_card_padding_top)
        val padBottom = context.resources.getDimensionPixelSize(R.dimen.dan_history_card_padding_bottom)
        return (cellHeight - padTop - padBottom).coerceAtLeast(1)
    }
}

/**
 * Dan (2026-09-20): unde incepe TEXTUL butoanelor de jos (browse_list), in coordonate ecran -
 * acolo se aliniaza marginea de jos a ferestrei PIP cand focusul ajunge peste ea, pe Home si Plus.
 * Masurat pe TV: 943px (rand 695-1040, textul 943-992).
 */
internal object BrowseRowMetrics {
    fun titleTopPx(context: Context): Int {
        val res = context.resources
        val probe = LayoutInflater.from(context).inflate(R.layout.dan_card_browse, null, false)
        probe.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val cellHeight = probe.measuredHeight
        // pozitia textului in interiorul celulei: padding sus + margine + patratul iconitei + margine text
        val titleOffset = res.getDimensionPixelSize(R.dimen.dan_browse_card_padding_top) +
                res.getDimensionPixelSize(R.dimen.dan_browse_card_bg_margin_top) +
                res.getDimensionPixelSize(R.dimen.dan_browse_card_bg_size) +
                res.getDimensionPixelSize(R.dimen.dan_browse_title_margin_top)
        val rowBottom = res.displayMetrics.heightPixels -
                res.getDimensionPixelSize(R.dimen.dan_home_browse_margin_bottom)
        return (rowBottom - cellHeight + titleOffset).coerceAtLeast(1)
    }
}
