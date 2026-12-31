/*****************************************************************************
 * MediaItemDetailsFragment.java
 *
 * Copyright © 2014-2019 VLC authors, VideoLAN and VideoLabs
 * Author: Geoffrey Métais
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston MA 02110-1301, USA.
 */
package org.videolan.television.ui

import android.annotation.TargetApi
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.view.View
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.setFragmentResultListener
import androidx.leanback.app.BackgroundManager
import androidx.leanback.app.DetailsSupportFragment
import androidx.leanback.widget.*
import androidx.lifecycle.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.actor
import org.videolan.libvlc.util.AndroidUtil
import org.videolan.medialibrary.MLServiceLocator
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.medialibrary.media.MediaLibraryItem
import org.videolan.moviepedia.database.models.MediaImage
import org.videolan.moviepedia.database.models.MediaImageType
import org.videolan.moviepedia.database.models.MediaMetadata
import org.videolan.moviepedia.database.models.Person
import org.videolan.moviepedia.repository.MediaMetadataRepository
import org.videolan.moviepedia.repository.MediaPersonRepository
import org.videolan.moviepedia.viewmodel.MediaMetadataFull
import org.videolan.moviepedia.viewmodel.MediaMetadataModel
import org.videolan.resources.ACTION_REMOTE_STOP
import org.videolan.resources.AndroidDevices
import org.videolan.resources.FAVORITE_TITLE
import org.videolan.resources.HEADER_DIRECTORIES
import org.videolan.resources.HEADER_NETWORK
import org.videolan.resources.util.parcelable
import org.videolan.resources.util.parcelableList
import org.videolan.television.ui.browser.VerticalGridActivity
import org.videolan.tools.AppScope
import org.videolan.tools.HttpImageLoader
import org.videolan.tools.retrieveParent
import org.videolan.vlc.BuildConfig
import org.videolan.vlc.R
import org.videolan.vlc.gui.DialogActivity
import org.videolan.vlc.gui.DialogActivity.Companion.EXTRA_MEDIA
import org.videolan.vlc.gui.dialogs.CONFIRM_DELETE_DIALOG_MEDIALIST
import org.videolan.vlc.gui.dialogs.CONFIRM_DELETE_DIALOG_RESULT
import org.videolan.vlc.gui.dialogs.ConfirmDeleteDialog
import org.videolan.vlc.gui.helpers.AudioUtil
import org.videolan.vlc.gui.helpers.UiTools
import org.videolan.vlc.gui.helpers.UiTools.addToPlaylist
import org.videolan.vlc.gui.helpers.UiTools.addToPlaylistAsync
import org.videolan.vlc.gui.video.VideoPlayerActivity
import org.videolan.vlc.media.MediaUtils
import org.videolan.vlc.media.PlaylistManager
import org.videolan.vlc.repository.BrowserFavRepository
import org.videolan.vlc.util.FileUtils
import org.videolan.vlc.util.Permissions
import org.videolan.vlc.util.convertFavorites
import org.videolan.vlc.util.getScreenWidth
import org.videolan.vlc.util.isSchemeFile
import org.videolan.vlc.util.isSchemeNetwork

private const val TAG = "MediaItemDetailsFragment"
private const val ID_PLAY = 1
private const val ID_NEXT_EPISODE = 2
private const val ID_LISTEN = 3
private const val ID_FAVORITE_ADD = 4
private const val ID_FAVORITE_DELETE = 5
private const val ID_BROWSE = 6
private const val ID_DL_SUBS = 7
private const val ID_PLAY_FROM_START = 8
private const val ID_PLAYLIST = 9
private const val ID_GET_INFO = 10
private const val ID_FAVORITE = 11
private const val ID_REMOVE_FROM_HISTORY = 12
private const val ID_NAVIGATE_PARENT = 13
private const val ID_FAVORITE_EDIT = 14
private const val ID_DELETE = 15
private const val ID_RESET_MEDIA = 16
private const val ID_RESET_PLAYLIST = 17
// Dan (2026-12-10): "Refacere miniaturi" - miniatura + cardul mare History, imediat (DanHistoryThumbs.refreshNow)
private const val ID_REFRESH_THUMB = 18
private const val ID_SET_WALLPAPER = 19   // Dan (2026-12-19): poza -> wallpaper (meniul de apasare lunga)
private const val ID_DAN_SERVER_DELETE = 20   // Dan (2026-12-20): server adaugat manual -> "Stergere server" (dupa Editare)
private const val ID_OPEN_DVD = 0         // Dan (2026-12-19): folder -> "Deschide ca DVD" (cheia cea mai mica = prima optiune)
// Dan (2026-12-10): cheile de ORDINE ale meniului unic (SparseArrayObjectAdapter ordoneaza dupa cheie, nu dupa id)
private const val DAN_MENU_KEY = 100

/* Dan (2026-11-25): ASCUNS - Moviepedia in ecranul de detalii (actiunea "Gaseste metadate" + datele de
 * film). false = oprit. Lista: Tema/FUNCTII-ASCUNSE.md. */
private const val DAN_MOVIEPEDIA_DETAILS = false
const val EXTRA_FROM_HISTORY = "from_history"
// Dan (2026-12-20): deschis cu apasare lunga dintr-un playlist izolat (id playlist + pozitia piesei)
const val EXTRA_FROM_LIST_ID = "dan_from_list_id"
const val EXTRA_FROM_LIST_POS = "dan_from_list_pos"
const val EXTRA_ITEM = "item"
const val EXTRA_MEDIA = "media"

@TargetApi(Build.VERSION_CODES.JELLY_BEAN_MR1)
class MediaItemDetailsFragment : DetailsSupportFragment(), CoroutineScope by MainScope(), OnItemViewClickedListener {

    private var fromHistory: Boolean = false
    // Dan: mod "izolat" Liste de redare - >0 cand aceasta intrare din istoric e un card de playlist
    // (marker "<playlistId>|<nume>" in META_APPLICATION_SPECIFIC). In acest caz meniul long-press
    // arata DOAR "Redare" si "Eliminati din istoric", iar ele actioneaza pe playlist.
    private var playlistCardId: Long = -1L
    // Dan (2026-12-20): piesa deschisa cu apasare lunga dintr-un playlist izolat (altfel -1)
    private var fromListId: Long = -1L
    private var fromListPos: Int = -1
    private lateinit var detailsDescriptionPresenter: DetailsDescriptionPresenter
    private lateinit var backgroundManager: BackgroundManager
    private lateinit var rowsAdapter: ArrayObjectAdapter
    private lateinit var browserFavRepository: BrowserFavRepository
    private lateinit var mediaMetadataRepository: MediaMetadataRepository
    private lateinit var mediaPersonRepository: MediaPersonRepository
    /* Dan (2026-11-25): ASCUNS - date Moviepedia (distributie, postere, episod urmator) oprite; nu
     * mai interoghez baza Moviepedia la fiecare deschidere. Reactivare: DAN_MOVIEPEDIA_DETAILS = true.
     * Lista: Tema/FUNCTII-ASCUNSE.md. */
    private var mediaMetadataModel: MediaMetadataModel? = null
    private lateinit var detailsOverview: DetailsOverviewRow
    private lateinit var arrayObjectAdapterPosters: ArrayObjectAdapter
    private var mediaStarted: Boolean = false
    private val viewModel: MediaItemDetailsModel by activityViewModels()
    private val actionsAdapter = SparseArrayObjectAdapter()
    // Promovate din buildDetails() la nivel de clasa - folosite si de executeAction().
    private var danSavedServer = false
    private val actionAdd by lazy { Action(ID_FAVORITE_ADD.toLong(), getString(R.string.favorites_add)) }
    private val actionEdit by lazy { Action(ID_FAVORITE_EDIT.toLong(), getString(R.string.favorites_edit)) }
    private val actionDelete by lazy { Action(ID_FAVORITE_DELETE.toLong(), getString(R.string.favorites_remove)) }

    private val imageDiffCallback = object : DiffCallback<MediaImage>() {
        override fun areItemsTheSame(oldItem: MediaImage, newItem: MediaImage) = oldItem.url == newItem.url

        override fun areContentsTheSame(oldItem: MediaImage, newItem: MediaImage) = oldItem.url == newItem.url
    }

    private val personsDiffCallback = object : DiffCallback<Person>() {
        override fun areItemsTheSame(oldItem: Person, newItem: Person) = oldItem.moviepediaId == newItem.moviepediaId

        override fun areContentsTheSame(oldItem: Person, newItem: Person) = oldItem.moviepediaId == newItem.moviepediaId && oldItem.image == newItem.image && oldItem.name == newItem.name
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        backgroundManager = BackgroundManager.getInstance(requireActivity())
        backgroundManager.isAutoReleaseOnStop = false
        browserFavRepository = BrowserFavRepository.getInstance(requireContext())
        viewModel.mediaStarted = false
        detailsDescriptionPresenter = DetailsDescriptionPresenter()
        arrayObjectAdapterPosters = ArrayObjectAdapter(MediaImageCardPresenter(requireActivity(), MediaImageType.POSTER))

        val extras = requireActivity().intent.extras ?: savedInstanceState ?: return
        viewModel.mediaItemDetails = extras.parcelable(EXTRA_ITEM) ?: return
        val hasMedia = extras.containsKey(org.videolan.television.ui.EXTRA_MEDIA)
        fromHistory = extras.getBoolean(EXTRA_FROM_HISTORY, false)
        fromListId = extras.getLong(EXTRA_FROM_LIST_ID, -1L)
        fromListPos = extras.getInt(EXTRA_FROM_LIST_POS, -1)
        val media = (extras.parcelable<Parcelable>(org.videolan.television.ui.EXTRA_MEDIA)
                ?: MLServiceLocator.getAbstractMediaWrapper(AndroidUtil.LocationToUri(viewModel.mediaItemDetails.location))) as MediaWrapper

        viewModel.media = media
        if (!hasMedia) viewModel.media.setDisplayTitle(viewModel.mediaItemDetails.title)
        // Dan: NU mai punem titlul sincron aici - se vedea un cadru scurt cu doar textul sus,
        // inainte ca randul complet (imagine + actiuni) sa fie gata din buildDetails() (asincron,
        // preluare copertei etc.) - mai vizibil pe surse SMB. Titlul ramane cel din randul de
        // detalii (DetailsOverviewRow / detailsDescriptionPresenter) si cel setat mai jos, async,
        // din updateMetadata() cand vine metadata reala (film/serial).
        if (fromHistory) {
            val m = viewModel.media.getMetaString(MediaWrapper.META_APPLICATION_SPECIFIC)
            if (!m.isNullOrEmpty() && m.contains('|'))
                playlistCardId = m.substringBefore('|').toLongOrNull()?.takeIf { it > 0L } ?: -1L
        }
        mediaMetadataRepository = MediaMetadataRepository.getInstance(requireContext())
        mediaPersonRepository = MediaPersonRepository.getInstance(requireContext())
        mediaStarted = false
        buildDetails()

        if (DAN_MOVIEPEDIA_DETAILS) {
            val model = ViewModelProvider(this, MediaMetadataModel.Factory(requireActivity(), mlId = media.id))[media.uri.path ?: "", MediaMetadataModel::class.java]
            mediaMetadataModel = model
            model.updateLiveData.observe(this, Observer {
                updateMetadata(it)
            })
            model.nextEpisode.observe(this, Observer {
                if (it != null) {
                    actionsAdapter.set(ID_NEXT_EPISODE, Action(ID_NEXT_EPISODE.toLong(), getString(R.string.next_episode)))
                    actionsAdapter.notifyArrayItemRangeChanged(0, actionsAdapter.size())
                }
            })
        } else {
            // Modelul trimitea MEREU un raspuns, gol cand filmul n-are date Moviepedia, iar
            // updateMetadata() e singurul loc care pune pe ecran randul principal (imagine +
            // butoane). Fara model: acelasi raspuns gol, o data -> ecranul identic cu inainte.
            updateMetadata(MediaMetadataFull())
        }

        viewModel.browserFavUpdated.observe(this, Observer { newMedia ->
            val intent = Intent(requireActivity(), DetailsActivity::class.java)
            intent.putExtra(org.videolan.television.ui.EXTRA_MEDIA, newMedia)
            intent.putExtra(EXTRA_ITEM, MediaItemDetails(newMedia.title, newMedia.artistName, newMedia.albumName, newMedia.location, newMedia.artworkURL))
            startActivity(intent)
            requireActivity().finish()
        })

        onItemViewClickedListener = this
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        requireActivity().supportFragmentManager.setFragmentResultListener(CONFIRM_DELETE_DIALOG_RESULT, viewLifecycleOwner) { requestKey, bundle ->
            var preventFinish = false
            MediaUtils.deleteItem(requireActivity(), viewModel.media) {
                onDeleteFailed(it)
                preventFinish = true
            }
            if (!preventFinish) requireActivity().finish()
        }
    }

    override fun onResume() {
        super.onResume()
//        buildDetails()
        if (!backgroundManager.isAttached) backgroundManager.attachToView(view)
    }

    override fun onPause() {
        backgroundManager.release()
        super.onPause()
        if (viewModel.mediaStarted) {
            context?.sendBroadcast(Intent(ACTION_REMOTE_STOP))
        }
    }

    private fun onDeleteFailed(item: MediaLibraryItem) {
        Toast.makeText(requireActivity(), getString(R.string.msg_delete_failed, item.title), Toast.LENGTH_LONG).show()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putParcelable(EXTRA_ITEM, viewModel.mediaItemDetails)
        outState.putParcelable(org.videolan.television.ui.EXTRA_MEDIA, viewModel.media)
        super.onSaveInstanceState(outState)
    }

    /*
     * Dan (2026-12-10): "Refacere miniaturi" = ALEGERE - pagina urca si dedesubt apar poza actuala + cadrele de la
     * 15/25/30/40/50/60/80/90% din film, pe masura ce sunt gata; cel ales devine poza History + miniatura. BACK fara alegere = ramane
     * poza de dinainte. Pe cardul de playlist: cadrele piesei-sursa, iar cardul playlistului ia poza aleasa.
     */
    /* Dan (2026-12-13): bitmap null = loc "se incarca", pus IMEDIAT la "Refacere miniaturi" (pe retea fiecare cadru poate
     * dura zeci de secunde, iar randurile goale pareau ca nu merge nimic); inlocuit pe rand cu cadrele reale. */
    private class DanThumbChoice(val bitmap: Bitmap?)

    private class DanThumbChoicePresenter : Presenter() {
        override fun onCreateViewHolder(parent: android.view.ViewGroup): ViewHolder {
            val card = ImageCardView(parent.context)
            card.isFocusable = true
            card.isFocusableInTouchMode = true
            card.cardType = BaseCardView.CARD_TYPE_MAIN_ONLY
            card.setMainImageDimensions(400, 225)
            card.setMainImageScaleType(android.widget.ImageView.ScaleType.CENTER_CROP)
            return ViewHolder(card)
        }
        override fun onBindViewHolder(viewHolder: ViewHolder, item: Any?) {
            val bmp = (item as DanThumbChoice).bitmap
            val iv = (viewHolder.view as ImageCardView).mainImageView
            if (bmp != null) iv?.setImageBitmap(bmp)
            else iv?.setImageDrawable(android.graphics.drawable.ColorDrawable(0xFF3A3A3A.toInt()))   // loc "se incarca"
        }
        override fun onUnbindViewHolder(viewHolder: ViewHolder) {
            (viewHolder.view as ImageCardView).mainImage = null
        }
    }

    /* Dan (2026-12-10): randurile cu cadre NU deruleaza - cele 4 cadre incap pe ecran, focusul se muta pe ele (in
     * randul obisnuit leanback focusul sta pe loc si se misca poza = "sagetile duc de-a-ndoaselea"). */
    private class DanChoiceRow(header: HeaderItem, adapter: ObjectAdapter) : ListRow(header, adapter)
    private class DanChoiceRowPresenter : ListRowPresenter() {
        init { headerPresenter = null; shadowEnabled = false; selectEffectEnabled = false }
        override fun initializeRowViewHolder(holder: RowPresenter.ViewHolder) {
            super.initializeRowViewHolder(holder)
            (holder as ListRowPresenter.ViewHolder).gridView.apply {
                windowAlignment = BaseGridView.WINDOW_ALIGN_NO_EDGE
                windowAlignmentOffset = 0
                windowAlignmentOffsetPercent = 0f
                itemAlignmentOffsetPercent = 0f
                setFocusScrollStrategy(BaseGridView.FOCUS_SCROLL_ITEM)
            }
        }
    }

    private var danCandRow: ListRow? = null
    private var danCandJob: Job? = null
    @Volatile private var danCandMedia: MediaWrapper? = null

    // Dan (2026-12-10): 8 cadre in doua randuri, unul sub altul: 15/25/30/40% sus, 50/60/80/90% jos
    private fun danShowThumbChoices() {
        if (danCandRow != null) return
        val top = ArrayObjectAdapter(DanThumbChoicePresenter())
        val bottom = ArrayObjectAdapter(DanThumbChoicePresenter())
        (rowsAdapter.presenterSelector as? ClassPresenterSelector)?.addClassPresenter(DanChoiceRow::class.java, DanChoiceRowPresenter())
        val rowTop = DanChoiceRow(HeaderItem(0, ""), top)
        val rowBottom = DanChoiceRow(HeaderItem(1, ""), bottom)
        rowsAdapter.add(rowTop)
        rowsAdapter.add(rowBottom)
        danCandRow = rowTop
        // Dan (2026-12-13): cele 8 locuri apar IMEDIAT ("se incarca"), cadrele le inlocuiesc pe rand
        repeat(4) { top.add(DanThumbChoice(null)); bottom.add(DanThumbChoice(null)) }
        setSelectedPosition(rowsAdapter.indexOf(rowTop), true)
        val pid = playlistCardId
        val m0 = viewModel.media
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var n = 0
        danCandJob = AppScope.launch(Dispatchers.IO) {
            val m = if (pid > 0L) org.videolan.vlc.util.DanHistoryThumbs.playlistSourceId(pid).takeIf { it > 0L }
                    ?.let { Medialibrary.getInstance().getMedia(it) } else danLibraryMedia(m0)
            if (m == null || m.id <= 0L) {
                // Dan (2026-12-19): fara fisier in biblioteca - locurile "se incarca" se scot, nu raman agatate
                handler.post { if (isAdded) { top.clear(); bottom.clear() } }
                return@launch
            }
            danCandMedia = m
            org.videolan.vlc.util.ThumbnailsProvider.danThumbCandidates(m, org.videolan.vlc.util.DanHistoryThumbs.width()) { bmp ->
                handler.post {
                    if (!isAdded) return@post
                    val i = n++
                    if (i >= 8) return@post
                    (if (i < 4) top else bottom).replace(i % 4, DanThumbChoice(bmp))
                }
            }
            // locurile ramase "se incarca" (cadre care n-au iesit) se scot
            handler.post {
                if (!isAdded) return@post
                for (a in listOf(bottom, top)) for (k in a.size() - 1 downTo 0)
                    if ((a.get(k) as? DanThumbChoice)?.bitmap == null) a.removeItems(k, 1)
            }
        }
    }

    override fun onItemClicked(itemViewHolder: Presenter.ViewHolder?, item: Any?, rowViewHolder: RowPresenter.ViewHolder?, row: Row?) {
        when (item) {
            is DanThumbChoice -> {
                val chosen = item.bitmap ?: return   // Dan (2026-12-13): locul "se incarca" nu se poate alege
                val m = danCandMedia ?: return
                val job = danCandJob
                val pid = playlistCardId
                org.videolan.vlc.util.ThumbnailsProvider.danCandStop(m.id)
                AppScope.launch(Dispatchers.IO) {
                    job?.join()
                    org.videolan.vlc.util.DanHistoryThumbs.applyChosen(m, chosen, pid)
                }
                requireActivity().finish()
            }
            is MediaImage -> {
                mediaMetadataModel?.updateMetadataImage(item)
            }
        }
    }

    private fun loadBackdrop(url: String? = null, bitmap: Bitmap? = null) {
        lifecycleScope.launchWhenStarted {
            when {
                bitmap != null -> UiTools.blurBitmap(bitmap)
                !url.isNullOrEmpty() -> HttpImageLoader.downloadBitmap(url)
                viewModel.media.type == MediaWrapper.TYPE_AUDIO || viewModel.media.type == MediaWrapper.TYPE_VIDEO -> {
                    withContext(Dispatchers.IO) {
                        AudioUtil.readCoverBitmap(viewModel.mediaItemDetails.artworkUrl, 512)?.let { UiTools.blurBitmap(it) }
                    }
                }
                else -> null
            }?.let { backgroundManager.setBitmap(it) }
        }
    }

    private fun updateMetadata(mediaMetadataFull: MediaMetadataFull?) {
        var backdropLoaded = false
        mediaMetadataFull?.let { mediaMetadata ->
            detailsDescriptionPresenter.metadata = mediaMetadata.metadata
            mediaMetadata.metadata?.metadata?.let {
                loadBackdrop(it.currentBackdrop)
                backdropLoaded = true
            }
            lifecycleScope.launchWhenStarted {
                if (!mediaMetadata.metadata?.metadata?.currentPoster.isNullOrEmpty()) {
                    detailsOverview.setImageBitmap(requireActivity(), HttpImageLoader.downloadBitmap(mediaMetadata.metadata?.metadata?.currentPoster!!))
                }
            }
            title = mediaMetadata.metadata?.metadata?.title

            val items = ArrayList<Any>()
            items.add(detailsOverview)

            if (!mediaMetadata.writers.isNullOrEmpty()) {
                val arrayObjectAdapterWriters = ArrayObjectAdapter(PersonCardPresenter(requireActivity()))
                arrayObjectAdapterWriters.setItems(mediaMetadata.writers, personsDiffCallback)
                val headerWriters = HeaderItem(mediaMetadata.metadata?.metadata?.moviepediaId?.toLong(36)
                        ?: 0, getString(R.string.written_by))
                items.add(ListRow(headerWriters, arrayObjectAdapterWriters))
            }

            if (!mediaMetadata.actors.isNullOrEmpty()) {
                val arrayObjectAdapterActors = ArrayObjectAdapter(PersonCardPresenter(requireActivity()))
                arrayObjectAdapterActors.setItems(mediaMetadata.actors, personsDiffCallback)
                val headerActors = HeaderItem(mediaMetadata.metadata?.metadata?.moviepediaId?.toLong(36)
                        ?: 0, getString(R.string.casting))
                items.add(ListRow(headerActors, arrayObjectAdapterActors))
            }

            if (!mediaMetadata.directors.isNullOrEmpty()) {
                val arrayObjectAdapterDirectors = ArrayObjectAdapter(PersonCardPresenter(requireActivity()))
                arrayObjectAdapterDirectors.setItems(mediaMetadata.directors, personsDiffCallback)
                val headerDirectors = HeaderItem(mediaMetadata.metadata?.metadata?.moviepediaId?.toLong(36)
                        ?: 0, getString(R.string.directed_by))
                items.add(ListRow(headerDirectors, arrayObjectAdapterDirectors))
            }

            if (!mediaMetadata.producers.isNullOrEmpty()) {
                val arrayObjectAdapterProducers = ArrayObjectAdapter(PersonCardPresenter(requireActivity()))
                arrayObjectAdapterProducers.setItems(mediaMetadata.producers, personsDiffCallback)
                val headerProducers = HeaderItem(mediaMetadata.metadata?.metadata?.moviepediaId?.toLong(36)
                        ?: 0, getString(R.string.produced_by))
                items.add(ListRow(headerProducers, arrayObjectAdapterProducers))
            }

            if (!mediaMetadata.musicians.isNullOrEmpty()) {
                val arrayObjectAdapterMusicians = ArrayObjectAdapter(PersonCardPresenter(requireActivity()))
                arrayObjectAdapterMusicians.setItems(mediaMetadata.musicians, personsDiffCallback)
                val headerMusicians = HeaderItem(mediaMetadata.metadata?.metadata?.moviepediaId?.toLong(36)
                        ?: 0, getString(R.string.music_by))
                items.add(ListRow(headerMusicians, arrayObjectAdapterMusicians))
            }

            mediaMetadata.metadata?.let { metadata ->
                if (metadata.images.any { it.imageType == MediaImageType.POSTER }) {
                    arrayObjectAdapterPosters.setItems(metadata.images.filter { it.imageType == MediaImageType.POSTER }, imageDiffCallback)
                    val headerPosters = HeaderItem(mediaMetadata.metadata?.metadata?.moviepediaId?.toLong(36)
                            ?: 0, getString(R.string.posters))
                    items.add(ListRow(headerPosters, arrayObjectAdapterPosters))
                }

                if (metadata.images.any { it.imageType == MediaImageType.BACKDROP }) {
                    val arrayObjectAdapterBackdrops = ArrayObjectAdapter(MediaImageCardPresenter(requireActivity(), MediaImageType.BACKDROP))
                    arrayObjectAdapterBackdrops.setItems(metadata.images.filter { it.imageType == MediaImageType.BACKDROP }, imageDiffCallback)
                    val headerBackdrops = HeaderItem(mediaMetadata.metadata?.metadata?.moviepediaId?.toLong(36)
                            ?: 0, getString(R.string.backdrops))
                    items.add(ListRow(headerBackdrops, arrayObjectAdapterBackdrops))
                }
            }
            rowsAdapter.setItems(items, object : DiffCallback<Row>() {
                override fun areItemsTheSame(oldItem: Row, newItem: Row) = (oldItem is DetailsOverviewRow && newItem is DetailsOverviewRow && (oldItem.item == newItem.item)) || (oldItem is ListRow && newItem is ListRow && oldItem.contentDescription == newItem.contentDescription && oldItem.adapter.size() == newItem.adapter.size() && oldItem.id == newItem.id)

                override fun areContentsTheSame(oldItem: Row, newItem: Row): Boolean {
                    if (oldItem is DetailsOverviewRow && newItem is DetailsOverviewRow) {
                        return oldItem.item as MediaItemDetails == newItem.item as MediaItemDetails
                    }
                    return true
                }
            })
            rowsAdapter.notifyItemRangeChanged(0, 1)
        }
        if (!backdropLoaded) loadBackdrop()
    }

    private var danDvd: org.videolan.vlc.util.DanDvdFolder.Dvd? = null

    private fun executeAction(action: Action) {
        val activity = requireActivity()
        when (action.id.toInt()) {
            ID_OPEN_DVD -> danDvd?.let { dvd ->
                // Dan (2026-12-19): prima bucata a filmului DVD; PlaylistManager ii lipeste restul, pune titlul (numele
                // folderului) si subtitrarea cu numele folderului - din setarile programului; titlul fisierului NU se atinge
                org.videolan.vlc.util.DanDvdFolder.remember(activity, dvd)
                val mw = MLServiceLocator.getAbstractMediaWrapper(dvd.part1)
                if (!dvd.title.isNullOrEmpty()) mw.title = dvd.title
                MediaUtils.openMedia(activity, mw)
            }
            ID_LISTEN -> {
                MediaUtils.openMedia(activity, viewModel.media)
                viewModel.mediaStarted = true
            }
            ID_PLAY -> {
                viewModel.mediaStarted = false
                if (playlistCardId > 0L) {
                    // Dan: cardul e o intrare sintetica - autoPiP se armeaza pe sesiune (playIndex
                    // leaga apoi id-ul piesei reale). Nu pasa media sintetica lui armPlaylistAutoPiP.
                    TvUtil.armPlaylistAutoPiP(activity, null)
                    MediaUtils.openPlaylist(activity, playlistCardId, 0, resumeLast = true)
                } else TvUtil.playMedia(activity, viewModel.media)
                activity.finish()
            }
            ID_REMOVE_FROM_HISTORY -> {
                // Dan: card de playlist izolat eliminat cat timp playlistul inca ruleaza (auto-PIP) ->
                // invalideaza cardul pentru sesiunea curenta, ca sa nu fie re-creat la urmatoarea salvare.
                if (playlistCardId > 0L) PlaylistManager.invalidateIsolatedCard(playlistCardId)
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        if (playlistCardId > 0L) {
                            // Cardul e o intrare sintetica EXTERNAL -> se sterge complet, nu doar din istoric.
                            viewModel.media.setStringMeta(MediaWrapper.META_APPLICATION_SPECIFIC, "")
                            viewModel.media.removeFromHistory()
                            Medialibrary.getInstance().removeExternalMedia(viewModel.media.id)
                        } else {
                            viewModel.media.removeFromHistory()
                            org.videolan.tools.AppScope.launch { org.videolan.vlc.util.DanSubtitleCleanup.mediaLeft(viewModel.media.uri?.path) }   // Dan (2026-12-28)
                        }
                    }
                    activity.finish()
                }
            }
            ID_RESET_PLAYLIST -> {
                if (playlistCardId > 0L) PlaylistManager.invalidateIsolatedCard(playlistCardId)
                // Dan: iesi din card IMEDIAT (ca "Elimina din istoric"). resetPlaylist ruleaza in
                // fundal (AppScope, supravietuieste fragmentului) - pe playlist mare dureaza secunde.
                val pid = playlistCardId
                val card = viewModel.media
                DanHistoryTvFragment.danMarkResetting(if (pid > 0L) "p:$pid" else "m:${card.id}")   // Dan (2026-12-12): focus pe vecin
                AppScope.launch { MediaUtils.resetPlaylist(pid, card) }
                activity.finish()
            }
            ID_NAVIGATE_PARENT -> {
                // Dan (2026-12-13): card de playlist din History -> direct in playlist (ecranul cu piesele lui)
                // Dan (2026-12-24): la fel un stream - playlistul care il contine
                if (playlistCardId > 0L || danStreamPlaylistId > 0L) {
                    val pid = if (playlistCardId > 0L) playlistCardId else danStreamPlaylistId
                    lifecycleScope.launch {
                        val pl = withContext(Dispatchers.IO) { Medialibrary.getInstance().getPlaylist(pid, org.videolan.tools.Settings.includeMissing, false) }
                        if (pl != null) activity.startActivity(Intent(activity, org.videolan.television.ui.details.MediaListActivity::class.java)
                                .putExtra(org.videolan.resources.ITEM, pl as android.os.Parcelable))
                    }
                    return
                }
                // Dan (2026-12-19): film deschis cu "Deschide ca DVD" -> in afara folderului DVD (folderul care il contine):
                // bucata e in <DVD>/VTS_..  sau in <DVD>/VIDEO_TS/VTS_..
                val danUri = viewModel.media.uri
                val danParent = if (org.videolan.vlc.util.DanDvdFolder.isWhole(activity, danUri)) {
                    val p1 = danUri.retrieveParent()
                    val dvdDir = if (p1?.lastPathSegment.equals("VIDEO_TS", ignoreCase = true)) p1?.retrieveParent() else p1
                    dvdDir?.retrieveParent()
                } else danUri.retrieveParent()
                danParent?.let { item ->
                    val intent = Intent(activity, VerticalGridActivity::class.java)
                    intent.putExtra(MainTvActivity.BROWSER_TYPE, if ("file" == item.scheme) HEADER_DIRECTORIES else HEADER_NETWORK)
                    intent.putExtra(FAVORITE_TITLE, item.lastPathSegment)
                    intent.data = item
                    activity.startActivity(intent)
                }
            }
            ID_DELETE -> {
                if (!Permissions.canWriteStorage(requireActivity())) {
                    Permissions.askWriteStoragePermission(requireActivity(), false) {
                        delete()
                    }
                    return
                }
                delete()
            }
            ID_PLAYLIST -> {
                if (viewModel.media.type == MediaWrapper.TYPE_DIR) {
                    requireActivity().addToPlaylistAsync(viewModel.media.uri.toString(), includeSubfolders = true, defaultTitle = viewModel.media.title)
                } else if (org.videolan.vlc.util.DanPlaylistFile.isPlaylistFile(viewModel.media)) {
                    // Dan (2026-12-24): fisier de playlist (fara .ifo) -> se adauga PIESELE din el, nu fisierul;
                    // numele propus = numele fisierului fara extensie. Citire esuata / goala -> ca inainte (fisierul).
                    val mw = viewModel.media
                    val act = requireActivity()
                    lifecycleScope.launch {
                        val tracks = org.videolan.vlc.util.DanPlaylistFile.tracks(act.applicationContext, mw.uri)
                        if (!isAdded) return@launch
                        val name = (mw.uri?.lastPathSegment ?: mw.title ?: "").substringBeforeLast('.')
                        if (tracks.isNotEmpty()) act.addToPlaylist(tracks, name)
                        else act.addToPlaylist(arrayListOf(mw))
                    }
                } else {
                    requireActivity().addToPlaylist(arrayListOf(viewModel.media))
                }
            }
            ID_FAVORITE_ADD -> if (danSavedServer) {
                val uri = viewModel.media.uri
                org.videolan.vlc.util.DanNetworkServers.setOnHome(requireContext().applicationContext, uri, true)
                // reinscrierea in baza anunta Home-ul (acelasi server, aceleasi date)
                lifecycleScope.launch { browserFavRepository.addNetworkFavItem(uri, viewModel.mediaItemDetails.title ?: "", viewModel.mediaItemDetails.artworkUrl) }
                actionsAdapter.clear(ID_FAVORITE)
                rowsAdapter.notifyArrayItemRangeChanged(0, rowsAdapter.size())
                Toast.makeText(activity, R.string.favorite_added, Toast.LENGTH_SHORT).show()
            } else {
                val uri = viewModel.mediaItemDetails.location!!.toUri()
                val local = "file" == uri.scheme
                lifecycleScope.launch {
                    if (local)
                        browserFavRepository.addLocalFavItem(uri, viewModel.mediaItemDetails.title
                                ?: "", viewModel.mediaItemDetails.artworkUrl)
                    else
                        browserFavRepository.addNetworkFavItem(uri, viewModel.mediaItemDetails.title
                                ?: "", viewModel.mediaItemDetails.artworkUrl)
                }
                actionsAdapter.set(ID_FAVORITE, actionDelete)
                rowsAdapter.notifyArrayItemRangeChanged(0, rowsAdapter.size())
                Toast.makeText(activity, R.string.favorite_added, Toast.LENGTH_SHORT).show()
            }
            ID_DAN_SERVER_DELETE -> {
                // Dan (2026-12-20): sterge serverul adaugat manual - din "Retea locala" si de pe Home
                val uri = viewModel.media.uri
                val app = requireContext().applicationContext
                lifecycleScope.launch {
                    browserFavRepository.deleteBrowserFav(uri)
                    org.videolan.vlc.util.DanNetworkServers.forget(app, uri)
                    activity?.finish()
                }
            }
            ID_FAVORITE_EDIT -> {
                viewModel.listenForNetworkFav = true
                requireActivity().startActivity(Intent(activity, DialogActivity::class.java).setAction(DialogActivity.KEY_SERVER).apply {
                    putExtra(EXTRA_MEDIA, viewModel.media)
                })
            }
            ID_FAVORITE_DELETE -> {
                lifecycleScope.launch { browserFavRepository.deleteBrowserFav(viewModel.mediaItemDetails.location!!.toUri()) }
                actionsAdapter.set(ID_FAVORITE, actionAdd)
                rowsAdapter.notifyArrayItemRangeChanged(0, rowsAdapter.size())
                Toast.makeText(activity, R.string.favorite_removed, Toast.LENGTH_SHORT).show()
            }
            ID_BROWSE -> TvUtil.openMedia(activity, viewModel.media)
            ID_DL_SUBS -> MediaUtils.getSubs(requireActivity(), viewModel.media)
            ID_PLAY_FROM_START -> {
                viewModel.mediaStarted = false
                // Dan (2026-12-12): cardul unui playlist -> playlistul de la prima piesa, de la 0
                if (playlistCardId > 0L) {
                    TvUtil.armPlaylistAutoPiP(activity, null)
                    MediaUtils.openPlaylist(activity, playlistCardId, 0, fromStart = true)
                    activity.finish()
                    return
                }
                // Dan (2026-12-20): piesa dintr-un playlist izolat (apasare lunga in playlist) -> playlistul izolat,
                // de la aceasta piesa, de la 0 (ca butonul Play din rand, dar de la inceput)
                if (fromListId > 0L && fromListPos >= 0) {
                    TvUtil.armPlaylistAutoPiP(activity, viewModel.media)
                    MediaUtils.openPlaylist(activity, fromListId, fromListPos, fromStart = true)
                    activity.finish()
                    return
                }
                // Dan (2026-12-10): la audio "Redare de la inceput" porneste piesa de la 0 (nu playerul video)
                // Dan (2026-12-26): cu PIP Total si filmul trece pe acelasi drum (se deschide direct in PIP, de la 0)
                val pipTotal = org.videolan.tools.Settings.getInstance(activity).getString(org.videolan.tools.KEY_VIDEO_APP_SWITCH, "0") == "6"
                if (viewModel.media.type == MediaWrapper.TYPE_AUDIO || pipTotal) {
                    viewModel.media.addFlags(MediaWrapper.MEDIA_FROM_START)
                    MediaUtils.openMedia(activity, viewModel.media)
                } else VideoPlayerActivity.start(requireActivity(), viewModel.media.uri, true)
                activity.finish()
            }
            ID_REFRESH_THUMB -> if (playlistCardId <= 0L && danIsWallpaperImage(viewModel.media)) danRefreshImageThumb() else danShowThumbChoices()
            ID_SET_WALLPAPER -> danSetWallpaper()
            ID_GET_INFO -> startActivity(Intent(requireActivity(), MediaScrapingTvActivity::class.java).apply { putExtra(MediaScrapingTvActivity.MEDIA, viewModel.media) })
            ID_NEXT_EPISODE -> mediaMetadataModel?.nextEpisode?.value?.media?.let {
                TvUtil.showMediaDetail(requireActivity(), it)
                requireActivity().finish()
            }
            ID_RESET_MEDIA -> {
                DanHistoryTvFragment.danMarkResetting(if (viewModel.media.id > 0L) "m:${viewModel.media.id}" else "u:${viewModel.media.uri}")   // Dan (2026-12-12)
                MediaUtils.resetMedia(viewModel.media)
                activity.finish()
            }
        }
    }

    private fun buildDetails() {
        val selector = ClassPresenterSelector()

        // Attach your media item details presenter to the row presenter:
        val rowPresenter = FullWidthDetailsOverviewRowPresenter(detailsDescriptionPresenter)
        val videoPresenter = VideoDetailsPresenter(requireActivity(), requireActivity().getScreenWidth())

        val activity = requireActivity()
        detailsOverview = DetailsOverviewRow(viewModel.mediaItemDetails)

        // Dan (2026-12-26): banda de sub titlu = culoarea butoanelor din Teme, plina, fara gradient (era portocaliul VLC)
        rowPresenter.backgroundColor = DanButtonTheme.accentOrGreen(activity)
        rowPresenter.onActionClickedListener = OnActionClickedListener { action -> executeAction(action) }
        selector.addClassPresenter(DetailsOverviewRow::class.java, rowPresenter)
        selector.addClassPresenter(VideoDetailsOverviewRow::class.java, videoPresenter)
        selector.addClassPresenter(ListRow::class.java,
                ListRowPresenter())
        rowsAdapter = ArrayObjectAdapter(selector)
        lifecycleScope.launchWhenStarted {
            val cover = if (viewModel.media.type == MediaWrapper.TYPE_AUDIO || viewModel.media.type == MediaWrapper.TYPE_VIDEO)
                withContext(Dispatchers.IO) { AudioUtil.readCoverBitmap(viewModel.mediaItemDetails.artworkUrl, 512) }
            else if (viewModel.media.type == MediaWrapper.TYPE_ALL) {
              withContext(Dispatchers.IO) { AudioUtil.fetchCoverBitmap(viewModel.media.uri.toString(), 512) }
            } else null
            val browserFavExists = browserFavRepository.browserFavExists(viewModel.mediaItemDetails.location!!.toUri())
            val isDir = viewModel.media.type == MediaWrapper.TYPE_DIR
            val canSave = isDir && withContext(Dispatchers.IO) { FileUtils.canSave(viewModel.media) }
            if (activity.isFinishing) return@launchWhenStarted
            val isNetwork = viewModel.media.uri.scheme.isSchemeNetwork()
            val res = resources
            // Dan: mod "izolat" Liste de redare - card de playlist: DOAR cele doua actiuni discutate.
            if (playlistCardId > 0L) {
                if (cover == null) detailsOverview.imageDrawable = ContextCompat.getDrawable(activity, R.drawable.ic_default_cone)
                else detailsOverview.setImageBitmap(context, cover)
                // Dan (2026-12-10): fara Redare / Eliminare din istoric (meniul unic) - Refacere miniaturi + Reseteaza
                // Dan (2026-12-12): + "Redare de la inceput" in fata (ca la piese) - playlistul de la prima piesa, de la 0
                var k = DAN_MENU_KEY
                actionsAdapter.set(k++, Action(ID_PLAY_FROM_START.toLong(), res.getString(R.string.play_from_start)))
                // Dan (2026-12-13): "Rasfoiti parintele" imediat dupa "Redare de la inceput" - te duce direct in playlist
                // (ecranul cu piesele lui). Playlist sters -> randul nu apare.
                val pl = withContext(Dispatchers.IO) { Medialibrary.getInstance().getPlaylist(playlistCardId, org.videolan.tools.Settings.includeMissing, false) }
                if (pl != null) actionsAdapter.set(k++, Action(ID_NAVIGATE_PARENT.toLong(), res.getString(R.string.go_to_folder)))
                actionsAdapter.set(k++, Action(ID_REFRESH_THUMB.toLong(), res.getString(R.string.dan_refresh_thumbs)))
                actionsAdapter.set(k, Action(ID_RESET_PLAYLIST.toLong(), res.getString(R.string.dan_reset_remove_history)))
                adapter = rowsAdapter
                detailsOverview.actionsAdapter = actionsAdapter
                return@launchWhenStarted
            }
            if (isDir) {
                detailsOverview.imageDrawable = ContextCompat.getDrawable(activity, if (viewModel.media.uri.scheme == "file")
                    R.drawable.ic_folder_big
                else
                    R.drawable.ic_network_big)
                detailsOverview.isImageScaleUpAllowed = true
                // Dan (2026-12-19): "Incarcare dosar" scos (facea exact ce face OK pe folder)
                // Hide on drive/storage roots (whole partition or whole internal/external storage) -
                // only real folders below a drive should offer "add to playlist" (avoids enumerating
                // an entire drive's worth of files).
                val isDriveRoot = if (isNetwork) {
                    viewModel.media.uri.pathSegments.size <= 1
                } else {
                    val path = viewModel.media.uri.path
                    path == AndroidDevices.EXTERNAL_PUBLIC_DIRECTORY || AndroidDevices.externalStorageDirectories.contains(path)
                }
                if (!isDriveRoot) actionsAdapter.set(ID_PLAYLIST, Action(ID_PLAYLIST.toLong(), res.getString(R.string.add_to_playlist)))
                // Dan (2026-12-20): pe cardul unui server salvat - "Adauga la favorite" (il pune pe Home), nu "Elimina";
                // odata pus pe Home, randul dispare (se scoate de pe Home cu apasare lunga pe buton)
                danSavedServer = browserFavExists && isNetwork && org.videolan.vlc.util.DanNetworkServers.isServerUri(activity, viewModel.media.uri)
                if (danSavedServer) {
                    if (canSave && !org.videolan.vlc.util.DanNetworkServers.isOnHome(activity, viewModel.media.uri)) actionsAdapter.set(ID_FAVORITE, actionAdd)
                    actionsAdapter.set(ID_DAN_SERVER_DELETE, Action(ID_DAN_SERVER_DELETE.toLong(), res.getString(R.string.dan_server_delete)))
                } else if (canSave) actionsAdapter.set(ID_FAVORITE, if (browserFavExists) actionDelete else actionAdd)
                if (isDir && isNetwork && browserFavExists) actionsAdapter.set(ID_FAVORITE_EDIT, actionEdit)
                // Dan (2026-12-19): "Deschide ca DVD" - prima optiune, doar daca folderul are format DVD (verificare
                // rapida in fundal, meniul nu asteapta; folder fara DVD sau listare prea lunga -> optiunea nu apare)
                val folderUri = viewModel.media.uri
                lifecycleScope.launch {
                    val dvd = org.videolan.vlc.util.DanDvdFolder.detect(activity, folderUri) ?: return@launch
                    if (!isAdded) return@launch
                    danDvd = dvd
                    actionsAdapter.set(ID_OPEN_DVD, Action(ID_OPEN_DVD.toLong(), getString(R.string.dan_open_as_dvd)))
                }
            } else {
                // Dan (2026-12-10): MENIUL UNIC al apasarii lungi - IDENTIC in tot programul (History, file manager,
                // playlist; local = retea): Redare de la inceput · [audio: Asculta] · Adaugare la playlist ·
                // Rasfoiti parintele · Refacere miniaturi · Reseteaza. Scoase: Redare, Eliminare din istoric
                // (Reseteaza scoate si din istoric), Sterge, Descarca subtitrari.
                val t = viewModel.media.type
                // Dan (2026-12-20): .svg / .json - DOAR "Wallpaper" + "Rasfoiti parintele" (nu se deschid, nu au miniatura)
                if (TvUtil.danWallpaperOnly(viewModel.media)) {
                    var w = DAN_MENU_KEY
                    actionsAdapter.set(w++, Action(ID_SET_WALLPAPER.toLong(), res.getString(R.string.wallpaper)))
                    if (viewModel.media.uri.retrieveParent() != null) actionsAdapter.set(w, Action(ID_NAVIGATE_PARENT.toLong(), res.getString(R.string.go_to_folder)))
                    adapter = rowsAdapter
                    detailsOverview.actionsAdapter = actionsAdapter
                    return@launchWhenStarted
                }
                if (t == MediaWrapper.TYPE_AUDIO || t == MediaWrapper.TYPE_VIDEO || t == MediaWrapper.TYPE_ALL) {
                    if (cover == null) detailsOverview.imageDrawable = ContextCompat.getDrawable(activity, R.drawable.ic_default_cone)
                    else {
                        detailsOverview.setImageBitmap(context, cover)
                        if (t == MediaWrapper.TYPE_ALL) loadBackdrop(null, cover)
                    }
                } else if (fromHistory) detailsOverview.imageDrawable = ContextCompat.getDrawable(activity, R.drawable.ic_default_cone)
                var k = DAN_MENU_KEY
                // Dan (2026-12-19): la poze FARA "Redare de la inceput" si FARA "Adauga la playlist"; in locul lor "Wallpaper"
                // (pune poza ca wallpaper). Video / audio - neschimbate.
                val danImage = danIsWallpaperImage(viewModel.media)
                if (danImage) actionsAdapter.set(k++, Action(ID_SET_WALLPAPER.toLong(), res.getString(R.string.wallpaper)))
                else actionsAdapter.set(k++, Action(ID_PLAY_FROM_START.toLong(), res.getString(R.string.play_from_start)))
                if (t == MediaWrapper.TYPE_AUDIO) actionsAdapter.set(k++, Action(ID_LISTEN.toLong(), res.getString(R.string.listen)))
                if (!danImage) actionsAdapter.set(k++, Action(ID_PLAYLIST.toLong(), res.getString(R.string.add_to_playlist)))
                // Dan (2026-12-24): stream -> "Rasfoiti parintele" = playlistul care il contine (fara playlist -> randul nu apare)
                if (danIsStream(viewModel.media)) {
                    danStreamPlaylistId = withContext(Dispatchers.IO) { danPlaylistContaining(viewModel.media) }
                    if (danStreamPlaylistId > 0L) actionsAdapter.set(k++, Action(ID_NAVIGATE_PARENT.toLong(), res.getString(R.string.go_to_folder)))
                } else if (viewModel.media.uri.retrieveParent() != null) actionsAdapter.set(k++, Action(ID_NAVIGATE_PARENT.toLong(), res.getString(R.string.go_to_folder)))
                actionsAdapter.set(k++, Action(ID_REFRESH_THUMB.toLong(), res.getString(R.string.dan_refresh_thumbs)))
                actionsAdapter.set(k, Action(ID_RESET_MEDIA.toLong(), res.getString(R.string.dan_reset_remove_history)))
            }
            adapter = rowsAdapter
            detailsOverview.actionsAdapter = actionsAdapter
            //    updateMetadata(mediaMetadataModel.updateLiveData.value)
        }
    }

    /* Dan (2026-12-19): "Refacere miniaturi" din file manager / playlist pe un fisier NEREDAT (fara numar in biblioteca) -
     * fisierul trece in biblioteca exact ca la redare (addMedia, ca PlaylistManager), dar FARA istoric (nu se marcheaza
     * redat, nu primeste pozitie): ca un fisier redat si scos din istoric. Apoi refacerea merge ca in History. La o redare
     * ulterioara, History isi poate pune miniatura lui. Pe firul IO. */
    /** Dan (2026-12-24): playlistul (primul) in care e streamul; 0 = in niciunul. Fara adaugare in biblioteca. */
    private var danStreamPlaylistId = 0L

    private fun danIsStream(mw: MediaWrapper): Boolean =
        mw.uri?.scheme?.lowercase() in setOf("http", "https", "rtsp", "rtmp", "rtp", "udp", "mms", "mmsh")

    private fun danPlaylistContaining(mw: MediaWrapper): Long {
        val ml = Medialibrary.getInstance()
        val id = mw.id.takeIf { it > 0L } ?: try { mw.uri?.let { ml.getMedia(it) }?.id ?: 0L } catch (e: Exception) { 0L }
        if (id <= 0L) return 0L
        val lists = try { ml.getPlaylists(org.videolan.medialibrary.interfaces.media.Playlist.Type.All, false) } catch (e: Exception) { null } ?: return 0L
        for (pl in lists) {
            val ids = try { pl.getTracksLight(true, false)?.getOrNull(0) as? LongArray } catch (e: Throwable) { null }
                    ?: try { pl.tracks.map { it.id }.toLongArray() } catch (e: Throwable) { null } ?: continue
            if (id in ids) return pl.id
        }
        return 0L
    }

    @androidx.annotation.WorkerThread
    private fun danLibraryMedia(mw: MediaWrapper): MediaWrapper? {
        if (mw.id > 0L) return mw
        val ml = Medialibrary.getInstance()
        val uri = mw.uri ?: return null
        return try { ml.getMedia(uri)?.takeIf { it.id > 0L } ?: ml.addMedia(uri.toString(), mw.length) } catch (e: Exception) { null }
    }

    /* Dan (2026-12-19): "Refacere miniaturi" pe o poza - fara alegere de cadre: miniatura se reface direct din poza
     * (recitita), pusa ca la alegere (History daca are card + miniatura din file manager / liste). */
    private fun danRefreshImageThumb() {
        val m0 = viewModel.media
        AppScope.launch(Dispatchers.IO) {
            val m = danLibraryMedia(m0) ?: return@launch
            val w = org.videolan.vlc.util.DanHistoryThumbs.width()
            val uri = m.uri ?: return@launch
            val bmp = if (uri.scheme == "file") uri.path?.let { org.videolan.vlc.util.ThumbnailsProvider.decodeScaled(it, w) }
                      else org.videolan.vlc.util.ThumbnailsProvider.danNetworkImageForHistory(m, w)
            if (bmp != null) org.videolan.vlc.util.DanHistoryThumbs.applyChosen(m, bmp)
        }
        requireActivity().finish()
    }

    /* Dan (2026-12-19): poza (aceleasi terminatii ca OK in file manager, plus svg - wallpaper-ul stie si svg). */
    private fun danIsWallpaperImage(mw: MediaWrapper): Boolean {
        val ext = (mw.uri?.lastPathSegment ?: mw.title ?: "").substringAfterLast('.', "").lowercase()
        return ext in org.videolan.vlc.gui.helpers.DAN_IMAGE_EXTENSIONS || ext in org.videolan.vlc.gui.helpers.DAN_WALLPAPER_ONLY_EXTENSIONS
    }

    /* Dan (2026-12-19): "Wallpaper" din meniul pozei - acelasi drum ca alegerea din Home (DanWallpaper.importFrom).
     * Poza din retea se aduce intai local prin VLC (ca file manager-ul mic, dan_picker). Reusit -> meniul se inchide;
     * nerecunoscut -> mesajul existent, wallpaper-ul vechi ramane. */
    private fun danSetWallpaper() {
        val app = requireContext().applicationContext
        val mw = viewModel.media
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    val scheme = mw.uri?.scheme
                    val uri = if (scheme == "file" || scheme == "content") mw.uri else {
                        val libVlc = org.videolan.resources.VLCInstance.getInstance(app) as? org.videolan.libvlc.LibVLC
                        val dir = java.io.File(app.cacheDir, "dan_picker").apply { deleteRecursively(); mkdirs() }
                        val name = (mw.uri?.lastPathSegment ?: "poza").substringAfterLast('/').ifEmpty { "poza" }
                        val dst = java.io.File(dir, name)
                        if (libVlc != null && libVlc.fetchToFile(mw.location, dst.absolutePath, 64L * 1024 * 1024) && dst.length() > 0)
                            android.net.Uri.fromFile(dst) else null
                    }
                    uri != null && DanWallpaper.importFrom(app, uri)
                } catch (e: Exception) { false }
            }
            if (ok) activity?.finish()
            else Toast.makeText(app, org.videolan.resources.R.string.dan_wallpaper_unsupported, Toast.LENGTH_LONG).show()
        }
    }

    private fun delete() {
        val dialog = ConfirmDeleteDialog.newInstance(arrayListOf(viewModel.media))
        dialog.show(requireActivity().supportFragmentManager, ConfirmDeleteDialog::class.simpleName)
    }
}

class MediaItemDetailsModel(context: Application) : AndroidViewModel(context), CoroutineScope by MainScope() {
    lateinit var mediaItemDetails: MediaItemDetails
    lateinit var media: MediaWrapper
    var mediaStarted = false
    private val repository = BrowserFavRepository.getInstance(context)
    // Triggered when the current BrowserFav is updated to be able to relaunch the whole activity
    val browserFavUpdated: MediatorLiveData<MediaWrapper> = MediatorLiveData()
    private val oldList = ArrayList<MediaWrapper>()
    var listenForNetworkFav = false

    @OptIn(ObsoleteCoroutinesApi::class)
    private val updateActor = actor<MediaWrapper>(capacity = Channel.CONFLATED) {
        for (entry in channel) {
            browserFavUpdated.value = entry
        }
    }

    init {
        browserFavUpdated.addSource(repository.networkFavs.asLiveData()) { favList ->
            val convertFavorites = convertFavorites(favList)
            if (oldList.isEmpty()) oldList.addAll(convertFavorites)
            if (listenForNetworkFav)
                convertFavorites.forEach { media ->
                    if (oldList.none { it.uri == media.uri && it.title == media.title }) {
                        oldList.clear()
                        oldList.addAll(convertFavorites)
                        // we convert this new entry to a [MediaWrapper] and re-launch the activity with this new item
                        listenForNetworkFav = false
                       updateActor.trySend(media)
                    }
                }
        }
    }
}

class VideoDetailsOverviewRow(val item: MediaMetadata) : DetailsOverviewRow(item)
