/*
 * *************************************************************************
 *  MainTvModel.kt
 * **************************************************************************
 *  Copyright © 2019 VLC authors and VideoLAN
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
 *  ***************************************************************************
 */

package org.videolan.television.viewmodel

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.asLiveData
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.ObsoleteCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.actor
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.videolan.medialibrary.EventTools
import org.videolan.medialibrary.MLServiceLocator
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.medialibrary.interfaces.media.Playlist
import org.videolan.medialibrary.media.DummyItem
import org.videolan.medialibrary.media.MediaLibraryItem
import org.videolan.moviepedia.database.models.MediaMetadataWithImages
import org.videolan.moviepedia.repository.MediaMetadataRepository
import org.videolan.resources.AndroidDevices
import org.videolan.resources.AppContextProvider
import org.videolan.resources.CATEGORY_ALBUMS
import org.videolan.resources.CATEGORY_ARTISTS
import org.videolan.resources.CATEGORY_GENRES
import org.videolan.resources.CATEGORY_NOW_PLAYING
import org.videolan.resources.CATEGORY_NOW_PLAYING_PIP
import org.videolan.resources.CATEGORY_SONGS
import org.videolan.resources.FAVORITE_TITLE
import org.videolan.resources.HEADER_DIRECTORIES
import org.videolan.resources.HEADER_MOVIES
import org.videolan.resources.HEADER_NETWORK
import org.videolan.resources.HEADER_PERMISSION
import org.videolan.resources.HEADER_PLAYLISTS
import org.videolan.resources.HEADER_SERVER
import org.videolan.resources.HEADER_STREAM
import org.videolan.resources.HEADER_TV_SHOW
import org.videolan.resources.HEADER_VIDEO
import org.videolan.resources.util.getFromMl
import org.videolan.television.ui.FAVORITE_FLAG
import org.videolan.television.ui.MainTvActivity
import org.videolan.television.ui.NowPlayingDelegate
import org.videolan.television.ui.audioplayer.AudioPlayerActivity
import org.videolan.television.ui.browser.TVActivity
import org.videolan.television.ui.browser.VerticalGridActivity
import org.videolan.television.util.PersistentRowCache
import org.videolan.tools.KEY_HISTORY_MAX_ITEMS
import org.videolan.tools.NetworkMonitor
import org.videolan.tools.PLAYBACK_HISTORY
import org.videolan.tools.Settings
import org.videolan.tools.getContextWithLocale
import org.videolan.vlc.ExternalMonitor
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.R
import org.videolan.vlc.gui.DialogActivity
import org.videolan.vlc.gui.helpers.hf.StoragePermissionsDelegate.Companion.askStoragePermission
import org.videolan.vlc.media.MediaUtils
import org.videolan.vlc.media.PlaylistManager
import org.videolan.vlc.mediadb.models.BrowserFav
import org.videolan.vlc.repository.BrowserFavRepository
import org.videolan.vlc.repository.DirectoryRepository
import org.videolan.vlc.util.Permissions
import org.videolan.vlc.util.convertFavorites
import org.videolan.vlc.util.scanAllowed

private const val NUM_ITEMS_PREVIEW = 5
private const val TAG = "MainTvModel"

/**
 * Reprezentare minimală a unui playlist, folosită STRICT pentru placeholder-ul afișat din
 * PersistentRowCache la pornire rece, înainte ca Medialibrary să confirme playlisturile
 * reale (obiectul nativ Playlist nu poate fi construit fără Medialibrary pornită).
 */
data class PlaylistSnapshot(val id: Long, val title: String)

class MainTvModel(app: Application) : AndroidViewModel(app), Medialibrary.OnMedialibraryReadyListener,
        Medialibrary.OnDeviceChangeListener, Medialibrary.HistoryCb {

    init { if (org.videolan.tools.DanDiag.ENABLED) android.util.Log.d("DIAG_FAV", "MainTvModel creat") }

    val context = getApplication<Application>().getContextWithLocale(AppContextProvider.locale)
    private val medialibrary = Medialibrary.getInstance()
    private val networkMonitor = NetworkMonitor.getInstance(context)
    val settings = Settings.getInstance(context)
    private val showInternalStorage = AndroidDevices.showInternalStorage()
    private val browserFavRepository = BrowserFavRepository.getInstance(context)
    private val mediaMetadataRepository = MediaMetadataRepository.getInstance(context)
    private var updatedFavoriteList: List<MediaWrapper> = listOf()
    var favoritesLoaded = false
        private set

    // Dan (2026-09-26): true imediat ce cache-urile persistente au fost citite, la crearea
    // modelului - fie că aveau conținut, fie că erau goale. E semnalul "se poate desena rândul
    // acum", separat de favoritesLoaded, care înseamnă "Room a confirmat favoritele".
    var initialCacheRead = false
        private set
    // Ultima listă BROWSER_FAV brută (neverificată) pe baza căreia s-a publicat starea curentă -
    // fie din FavoritesDisplayCache la pornire, fie dintr-o emisie anterioară Room. Comparată
    // direct (BrowserFav e data class) cu fiecare emisie nouă Room, ca să nu se reconstruiască
    // rândul când lista chiar nu s-a schimbat.
    private var lastPublishedFavRaw: List<BrowserFav> = emptyList()
    var showHistory = false
        private set

    // Playlisturi: aceeași strategie ca la Favorite, dar sursa reală e Medialibrary (nativ), nu
    // Room - un obiect Playlist real NU poate fi construit fără Medialibrary pornită, deci
    // placeholder-ul din cache e o listă separată (playlistPlaceholders), nu e amestecat cu
    // `playlist` (care conține mereu doar obiecte Playlist reale, confirmate).
    var playlistsLoaded = false
        private set
    private var lastPublishedPlaylistRaw: List<PlaylistSnapshot> = emptyList()
    val playlistPlaceholders: LiveData<List<PlaylistSnapshot>> = MutableLiveData()
    // Cerere de deschidere amânată: userul a apăsat pe un placeholder de playlist înainte ca
    // Medialibrary să confirme - se execută automat, o singură dată, imediat ce playlistul cu
    // acest id apare în răspunsul real (updatePlaylists()).
    private var pendingPlaylistOpen: Pair<Long, FragmentActivity>? = null

    // Cache-uri de AFIȘARE (PersistentRowCache) - accelerator strict pentru randarea inițială la
    // pornire rece; Room/Medialibrary rămân singurele surse de adevăr, vezi favObserver/updatePlaylists().
    private val favoritesCache = PersistentRowCache<BrowserFav>(
        context = context,
        cacheKey = "favorites",
        serialize = { fav ->
            JSONObject().apply {
                put("uri", fav.uri.toString())
                put("type", fav.type)
                put("title", fav.title)
                put("icon_url", fav.iconUrl)
            }
        },
        deserialize = { obj ->
            BrowserFav(
                uri = Uri.parse(obj.getString("uri")),
                type = obj.getInt("type"),
                title = obj.getString("title"),
                iconUrl = if (obj.isNull("icon_url")) null else obj.getString("icon_url")
            )
        }
    )
    private val playlistCache = PersistentRowCache<PlaylistSnapshot>(
        context = context,
        cacheKey = "playlists",
        serialize = { snap -> JSONObject().apply { put("id", snap.id); put("title", snap.title) } },
        deserialize = { obj -> PlaylistSnapshot(obj.getLong("id"), obj.getString("title")) }
    )

    // Mapare STRICT pentru afișarea din favoritesCache (pornire rece, înainte ca Room să
    // răspundă) - identică structural cu org.videolan.vlc.util.convertFavorites(), dar FĂRĂ
    // filtrul File.exists(): cache-ul n-are voie să fie folosit pentru verificarea existenței
    // (cerință explicită) - doar Room/convertFavorites() verifică. Duplicat intenționat aici (nu
    // în Browserutils.kt) ca să nu se atingă mecanismul folosit și de alte ecrane.
    private fun mapCachedFavorites(list: List<BrowserFav>): List<MediaWrapper> = list.filter { org.videolan.vlc.util.DanNetworkServers.showOnHome(context, it) }.map { (uri, _, title, iconUrl) ->
        MLServiceLocator.getAbstractMediaWrapper(uri).apply {
            setDisplayTitle(Uri.decode(title))
            type = MediaWrapper.TYPE_DIR
            iconUrl?.let { artworkURL = Uri.decode(it) }
            setStateFlags(MediaLibraryItem.FLAG_FAVORITE)
        }
    }

    // Apelat de UI când userul selectează un placeholder de playlist (încă neconfirmat de
    // Medialibrary) - amână deschiderea până când playlistul real cu acest id devine disponibil,
    // în loc să nu facă nimic la apăsare.
    fun requestOpenPlaylist(id: Long, activity: FragmentActivity) {
        // Apasari repetate rapide pe acelasi playlist (inainte ca prima cerere sa se rezolve)
        // porneau cate o coroutine updatePlaylists() separata pentru fiecare apasare; daca mai
        // multe rulau concurent (fiecare asteptand propriul getFromMl), toate gaseau acelasi
        // pendingPlaylistOpen nenul si apelau open() de mai multe ori - playlistul se deschidea
        // de mai multe ori. Daca exista deja o cerere in curs pentru ACELASI id, ignora cererea
        // noua in loc sa porneasca inca o coroutine.
        if (pendingPlaylistOpen?.first == id) return
        pendingPlaylistOpen = id to activity
        updatePlaylists()
    }

    private var danLastHomeKey: Set<String> = emptySet()

    fun deleteFavorite(uri: Uri) = viewModelScope.launch {
        // Dan (2026-12-20): un server pus pe Home se scoate doar de pe Home - serverul ramane in "Retea locala"
        if (org.videolan.vlc.util.DanNetworkServers.isOnHome(context, uri) && withContext(Dispatchers.IO) { browserFavRepository.isFavNetwork(uri) } &&
                org.videolan.vlc.util.DanNetworkServers.isServerUri(context, uri)) {
            org.videolan.vlc.util.DanNetworkServers.setOnHome(context, uri, false)
            updatedFavoriteList = updatedFavoriteList.filterNot { it.uri == uri }
            danLastHomeKey = org.videolan.vlc.util.DanNetworkServers.homeKey(context)
            updateActor.trySend(Unit)
            return@launch
        }
        browserFavRepository.deleteBrowserFav(uri)
        updateActor.trySend(Unit)
    }

    fun deletePlaylist(playlist: Playlist) = viewModelScope.launch {
        withContext(Dispatchers.IO) { playlist.delete() }
        org.videolan.vlc.media.MediaUtils.danPlaylistDeleted(playlist.id)
        updatePlaylists()
    }
    // LiveData
    private val favorites: LiveData<List<BrowserFav>> = browserFavRepository.getFavDao().asLiveData(viewModelScope.coroutineContext)
    val nowPlaying: LiveData<List<MediaLibraryItem>> = MutableLiveData()
    val videos: LiveData<List<MediaLibraryItem>> = MutableLiveData()
    val audioCategories: LiveData<List<MediaLibraryItem>> = MutableLiveData()
    val favoritesList: LiveData<List<MediaLibraryItem>> = MutableLiveData()
    val browsers: LiveData<List<MediaLibraryItem>> = MutableLiveData()
    val history: LiveData<List<MediaWrapper>> = MutableLiveData()
    // Dan: mod "izolat" Liste de redare - snapshot al markerelor "<playlistId>|<nume>" (cheie =
    // media.id), calculat pe firul ML in updateHistory() ODATA cu lista, ca DanTvFragment sa nu
    // apeleze getMetaString (query DB live) din adapter/diff. Reimprospatat la fiecare updateHistory.
    var historyPlaylistMarkers: Map<Long, String> = emptyMap()
        private set
    // Dan: pentru fiecare card sintetic de playlist (cheie = media.id a sinteticei) -> prima piesa
    // a playlistului, folosita DOAR pentru imaginea cardului (sintetica nu are thumbnail propriu).
    var historyPlaylistFirstTrack: Map<Long, MediaWrapper> = emptyMap()
        private set
    val playlist: LiveData<List<MediaLibraryItem>> = MutableLiveData()
    val recentlyPlayed: MediatorLiveData<List<MediaMetadataWithImages>> = MediatorLiveData()
    val recentlyAdded: MediatorLiveData<List<MediaMetadataWithImages>> = MediatorLiveData()

    private val nowPlayingDelegate = NowPlayingDelegate(this)

    @OptIn(ObsoleteCoroutinesApi::class)
    private val updateActor = viewModelScope.actor<Unit>(capacity = Channel.CONFLATED) {
        for (action in channel) updateBrowsers()
    }

    @OptIn(ObsoleteCoroutinesApi::class)
    private val historyActor = viewModelScope.actor<Unit>(capacity = Channel.CONFLATED) {
        for (action in channel) setHistory()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val favObserver = Observer<List<BrowserFav>> { list ->
        // convertFavorites() face File.exists() (I/O de disc) + MLServiceLocator.getAbstractMediaWrapper()
        // (alocare obiect nativ) per favorit - mutat pe IO ca să nu mai blocheze Main-ul; ordinea e
        // garantată de execuția secvențială în coroutină: updatedFavoriteList e complet scris înainte
        // de trySend().
        if (org.videolan.tools.DanDiag.ENABLED) android.util.Log.d("DIAG_FAV", "favorites Flow emitted, count=${list.size}")
        viewModelScope.launch(Dispatchers.IO) {
            // Room e mereu sursa de adevăr. Dacă am publicat deja starea asta exactă (din cache
            // sau dintr-o emisie Room anterioară), nu reconstruim nimic. Prima emisie Room
            // (favoritesLoaded încă false - niciun cache utilizabil) publică mereu, ca să
            // deschidă gate-ul din updateBrowsers() chiar și cu 0 favorite.
            if (favoritesLoaded && list == lastPublishedFavRaw && org.videolan.vlc.util.DanNetworkServers.homeKey(context) == danLastHomeKey) {
                if (org.videolan.tools.DanDiag.ENABLED) android.util.Log.d("DIAG_FAV", "Room: neschimbat față de starea afișată, fără reconstruire")
                return@launch
            }
            // Dan (2026-12-20): serverele adaugate nu mai apar pe Home - doar in "Retea locala"
            updatedFavoriteList = convertFavorites(list.filter { org.videolan.vlc.util.DanNetworkServers.showOnHome(context, it) })
            danLastHomeKey = org.videolan.vlc.util.DanNetworkServers.homeKey(context)
            lastPublishedFavRaw = list
            favoritesLoaded = true
            favoritesCache.write(list)
            if (org.videolan.tools.DanDiag.ENABLED) android.util.Log.d("DIAG_FAV", "Room: publicare + cache actualizat, count=${updatedFavoriteList.size}")
            if (!updateActor.isClosedForSend) updateActor.trySend(Unit)
        }
    }

    private val playerObserver = Observer<Boolean> { updateAudioCategories() }

    private val videoObserver = Observer<Any> { updateVideos() }

    // Dan: cand thumbnail-ul unei piese devine gata (EventTools.thumbReady - LiveData normala,
    // separata de lastThumb care e SingleEvent si e deja consumata de TvChannels), reimprospata
    // randul de istoric DOAR daca piesa e in randul curent - altfel cardul ramane gol pana cand
    // userul iese si reintra in ecran. Actorul e CONFLATED, deci rafalele dintr-un scan se comaseaza.
    private val thumbReadyObserver = Observer<MediaWrapper?> { m ->
        if (m == null) return@Observer
        var shouldRefresh = history.value?.any { it.id == m.id } == true
        // Dan: piesa-sursa a imaginii unui card de playlist izolat e SUPRIMATA din istoric (nu are
        // intrare proprie cat timp nu e decuplata) - verificarea de mai sus n-o prinde niciodata.
        // Verificam explicit daca thumbnail-ul ei tocmai aparut era asteptat de vreun card de
        // playlist izolat afisat acum, ca sa-i cream abia acum copia proprie (maybeCaptureSyntheticThumbnail).
        historyPlaylistMarkers.values.forEach { raw ->
            val pid = raw.substringBefore('|').toLongOrNull()?.takeIf { it > 0L } ?: return@forEach
            if (PlaylistManager.pendingThumbSourceMediaId(pid) == m.id) {
                PlaylistManager.maybeCaptureSyntheticThumbnail(pid, m)
                shouldRefresh = true
            }
        }
        if (shouldRefresh && !historyActor.isClosedForSend) historyActor.trySend(Unit)
    }

    init {
        medialibrary.addOnMedialibraryReadyListener(this)
        medialibrary.addOnDeviceChangeListener(this)
        // Dan: refresh "push" al randului de istoric de pe Home. Nativul emite onHistoryChanged la
        // markAsPlayed / setLastTime / removeFromHistory; fara asta randul se reimprospata doar la
        // onResume / cand coada de fundal a ML devine idle.
        medialibrary.addHistoryCb(this)
        EventTools.getInstance().thumbReady.observeForever(thumbReadyObserver)
        // Afișare inițială din cache-ul de disc (PersistentRowCache), înainte ca sursa reală să
        // apuce să răspundă - doar accelerator de afișare, nu condiție: dacă cache-ul e gol/lipsă/
        // corupt, gate-urile rămân închise și primul răspuns real (mai jos) le deschide normal,
        // ca înainte. Room/Medialibrary rămân singurele surse de adevăr.
        val cachedFavorites = favoritesCache.read()
        if (cachedFavorites.isNotEmpty()) {
            updatedFavoriteList = mapCachedFavorites(cachedFavorites)
            lastPublishedFavRaw = cachedFavorites
            favoritesLoaded = true
            if (org.videolan.tools.DanDiag.ENABLED) android.util.Log.d("DIAG_FAV", "Cache: afișare inițială Favorite din SharedPreferences, count=${updatedFavoriteList.size}")
            if (!updateActor.isClosedForSend) updateActor.trySend(Unit)
        }
        val cachedPlaylists = playlistCache.read()
        if (cachedPlaylists.isNotEmpty()) {
            lastPublishedPlaylistRaw = cachedPlaylists
            (playlistPlaceholders as MutableLiveData).value = cachedPlaylists
            if (org.videolan.tools.DanDiag.ENABLED) android.util.Log.d("DIAG_FAV", "Cache: afișare inițială Playlisturi din SharedPreferences, count=${cachedPlaylists.size}")
        }
        // Dan (2026-09-26): cache-ul a fost CITIT - indiferent dacă avea ceva în el sau nu.
        // Distincția contează: `favoritesLoaded` devine true din cache doar când există favorite,
        // așa că un utilizator cu ZERO favorite nu deschidea niciodată calea instantanee, iar
        // ecranul principal aștepta degeaba răspunsul Room (măsurat pe Streamer: 400 ms, cu
        // playlisturile deja citite din cache la milisecunda 12). Un cache gol e tot un răspuns:
        // "ultima oară nu erau favorite", deci se poate desena imediat.
        initialCacheRead = true
        // Dan (2026-09-26): randul de istoric porneste cu ce stia ecranul anterior, ca sa nu mai
        // existe jumatatea de secunda de rand gol la intrarea in Plus. Se inlocuieste singur cand
        // vine raspunsul real al bibliotecii - vezi lastHistorySnapshot.
        lastHistorySnapshot?.let { snapshot ->
            historyPlaylistMarkers = lastHistoryMarkers
            (history as MutableLiveData).value = snapshot
        }
        favorites.observeForever(favObserver)
        networkMonitor.connectionFlow.onEach { updateActor.trySend(Unit) }.launchIn(viewModelScope)
        ExternalMonitor.storageEvents.onEach { updateActor.trySend(Unit) }.launchIn(viewModelScope)
        PlaylistManager.showAudioPlayer.observeForever(playerObserver)
        mediaMetadataRepository.getAllLive().observeForever(videoObserver)
    }

    fun refresh() = viewModelScope.launch {
        updateNowPlaying()
        updateVideos()
        updateRecentlyPlayed()
        updateRecentlyAdded()
        updateAudioCategories()
        historyActor.trySend(Unit)
        updateActor.trySend(Unit)
        updatePlaylists()
    }

    private suspend fun setHistory() {
        if (!medialibrary.isStarted) return
        val historyEnabled = settings.getBoolean(PLAYBACK_HISTORY, true)
        showHistory = historyEnabled
        if (!historyEnabled) (history as MutableLiveData).value = emptyList()
        else updateHistory()
    }

    suspend fun updateHistory() {
        if (!showHistory) return
        // Implicit 50 (aceeasi constanta ca meniul - PlusMenuController.HISTORY_MAX_ITEMS_DEFAULT, presetul
        // din meniul Carduri) - limita nativă absolută (Medialibrary) rămâne 100, indiferent ce
        // alege userul din meniu/dialogul "Altul".
        val maxItems = settings.getInt(KEY_HISTORY_MAX_ITEMS, org.videolan.television.ui.PlusMenuController.HISTORY_MAX_ITEMS_DEFAULT)   // Dan (2026-12-12): aceeasi valoare ca meniul (50)
        val list = context.getFromMl { history(Medialibrary.HISTORY_TYPE_GLOBAL).toMutableList() }.take(maxItems)   // Dan (2026-12-24): GLOBAL (local + streamuri) - "Adauga in istoric" pe un stream apare in History
        // Dan: mod "izolat" Liste de redare - citeste markerele acum, pe firul ML, nu din adapter.
        // NIMIC altceva aici (fara getPlaylist/getPagedTracks per item) - updateHistory se apeleaza
        // des si serializeaza in spatele ML-ului ocupat -> "scaneaza la infinit".
        historyPlaylistMarkers = withContext(Dispatchers.IO) {
            list.filter { it.id != 0L }.mapNotNull { m ->
                m.getMetaString(MediaWrapper.META_APPLICATION_SPECIFIC)?.takeIf { it.contains('|') }?.let { m.id to it }
            }.toMap()
        }
        // Dan (2026-09-26): vezi lastHistorySnapshot - de aici se alimenteaza urmatorul ecran.
        lastHistorySnapshot = list
        lastHistoryMarkers = historyPlaylistMarkers
        (history as MutableLiveData).value = list
    }

    private fun updateVideos() = viewModelScope.launch {
        if (!Permissions.canReadStorage(context)) {
            (videos as MutableLiveData).value =
                listOf(DummyItem(HEADER_PERMISSION, context.getString(R.string.permission_media), context.getString(R.string.permission_ask_again)))
            return@launch
        }
        val allMovies = withContext(Dispatchers.IO) { mediaMetadataRepository.getMovieCount() }
        val allTvshows = withContext(Dispatchers.IO) { mediaMetadataRepository.getTvshowsCount() }
        val videoNb = context.getFromMl { videoCount }
        context.getFromMl {
            getPagedVideos(Medialibrary.SORT_INSERTIONDATE, true, true, false, NUM_ITEMS_PREVIEW, 0)
        }.let {
            (videos as MutableLiveData).value = mutableListOf<MediaLibraryItem>().apply {
                add(DummyItem(HEADER_VIDEO, context.getString(R.string.videos_all), context.resources.getQuantityString(R.plurals.videos_quantity, videoNb, videoNb)))
                if (allMovies > 0) {
                    add(DummyItem(HEADER_MOVIES, context.getString(R.string.header_movies), context.resources.getQuantityString(R.plurals.movies_quantity, allMovies, allMovies)))
                }
                if (allTvshows > 0) {
                    add(DummyItem(HEADER_TV_SHOW, context.getString(R.string.header_tvshows), context.resources.getQuantityString(R.plurals.tvshow_quantity, allTvshows, allTvshows)))
                }
                addAll(it)
            }
        }
    }

    private fun updateRecentlyPlayed() = viewModelScope.launch {
        // Dan: exclude cardurile sintetice de playlist izolat.
        val history = context.getFromMl { history(Medialibrary.HISTORY_TYPE_LOCAL).toMutableList() }
            .filter { !PlaylistManager.isSyntheticPlaylistCard(it.uri) }.toMutableList()
        recentlyPlayed.addSource(withContext(Dispatchers.IO) { mediaMetadataRepository.getByIds(history.map { it.id }) }) {
            recentlyPlayed.value = it.sortedBy { history.indexOf(history.find { media -> media.id == it.metadata.mlId }) }
        }

    }

    private fun updateRecentlyAdded() = viewModelScope.launch {
        recentlyAdded.addSource(withContext(Dispatchers.IO) { mediaMetadataRepository.getRecentlyAdded() }) {
            recentlyAdded.value = it
        }

    }

    fun updateNowPlaying() = viewModelScope.launch {
        val list = mutableListOf<MediaLibraryItem>()
        PlaybackService.instance?.takeIf { it.isPlaying }?.run {
            currentMediaWrapper?.let {
                if (this.playlistManager.player.isVideoPlaying())
                    DummyItem(CATEGORY_NOW_PLAYING_PIP, it.title, it.artistName).apply { setArtWork(coverArt) }
                else
                    DummyItem(CATEGORY_NOW_PLAYING, it.title, it.artistName).apply { setArtWork(coverArt) }
            }
        }?.let { list.add(0, it) }
        (nowPlaying as MutableLiveData).value = list
    }

    private fun updatePlaylists() = viewModelScope.launch {
        val realPlaylists = context.getFromMl {
            getPagedPlaylists(Playlist.Type.All, Medialibrary.SORT_INSERTIONDATE, true, true, false, 50, 0)
        }
        // Rezolvă orice deschidere amânată (userul a apăsat pe un placeholder înainte ca
        // Medialibrary să confirme) - indiferent dacă lista în ansamblu s-a schimbat sau nu.
        pendingPlaylistOpen?.let { (id, activity) ->
            realPlaylists.find { it.id == id }?.let { match ->
                pendingPlaylistOpen = null
                open(activity, match)
            }
        }
        val snapshot = realPlaylists.map { PlaylistSnapshot(it.id, it.title) }
        // Medialibrary e mereu sursa de adevăr. Dacă am publicat deja starea asta exactă (din
        // cache sau dintr-o confirmare anterioară), nu reconstruim nimic. Prima confirmare reală
        // (playlistsLoaded încă false) publică mereu, ca să treacă de la placeholder-e la lista
        // reală chiar și cu 0 playlisturi.
        if (playlistsLoaded && snapshot == lastPublishedPlaylistRaw) {
            if (org.videolan.tools.DanDiag.ENABLED) android.util.Log.d("DIAG_FAV", "Playlists: neschimbat față de starea afișată, fără reconstruire")
            return@launch
        }
        lastPublishedPlaylistRaw = snapshot
        playlistsLoaded = true
        playlistCache.write(snapshot)
        (playlist as MutableLiveData).value = mutableListOf<MediaLibraryItem>().apply {
            add(DummyItem(HEADER_PLAYLISTS, context.getString(R.string.playlists), ""))
            addAll(realPlaylists)
        }
        if (org.videolan.tools.DanDiag.ENABLED) android.util.Log.d("DIAG_FAV", "Playlists: publicare + cache actualizat, count=${snapshot.size}")
    }

    private fun updateAudioCategories() {
        val list = if (!Permissions.canReadStorage(context)) mutableListOf<MediaLibraryItem>(
            DummyItem(
                HEADER_PERMISSION,
                context.getString(R.string.permission_media),
                context.getString(R.string.permission_ask_again)
            )
        )
        else mutableListOf<MediaLibraryItem>(
            DummyItem(CATEGORY_ARTISTS, context.getString(R.string.artists), ""),
            DummyItem(CATEGORY_ALBUMS, context.getString(R.string.albums), ""),
            DummyItem(CATEGORY_GENRES, context.getString(R.string.genres), ""),
            DummyItem(CATEGORY_SONGS, context.getString(R.string.tracks), "")
        )
        (audioCategories as MutableLiveData).value = list
    }

    private suspend fun updateBrowsers() {
        if (!favoritesLoaded) {
            if (org.videolan.tools.DanDiag.ENABLED) android.util.Log.d("DIAG_FAV", "updateBrowsers() ignorat (favoritesLoaded=false)")
            return
        }
        if (org.videolan.tools.DanDiag.ENABLED) android.util.Log.d("DIAG_FAV", "updateBrowsers() rulează (favoritesLoaded=true), updatedFavoriteList count=${updatedFavoriteList.size}")
        val favList = mutableListOf<MediaLibraryItem>()
        updatedFavoriteList.forEach {
            it.description = it.uri.scheme
            it.addFlags(FAVORITE_FLAG)
            favList.add(it)
        }
        (favoritesList as MutableLiveData).value = favList
        if (org.videolan.tools.DanDiag.ENABLED) android.util.Log.d("DIAG_FAV", "favoritesList actualizat, count=${favList.size}")
        val list = mutableListOf<MediaLibraryItem>()
        val directories = DirectoryRepository.getInstance(context).getMediaDirectoriesList(context).toMutableList()
        if (!showInternalStorage && directories.isNotEmpty()) directories.removeAt(0)
        directories.forEach { if (it.location.scanAllowed()) list.add(it) }

        if (networkMonitor.isLan) {
            list.add(DummyItem(HEADER_NETWORK, context.getString(R.string.network_browsing), null))
            list.add(DummyItem(HEADER_STREAM, context.getString(R.string.streams), null))
            list.add(DummyItem(HEADER_SERVER, context.getString(R.string.server_add_title), null))
        }
        (browsers as MutableLiveData).value = list
    }

    override fun onMedialibraryIdle() {
        refresh()
    }

    override fun onMedialibraryReady() {
        refresh()
    }

    override fun onDeviceChange() {
        refresh()
    }

    override fun onHistoryModified() {
        if (!historyActor.isClosedForSend) historyActor.trySend(Unit)
    }

    override fun onCleared() {
        super.onCleared()
        medialibrary.removeOnMedialibraryReadyListener(this)
        medialibrary.removeOnDeviceChangeListener(this)
        medialibrary.removeHistoryCb(this)
        EventTools.getInstance().thumbReady.removeObserver(thumbReadyObserver)
        favorites.removeObserver(favObserver)
        PlaylistManager.showAudioPlayer.removeObserver(playerObserver)
        nowPlayingDelegate.onClear()
    }

    fun open(activity: FragmentActivity, item: Any?) {
        when (item) {
            is MediaWrapper -> when (item.type) {
                MediaWrapper.TYPE_DIR -> {
                    val intent = Intent(activity, VerticalGridActivity::class.java)
                    intent.putExtra(MainTvActivity.BROWSER_TYPE, if ("file" == item.uri.scheme) HEADER_DIRECTORIES else HEADER_NETWORK)
                    intent.putExtra(FAVORITE_TITLE, item.title)
                    intent.data = item.uri
                    activity.startActivity(intent)
                }
                else -> {
                    MediaUtils.openMedia(activity, item)
                    if (item.type == MediaWrapper.TYPE_AUDIO) {
                        activity.startActivity(Intent(activity, AudioPlayerActivity::class.java))
                    }
                }
            }
            is DummyItem -> when (item.id) {
                HEADER_PERMISSION -> activity.askStoragePermission(false, null)
                HEADER_STREAM -> {
                    val intent = Intent(activity, TVActivity::class.java)
                    intent.putExtra(MainTvActivity.BROWSER_TYPE, HEADER_STREAM)
                    activity.startActivity(intent)
                }
                HEADER_SERVER -> activity.startActivity(Intent(activity, DialogActivity::class.java).setAction(DialogActivity.KEY_SERVER))
                else -> {
                    val intent = Intent(activity, VerticalGridActivity::class.java)
                    intent.putExtra(MainTvActivity.BROWSER_TYPE, item.id)
                    activity.startActivity(intent)
                }
            }
            is MediaMetadataWithImages -> {
                item.metadata.mlId?.let {
                    viewModelScope.launch {
                        context.getFromMl {
                            getMedia(it)
                        }.let {
                            val intent = Intent(activity, org.videolan.television.ui.DetailsActivity::class.java)
                            // pass the item information
                            intent.putExtra("media", it)
                            intent.putExtra("item", org.videolan.television.ui.MediaItemDetails(it.title, it.artistName, it.albumName, it.location, it.artworkURL))
                            intent.putExtra(org.videolan.television.ui.EXTRA_FROM_HISTORY, true)
                            activity.startActivity(intent)
                        }
                    }
                }
            }
            is MediaLibraryItem -> org.videolan.television.ui.TvUtil.openAudioCategory(activity, item)
        }
    }

    companion object {
        fun Fragment.getMainTvModel() = ViewModelProvider(requireActivity(), Factory(requireActivity().application))[MainTvModel::class.java]

        /* Dan (2026-09-26): ultima lista de istoric publicata, tinuta la nivel de PROGRAM, nu de
         * ecran. Fiecare ecran (Home, Plus) isi are propriul model, iar un model nou interoga
         * istoricul de la zero - masurat pe Streamer: 691 ms in care randul din Plus era gol,
         * apoi apareau cardurile. Favoritele si playlisturile n-au problema asta, fiindca ele au
         * deja un cache; istoricul nu avea niciunul.
         *
         * Un model nou publica imediat ce stia cel anterior, apoi il inlocuieste cand vine
         * raspunsul real - de regula identic, deci nu se vede nicio schimbare.
         *
         * Traieste doar cat procesul: ajuta la navigarea intre ecrane, NU si la prima pornire a
         * aplicatiei. Pentru aceea e nevoie de un cache pe disc, ca la playlisturi
         * (PersistentRowCache) - tema separata, ceruta de Dan, care va alimenta exact acelasi loc
         * de aici. Cand vine, randurile astea nu se arunca, doar se completeaza. */
        private var lastHistorySnapshot: List<MediaWrapper>? = null
        private var lastHistoryMarkers: Map<Long, String> = emptyMap()
    }

    class Factory(private val app: Application) : ViewModelProvider.NewInstanceFactory() {
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            @Suppress("UNCHECKED_CAST")
            return MainTvModel(app) as T
        }
    }
}
