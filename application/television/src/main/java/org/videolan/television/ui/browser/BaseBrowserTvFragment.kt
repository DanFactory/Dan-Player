/*
 * ************************************************************************
 *  MediaBrowserTvFragment.kt
 * *************************************************************************
 *  Copyright © 2016-2019 VLC authors and VideoLAN
 *
 *  This program is free software; you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation; either version 2 of the License, or
 *  (at your option) any later version.
 *
 *  This program is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with this program; if not, write to the Free Software
 *  Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston MA 02110-1301, USA.
 *
 *  *************************************************************************
 */

package org.videolan.television.ui.browser

import android.annotation.TargetApi
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent.*
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.PopupMenu
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.fragment.app.Fragment
import androidx.leanback.app.BackgroundManager
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.medialibrary.media.MediaLibraryItem
import org.videolan.resources.util.HeadersIndex
import org.videolan.resources.util.findActivity
import org.videolan.television.R
import org.videolan.television.databinding.SongBrowserBinding
import org.videolan.television.ui.*
import org.videolan.tools.Settings
import org.videolan.tools.putSingle
import org.videolan.vlc.BuildConfig
import org.videolan.vlc.gui.view.EmptyLoadingState
import org.videolan.vlc.gui.view.RecyclerSectionItemGridDecoration
import org.videolan.vlc.interfaces.BrowserFragmentInterface
import org.videolan.vlc.interfaces.IEventsHandler
import org.videolan.vlc.util.RefreshModel
import org.videolan.vlc.util.getScreenWidth
import org.videolan.vlc.viewmodels.SortableModel
import org.videolan.vlc.viewmodels.browser.TYPE_FILE
import org.videolan.vlc.viewmodels.browser.TYPE_NETWORK
import org.videolan.vlc.viewmodels.tv.TvBrowserModel

private const val TAG = "MediaBrowserTvFragment"

@TargetApi(Build.VERSION_CODES.JELLY_BEAN_MR1)
abstract class BaseBrowserTvFragment<T> : Fragment(), BrowserFragmentInterface, IEventsHandler<T>,
        PopupMenu.OnMenuItemClickListener, MediaHeaderAdapter.OnHeaderSelected,
        VerticalGridActivity.OnKeyPressedListener {

    abstract fun getTitle(): String
    abstract fun getCategory(): Long
    abstract fun getColumnNumber(): Int
    abstract fun provideAdapter(eventsHandler: IEventsHandler<T>, itemSize: Int): TvItemAdapter
    abstract fun getDisplayPrefId(): String

    private var recyclerSectionItemGridDecoration: RecyclerSectionItemGridDecoration? = null
    lateinit var binding: SongBrowserBinding
    lateinit var viewModel: TvBrowserModel<T>
    private var spacing: Int = 0
    abstract var adapter: TvItemAdapter
    lateinit var headerAdapter: MediaHeaderAdapter
    private lateinit var gridLayoutManager: LinearLayoutManager
    private var currentArt: String? = null
    private lateinit var backgroundManager: BackgroundManager
    internal lateinit var animationDelegate: MediaBrowserAnimatorDelegate
    private var setFocus = true
    private var inGrid = true
    protected var restarted = false
        private set
    private var previouslySelectedItem:Int = 0

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        binding = SongBrowserBinding.inflate(inflater, container, false)
        binding.emptyLoading.state = EmptyLoadingState.NONE
        return binding.root
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        backgroundManager = BackgroundManager.getInstance(requireActivity())
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        // Dan (2026-11-26): PIP ridicat cat focusul e pe rotita (doar file manager) - vezi danPipLiftFocusListener
        if (this is FileBrowserTvFragment) view.viewTreeObserver.addOnGlobalFocusChangeListener(danPipLiftFocusListener)
        // Dan (2026-11-27): HDR psihovizual - fundalul file manager-ului inchis cu 30% cat e HDR (instant).
        // Prima stare "fara HDR" nu atinge nimic (fundalul ramane exact cum era).
        if (this is FileBrowserTvFragment) {
            var danHdrSeen = false
            org.videolan.vlc.util.DanHdrUi.dark.observe(viewLifecycleOwner) { dark ->
                if (dark || danHdrSeen) org.videolan.television.ui.danReapplyBackground(requireContext(), backgroundManager)
                if (dark) danHdrSeen = true
            }
        }

        //overscan
        val hp = TvUtil.getOverscanHorizontal(requireContext())
        val vp = TvUtil.getOverscanVertical(requireContext())
        binding.headerList.setPadding(binding.list.paddingLeft + hp, binding.list.paddingTop + vp, binding.list.paddingRight + hp, binding.list.paddingBottom + vp)

        val lp = (binding.imageButtonSettings.layoutParams as ConstraintLayout.LayoutParams)
        lp.leftMargin += hp
        lp.rightMargin += hp
        lp.topMargin += vp
        lp.bottomMargin += vp

        calculateNbColumns()

        binding.title.text = viewModel.currentItem?.let {
            when (it) {
                is MediaLibraryItem -> if (getCategory() == TYPE_NETWORK || getCategory() == TYPE_FILE) {
                    ""
                } else it.title
                else -> ""
            }

        } ?: getTitle()

        val searchHeaderClick: (View) -> Unit = { animationDelegate.hideFAB() }
        val displayClick: (View) -> Unit = {
            changeDisplayMode()
        }

        val sortClick: (View) -> Unit = { v ->
            sort(v)
        }

        binding.headerButton.setOnClickListener(searchHeaderClick)
        binding.imageButtonHeader.setOnClickListener(searchHeaderClick)

        binding.sortButton.setOnClickListener(sortClick)
        binding.imageButtonSort.setOnClickListener(sortClick)

        binding.displayButton.setOnClickListener(displayClick)
        binding.imageButtonDisplay.setOnClickListener(displayClick)

        spacing = resources.getDimensionPixelSize(R.dimen.kl_small)
        recyclerSectionItemGridDecoration = RecyclerSectionItemGridDecoration(resources.getDimensionPixelSize(R.dimen.recycler_section_header_tv_height), spacing, spacing, true, viewModel.nbColumns, viewModel.provider)
        // Dan (2026-11-27): "Ascunde literele" - doar file manager
        danHideLetters = this is FileBrowserTvFragment && Settings.getInstance(requireContext()).getBoolean(DAN_KEY_FM_HIDE_LETTERS, true)   // implicit: literele ascunse
        recyclerSectionItemGridDecoration?.danHideHeaders = { danHideLetters }
        // Dan (2026-11-27): file manager implicit LISTA la prima instalare; celelalte ecrane raman implicit grila
        inGrid = Settings.getInstance(requireActivity()).getBoolean(getDisplayPrefId(), this !is FileBrowserTvFragment)
        setupDisplayIcon()
        setupLayoutManager()


        //size of an item
        val itemSize = RecyclerSectionItemGridDecoration.getItemSize(requireActivity().getScreenWidth() - binding.list.paddingLeft - binding.list.paddingRight, viewModel.nbColumns, spacing, spacing)

        adapter = provideAdapter(this, itemSize)
        adapter.displaySwitch(inGrid)

        recyclerSectionItemGridDecoration?.let { binding.list.addItemDecoration(it)}

        //header list
        binding.headerListContainer.visibility = View.GONE
        headerAdapter = MediaHeaderAdapter(this)
        binding.headerList.adapter = headerAdapter
        binding.headerList.itemAnimator = null
        binding.headerList.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
                super.getItemOffsets(outRect, view, parent, state)
                outRect.bottom = 2
                outRect.top = 2
                outRect.left = 2
                outRect.right = 2
            }
        })
        setAnimator(view as ConstraintLayout)
        binding.list.adapter = adapter as RecyclerView.Adapter<*>
        // Dan (2026-11-26): rezerva de carduri construita DINAINTE, din timpul incarcarii folderului
        danPrebuildCards(waitWithText = true)
        // Dan (2026-11-25): file manager, carduri mari - centrarea dupa focus rapida (DAN_FM_CENTER_MS).
        (binding.list as? org.videolan.television.ui.FocusableRecyclerView)?.danCenterScrollMs =
                { if (adapter is org.videolan.television.ui.FileTvItemAdapter) 0 else -1 }  // Dan (2026-11-27): 0 = fara centrare, lista curge (danGlideStep) - grila SI lista
        // Dan (2026-11-25): derulat departe de lotul preincarcat -> se reia preincarcarea de la noua pozitie
        binding.list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (danPreloadCenter != Int.MIN_VALUE && kotlin.math.abs(danCurrentPos() - danPreloadCenter) > DAN_PRELOAD_RESTART)
                    danStartPreload()
            }
        })
        binding.list.itemAnimator = null
        if (!backgroundManager.isAttached) {
            backgroundManager.attachToView(view)
        }
        // Dan (2026-11-27): HDR psihovizual - fundalul inchis si DUPA atasare (folder nou = ecran nou; culoarea
        // pusa inainte de atasare se pierdea - "a doua adancime nu mai e inchisa")
        if (this is FileBrowserTvFragment && org.videolan.vlc.util.DanHdrUi.isDark())
            view.post { if (isAdded) org.videolan.television.ui.danReapplyBackground(requireContext(), backgroundManager) }
        super.onViewCreated(view, savedInstanceState)
    }

    private fun setupLayoutManager() {
        // Dan (2026-11-26): file manager - rezerva de carduri GATA CONSTRUITE, refolosite la derulare (implicit
        // Android: 5). Profilare .253: 315 carduri construite de la zero la 656 afisari, >11 s pe firul principal -
        // la fiecare saritura de cateva randuri ieseau 14-21 de carduri, se pastrau 5, restul se reconstruiau.
        // 60 = ~8 randuri de carduri mari (tipul 0) / 60 de randuri la lista (tipul 1).
        if (this is FileBrowserTvFragment) {
            // Dan (2026-12-01): rezerva e COMUNA pentru tot file managerul (toate folderele din acest ecran), nu a
            // fiecarui folder - ramele se construiesc o singura data, nu la fiecare folder (Nokia: ~50 ms / rama).
            if (binding.list.recycledViewPool !== danSharedPool()) binding.list.setRecycledViewPool(danSharedPool())
            binding.list.recycledViewPool.setMaxRecycledViews(0, 60)
            binding.list.recycledViewPool.setMaxRecycledViews(1, 60)
        }
        if (inGrid) {
            gridLayoutManager = object : GridLayoutManager(requireActivity(), viewModel.nbColumns) {
                override fun requestChildRectangleOnScreen(parent: RecyclerView, child: View, rect: Rect, immediate: Boolean) = false

                override fun requestChildRectangleOnScreen(parent: RecyclerView, child: View, rect: Rect, immediate: Boolean, focusedChildVisible: Boolean) = false
                override fun onLayoutChildren(recycler: RecyclerView.Recycler?, state: RecyclerView.State?) {
                    super.onLayoutChildren(recycler, state)
                    danRestoreSelection { scrollToPosition(it) }
                }
            }
            (gridLayoutManager as? GridLayoutManager)?.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int {

                    if (position == (adapter as RecyclerView.Adapter<*>).itemCount - 1) {
                        return 1
                    }
                    if (viewModel.provider.isFirstInSection(position + 1) && Settings.showHeaders && !danHideLetters) {

                        //calculate how many cell it must take
                        val firstSection = viewModel.provider.getPositionForSection(position)
                        val nbItems = position - firstSection
                        // Dan (2026-11-25): log VLC de depanare, de zeci de ori pe pas la derulare -> sub DanDiag
                        if (BuildConfig.DEBUG && org.videolan.tools.DanDiag.ENABLED)
                            Log.d("SongsBrowserFragment", "Position: " + position + " nb items: " + nbItems + " span: " + (viewModel.nbColumns - nbItems % viewModel.nbColumns))

                        return viewModel.nbColumns - nbItems % viewModel.nbColumns
                    }
                    return 1
                }
            }
        } else {
            gridLayoutManager = object : LinearLayoutManager(requireActivity()) {
                // Dan (2026-11-27): lista file manager-ului curge ca grila (danGlideStep) - focusul nu mai trage lista
                override fun requestChildRectangleOnScreen(parent: RecyclerView, child: View, rect: Rect, immediate: Boolean) =
                        if (adapter is org.videolan.television.ui.FileTvItemAdapter) false else super.requestChildRectangleOnScreen(parent, child, rect, immediate)
                override fun requestChildRectangleOnScreen(parent: RecyclerView, child: View, rect: Rect, immediate: Boolean, focusedChildVisible: Boolean) =
                        if (adapter is org.videolan.television.ui.FileTvItemAdapter) false else super.requestChildRectangleOnScreen(parent, child, rect, immediate, focusedChildVisible)
                override fun onLayoutChildren(recycler: RecyclerView.Recycler?, state: RecyclerView.State?) {
                    super.onLayoutChildren(recycler, state)
                    danRestoreSelection { scrollToPosition(it) }
                }
            }
        }
        recyclerSectionItemGridDecoration?.isList = !inGrid
        binding.list.layoutManager = gridLayoutManager
    }

    override fun onPause() {
        val lm = binding.list.layoutManager as LinearLayoutManager
        previouslySelectedItem = lm.focusedChild?.let { lm.getPosition(it) } ?: 0
        super.onPause()
    }


    fun updateHeaders(it: HeadersIndex) {
        val headerItems = ArrayList<String>()
        it.run {
            for (i in 0 until size()) {
                headerItems.add(valueAt(i))
            }
        }
        headerAdapter.items = headerItems
        headerAdapter.notifyDataSetChanged()
    }

    private fun changeDisplayMode() {
        inGrid = !inGrid
        Settings.getInstance(requireActivity()).putSingle(getDisplayPrefId(), inGrid)
        adapter.displaySwitch(inGrid)
        setupDisplayIcon()
        setupLayoutManager()
        // Dan (2026-11-25): preincarcarea doar la carduri mari - la lista se scoate, la carduri porneste
        binding.list.post { danStartPreload() }
        // Dan (2026-11-26): modul nou (carduri/lista) are alt tip de card - rezerva lui se construieste acum
        danPrebuildCards()
    }

    /*
     * Dan (2026-11-26): REZERVA DE CARDURI CONSTRUITA DINAINTE (file manager, carduri mari SI lista).
     * La deschiderea folderului, in timpul incarcarii, se construiesc DAN_PREBUILD_CARDS carduri goale de tipul
     * modului curent si se pun in rezerva listei - la derulare vin gata construite, primesc doar textul si poza.
     * Profilare .253: construirea unui card (inflate) = cel mai mare cost pe firul principal la prima derulare.
     * Cate DAN_PREBUILD_PER_FRAME pe cadru, ca ecranul sa nu se blocheze; se opreste la iesirea din folder.
     */
    private val DAN_PREBUILD_CARDS = 60
    private val DAN_PREBUILD_PER_FRAME = 4
    // Dan (2026-12-01): la prima umplere, cu lista ascunsa sub textul de incarcare - cat mai repede
    private val DAN_PREBUILD_PER_FRAME_WAIT = 8
    private var danPrebuildToken = 0

    /** Dan (2026-12-01): rezerva comuna a ecranului (activitatii) - aceeasi pentru toate folderele. */
    private fun danSharedPool(): RecyclerView.RecycledViewPool =
            danPools.getOrPut(requireActivity()) { RecyclerView.RecycledViewPool() }

    /**
     * Dan (2026-12-01): ramele se construiesc O SINGURA DATA pe ecran si tip (carduri / lista), in rezerva comuna.
     * waitWithText = intrarea in folder: lista sta ascunsa sub textul de incarcare existent pana se termina (o singura
     * data - pe Nokia ~3 s), ca sa nu concureze cu derularea. Schimbarea carduri/lista: ritmul de dinainte, fara asteptare.
     */
    private fun danPrebuildCards(waitWithText: Boolean = false) {
        if (this !is FileBrowserTvFragment) return
        val rv = binding.list
        val type = if (inGrid) 0 else 1
        val filled = danPoolsFilled.getOrPut(requireActivity()) { HashSet() }
        if (type in filled) return
        val token = ++danPrebuildToken
        val t0 = android.os.SystemClock.uptimeMillis()
        var built = 0
        val wait = waitWithText && rv.recycledViewPool.getRecycledViewCount(type) < DAN_PREBUILD_CARDS
        if (wait) {
            rv.alpha = 0f
            binding.emptyLoading.state = EmptyLoadingState.LOADING
        }
        val step = object : Runnable {
            override fun run() {
                if (token != danPrebuildToken || view == null || rv.adapter == null) { if (view != null) rv.alpha = 1f; return }
                val pool = rv.recycledViewPool
                if (wait && binding.emptyLoading.state != EmptyLoadingState.LOADING) binding.emptyLoading.state = EmptyLoadingState.LOADING
                var n = 0
                val perFrame = if (wait) DAN_PREBUILD_PER_FRAME_WAIT else DAN_PREBUILD_PER_FRAME
                while (n < perFrame && pool.getRecycledViewCount(type) < DAN_PREBUILD_CARDS) {
                    @Suppress("UNCHECKED_CAST")
                    val vh = (rv.adapter as RecyclerView.Adapter<RecyclerView.ViewHolder>).createViewHolder(rv, type)
                    pool.putRecycledView(vh)
                    n++; built++
                }
                if (pool.getRecycledViewCount(type) < DAN_PREBUILD_CARDS) { rv.postOnAnimation(this); return }
                filled.add(type)
                if (wait) {
                    rv.alpha = 1f
                    val loading = (viewModel.provider as? org.videolan.vlc.providers.BrowserProvider)?.loading?.value == true
                    binding.emptyLoading.state = when {
                        (rv.adapter?.itemCount ?: 0) > 0 -> EmptyLoadingState.NONE
                        loading -> EmptyLoadingState.LOADING
                        else -> EmptyLoadingState.EMPTY
                    }
                }
                if (org.videolan.tools.DanDiag.FM_THUMB) Log.i("DIAG_FMTHUMB",
                        "prebuild tip=$type construite=$built in ${android.os.SystemClock.uptimeMillis() - t0} ms asteptare=$wait")
            }
        }
        rv.postOnAnimation(step)
    }

    private fun setupDisplayIcon() {
        binding.imageButtonDisplay.setImageResource(if (inGrid) R.drawable.ic_fabtvmini_list else R.drawable.ic_fabtvmini_grid)
        binding.displayButton.setImageResource(if (inGrid) R.drawable.ic_tv_browser_list else R.drawable.ic_tv_browser_grid)
        binding.displayDescription.setText(if (inGrid) R.string.display_in_list else R.string.display_in_grid)
        binding.displayButton.contentDescription = getString(if (inGrid) R.string.display_in_list else R.string.display_in_grid)
        binding.imageButtonDisplay.contentDescription = getString(if (inGrid) R.string.display_in_list else R.string.display_in_grid)
    }

    override fun onStart() {
        clearBackground(requireContext(), backgroundManager)
        super.onStart()
        setFocus = true
    }

    override fun onStop() {
        super.onStop()
        restarted = true
    }

    private fun calculateNbColumns() {
        viewModel.nbColumns = getColumnNumber()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)

        calculateNbColumns()
        (gridLayoutManager as? GridLayoutManager)?.spanCount = viewModel.nbColumns
        if (BuildConfig.DEBUG) Log.d(TAG, "${viewModel.nbColumns}")
        binding.list.layoutManager = gridLayoutManager
    }

    override fun refresh() = (viewModel as RefreshModel).refresh()

    override fun onLongClick(v: View, position: Int, item: T): Boolean {
        // Dan (2026-12-19): in file manager apasarea lunga (meniul cu Redare / Adauga la playlist ...) doar pe ce se poate
        // deschide - video, audio, poze (aceeasi regula ca OK, TvUtil.danOpenable). Restul (.srt, .txt, .nfo ...) - nimic.
        if (item is MediaWrapper && !org.videolan.television.ui.TvUtil.danOpenable(item) &&
                !org.videolan.television.ui.TvUtil.danWallpaperOnly(item)) return true   // Dan (2026-12-20): .svg / .json au meniu
        if (item is MediaWrapper) {
            TvUtil.showMediaDetail(requireActivity(), item)
        }
        return true
    }

    override fun onCtxClick(v: View, position: Int, item: T) {}

    override fun onUpdateFinished(adapter: RecyclerView.Adapter<*>) {}

    override fun onImageClick(v: View, position: Int, item: T) {}

    override fun onItemFocused(v: View, item: T) {
        binding.list.findContainingItemView(v)?.let { danLastCardPos = binding.list.getChildAdapterPosition(it) }
        // Dan (2026-12-18): pe Android TV, in file manager fara fundal cu poza elementului selectat (in niciun folder, nici din
        // "Rasfoiti parintele"); tableta / telefonul raman ca inainte
        if (this is FileBrowserTvFragment && org.videolan.tools.Settings.device.isTv) return
        (item as? MediaLibraryItem)?.run {
            if (currentArt == artworkMrl) return@run
            currentArt = artworkMrl
            v.context.findActivity()?.let { lifecycleScope.updateBackground(it, backgroundManager, this) }
        }
    }

    override fun onMainActionClick(v: View, position: Int, item: T) {}

    private fun sort(v: View) {
        val menu = PopupMenu(v.context, v)
        menu.inflate(R.menu.sort_options)
        val canSortByFileNameName = (viewModel as SortableModel).canSortByFileNameName()
        menu.menu.findItem(R.id.ml_menu_sortby_filename).isVisible = canSortByFileNameName
        menu.menu.findItem(R.id.ml_menu_sortby_length).isVisible = (viewModel as SortableModel).canSortByDuration()
        menu.menu.findItem(R.id.ml_menu_sortby_insertion_date).isVisible = (viewModel as SortableModel).canSortByInsertionDate()
        menu.menu.findItem(R.id.ml_menu_sortby_date).isVisible = (viewModel as SortableModel).canSortByReleaseDate()
        menu.menu.findItem(R.id.ml_menu_sortby_last_modified).isVisible = (viewModel as SortableModel).canSortByLastModified()
        menu.menu.findItem(R.id.ml_menu_sortby_number).isVisible = false
        // Dan (2026-11-27): ultima optiune, doar file manager - literele din stanga ascunse, cardurile curg continuu
        if (this is FileBrowserTvFragment) menu.menu.add(0, DAN_MENU_HIDE_LETTERS, 1000, org.videolan.resources.R.string.dan_fm_hide_letters).apply {
            isCheckable = true
            isChecked = danHideLetters
        }
        menu.setOnMenuItemClickListener(this)
        menu.show()
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        if (animationDelegate.isFABExpanded()) animationDelegate.collapseExtendedFAB()
        if (item.itemId == DAN_MENU_HIDE_LETTERS) {
            danHideLetters = !danHideLetters
            Settings.getInstance(requireContext()).putSingle(DAN_KEY_FM_HIDE_LETTERS, danHideLetters)
            (binding.list.layoutManager as? GridLayoutManager)?.spanSizeLookup?.invalidateSpanIndexCache()
            binding.list.invalidateItemDecorations()
            binding.list.adapter?.let { it.notifyItemRangeChanged(0, it.itemCount) }
            return true
        }
        when (item.itemId) {
            R.id.ml_menu_sortby_name -> {
                sortBy(Medialibrary.SORT_ALPHA)
                return true
            }
            R.id.ml_menu_sortby_filename -> {
                sortBy(Medialibrary.SORT_FILENAME)
                return true
            }
            R.id.ml_menu_sortby_length -> {
                sortBy(Medialibrary.SORT_DURATION)
                return true
            }
            R.id.ml_menu_sortby_date -> {
                sortBy(Medialibrary.SORT_RELEASEDATE)
                return true
            }
            R.id.ml_menu_sortby_last_modified -> {
                sortBy(Medialibrary.SORT_LASTMODIFICATIONDATE)
                return true
            }
            R.id.ml_menu_sortby_artist_name -> {
                sortBy(Medialibrary.SORT_ARTIST)
                return true
            }
            R.id.ml_menu_sortby_album_name -> {
                sortBy(Medialibrary.SORT_ALBUM)
                return true
            }
            R.id.ml_menu_sortby_number -> {
                sortBy(Medialibrary.SORT_FILESIZE)
                return super.onOptionsItemSelected(item)
            }
            else -> return super.onOptionsItemSelected(item)
        }
    }

    private fun sortBy(sort: Int) = (viewModel as SortableModel).sort(sort)

    override fun onHeaderSelected(header: String) {
        hideHeaderSelectionScreen()

        val positionForSectionByName = viewModel.provider.getPositionForSectionByName(header)
        val linearLayoutManager: LinearLayoutManager = binding.list.layoutManager as LinearLayoutManager

        val view = linearLayoutManager.findViewByPosition(positionForSectionByName)

        if (view == null) {
            adapter.focusNext = positionForSectionByName
        } else {
            binding.list.getChildAt(positionForSectionByName).requestFocus()
        }
        binding.list.scrollToPosition(positionForSectionByName)
    }

    private fun hideHeaderSelectionScreen() {
        binding.headerListContainer.visibility = View.GONE
        binding.list.visibility = View.VISIBLE
        animationDelegate.showFAB()
    }

    private var lastDpadEventTime = 0L
    private var danLastGridStep = 0L
    // Dan (2026-11-25): pas carduri mari = marire 0,08 + 0,04 = 0,12 s (~7,5 pasi/s, cu 25% mai rar ca 0,09 s)
    private val DAN_FM_STEP_EXTRA_MS = 33L   // Dan (2026-11-27): pas 0,183 s (derulare cu 20% mai rapida decat 0,22 s)

    /**
     * Dan (2026-11-25): "rotita" (meniul de sus strans dupa derulare) - focusul ajunge pe ea usor si pare ca
     * e pe un card; primul BACK de pe ea (sau de pe butoanele ei desfacute) NU iese din folder, ci duce
     * focusul inapoi pe ultimul card (sau pe primul vizibil). Meniul intreg (lista sus) -> BACK ca inainte.
     */
    protected fun danBackFromGear(): Boolean {
        if (binding.list.hasFocus()) return false
        if (!animationDelegate.isScrolled() && !animationDelegate.isFABExpanded()) return false
        if (activity?.currentFocus == null) return false
        val lm = binding.list.layoutManager as? LinearLayoutManager ?: return false
        val first = lm.findFirstCompletelyVisibleItemPosition()
        val last = lm.findLastCompletelyVisibleItemPosition()
        // Dan (2026-11-27): carduri mari - BACK de pe rotita duce focusul pe cardul de DEASUPRA rotitei, pe RANDUL DIN
        // MIJLOCUL ecranului (cel mai din dreapta de pe el) - nu jos, sub PIP.
        val middle = if (inGrid && first >= 0) {
            val list = binding.list
            val center = (list.paddingTop + list.height - list.paddingBottom) / 2
            var best: View? = null
            var bestDist = Int.MAX_VALUE
            for (p in first..last) {
                val v = lm.findViewByPosition(p) ?: continue
                val dist = kotlin.math.abs((v.top + v.bottom) / 2 - center)
                if (dist < bestDist - 4 || (kotlin.math.abs(dist - bestDist) <= 4 && v.left > (best?.left ?: -1))) { bestDist = minOf(dist, bestDist); best = v }
            }
            best
        } else null
        val target = middle
                ?: (if (danLastCardPos in first..last) lm.findViewByPosition(danLastCardPos) else null)
                ?: (if (first >= 0) lm.findViewByPosition(first) else null) ?: return false
        if (animationDelegate.isFABExpanded()) animationDelegate.collapseExtendedFAB()
        return target.requestFocus()
    }
    private var danLastCardPos = -1
    private var danLastListStep = 0L

    /**
     * Dan (2026-11-25): file manager (carduri si lista) - JOS de pe ultimul rand nu mai iese din lista
     * (Android cauta atunci orice element focusabil de sub ea, in toata fereastra, si gasea un buton
     * ascuns al meniului -> focusul "disparea"). Focusul ramane pe loc. true = tasta consumata.
     */
    private fun danAtListBottom(): Boolean {
        if (adapter !is org.videolan.television.ui.FileTvItemAdapter) return false
        val list = binding.list
        if (!list.hasFocus() || list.canScrollVertically(1)) return false
        val focused = activity?.currentFocus ?: return false
        val next = danFindNext(list, focused, View.FOCUS_DOWN)
        return next == null || list.findContainingItemView(next) == null
    }

    /*
     * Dan (2026-11-25): preincarcarea pozelor cardurilor in RAM (file manager, carduri mari si lista).
     * Maxim DAN_PRELOAD_DOWN + DAN_PRELOAD_UP carduri in jurul pozitiei, doar poze deja facute (de pe disc),
     * in fundal (2 fire, prioritate mica). Derulat departe -> lotul vechi e scos si se reia de la noua
     * pozitie. La iesirea din folder playerul scoate din RAM tot ce a pus preincarcarea.
     */
    private val DAN_PRELOAD_DOWN = 100
    private val DAN_PRELOAD_UP = 50
    private val DAN_PRELOAD_RESTART = 40
    private var danPreloadJob: kotlinx.coroutines.Job? = null
    private val danPreloadedKeys = java.util.Collections.synchronizedSet(HashSet<String>())
    private var danPreloadCenter = Int.MIN_VALUE

    private fun danPreloadWidth(): Int = if (inGrid)
        resources.getDimensionPixelSize(org.videolan.resources.R.dimen.tv_grid_card_thumb_width)
    else (0 until binding.list.childCount).firstNotNullOfOrNull { i ->
        binding.list.getChildAt(i)?.findViewById<View>(org.videolan.vlc.R.id.media_cover)?.width?.takeIf { it > 0 }
    } ?: 0

    private fun danCurrentPos(): Int {
        val list = binding.list
        list.focusedChild?.let { c -> list.getChildAdapterPosition(c).takeIf { it >= 0 }?.let { return it } }
        return maxOf((list.layoutManager as? LinearLayoutManager)?.findFirstVisibleItemPosition() ?: 0, 0)
    }

    /** Dan (2026-11-26): lista noua sau schimbata -> preincarcare; aceeasi lista cu preincarcarea in curs -> nu se reia. */
    private var danPreloadListSize = -1
    private fun danStartPreloadIfNewList() {
        if (!isAdded || view == null) return
        val size = (adapter as? org.videolan.television.ui.FileTvItemAdapter)?.dataset?.size ?: return
        if (size == danPreloadListSize && danPreloadJob?.isActive == true) return
        danPreloadListSize = size
        danStartPreload()
    }

    private fun danStartPreload() {
        if (!isAdded || view == null) return
        // Dan (2026-12-06): bifa "Miniaturi dezactivate" (teste) - nicio preincarcare de miniaturi in file manager
        if (Settings.getInstance(requireContext()).getBoolean(org.videolan.tools.KEY_DAN_THUMBS_DISABLED, false)) return
        val fileAdapter = adapter as? org.videolan.television.ui.FileTvItemAdapter ?: return
        val items = fileAdapter.dataset.toList()
        danClearPreload()
        // Dan (2026-11-25): carduri si lista (lista readusa la cererea lui Dan, pentru analiza bug-ului 1)
        if (items.isEmpty()) return
        val center = danCurrentPos().coerceIn(0, items.size - 1)
        danPreloadCenter = center
        val order = ArrayList<MediaWrapper>(DAN_PRELOAD_DOWN + DAN_PRELOAD_UP)
        for (i in center until minOf(items.size, center + DAN_PRELOAD_DOWN)) order.add(items[i])
        for (i in center - 1 downTo maxOf(0, center - DAN_PRELOAD_UP)) order.add(items[i])
        val width = danPreloadWidth()
        if (org.videolan.tools.DanDiag.FM_THUMB) Log.i("DIAG_FMTHUMB", "preload start inGrid=$inGrid items=${items.size} center=$center count=${order.size} width=$width")
        val next = java.util.concurrent.atomic.AtomicInteger(0)
        danPreloadJob = lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            repeat(2) {
                launch {
                    val tid = android.os.Process.myTid()
                    val oldPriority = android.os.Process.getThreadPriority(tid)
                    try {
                        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                        while (isActive) {
                            val i = next.getAndIncrement()
                            if (i >= order.size) break
                            val added = try { org.videolan.vlc.util.ThumbnailsProvider.danPreloadCard(order[i], width) } catch (e: Exception) { emptyList() }
                            if (!isActive) { added.forEach { org.videolan.tools.BitmapCache.remove(it) }; break }
                            danPreloadedKeys.addAll(added)
                        }
                    } finally {
                        android.os.Process.setThreadPriority(oldPriority)
                    }
                }
            }
        }
    }

    private fun danClearPreload() {
        danPreloadJob?.cancel()
        danPreloadJob = null
        val keys = synchronized(danPreloadedKeys) { danPreloadedKeys.toList().also { danPreloadedKeys.clear() } }
        keys.forEach { org.videolan.tools.BitmapCache.remove(it) }
        danPreloadCenter = Int.MIN_VALUE
    }

    override fun onDestroyView() {
        danClearPreload()
        danPipLiftHandler.removeCallbacks(danPipLiftRunnable)
        view?.viewTreeObserver?.removeOnGlobalFocusChangeListener(danPipLiftFocusListener)
        super.onDestroyView()
    }

    /*
     * Dan (2026-11-26): file manager (Retea, Memorie interna, foldere, favorite - carduri si lista).
     * Cat timp focusul e pe rotita (derulat, jos-dreapta) sau pe butoanele ei desfacute, fereastra PIP
     * urca in dreapta: marginea ei de jos (banda de text inclusa) ajunge deasupra butonului de sus
     * "Afisare sub forma de grila" si a etichetei lui. Cand focusul pleaca, revine in colt.
     * Pozitia se calculeaza pe loc, din dimensiunile fixe ale meniului, de la marginea de jos a ecranului.
     */
    private val danPipLiftHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var danPipLifted = false

    private fun danPipColumnHasFocus(): Boolean {
        if (this !is FileBrowserTvFragment || !isResumed) return false
        if (!animationDelegate.isScrolled() && !animationDelegate.isFABExpanded()) return false
        return binding.imageButtonSettings.hasFocus() || binding.imageButtonDisplay.hasFocus() ||
                binding.imageButtonFavorite.hasFocus() || binding.imageButtonSort.hasFocus() ||
                binding.imageButtonHeader.hasFocus()
    }

    private val danPipLiftRunnable = Runnable {
        if (!danPipColumnHasFocus()) return@Runnable
        val service = org.videolan.vlc.PlaybackService.instance ?: return@Runnable
        if (!service.isPlayingPopup) return@Runnable
        // Marginea de sus a meniului DESFACUT, calculata din dimensiuni fixe, de la marginea de jos a
        // ecranului (containerul nu se misca): rotita (marginea ei de jos + inaltime), apoi in sus
        // Antet, Sortare, Favorite (daca exista), Afisare - fiecare inaltimea + marginea lui de jos.
        // Nu se citeste nicio pozitie de buton (care se misca in timpul desfacerii).
        val container = binding.imageButtonSettings.parent as? View ?: return@Runnable
        val containerBottom = IntArray(2).also { container.getLocationOnScreen(it) }[1] + container.height
        fun h(v: View) = if (v.height > 0) v.height else v.measuredHeight
        fun mb(v: View) = (v.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0
        val gear = binding.imageButtonSettings
        var y = containerBottom - mb(gear) - h(gear)
        for (b in listOf<View>(binding.imageButtonHeader, binding.imageButtonSort, binding.imageButtonFavorite, binding.imageButtonDisplay)) {
            if (b.visibility == View.GONE) continue
            y -= mb(b) + h(b)
        }
        // y = marginea de sus a butonului "Afisare"; eticheta lui e centrata pe buton - se ia cea mai inalta
        val label = binding.displayDescription
        val labelTop = y + (h(binding.imageButtonDisplay) - h(label)) / 2
        val top = minOf(y, labelTop)
        if (top <= 0) return@Runnable
        val gap = (8 * resources.displayMetrics.density).toInt()
        danPipLifted = true
        service.setPopupAnchor(org.videolan.vlc.gui.view.PopupLayout.ANCHOR_RIGHT_ABOVE_EDGE, 0, 0, top - gap)
    }

    private val danPipLiftFocusListener = android.view.ViewTreeObserver.OnGlobalFocusChangeListener { _, _ ->
        danPipLiftHandler.removeCallbacks(danPipLiftRunnable)
        if (danPipColumnHasFocus()) {
            danPipLiftRunnable.run()
        } else if (danPipLifted) {
            danPipLifted = false
            (activity as? org.videolan.vlc.gui.view.PopupAnchorProvider)?.applyPopupAnchor()
        }
    }

    /**
     * Dan (2026-11-26): vecinul de focus, FARA prabusire. FocusFinder cade (NullPointerException in
     * getEffectiveRoot) cand View-ul cu focus nu mai e in lista - card tocmai reciclat/detasat in timpul
     * derularii. Prabusirea inchidea aplicatia si sistemul redeschidea file managerul (log .253, 20:33:24).
     * Focus in afara listei -> null (tasta merge pe drumul normal Android).
     */
    private fun danFindNext(root: ViewGroup, focused: View, dir: Int): View? {
        if (!focused.isAttachedToWindow || (root as? RecyclerView)?.findContainingItemView(focused) == null) return null
        return try { android.view.FocusFinder.getInstance().findNextFocus(root, focused, dir) } catch (e: RuntimeException) { null }
    }

    /** Dan (2026-11-25): file manager, carduri mari, focus in grila -> navigarea tinand apasat e ritmata. */
    private fun danGridPaced() = inGrid && adapter is org.videolan.television.ui.FileTvItemAdapter && binding.list.hasFocus()

    /** Dan (2026-11-27): sus/jos cu alunecare (danGlideStep) - file manager, grila SI lista. */
    private fun danGlidePaced() = adapter is org.videolan.television.ui.FileTvItemAdapter && binding.list.hasFocus()

    /**
     * Dan (2026-11-25): carduri mari, sus/jos. Un pas abia dupa ce cardul curent s-a marit complet
     * (DAN_FM_ZOOM_MS), ca marirea sa se vada la fiecare pas tinand apasat. Daca randul tinta nu e complet
     * pe ecran si centrarea animata inca ruleaza, se asteapta s-o aduca - focusul nu mai iese de pe ecran.
     * false = mutarea o face Android (focus + centrare animata, ca inainte); true = tasta consumata.
     */
    /*
     * Dan (2026-11-27): carduri mari, SUS/JOS - LISTA CURGE LIN, FOCUSUL PE RANDUL CENTRAL.
     * Pana la randul din mijlocul ecranului se muta doar focusul (randul tinta e deja pe ecran). De acolo, la fiecare
     * pas lista aluneca exact un rand (inaltimea reala, cu antetele de litera incluse), cu viteza constanta, in
     * timpul pasului (DAN_FM_ZOOM_MS + DAN_FM_STEP_EXTRA_MS = 0,183 s), iar focusul trece pe cardul de sub/deasupra
     * care ajunge in acelasi loc - tinand apasat, alunecarile se leaga. La capetele folderului (lista nu mai
     * poate curge) se muta doar focusul. Fara centrare animata (danCenterScrollMs = 0), fara salturi instant.
     * Focusul ramane pe mijloc, deci la DREAPTA nu ajunge sub PIP (coltul dreapta-jos).
     * false = Android (margini: SUS din primul rand -> meniul de sus, ca inainte); true = tasta consumata.
     */
    /*
     * Dan (2026-11-27): revenirea la cardul selectat (dupa redare/pauza) - O SINGURA DATA. Codul VLC original o
     * relua la FIECARE reasezare a listei pana gasea cardul; daca nu-l gasea din prima, orice reasezare ulterioara
     * (ex. actualizarea descrierilor de folder) tragea lista inapoi la pozitia veche ("ecranul sare inapoi").
     * Acum: o derulare la el + o singura incercare de focus imediat dupa, apoi se renunta.
     */
    // Dan (2026-11-27): "Ascunde literele" (meniul Sortare, doar file manager), tinut minte
    private var danHideLetters = false
    private val DAN_KEY_FM_HIDE_LETTERS = "dan_fm_hide_letters"
    private val DAN_MENU_HIDE_LETTERS = 0x0DA0

    private fun danRestoreSelection(scrollTo: (Int) -> Unit) {
        val target = previouslySelectedItem
        if (target == -1 || (binding.list.adapter?.itemCount ?: 0) <= target) return
        previouslySelectedItem = -1
        scrollTo(target)
        val holder = binding.list.findViewHolderForLayoutPosition(target)
        if (holder != null) (holder as MediaTvItemAdapter.AbstractMediaItemViewHolder<*>).getView().requestFocus()
        else binding.list.post {
            (binding.list.findViewHolderForLayoutPosition(target) as? MediaTvItemAdapter.AbstractMediaItemViewHolder<*>)?.getView()?.requestFocus()
        }
    }

    // Dan (2026-11-27): coloana tinuta minte cat se apasa doar SUS/JOS (se reseteaza la STANGA/DREAPTA)
    private var danGlideCol = -1
    private var danGlideLastPos = -1

    private fun danGlideStep(down: Boolean, now: Long): Boolean {
        // Dan (2026-12-01): LISTA cu 25% mai rapida tinand apasat (0,146 s pe rand); grila ramane la 0,183 s
        val stepMs = if (binding.list.layoutManager is GridLayoutManager) DAN_FM_ZOOM_MS + DAN_FM_STEP_EXTRA_MS
                     else (DAN_FM_ZOOM_MS + DAN_FM_STEP_EXTRA_MS) * 4 / 5
        // Dan (2026-11-27): ritmul de 0,22 s DOAR la tasta tinuta apasata; o apasare noua muta mereu focusul
        if (danKeyRepeat > 0 && now - danLastGridStep < stepMs) return true
        val list = binding.list
        val focused = activity?.currentFocus ?: return false
        val item = list.findContainingItemView(focused) ?: return false
        val pos = list.getChildAdapterPosition(item)
        if (pos == RecyclerView.NO_POSITION) return false
        val count = list.adapter?.itemCount ?: 0
        // Dan (2026-11-27): LISTA - randul urmator/anterior, aceeasi alunecare ca la grila
        val glm = list.layoutManager as? GridLayoutManager
        if (glm == null) {
            val llm = list.layoutManager as? LinearLayoutManager ?: return false
            val t = if (down) pos + 1 else pos - 1
            if (t !in 0 until count) return !(!down && pos == 0)   // primul rand: SUS -> meniul de sus (Android)
            return danGlideTo(llm, item, t, down, now, stepMs)
        }
        val lm: GridLayoutManager = glm
        // Dan (2026-11-27): cardul tinta = RANDUL REAL urmator/anterior din grila, coloana cea mai apropiata.
        // NU pozitia +/- 7: fiecare sectiune de litera incepe pe rand nou (ultimul card al sectiunii ocupa restul
        // randului - spanSizeLookup), deci +7 nimerea alta coloana (salt dreapta/stanga) sau nimic (D, H, J).
        val sl = lm.spanSizeLookup
        val spans = lm.spanCount
        val row = sl.getSpanGroupIndex(pos, spans)
        // Coloana = unde SE VEDE cardul (unde incepe), nu mijlocul lui: ultimul card al unei sectiuni ocupa restul
        // randului, iar mijlocul lui cadea in centru -> focusul sarea in dreapta. Coloana tinuta minte la SUS/JOS.
        if (danGlideLastPos != pos) danGlideCol = -1
        val col = sl.getSpanIndex(pos, spans)   // Dan (2026-11-27): FARA memorie de coloana - ramane unde a ajuns (ex. mutat in stanga)
        // Regula Dan: exista card in aceeasi coloana pe randul tinta -> drept in jos/sus; altfel cel mai apropiat
        // din STANGA (ultimul de pe randul mai scurt).
        var targetPos = -1
        var bestStart = -1
        var p = if (down) pos + 1 else pos - 1
        while (p in 0 until count) {
            val r = sl.getSpanGroupIndex(p, spans)
            if (r == row) { p += if (down) 1 else -1; continue }
            if (r != row + (if (down) 1 else -1)) break
            val start = sl.getSpanIndex(p, spans)
            if (start == col) { targetPos = p; break }
            if (start < col && start > bestStart) { bestStart = start; targetPos = p }
            p += if (down) 1 else -1
        }
        if (targetPos >= 0) danGlideCol = col
        if (targetPos < 0) return !(!down && row == 0)     // primul rand: SUS -> meniul de sus (Android); altfel capat
        return danGlideTo(lm, item, targetPos, down, now, stepMs)
    }

    /** Dan (2026-11-27): alunecarea propriu-zisa spre [targetPos] - comuna grilei si listei. */
    private fun danGlideTo(lm: LinearLayoutManager, item: View, targetPos: Int, down: Boolean, now: Long, stepMs: Long): Boolean {
        val list = binding.list
        // Randul tinta inca neasezat (alunecare in curs) -> se ASTEAPTA, nu se da pasul lui Android (alegea alt card).
        // Lista oprita si randul tot lipsa -> aluneca un rand, pasul urmator il gaseste.
        var targetView = lm.findViewByPosition(targetPos)
        if (targetView == null && danKeyRepeat == 0) {
            // apasare noua: alunecarea in curs se opreste, randul tinta se aseaza pe loc (un rand), apoi focus pe el
            list.stopScroll()
            list.scrollBy(0, if (down) item.height else -item.height)
            targetView = lm.findViewByPosition(targetPos)
        }
        if (targetView == null) {
            if (list.scrollState == RecyclerView.SCROLL_STATE_IDLE) {
                danLastGridStep = now
                list.smoothScrollBy(0, if (down) item.height else -item.height, android.view.animation.LinearInterpolator(), stepMs.toInt())
            }
            return true
        }
        danLastGridStep = now
        // Dan (2026-11-27): in LISTA locul de odihna al focusului e cu un rand mai sus decat mijlocul
        val center = (list.paddingTop + list.height - list.paddingBottom) / 2 - (if (lm !is GridLayoutManager) item.height else 0)
        // Dan (2026-11-27): lista aduce cardul TINTA exact in mijloc, calculat din pozitia REALA de acum - o alunecare
        // inlocuita de pasul urmator (tinand apasat) nu mai lasa lista in urma focusului; diferenta se recupereaza.
        val targetCenter = (targetView.top + targetView.bottom) / 2
        val desired = targetCenter - center
        val dy = targetView.top - item.top
        val canFlow = list.canScrollVertically(if (down) 1 else -1)
        val pastMiddle = if (down) desired > 0 else desired < 0
        if (canFlow && pastMiddle) {
            list.smoothScrollBy(0, desired, android.view.animation.LinearInterpolator(), stepMs.toInt())
        }
        val ok = targetView.requestFocus()
        if (ok) danGlideLastPos = targetPos
        if (org.videolan.tools.DanDiag.FM_FOCUS) Log.i("DIAG_GLIDE", "pas down=$down tinta=$targetPos dy=$dy curge=${canFlow && pastMiddle} focusOk=$ok focusAcum=${activity?.currentFocus?.let { list.findContainingItemView(it)?.let { v -> list.getChildAdapterPosition(v) } }}")
        return true
    }

    private fun danGridStep(down: Boolean, now: Long): Boolean {
        if (now - danLastGridStep < DAN_FM_ZOOM_MS + DAN_FM_STEP_EXTRA_MS) return true
        val list = binding.list
        val focused = activity?.currentFocus ?: return false
        val next = danFindNext(list, focused, if (down) View.FOCUS_DOWN else View.FOCUS_UP)
        val nextItem = next?.let { list.findContainingItemView(it) }
        val lm = list.layoutManager
        if (nextItem != null && lm != null) {
            val fully = lm.getDecoratedTop(nextItem) >= list.paddingTop && lm.getDecoratedBottom(nextItem) <= list.height - list.paddingBottom
            if (!fully && list.scrollState != RecyclerView.SCROLL_STATE_IDLE) return true
        }
        danLastGridStep = now
        return false
    }

    override fun onKeyPressed(keyCode: Int) = when (keyCode) {
        KEYCODE_MENU -> {
            binding.imageButtonSettings.requestFocusFromTouch()
            animationDelegate.expandExtendedFAB()
            true
        }
        KEYCODE_BACK -> {
            if (binding.headerListContainer.visibility == View.VISIBLE) {
                hideHeaderSelectionScreen()
                true
            } else danBackFromGear()
        }
        /**
         * mitigate the perf issue when scrolling fast with d-pad
         */
        KEYCODE_DPAD_DOWN, KEYCODE_DPAD_UP -> {
            val now = System.currentTimeMillis()
            if (org.videolan.tools.DanDiag.FM_FOCUS) danLogFocus(keyCode, now - lastDpadEventTime > 200)
            // Dan (2026-11-25): carduri MICI - fiecare apasare (si cele repetate, tinand apasat) muta instant
            // un rand, FARA limita de 200 ms de mai jos, ca in managerul mic; lista curge continuu.
            // Carduri MARI - metoda VLC de dinainte (o apasare la 200 ms + centrare animata), cu
            // siguranta danFocusGuard: focusul ramas sub ecran e adus inapoi, nu se mai blocheaza.
            // Dan (2026-11-27): la carduri mari cu alunecare (danGlideStep) tinta e mereu pe ecran - fara saritura danFocusGuard
            // Dan (2026-11-27): lista file manager-ului = aceeasi alunecare ca grila (danGlideStep), fara animatie
            if (!danGlidePaced() && danFocusGuard()) true
            else if (keyCode == KEYCODE_DPAD_DOWN && danAtListBottom()) true
            else if (danGlidePaced()) danGlideStep(keyCode == KEYCODE_DPAD_DOWN, now)
            else if (!inGrid && danKeyMove(keyCode == KEYCODE_DPAD_DOWN)) { danLastListStep = now; true }
            else if (now - lastDpadEventTime > 200) {
                lastDpadEventTime = now
                if (BuildConfig.DEBUG) Log.d("keydown", "Keydown propagated")
                false
            } else true
        }
        KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_LEFT -> {
            if (!inGrid && binding.list.hasFocus() && animationDelegate.isScrolled()) {
                binding.imageButtonSettings.requestFocusFromTouch()
                true
            } else if (danGridPaced()) {
                // Dan (2026-11-25): carduri mari - stanga/dreapta nu ies niciodata din grila (la capatul
                // randului focusul ramane pe loc; in meniul de sus se ajunge doar cu SUS din primul rand)
                // si, tinut apasat, asteapta marirea cardului.
                val now = System.currentTimeMillis()
                val focused = activity?.currentFocus
                val next = focused?.let { danFindNext(binding.list, it,
                        if (keyCode == KEYCODE_DPAD_RIGHT) View.FOCUS_RIGHT else View.FOCUS_LEFT) }
                // Blocat doar cand meniul de sus e intreg (lista sus); cu meniul strans in rotita, stanga/dreapta
                // fac ce faceau inainte (asa se ajunge pe rotita).
                val menuFull = !animationDelegate.isScrolled() && !animationDelegate.isFABExpanded()
                if (menuFull && (next == null || binding.list.findContainingItemView(next) == null)) true
                else if (danKeyRepeat > 0 && now - danLastGridStep < DAN_FM_ZOOM_MS + DAN_FM_STEP_EXTRA_MS) true
                else { danLastGridStep = now; false }
            } else false
        }
        else -> false
    }

    /**
     * Dan (2026-11-25): file manager (carduri mari si mici) - focusul nu mai poate fugi de pe ecran.
     * Lista e derulata de centrarea animata dupa focus (FocusableRecyclerView); sub incarcare
     * (miniaturi + citirea subfolderelor) animatia ramanea in urma, focusul ajungea pe un card de sub
     * marginea ecranului si de acolo sus/jos nu mai gaseau vecini -> blocat (doar BACK mergea).
     * Siguranta: focusul e pe un card din afara ecranului -> tasta aduce intai cardul in centru
     * (fara animatie). true = tasta consumata aici. Focus in afara listei (butoane, antete) -> neatins.
     */
    private fun danFocusGuard(): Boolean {
        val list = binding.list
        if (!list.hasFocus()) return false
        val child = list.focusedChild ?: return false
        if (list.getChildAdapterPosition(child) == RecyclerView.NO_POSITION) return false
        if (child.bottom <= list.paddingTop || child.top >= list.height - list.paddingBottom) {
            list.stopScroll()
            list.scrollBy(0, child.top + child.height / 2 - list.height / 2)
            return true
        }
        return false
    }

    /**
     * Dan (2026-11-25): sus/jos ca in managerul mic (FilePickerActivity) - focusul nu iese niciodata de
     * pe ecran. Tinand apasat jos, focusul ramane pe ULTIMUL rand vizibil complet si lista curge pe sub
     * el; in sus, pe primul. Daca randul tinta nu e complet vizibil, lista se muta EXACT cat lipseste,
     * instant (scrollBy, fara animatie), apoi focusul trece pe el (aceeasi coloana - FocusFinder).
     * Centrarea animata (FocusableRecyclerView) pornita de schimbarea focusului e oprita imediat.
     * Marginile (sus din primul rand -> butoanele de sus, jos din ultimul) = comportamentul de dinainte.
     * Carduri mari (grila) si mici (lista). true = tasta consumata.
     */
    private fun danKeyMove(down: Boolean): Boolean {
        val list = binding.list
        if (!list.hasFocus()) return false
        val focused = activity?.currentFocus ?: return false
        if (list.findContainingItemView(focused) == null) return false
        val lm = list.layoutManager ?: return false
        val dir = if (down) View.FOCUS_DOWN else View.FOCUS_UP
        fun findNext(): View? = danFindNext(list, focused, dir)
                ?.takeIf { list.findContainingItemView(it) != null }
        var next = findNext()
        if (next == null) {
            // randul tinta nu e inca desenat (reciclat) - lista se muta instant cu un rand, ca sa apara
            val item = list.findContainingItemView(focused) ?: return false
            val before = list.computeVerticalScrollOffset()
            list.stopScroll()
            list.scrollBy(0, if (down) item.height else -item.height)
            if (list.computeVerticalScrollOffset() == before) return false   // margine: ca inainte
            next = findNext() ?: return false
        }
        val nextItem = list.findContainingItemView(next) ?: return false
        val top = list.paddingTop
        val bottom = list.height - list.paddingBottom
        val delta = if (down) lm.getDecoratedBottom(nextItem) - bottom else lm.getDecoratedTop(nextItem) - top
        list.stopScroll()
        if ((down && delta > 0) || (!down && delta < 0)) list.scrollBy(0, delta)
        next.requestFocus()
        list.stopScroll()
        return true
    }

    // Dan (2026-11-25): diagnostic TEMPORAR (DanDiag.FM_FOCUS) - unde e focusul inainte si dupa o tasta sus/jos.
    private fun danFocusDesc(): String {
        val list = binding.list
        val f = activity?.currentFocus
        val child = list.focusedChild
        val pos = if (child != null) list.getChildAdapterPosition(child) else -2
        val lm = list.layoutManager as? LinearLayoutManager
        return "pos=$pos inList=${list.hasFocus()} focus=${f?.javaClass?.simpleName}#${f?.id?.let { if (it > 0) try { resources.getResourceEntryName(it) } catch (e: Exception) { it.toString() } else "-" }} " +
                "vizibil=${lm?.findFirstVisibleItemPosition()}..${lm?.findLastVisibleItemPosition()} items=${list.adapter?.itemCount} layout=${list.isLayoutRequested} scroll=${list.scrollState}"
    }

    private fun danLogFocus(keyCode: Int, propagated: Boolean) {
        val key = if (keyCode == KEYCODE_DPAD_DOWN) "JOS" else "SUS"
        Log.i("DIAG_FMFOCUS", "$key ${if (propagated) "trimis" else "oprit(200ms)"} inainte: ${danFocusDesc()}")
        if (propagated) binding.list.postDelayed({ if (isAdded) Log.i("DIAG_FMFOCUS", "$key dupa 150ms: ${danFocusDesc()}") }, 150)
    }

    fun submitList(pagedList: Any) {
        if (org.videolan.tools.DanDiag.FM_FOCUS) Log.i("DIAG_FMFOCUS", "submitList (lista reincarcata) setFocus=$setFocus inainte: ${danFocusDesc()}")
        // Dan (2026-11-26): preincarcarea porneste cand lista e EFECTIV in adaptor (onUpdateFinished), nu la cerere -
        // la cerere adaptorul era inca gol (diferenta se calcula in fundal) si preincarcarea iesea fara sa faca nimic
        // la prima intrare in folder (log .253: "Big Stan" 22:20:01 fara preincarcare, pornita abia la 22:20:39).
        (adapter as? org.videolan.television.ui.FileTvItemAdapter)?.danOnUpdateFinished = { danStartPreloadIfNewList() }
        adapter.submitList(pagedList)
        if (setFocus) {
            setFocus = false
            lifecycleScope.launchWhenStarted {
                yield()
                // If there is a previous selection, no need to request focus on the list here
                // as it is requested for the specific item in the onLayoutChildren override above.
                // This stops a flicker when coming back from playback.
                if (previouslySelectedItem == -1) {
                    binding.list.requestFocus()
                }
            }
        }
        animationDelegate.setVisibility(binding.imageButtonHeader, if (viewModel.provider.headers.isEmpty) View.GONE else View.VISIBLE)
        animationDelegate.setVisibility(binding.headerButton, if (viewModel.provider.headers.isEmpty) View.GONE else View.VISIBLE)
        animationDelegate.setVisibility(binding.headerDescription, if (viewModel.provider.headers.isEmpty) View.GONE else View.VISIBLE)
    }

    companion object {
        // Dan (2026-12-01): rezerva comuna de rame a file managerului, pe ecran (activitate), si tipurile deja umplute
        private val danPools = java.util.WeakHashMap<android.app.Activity, RecyclerView.RecycledViewPool>()
        private val danPoolsFilled = java.util.WeakHashMap<android.app.Activity, HashSet<Int>>()
        /** Dan (2026-11-27): repeatCount al ultimei taste (VerticalGridActivity) - 0 = apasare noua, > 0 = tinuta */
        @JvmStatic var danKeyRepeat = 0
    }
}
