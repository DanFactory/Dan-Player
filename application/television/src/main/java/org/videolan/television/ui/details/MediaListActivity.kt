package org.videolan.television.ui.details

import android.content.Intent
import android.os.Bundle
import android.os.Parcelable
import android.support.v4.media.session.PlaybackStateCompat
import android.view.View
import androidx.core.content.ContextCompat
import androidx.databinding.DataBindingUtil
import androidx.leanback.app.BackgroundManager
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.videolan.medialibrary.EventTools
import org.videolan.medialibrary.Tools
import org.videolan.medialibrary.interfaces.media.Playlist
import org.videolan.medialibrary.media.MediaLibraryItem
import org.videolan.resources.ITEM
import org.videolan.resources.util.parcelable
import org.videolan.television.R
import org.videolan.television.databinding.ActivityMediaListTvBinding
import org.videolan.television.ui.TvUtil
import org.videolan.television.ui.browser.BaseTvActivity
import org.videolan.television.ui.dialogs.ConfirmationTvActivity
import org.videolan.television.ui.dialogs.ConfirmationTvActivity.Companion.CONFIRMATION_DIALOG_TEXT
import org.videolan.television.ui.dialogs.ConfirmationTvActivity.Companion.CONFIRMATION_DIALOG_TITLE
import org.videolan.television.ui.clearBackground
import org.videolan.television.ui.updateBackground
import org.videolan.television.ui.audioplayer.AudioPlayerActivity
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.gui.dialogs.SavePlaylistDialog
import org.videolan.vlc.gui.helpers.UiTools.addToPlaylist
import org.videolan.vlc.gui.helpers.UiTools.showPinIfNeeded
import org.videolan.vlc.gui.video.VideoPlayerActivity
import org.videolan.vlc.interfaces.ITVEventsHandler
import org.videolan.vlc.media.MediaUtils
import org.videolan.vlc.media.PlaylistManager
import org.videolan.vlc.viewmodels.mobile.PlaylistViewModel
import org.videolan.tools.KEY_VIDEO_APP_SWITCH
import android.view.ViewGroup
import org.videolan.tools.Settings

class MediaListActivity : BaseTvActivity(), ITVEventsHandler {

    override fun refresh() {}

    private lateinit var adapter: MediaListAdapter
    private var thumbRefreshScheduled = false

    private fun scheduleVisibleThumbRefresh() {
        if (thumbRefreshScheduled || !::adapter.isInitialized) return
        thumbRefreshScheduled = true
        binding.mediaList.postDelayed({
            thumbRefreshScheduled = false
            if (org.videolan.tools.DanDiag.PL_THUMB) android.util.Log.i("DIAG_PLROW", "REIMPROSPATARE toate randurile (poza gata)")
            // Dan (2026-11-27): TOT intervalul, nu doar randurile vizibile - randurile de langa ecran,
            // deja legate si tinute de RecyclerView in rezerva, reveneau pe ecran FARA relegare (cu
            // pictograma veche). Costul ramane acelasi: se relegheaza doar randurile atasate; restul
            // sunt doar marcate, se relegheaza cand apar.
            if (adapter.itemCount > 0) adapter.notifyItemRangeChanged(0, adapter.itemCount)
        }, 1000L)
    }
    internal lateinit var binding: ActivityMediaListTvBinding
    private lateinit var item: MediaLibraryItem
    private lateinit var backgroundManager: BackgroundManager
    private lateinit var viewModel: PlaylistViewModel
    private var lateSelectedItem: MediaLibraryItem? = null
    private var firstFocusDone = false
    private var danKeyMove = false

    // Dan (2026-12-01): piesa care se reda si cea dinainte (salvarea ei poate veni dupa trecerea la urmatoarea)
    private val danPlayingIds = mutableListOf<Long>()

    /** Dan (2026-12-01): reface DOAR randurile pieselor de mai sus, daca biblioteca are acum alt timp sau alta poza
     *  pentru ele (o citire de 1-2 piese, in loc de toata lista). */
    private suspend fun danRefreshPlayingRows() {
        if (!::adapter.isInitialized) return
        for (id in danPlayingIds.toList()) {
            val pos = adapter.getItemPosition(id)
            if (pos < 0) continue
            val old = adapter.getItem(pos)
            val fresh = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                org.videolan.medialibrary.interfaces.Medialibrary.getInstance().getMedia(id)
            } ?: continue
            if (fresh.length == old.length && fresh.artworkMrl == old.artworkMrl) continue
            val p = adapter.getItemPosition(id)   // lista se poate schimba intre timp
            if (p >= 0) adapter.danReplaceAt(p, fresh)
        }
    }

    /**
     * Dan (2026-11-24): sus/jos in lista, ca in managerul mic de fisiere (FilePickerActivity).
     * Tinand apasat jos, focusul ramane pe ULTIMUL rand vizibil complet pe ecran si lista curge pe
     * sub el; in sus, pe primul rand. Daca randul tinta nu e complet vizibil, lista se muta EXACT cat
     * lipseste, instant (scrollBy, fara animatie), apoi focusul trece pe el - pe acelasi buton al
     * randului (aceeasi coloana). Inainte, focusul trecea pe randul deja desenat in zona de jos si
     * lista il aducea cu derulare animata; tinut apasat, animatiile se intrerupeau si focusul fugea.
     * Marginile (sus de pe prima piesa, jos de pe ultima) raman comportamentul de dinainte.
     */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val code = event.keyCode
        if (event.action != android.view.KeyEvent.ACTION_DOWN
                || (code != android.view.KeyEvent.KEYCODE_DPAD_DOWN && code != android.view.KeyEvent.KEYCODE_DPAD_UP)
                || !::binding.isInitialized) return super.dispatchKeyEvent(event)
        val list = binding.mediaList
        val focused = currentFocus ?: return super.dispatchKeyEvent(event)
        val item = list.findContainingItemView(focused) ?: return super.dispatchKeyEvent(event)
        val count = list.adapter?.itemCount ?: 0
        val pos = list.getChildAdapterPosition(item)
        if (count == 0 || pos == RecyclerView.NO_POSITION) return super.dispatchKeyEvent(event)
        val down = code == android.view.KeyEvent.KEYCODE_DPAD_DOWN
        val target = if (down) pos + 1 else pos - 1
        if (target < 0 || target >= count) return super.dispatchKeyEvent(event)   // marginile: ca inainte
        list.stopScroll()
        val top = list.paddingTop
        val bottom = list.height   // ultimul rand vizibil complet pe ecran (si in zona de jos a listei)
        var next = list.findViewHolderForAdapterPosition(target)?.itemView
        val delta = when {
            next == null && down -> item.bottom + item.height - bottom
            next == null -> item.top - item.height - top
            next.bottom > bottom -> next.bottom - bottom
            next.top < top -> next.top - top
            else -> 0
        }
        if (delta != 0) list.scrollBy(0, delta)
        next = list.findViewHolderForAdapterPosition(target)?.itemView
        if (next != null) focusRow(next, focused)
        else {
            // rar: randul tot nu e pregatit - focusul ramane pe loc, se muta cand apare
            list.scrollToPosition(target)
            list.post { list.findViewHolderForAdapterPosition(target)?.itemView?.let { focusRow(it, focused) } }
        }
        return true
    }

    /** Focus pe acelasi buton (acelasi id) in randul nou, altfel pe selectorul randului. */
    private fun focusRow(row: View, focused: View) {
        val same = if (focused.id != View.NO_ID) row.findViewById<View>(focused.id) else null
        val dest = same?.takeIf { it.isFocusable && it.visibility == View.VISIBLE }
                ?: row.findViewById<View>(R.id.item_selector) ?: row
        danKeyMove = true
        try { dest.requestFocus() } finally { danKeyMove = false }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = DataBindingUtil.setContentView(this, R.layout.activity_media_list_tv)
        // Dan (2026-12-01): BACK lung din playlistul gol. Containerul butoanelor de sus (HorizontalScrollView) isi
        // porneste singur focusabilitatea DUPA layout (initScrollView) - focusable="false" din XML era anulat. Cand
        // butoanele incap (nu are ce derula), el CONSUMA orice tasta (si BACK) ca sa mute focusul pe primul buton
        // (shuffle) -> prima apasare lunga nu ajungea la ecran. Scos aici, dupa constructor; butoanele raman focusabile.
        binding.horizontalScrollView.isFocusable = false
        item = (savedInstanceState?.parcelable(ITEM) ?: intent.parcelable<Parcelable>(ITEM)) as MediaLibraryItem
        binding.item = item

        backgroundManager = BackgroundManager.getInstance(this)
        if (!backgroundManager.isAttached) {
            backgroundManager.attachToView(binding.root)
        }
        // Dan (2026-12-21): playlist (si lista "media") = fundalul din Home - culoarea Home + wallpaper-ul din Home
        danHomeBg = item.itemType == MediaLibraryItem.TYPE_PLAYLIST || item is org.videolan.television.ui.DanInternalMediaItem
        if (danHomeBg) {
            org.videolan.television.ui.danAttachHomeBackground(this, binding.root as android.view.ViewGroup)
            // Dan (2026-12-21): "ceata" de la "Adaugare server" - val negru ~58% (masurat pe captura: 245 -> 102) peste
            // fundal si wallpaper, sub tot restul ecranului
            (binding.root as androidx.constraintlayout.widget.ConstraintLayout).addView(android.view.View(this).apply {
                setBackgroundColor(android.graphics.Color.argb(148, 0, 0, 0))
                isFocusable = false
            }, 1, androidx.constraintlayout.widget.ConstraintLayout.LayoutParams(0, 0).apply {
                topToTop = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
                bottomToBottom = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
                startToStart = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
                endToEnd = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
            })
            // Dan (2026-12-21): textele si butoanele de sus - albe sau negre dupa fundalul din spatele lor (danDetectTextColors).
            // Culoarea se alege INAINTE de primul cadru desenat (mostra gata din Home); daca nu e gata, ele raman
            // nevazute pana la alegere - nu apar intai cu alta culoare.
            danTopViews().forEach { it.alpha = 0f }
            binding.root.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    binding.root.viewTreeObserver.removeOnPreDrawListener(this)
                    danDetectTextColors()
                    return true
                }
            })
        }
        // Dan (2026-11-27): HDR psihovizual - fundalul playlistului inchis cu 30% cat e HDR (instant).
        // Prima stare "fara HDR" nu atinge nimic.
        run {
            var danHdrSeen = false
            org.videolan.vlc.util.DanHdrUi.dark.observe(this) { dark ->
                if (dark || danHdrSeen) {
                    org.videolan.television.ui.danReapplyBackground(this, backgroundManager)
                    if (danHomeBg) org.videolan.television.ui.DanButtonTheme.applyScreenBackground(this, binding.root)
                    if (::adapter.isInitialized) adapter.notifyItemRangeChanged(0, adapter.itemCount)   // randurile pieselor
                }
                if (dark) danHdrSeen = true
            }
        }

        // Dan (2026-11-24): cat timp sus/jos muta focusul (dispatchKeyEvent), lista NU se mai
        // deruleaza singura dupa focus - pozitia o stabileste dispatchKeyEvent, exact.
        val linearLayoutManager = object : LinearLayoutManager(this) {
            override fun requestChildRectangleOnScreen(parent: RecyclerView, child: View, rect: android.graphics.Rect, immediate: Boolean, focusedChildVisible: Boolean): Boolean =
                    if (danKeyMove) false else super.requestChildRectangleOnScreen(parent, child, rect, immediate, focusedChildVisible)
        }
        adapter = MediaListAdapter(item.itemType, this)
        adapter.danLightBound = { danLightBound(it) }   // Dan (2026-12-08): randurile usoare isi aduc datele complete
        
        // Step 1: Set initial Now Playing state BEFORE any list update
        adapter.setNowPlayingId(PlaylistManager.currentPlayedMedia.value?.id ?: -1L)

        binding.mediaList.layoutManager = linearLayoutManager
        binding.mediaList.adapter = adapter
        binding.mediaList.itemAnimator = null
        // Dan (2026-09-24): lista se aliniaza pe orizontala cu randul de carduri din Home -
        // numerele incep exact sub cardul din stanga, iar in dreapta e simetric. Valoarea vine
        // din ACEEASI sursa ca Home (HistoryRowMetrics), ca sa coincida cu adevarat, nu dintr-o
        // cifra scrisa de mana care s-ar desincroniza. Pe TV zona numelui se lungeste vizibil.
        if (Settings.device.isTv) {
            val margin = org.videolan.television.ui.HistoryRowMetrics.firstCardSelectionLeftPx(this)
            if (margin > 0) (binding.mediaList.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
                it.marginStart = margin
                it.marginEnd = margin
                binding.mediaList.layoutParams = it
            }
        }
        danFixedRows()
        DanTouchPlaylist.setup(binding)   // telefon/tableta: margini si marimi; pe TV nu face nimic
        // Dan (2026-09-24): lista si randul de comenzi coboara DOAR cat timp ruleaza fereastra
        // PIP, ca sa-i faca loc sus-stanga; cand nu ruleaza, stau sus ca inainte. Coborarea e o
        // valoare FIXA din resurse, nu citita din pozitia ferestrei - ea se aseaza animat si ar
        // fi citita gresit la prima deschidere.
        applyPipRoom(PlaybackService.instance?.isPlayingPopup == true)
        PlaybackService.serviceFlow.onEach { service ->
            // Dan (2026-12-25): semnalul e comun cu PIP-ul de sistem - loc se face doar pentru fereastra proprie
            service?.isInPiPMode?.observe(this) { pipOpen -> applyPipRoom(pipOpen && service.isPlayingPopup) }
        }.launchIn(lifecycleScope)
        // Dan (2026-11-23): o poza tocmai facuta de biblioteca apare singura, fara iesire din ecran
        // sau derulare. Se redeseneaza DOAR randurile vizibile, cel mult o data pe secunda - lista
        // nu se reincarca (si la playlisturi de mii de piese costul e acelasi: ~10 randuri).
        EventTools.getInstance().thumbReady.observe(this) { scheduleVisibleThumbRefresh() }

        // Step 2: Handle list updates. Show existing tracks immediately to avoid "skeleton" lines.
        // Dan (fix delay, analiza): item.tracks e un query SQLite complet + materializare
        // JNI a intregului array, FARA cache - se apela de 2 ori (aici si la totalTime mai jos),
        // pe main thread, la fiecare deschidere de playlist. Ridicat o singura data, reutilizat.
        // Dan (2026-12-08): PLAYLIST - nicio citire pe firul interfetei. Pe alt fir: intai lista USOARA (id, titlu, durata,
        // tip - fara interogarile pe piesa; Nokia 778 piese: ~0,04 s fata de ~3 s) -> ecranul are lista COMPLETA, cu titluri si
        // durate reale, focus + centrare pe piesa care se reda din prima; apoi lista completa (pentru miniaturi / apasare),
        // care o inlocuieste pe loc (aceleasi piese, aceleasi pozitii). Randurile vazute isi aduc datele complete imediat
        // (danLightBound). Albume / alte liste: ca inainte. Motiv: ANR Nokia (citirea completa pe firul interfetei > 5 s).
        val danPl = item as? Playlist
        var initialTracks: List<org.videolan.medialibrary.interfaces.media.MediaWrapper> = emptyList()
        if (danPl == null) {
            initialTracks = item.tracks.toList()
            danFull = initialTracks
            onListUpdated(initialTracks)
            danRescanInternal()   // Dan (2026-12-13): "media" - scanare la fiecare intrare
        } else {
            danPartialList = true
        }
        if (item.itemType == MediaLibraryItem.TYPE_PLAYLIST) {
            viewModel = getViewModel(item)
            // Dan (2026-12-01): cat merge un film, biblioteca anunta "piesa modificata" la ~5 s (salvarea pozitiei) si
            // lista se recitea INTREAGA (sute de piese, pe firul interfetei) fara nimic nou pe ecran. Acum se reface doar
            // randul piesei care se reda (timp + card). Mutare/eliminare raman pe "playlist modificat" (neatins).
            viewModel.danMediaModifiedHook = { lifecycleScope.launch { danRefreshPlayingRows() } }
            viewModel.tracksProvider.pagedList.observe(this) { tracks ->
                // Dan (2026-09-27): lista paginata are enablePlaceholders=true (in providerul
                // COMUN, MedialibraryProvider.kt:77) - pozitiile inca neaduse din baza sunt NULL.
                // Masurat pe aparat: 768 de piese, 268 goluri.
                //
                // De la 763332810 (5 septembrie) lista sare la piesa care se reda ca sa o vezi
                // centrata; saltul obliga desenarea randurilor din jurul ei, iar daca acelea sunt
                // goluri, `item.id` din MediaListAdapter pica. Latent pana acum: musca doar cand
                // piesa curenta e dincolo de paginile aduse, adica pe playlisturi mari.
                //
                // Golurile se completeaza din lista INTREAGA citita deja mai sus (initialTracks),
                // pe aceeasi pozitie. Nimic nu se muta - apasarea pe un rand porneste tot piesa
                // aceea (onClickPlay indexeaza in item.tracks dupa pozitie). Desenarea randului
                // NU se atinge.
                if (danPartialList) return@observe   // Dan (2026-12-06): playlist - se asteapta lista intreaga (fundal)
                danFull = null   // Dan (2026-12-08): playlistul s-a schimbat (mutare / eliminare) - apasarea reciteste lista
                if (tracks != null) onListUpdated(
                        tracks.toList().mapIndexed { i, t -> t ?: initialTracks.getOrNull(i) }
                                .filterNotNull())
            }
        }
        if (danPl != null) lifecycleScope.launch {
            val light = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { danLightList(danPl) }
            if (!light.isNullOrEmpty()) {
                onListUpdated(light)
                binding.totalTime = Tools.millisToString(light.sumOf { it.length })
            }
            val full = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { item.tracks.toList() }
            initialTracks = full
            danFull = full
            danPartialList = false
            onListUpdated(full)
            binding.totalTime = Tools.millisToString(full.sumOf { it.length })
        }

        binding.title = item.title
        if (item.description?.isNotEmpty() == true) {

            binding.subtitle = item.description
        } else {
            binding.albumSubtitle.visibility = View.GONE
        }

        if (danPl == null) binding.totalTime = Tools.millisToString(initialTracks.sumOf { it.length })


        binding.play.setOnClickListener { danWithTracks { t -> danPlayFromButton(t.toMutableList()) } }
        binding.append.setOnClickListener { danWithTracks { t -> MediaUtils.appendMedia(this, t.toTypedArray()) } }
        binding.insertNext.setOnClickListener { danWithTracks { t -> MediaUtils.insertNext(this, t.toTypedArray()) } }
        binding.addPlaylist.setOnClickListener { danWithTracks { t -> addToPlaylist(t.toTypedArray(), SavePlaylistDialog.KEY_NEW_TRACKS) } }
        danOnCreateRest()
    }

    /** Dan (2026-12-08): butonul Play (lista citita pe alt fir - vezi danWithTracks). */
    private fun danPlayFromButton(tracks: MutableList<org.videolan.medialibrary.interfaces.media.MediaWrapper>) {
            if (isCurrentlyPlaying(tracks.getOrNull(0))) {
                openNowPlayingInterface()
                return
            }
            markAutoPiPPlaylistSession()
            // Dan: mod "izolat" Liste de redare - orice ramura care porneste playlist-ul (inclusiv
            // caile PIP/Auto prin MediaUtils.openList) armeaza contextul de izolare.
            (item as? Playlist)?.let { PlaylistManager.armPlaylistContext(it.id, it.title) }
            danArmInternalMedia()
            // PIP activ: trimite playlistul video prin acelasi flux ca Folder/History
            // (MediaUtils.openList, fara hop prin AudioPlayerActivity) ca sa nu se
            // strice fereastra PIP - vezi investigatia PIP-Playlist. Doar cand PIP e
            // activ si track-ul nu e audio; altfel comportamentul ramane neschimbat.
            // Dan (2026-09-27): fara excluderea de audio - vezi shouldAutoPiP().
            if (PlaybackService.instance?.isInPiPMode?.value == true) {
                MediaUtils.openList(this, tracks, 0)
            } else if (shouldAutoPiP(tracks.getOrNull(0))) {
                tracks.getOrNull(0)?.let { PlaylistManager.armAutoPiP(it.id) }
                MediaUtils.openList(this, tracks, 0)
            } else if (item is Playlist) TvUtil.playPlaylist(this, item as Playlist)
            else TvUtil.playMedia(this, tracks)
    }

    private fun danOnCreateRest() {
        // "Piesă atașată" (append) dezactivată din interfață (binding.append e visibility="gone" în layout) -
        // bug neconfirmat, raportat crash la video. Wiring-ul și MediaUtils.appendMedia() raman functionale
        // in cod pentru o eventuala reactivare ulterioara. NU reactiva fara aprobare explicita.
        // "Piesă inserată" (insertNext) dezactivată din interfață (binding.insertNext e visibility="gone" în layout),
        // la cererea utilizatorului, împreună cu "Piesă atașată". Wiring-ul și MediaUtils.insertNext() raman
        // functionale in cod pentru o eventuala reactivare ulterioara. NU reactiva fara aprobare explicita.
        binding.delete.setOnClickListener {
            if (!showPinIfNeeded()) {
                val intent = Intent(this, ConfirmationTvActivity::class.java)
                intent.putExtra(CONFIRMATION_DIALOG_TITLE, getString(R.string.validation_delete_playlist))
                intent.putExtra(CONFIRMATION_DIALOG_TEXT, getString(R.string.validation_delete_playlist_text))
                startActivityForResult(intent, REQUEST_DELETE_PLAYLIST)
            }
        }

        if (item.itemType != MediaLibraryItem.TYPE_PLAYLIST) {
            // Dan (2026-12-30): locul butonului ramane, altfel butoanele nu mai cad pe coloanele pieselor (albumele n-au coloana de stergere)
            binding.delete.visibility = if (item.itemType == MediaLibraryItem.TYPE_ALBUM) View.GONE else View.INVISIBLE
        }

        PlaylistManager.currentPlayedMedia.observe(this) { media ->
            if (media != null && media.id != danPlayingIds.lastOrNull()) {   // Dan (2026-12-01): piesa curenta + cea dinainte
                danPlayingIds.add(media.id)
                while (danPlayingIds.size > 2) danPlayingIds.removeAt(0)
            }
            adapter.setNowPlayingId(media?.id ?: -1L)
            // Dan (2026-09-25): la orice schimbare de piesa - next din fereastra PIP, din meniu,
            // sau trecerea automata la urmatoarea - lista sare pe piesa care se reda, DAR numai
            // daca nu e deja pe ecran. Daca e vizibila, nu se misca nimic, ca sa nu-ti fuga lista
            // de sub ochi. Focusul ramane unde e.
            // Cel mai vizibil la shuffle: acolo urmatoarea piesa e oriunde in lista si, fara asta,
            // nu mai stiai unde a sarit.
            scrollToNowPlayingIfOffScreen(media?.id ?: -1L)
        }

        // Dan (ANALIZA PLAYLIST, Pas 4, 2026-09-22): control de shuffle/repeat direct din ecranul
        // Playlist, independent de player - foloseste acelasi motor (PlaylistManager), la fel ca
        // butoanele din playerul audio TV. Colectarea live tine iconul corect chiar daca modul e
        // schimbat din alta parte (telecomanda, alt player) cat timp ecranul e deschis.
        binding.shuffle.setOnClickListener { PlaylistManager.setShuffle(!PlaylistManager.shuffling.value) }
        binding.repeat.setOnClickListener { switchRepeatMode() }
        binding.previousTrack.setOnClickListener { PlaybackService.instance?.previous(false) }
        binding.nextTrack.setOnClickListener { PlaybackService.instance?.next() }
        // Dan (2026-11-23): "du-ma la piesa care canta" - aceeasi asezare ca la intrarea in
        // playlist (onListUpdated): un rand deasupra centrului + focus pe ea. Fara piesa care
        // canta in aceasta lista -> nimic.
        // Dan (2026-12-10): lupa = cautarea existenta, DOAR in aceasta lista (SearchActivity cu lista)
        // Dan (2026-12-11): pe ORICE lista din acest ecran (si "media" / albume), nu doar pe playlisturi
        binding.danSearch.visibility = View.VISIBLE
        binding.danSearch.setOnClickListener {
            val i = android.content.Intent(this, org.videolan.television.ui.SearchActivity::class.java)
            val pl = item as? Playlist
            if (pl != null) i.putExtra(org.videolan.television.ui.SearchFragment.DAN_PLAYLIST_ID, pl.id)
            else i.putExtra(org.videolan.television.ui.SearchFragment.DAN_SCOPE_ITEM, item as Parcelable)
            // Dan (2026-12-24): lista izolabila (playlist / "media" pe TV) - rezultatul ales se reda IN lista, de la el
            // (ca Play pe randul lui: izolat, continua cu urmatoarele, cardul playlistului il tine minte)
            if (danIsolatedListId() > 0L) {
                i.putExtra(org.videolan.television.ui.SearchFragment.DAN_RETURN_PICK, true)
                startActivityForResult(i, DAN_REQUEST_SEARCH)
            } else startActivity(i)
        }
        binding.nowPlaying.setOnClickListener {
            val nowId = PlaylistManager.currentPlayedMedia.value?.id ?: -1L
            val idx = if (nowId != -1L) adapter.getItemPosition(nowId) else -1
            if (idx < 0) return@setOnClickListener
            adapter.focusItem(idx)
            binding.mediaList.post {
                val lm = binding.mediaList.layoutManager as? LinearLayoutManager ?: return@post
                lm.scrollToPositionWithOffset(idx, danCenterOffset())
            }
        }
        // eticheta "Redare" sub buton, doar cat are focusul
        binding.nowPlaying.setOnFocusChangeListener { v, hasFocus ->
            val label = binding.nowPlayingLabel
            if (!hasFocus) { label.visibility = View.INVISIBLE; return@setOnFocusChangeListener }
            label.post {
                val loc = IntArray(2); v.getLocationInWindow(loc)
                val rootLoc = IntArray(2); (label.parent as View).getLocationInWindow(rootLoc)
                label.x = (loc[0] - rootLoc[0] + v.width / 2 - label.width / 2).toFloat()
                label.visibility = View.VISIBLE
            }
        }
        lifecycleScope.launchWhenStarted {
            PlaylistManager.shuffling.collect { updateShuffleButton(it) }
        }
        lifecycleScope.launchWhenStarted {
            PlaylistManager.repeating.collect { updateRepeatButton(it) }
        }
    }

    // Dan (2026-12-21): pe fundalul din Home - butoanele de sus (lupa, amesteca, repeta, acum se reda, reda, anterior,
    // urmator, adauga, sterge) negre, nu albe - toate, si amesteca / repeta pornite (cerut de Dan).
    private var danHomeBg = false
    // Dan (2026-12-22): culoarea de pornire / de rezerva = ALB (era negru: daca detectia nu se putea face - ecran fara marime
    // stabilita - textele ramaneau negre si pe fundalul cu val). Negru doar cand detectia chiar gaseste fundal deschis.
    private var danTitleColor = android.graphics.Color.WHITE
    private var danTimeColor = android.graphics.Color.WHITE
    private var danButtonsColor = android.graphics.Color.WHITE

    private fun danApplyTopColors() {
        binding.albumTitle.setTextColor(danTitleColor)
        binding.albumSubtitle.setTextColor(danTitleColor)
        binding.albumTotalTime.setTextColor(danTimeColor)
        binding.nowPlayingLabel.setTextColor(danButtonsColor)
        danTintHeaderButtons()
    }

    /** Dan (2026-12-21): o singura data la deschidere - 50 de puncte din wallpaper (primul cadru la cele animate), pe 3 randuri:
     *  titlu (17), timp (16), butoane (17). Luminozitatea fiecarui rand (cu valul negru de ~58% peste) -> sub jumatate = alb,
     *  peste = negru. Pragul (jumatate, 128 din 255) e ales, nu masurat. Fara wallpaper -> culoarea fundalului Home. */
    private fun danTopViews() = listOf(binding.albumTitle, binding.albumSubtitle, binding.albumTotalTime, binding.horizontalScrollView)

    private fun danDetectTextColors() {
        if (!danHomeBg) return
        val ctx = applicationContext
        val ready = org.videolan.television.ui.danWallpaperSampleIfReady(ctx)
        val f = org.videolan.television.ui.DanWallpaper.file(ctx)
        if (ready != null || !f.exists()) { danComputeTextColors(ready); return }
        lifecycleScope.launch {
            val bmp: android.graphics.Bitmap? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { org.videolan.television.ui.danWallpaperSampleCached(ctx) }
            if (isFinishing || isDestroyed) return@launch
            danComputeTextColors(bmp)
        }
    }

    private fun danComputeTextColors(bmp: android.graphics.Bitmap?) {
        val root = binding.root
        run {
            val W = root.width.toFloat(); val H = root.height.toFloat()
            if (W <= 0f || H <= 0f) { danTopViews().forEach { it.alpha = 1f }; return }
            val veil = 1f - 148f / 255f
            val homeLuma = (root.background as? android.graphics.drawable.ColorDrawable)?.color?.let { lumaOf(it) } ?: 245.0
            fun rowLuma(v: android.view.View, points: Int): Double {
                val loc = IntArray(2); v.getLocationInWindow(loc)
                val rl = IntArray(2); root.getLocationInWindow(rl)
                val x0 = (loc[0] - rl[0]).toFloat(); val y = (loc[1] - rl[1]) + v.height / 2f
                val w = if (v === binding.horizontalScrollView) minOf(v.width.toFloat(), W - x0) else v.width.toFloat()
                var sum = 0.0
                for (i in 0 until points) {
                    val sx = x0 + w * (i + 0.5f) / points
                    sum += if (bmp == null) homeLuma else {
                        // wallpaper-ul e "centerCrop" pe tot ecranul -> punctul de pe ecran in mostra
                        val s = maxOf(W / bmp.width, H / bmp.height)
                        val dx = (W - bmp.width * s) / 2f; val dy = (H - bmp.height * s) / 2f
                        val px = ((sx - dx) / s).toInt().coerceIn(0, bmp.width - 1)
                        val py = ((y - dy) / s).toInt().coerceIn(0, bmp.height - 1)
                        lumaOf(bmp.getPixel(px, py))
                    }
                }
                return sum / points * veil
            }
            fun pick(l: Double) = if (l < 128.0) android.graphics.Color.WHITE else android.graphics.Color.BLACK
            danTitleColor = pick(rowLuma(binding.albumTitle, 17))
            danTimeColor = pick(rowLuma(binding.albumTotalTime, 16))
            danButtonsColor = pick(rowLuma(binding.horizontalScrollView, 17))
            danApplyTopColors()
            danTopViews().forEach { it.alpha = 1f }
        }
    }

    private fun lumaOf(c: Int): Double =
            0.299 * ((c shr 16) and 0xff) + 0.587 * ((c shr 8) and 0xff) + 0.114 * (c and 0xff)

    private fun danTintHeaderButtons() {
        if (!danHomeBg) return
        val black = android.content.res.ColorStateList.valueOf(danButtonsColor)
        val row = binding.horizontalScrollView.getChildAt(0) as? android.view.ViewGroup ?: return
        for (i in 0 until row.childCount) {
            val b = row.getChildAt(i) as? android.widget.ImageView ?: continue
            androidx.core.widget.ImageViewCompat.setImageTintList(b, black)
        }
        // Dan (2026-12-24): Shuffle / Repeat ACTIVE = culoarea fundalului pieselor din playlist, opaca, fara efectele
        // temei (recolorarea de mai sus, din 22.12, le stingea portocaliul de "activ").
        val active = android.content.res.ColorStateList.valueOf(
                org.videolan.television.ui.DanButtonTheme.rowBgColor(this) or 0xFF000000.toInt())
        if (PlaylistManager.shuffling.value)
            androidx.core.widget.ImageViewCompat.setImageTintList(binding.shuffle, active)
        if (PlaylistManager.repeating.value != PlaybackStateCompat.REPEAT_MODE_NONE)
            androidx.core.widget.ImageViewCompat.setImageTintList(binding.repeat, active)
    }

    private fun updateShuffleButton(shuffling: Boolean) {
        binding.shuffle.setImageResource(if (shuffling) R.drawable.ic_tv_list_shuffle_on else R.drawable.ic_tv_list_shuffle)
        binding.shuffle.contentDescription = getString(if (shuffling) org.videolan.vlc.R.string.shuffle_on else org.videolan.vlc.R.string.shuffle)
        danTintHeaderButtons()
    }

    private fun updateRepeatButton(repeatType: Int) {
        when (repeatType) {
            PlaybackStateCompat.REPEAT_MODE_ALL -> {
                binding.repeat.setImageResource(R.drawable.ic_tv_list_repeat_on)
                binding.repeat.contentDescription = getString(org.videolan.vlc.R.string.repeat_all)
            }
            PlaybackStateCompat.REPEAT_MODE_ONE -> {
                binding.repeat.setImageResource(R.drawable.ic_tv_list_repeat_one)
                binding.repeat.contentDescription = getString(org.videolan.vlc.R.string.repeat_single)
            }
            else -> {
                binding.repeat.setImageResource(R.drawable.ic_tv_list_repeat)
                binding.repeat.contentDescription = getString(org.videolan.vlc.R.string.repeat_none)
            }
        }
        danTintHeaderButtons()
    }

    private fun switchRepeatMode() {
        PlaylistManager.setRepeatType(when (PlaylistManager.repeating.value) {
            PlaybackStateCompat.REPEAT_MODE_NONE -> PlaybackStateCompat.REPEAT_MODE_ALL
            PlaybackStateCompat.REPEAT_MODE_ALL -> PlaybackStateCompat.REPEAT_MODE_ONE
            else -> PlaybackStateCompat.REPEAT_MODE_NONE
        })
    }

    // Dan (2026-12-06): playlist mare - prima bucata afisata, lista intreaga inca se citeste in fundal
    private var danPartialList = false

    /** Dan (2026-12-08): lista completa citita (pentru apasare / Play); null = de recitit (pe alt fir). */
    private var danFull: List<org.videolan.medialibrary.interfaces.media.MediaWrapper>? = null

    /** Dan (2026-12-08): apasarile folosesc lista deja citita, altfel o citesc PE ALT FIR (niciodata pe firul interfetei). */
    private fun danWithTracks(block: (List<org.videolan.medialibrary.interfaces.media.MediaWrapper>) -> Unit) {
        danFull?.let { block(it); return }
        lifecycleScope.launch {
            val t = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { item.tracks.toList() }
            block(t)
        }
    }

    /** Dan (2026-12-08): lista usoara -> randuri cu id / titlu / durata / tip reale (adresa "danlight://" = fara restul datelor). */
    private fun danLightList(pl: Playlist): List<org.videolan.medialibrary.interfaces.media.MediaWrapper>? {
        val r = try { pl.getTracksLight(true, false) } catch (e: Throwable) { null } ?: return null
        val ids = r.getOrNull(0) as? LongArray ?: return null
        val titles = r.getOrNull(1) as? Array<*> ?: return null
        val durations = r.getOrNull(2) as? LongArray ?: return null
        val types = r.getOrNull(3) as? IntArray ?: return null
        if (titles.size != ids.size || durations.size != ids.size || types.size != ids.size) return null
        return ids.indices.map { i ->
            val t = titles[i] as? String ?: ""
            org.videolan.medialibrary.MLServiceLocator.getAbstractMediaWrapper(
                    ids[i], "danlight://${ids[i]}", 0L, 0f, durations[i], types[i], t, t, 0L, 0L, "", "", 0L, "", "",
                    0, 0, null, 0, 0, 0, 0, 0L, 0L, true, false, 0, true, 0L)
        }
    }

    /** Dan (2026-12-08): un rand usor a ajuns pe ecran - datele lui complete (miniatura etc.) se aduc imediat, pe alt fir. */
    private val danLightAsked = HashSet<Long>()
    private fun danLightBound(id: Long) {
        if (!danLightAsked.add(id)) return
        lifecycleScope.launch {
            val full = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                try { org.videolan.medialibrary.interfaces.Medialibrary.getInstance().getMedia(id) } catch (e: Exception) { null }
            } ?: return@launch
            danReplaceLightWhenIdle(id, full)
        }
    }

    /** Dan (2026-12-08): inlocuirea randului NICIODATA cat lista se aseaza / deruleaza (Android interzice -> crash Nokia
     *  22:47 / 22:51, "Cannot call this method while RecyclerView is computing a layout or scrolling"): dupa pasul curent
     *  al interfetei, iar daca lista e tot ocupata, inca o data. */
    private fun danReplaceLightWhenIdle(id: Long, full: org.videolan.medialibrary.interfaces.media.MediaWrapper, tries: Int = 0) {
        binding.mediaList.post {
            if (isFinishing || isDestroyed) return@post
            if (binding.mediaList.isComputingLayout && tries < 20) { danReplaceLightWhenIdle(id, full, tries + 1); return@post }
            val idx = adapter.dataset.indexOfFirst { it.id == id }
            if (idx >= 0 && adapter.dataset[idx].uri?.scheme == "danlight") adapter.danReplaceAt(idx, full)
        }
    }

    /** [partial] = doar prima bucata a unui playlist mare: daca piesa care se reda nu e in ea, centrarea pe ea se face
     *  la sosirea listei intregi (focus provizoriu pe prima piesa). */
    /* Dan (2026-12-13): "media" - la FIECARE intrare se scaneaza din nou folderele LOCALE ale bibliotecii (fara retea).
     * Biblioteca scana doar la pornirea aplicatiei, deci un fisier copiat cat aplicatia rula (ex. Download/Goldenboy 03.ogm)
     * nu aparea pana la repornire. Ce gaseste scanarea apare pe loc in lista (biblioteca anunta piesele noi). */
    private var danMediaCb: org.videolan.medialibrary.interfaces.Medialibrary.MediaCb? = null
    private var danReloadPending = false

    private fun danRescanInternal() {
        val media = item as? org.videolan.television.ui.DanInternalMediaItem ?: return
        val ml = org.videolan.medialibrary.interfaces.Medialibrary.getInstance()
        if (!ml.isStarted || danMediaCb != null) return
        val cb = object : org.videolan.medialibrary.interfaces.Medialibrary.MediaCb {
            override fun onMediaAdded() = danReloadInternal(media)
            override fun onMediaModified() {}
            override fun onMediaDeleted(id: LongArray?) = danReloadInternal(media)
            override fun onMediaConvertedToExternal(id: LongArray?) {}
        }
        danMediaCb = cb
        ml.addMediaCb(cb)
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            ml.foldersList?.filter { it.startsWith("file://") }?.forEach { ml.reload(it) }
        }
    }

    /** Chemat de biblioteca (firul ei): lista "media" recitita, cel mult o data pe secunda. */
    private fun danReloadInternal(media: org.videolan.television.ui.DanInternalMediaItem) {
        runOnUiThread {
            if (danReloadPending || isFinishing) return@runOnUiThread
            danReloadPending = true
            lifecycleScope.launch {
                kotlinx.coroutines.delay(1000)
                danReloadPending = false
                media.refresh()
                val t = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { media.tracks.toList() }
                danFull = t
                onListUpdated(t)
                binding.totalTime = Tools.millisToString(t.sumOf { it.length })
            }
        }
    }

    override fun onDestroy() {
        danMediaCb?.let { org.videolan.medialibrary.interfaces.Medialibrary.getInstance().removeMediaCb(it) }
        danMediaCb = null
        super.onDestroy()
    }

    private fun onListUpdated(list: List<org.videolan.medialibrary.interfaces.media.MediaWrapper>, partial: Boolean = false) {
        if (org.videolan.tools.DanDiag.PL_THUMB) android.util.Log.i("DIAG_PLROW", "LISTA actualizata: ${list.size} piese")
        if (list.isEmpty()) return
        // Dan (2026-12-08): focusul pe piesa care se reda se pune DUPA ce lista e pe ecran (adapter.update e asincron) -
        // exact ca butonul "du-ma la piesa care canta" (care merge: e apasat cand lista e deja afisata).
        adapter.danAfterUpdate = { danFirstFocus(partial) }
        adapter.update(list)
    }

    private var danProvisionalFocus = false

    private fun danFirstFocus(partial: Boolean) {
        val list = adapter.dataset
        if (!firstFocusDone) {
            // Dan: daca playlistul deschis contine piesa care se reda acum (marcata portocaliu),
            // deschidem lista centrata pe ea (+ focus pe ea) - eviti cautarea printre sute de piese.
            // Altfel, ca inainte: focus pe prima piesa.
            val nowId = PlaylistManager.currentPlayedMedia.value?.id ?: -1L
            val nowIdx = if (nowId != -1L) list.indexOfFirst { it.id == nowId } else -1
            firstFocusDone = !partial || nowIdx >= 0
            if (nowIdx < 0 && danProvisionalFocus) return   // focus provizoriu deja pe prima piesa (nu-l mai mutam)
            if (nowIdx >= 0) {
                adapter.focusItem(nowIdx)
                // Dan: cu un rand mai sus de centru (la cerere - lista cu numar par de piese
                // nu se poate centra exact pe randul portocaliu).
                // Dan (2026-12-08): pozitia se aplica ACUM, in acelasi pas cu lista (inainte de primul ei cadru) - cu
                // post{} se aplica DUPA primul cadru: lista aparea de sus si sarea un rand (inregistrare Nokia, cadrele 20-25).
                val lm = binding.mediaList.layoutManager as? LinearLayoutManager
                if (lm != null && binding.mediaList.height > 0)
                    lm.scrollToPositionWithOffset(nowIdx, danCenterOffset())
                else binding.mediaList.post {
                    (binding.mediaList.layoutManager as? LinearLayoutManager)
                            ?.scrollToPositionWithOffset(nowIdx, danCenterOffset())
                }
            } else {
                adapter.focusItem(0)
                danProvisionalFocus = true
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {

        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode == DAN_REQUEST_SEARCH && resultCode == RESULT_OK && data != null) {
            val pickId = data.getLongExtra(org.videolan.television.ui.SearchFragment.DAN_PICK_ID, 0L)
            val pickUri = data.getStringExtra(org.videolan.television.ui.SearchFragment.DAN_PICK_URI)
            danWithTracks { tracks ->
                val idx = tracks.indexOfFirst { (pickId > 0L && it.id == pickId) || (pickUri != null && it.uri?.toString() == pickUri) }
                if (idx >= 0) danPlayAt(tracks, idx)
            }
            return
        }
        if (requestCode == REQUEST_DELETE_PLAYLIST) {
            if (resultCode == ConfirmationTvActivity.ACTION_ID_POSITIVE) {
                if (!isRealPlaylist()) return
                (viewModel.playlist as Playlist).let { it.delete(); MediaUtils.danPlaylistDeleted(it.id) }
                finish()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Dan: la playlist, NU fundal dinamic din imaginile pieselor - ramane culoarea simpla de
        // fundal. Albumele raman neschimbate (fundal dinamic ca inainte).
        // Dan (2026-09-26): "media" e tot o lista de redare pentru utilizator, doar ca nu e una din
        // biblioteca - deci fundal curat, ca la listele reale. Fara asta cadea pe ramura a doua si
        // primea un fundal din artwork.
        if (item.itemType == MediaLibraryItem.TYPE_PLAYLIST || item is org.videolan.television.ui.DanInternalMediaItem)
            clearBackground(this, backgroundManager)
        else lifecycleScope.updateBackground(this, backgroundManager, item)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putParcelable(ITEM, item)
    }

    override fun onClickPlay(v: View, position: Int) = danWithTracks { tracks -> danPlayAt(tracks, position) }

    /** Dan (2026-12-11): "media" (memoria interna) izolat ca un playlist - DOAR pe TV / Android TV; pe
     *  telefon / tableta ramane ca inainte. Izolarea tot depinde de setare (oprita -> "media" normal). */
    /** Dan (2026-12-20): lista izolata a acestui ecran (playlist / "media" pe TV), altfel -1 - pentru apasarea lunga. */
    fun danIsolatedListId(): Long = when {
        !::item.isInitialized -> -1L
        item is Playlist -> (item as Playlist).id
        item is org.videolan.television.ui.DanInternalMediaItem && org.videolan.tools.Settings.device.isTv -> org.videolan.vlc.media.DanInternalMedia.ISOLATED_ID
        else -> -1L
    }

    private fun danArmInternalMedia() {
        if (item is org.videolan.television.ui.DanInternalMediaItem && org.videolan.tools.Settings.device.isTv)
            PlaylistManager.armPlaylistContext(org.videolan.vlc.media.DanInternalMedia.ISOLATED_ID, item.title)
    }

    private fun danPlayAt(tracks: List<org.videolan.medialibrary.interfaces.media.MediaWrapper>, position: Int) {
        if (isCurrentlyPlaying(tracks.getOrNull(position))) {
            openNowPlayingInterface()
            return
        }
        markAutoPiPPlaylistSession()
        (item as? Playlist)?.let { PlaylistManager.armPlaylistContext(it.id, it.title) }
        danArmInternalMedia()
        // Dan (2026-09-27): fara excluderea de audio - vezi shouldAutoPiP().
        if (PlaybackService.instance?.isInPiPMode?.value == true) {
            MediaUtils.openList(this, tracks, position)
        } else if (shouldAutoPiP(tracks.getOrNull(position))) {
            tracks.getOrNull(position)?.let { PlaylistManager.armAutoPiP(it.id) }
            MediaUtils.openList(this, tracks, position)
        } else if (item is Playlist) TvUtil.playPlaylist(this, item as Playlist, position)
        else TvUtil.playMedia(this, tracks, position)
    }

    // Buton corespunzător (item_insert_next) e visibility="gone" în activity_media_list_tv_item.xml -
    // opțiune dezactivată din interfață, cod păstrat pentru o eventuala reactivare. NU reactiva fara aprobare explicita.
    override fun onClickPlayNext(v: View, position: Int) {
        danWithTracks { t -> t.getOrNull(position)?.let { MediaUtils.insertNext(this, it) } }
    }

    // Buton corespunzător (item_append) e visibility="gone" în activity_media_list_tv_item.xml -
    // opțiune dezactivată din interfață, cod păstrat pentru o eventuala reactivare. NU reactiva fara aprobare explicita.
    override fun onClickAppend(v: View, position: Int) {
        danWithTracks { t -> t.getOrNull(position)?.let { MediaUtils.appendMedia(this, it) } }
    }

    override fun onClickAddToPlaylist(v: View, position: Int) {
        danWithTracks { t -> t.getOrNull(position)?.let { addToPlaylist(arrayOf(it), SavePlaylistDialog.KEY_NEW_TRACKS) } }
    }

    override fun onClickMoveUp(v: View, position: Int) {
        if (!isRealPlaylist()) return
        if (!showPinIfNeeded()) {
            (viewModel.playlist as Playlist).move(position, position - 1)
        }
    }

    override fun onClickMoveDown(v: View, position: Int) {
        if (!isRealPlaylist()) return
        if (!showPinIfNeeded()) {
            (viewModel.playlist as Playlist).move(position, position + 1)
        }
    }

    override fun onClickRemove(v: View, position: Int) {
        if (!isRealPlaylist()) return
        if (!showPinIfNeeded()) {
            (viewModel.playlist as Playlist).remove(position)
        }
    }

    /* Dan (2026-09-26): ecranul asta primeste si itemi care NU sunt liste de redare din biblioteca
     * - intrarea "media" din Home, care isi aduna continutul la cerere. Pentru ele `viewModel` nu
     * e initializat deloc (se creeaza doar la TYPE_PLAYLIST, in onCreate), iar mutarea, scoaterea
     * unei piese si stergerea listei nici nu au ce sa insemne. Fara garda asta, apasarea lor ar
     * arunca UninitializedPropertyAccessException. */
    private fun isRealPlaylist() = item.itemType == MediaLibraryItem.TYPE_PLAYLIST && ::viewModel.isInitialized

    private fun isCurrentlyPlaying(media: MediaWrapper?): Boolean =
        media != null && media.id == PlaylistManager.currentPlayedMedia.value?.id

    // PIP2 ("4") si Auto ("5"): orice video deschis din Playlist intra automat in PIP, inclusiv
    // la prima redare - separat de optiunea PIP existenta ("2"), care ramane neschimbata si
    // ramane legata strict de PIP deja activ acum (isInPiPMode, mai sus). Diferenta dintre PIP2
    // si Auto ramane doar la Folder/History: PIP2 declanseaza PIP la BACK/onUserLeaveHint pentru
    // orice video, Auto doar cat timp sesiunea curenta a pornit din Playlist (autoPiPPlaylistSession) -
    // in interiorul unei sesiuni de playlist, Auto se comporta identic cu PIP2 (Obiectiv 41).
    private fun shouldAutoPiP(media: MediaWrapper?): Boolean {
        val switchAction = Settings.getInstance(this).getString(KEY_VIDEO_APP_SWITCH, "0")
        // Dan (2026-09-27): fara excluderea de audio. Era pusa cand o piesa audio nu putea sta
        // in fereastra PIP; de cand fereastra arata o poza la audio (274003ae4), poate.
        // Fara asta, o piesa audio cadea pe TvUtil.playPlaylist, care deschide AudioPlayerActivity
        // pe TOT ECRANUL (TvUtil.kt:161) - si abia la BACK intra in fereastra.
        return media != null && (switchAction == "4" || switchAction == "5" || switchAction == "6")
    }

    // Marcheaza intreaga sesiune de playlist (nu doar track-ul apasat) ca fiind cu Auto/PIP2
    // activ - necesar ca PlaylistManager.playIndex() sa poata arma auto-PIP si pentru un video
    // la care se ajunge prin avans natural (next(), ex. dupa ce un audio se termina), nu doar la
    // click-ul initial. A se vedea PlaylistManager.autoPiPPlaylistSession.
    private fun markAutoPiPPlaylistSession() {
        val switchAction = Settings.getInstance(this).getString(KEY_VIDEO_APP_SWITCH, "0")
        PlaylistManager.autoPiPPlaylistSession = switchAction == "4" || switchAction == "5" || switchAction == "6"
    }

    private fun openNowPlayingInterface() {
        if (PlaybackService.instance?.danResumeVideoFromBackground() == true) return   // Dan (2026-12-11): film din Fundal
        // Dan (2026-11-20): hasVideoToShow, nu isVideoPlaying - vezi PlaybackService.hasVideoToShow
        val intent = if (PlaybackService.instance?.hasVideoToShow == true)
            Intent(this, VideoPlayerActivity::class.java)
        else {
            // Dan (2026-11-20): fereastra PIP se inchide, revine la iesirea din playerul audio
            PlaybackService.instance?.closePopupForAudioPlayer()
            Intent(this, AudioPlayerActivity::class.java)
        }
        startActivity(intent)
    }

    override fun onFocusChanged(item: MediaLibraryItem) {
        // Dan: la playlist, fundalul nu mai urmeaza piesa focusata - ramane culoarea simpla
        // (setata in onResume). Albumele raman neschimbate.
        // Dan (2026-09-26): la fel si pentru "media" - altfel fundalul ar reaparea la prima
        // schimbare de focus, chiar daca onResume l-a curatat.
        if (this.item.itemType != MediaLibraryItem.TYPE_PLAYLIST
                && this.item !is org.videolan.television.ui.DanInternalMediaItem
                && item != lateSelectedItem)
            lifecycleScope.updateBackground(this, backgroundManager, item)
        lateSelectedItem = item
    }

    /**
     * Dan (2026-09-24): face loc ferestrei PIP din coltul stanga-SUS. Lista coboara, iar randul
     * de comenzi o urmeaza (e legat de marginea ei de sus), deci nu se suprapun deloc - spre
     * deosebire de Home, unde fereastra statea peste un rand care aluneca.
     * Numele listei si timpul total NU se misca: sunt legate de banda de sus.
     * Valoarea e fixa, din resurse. NU se citeste pozitia reala a ferestrei: ea se aseaza animat,
     * deci la prima deschidere ar fi citita cea veche.
     */
    /** telefon/tableta: unde incepe lista fara locul facut pentru PIP = banda de sus din xml, fixa (nu pozitia de moment a listei) */
    private fun danListTop() = binding.spacer.layoutParams.height

    /**
     * Dan (2026-12-30): numar FIX de randuri intregi pe ecran, la toate (TV, telefon, tableta), cu sau fara PIP, si la capatul
     * listei. Inaltimea listei = multiplu de rand: ce nu ajunge pentru inca un rand ramane liber jos. Se verifica inaintea
     * fiecarui cadru; daca locul s-a schimbat (PIP, rotire), cadrul vechi nu se mai deseneaza.
     */
    private fun danFixedRows() {
        val list = binding.mediaList
        list.setPadding(list.paddingLeft, 0, list.paddingRight, 0)
        val row = DanTouchPlaylist.rowHeightPx(this).coerceAtLeast(1)
        // Dan (2026-12-30): pe TV fara fasie goala jos - restul coboara lista (si butoanele, legate de ea), ultimul rand sta pe margine
        val onTop = Settings.device.isTv
        list.viewTreeObserver.addOnPreDrawListener {
            val lp = list.layoutParams as ViewGroup.MarginLayoutParams
            val now = if (onTop) lp.topMargin - danPipRoom else lp.bottomMargin
            val room = list.height + now
            val rest = if (list.isLayoutRequested || room < row) now else room % row
            if (rest == now) {
                // la pornirea PIP Android tine randul cu focus pe ecran si decaleaza lista cu cativa pixeli -> inapoi pe rand intreg
                val top = list.getChildAt(0)?.top ?: 0
                val off = ((top % row) + row) % row
                if (off != 0 && !list.isLayoutRequested && list.scrollState == RecyclerView.SCROLL_STATE_IDLE)
                    list.scrollBy(0, if (off <= row / 2) off else off - row)
                true
            }
            else {
                if (onTop) lp.topMargin = danPipRoom + rest else lp.bottomMargin = rest
                list.layoutParams = lp
                false
            }
        }
        // cu degetul, lista se opreste mereu pe un rand intreg; pe TV sageata o muta deja rand cu rand
        if (!Settings.device.isTv) org.videolan.television.ui.DanStartSnap().attachToRecyclerView(list)
    }

    /** locul piesei care se reda la centrare: un rand mai sus de mijloc, in randuri intregi */
    private fun danCenterOffset(): Int {
        val row = DanTouchPlaylist.rowHeightPx(this).coerceAtLeast(1)
        return ((binding.mediaList.height / row - 1) / 2 - 1).coerceAtLeast(0) * row
    }

    private var danPipRoom = 0   // locul facut acum pentru PIP, fara restul de rand (danFixedRows)

    private fun applyPipRoom(pipOpen: Boolean) {
        val room = if (!pipOpen) 0
                else if (Settings.device.isTv) resources.getDimensionPixelSize(R.dimen.dan_playlist_list_top_offset)
                // Dan (2026-12-29): telefon/tableta - lista incepe sub fereastra PIP (rama + banda de text = 36dp cu tot cu gol)
                else (org.videolan.television.ui.HistoryRowMetrics.cardImageTopPx(this) + org.videolan.television.ui.HistoryRowMetrics.cardHeightPx(this) +
                        (36 * resources.displayMetrics.density).toInt() + DanTouchPlaylist.buttonsRoomPx(this) - danListTop()).coerceAtLeast(0)
        (binding.mediaList.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
            if (danPipRoom == room) return
            danPipRoom = room
            it.topMargin = room
            binding.mediaList.layoutParams = it
        }
    }

    /**
     * Dan (2026-09-25): centreaza lista pe piesa care se reda, dar NUMAI daca ea nu e deja
     * vizibila pe ecran. Aceeasi asezare ca la deschiderea ecranului: cu un rand mai sus de
     * centru. Nu se atinge focusul.
     */
    private fun scrollToNowPlayingIfOffScreen(nowId: Long) {
        if (nowId == -1L) return
        val lm = binding.mediaList.layoutManager as? LinearLayoutManager ?: return
        val idx = adapter.getItemPosition(nowId)
        if (idx < 0) return
        val first = lm.findFirstCompletelyVisibleItemPosition()
        val last = lm.findLastCompletelyVisibleItemPosition()
        if (first != RecyclerView.NO_POSITION && last != RecyclerView.NO_POSITION
                && idx in first..last) return
        binding.mediaList.post {
            lm.scrollToPositionWithOffset(idx, danCenterOffset())
        }
    }

    companion object {
        private const val REQUEST_DELETE_PLAYLIST = 1
        private const val DAN_REQUEST_SEARCH = 2   // Dan (2026-12-24): cautarea din lista izolabila
    }
}

internal fun MediaListActivity.getViewModel(playlist: MediaLibraryItem) = ViewModelProvider(this, PlaylistViewModel.Factory(this, playlist))[PlaylistViewModel::class.java]