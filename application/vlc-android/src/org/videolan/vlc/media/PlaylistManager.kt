package org.videolan.vlc.media

import android.content.Intent
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import android.widget.Toast
import androidx.annotation.MainThread
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.asFlow
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ObsoleteCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.actor
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.videolan.libvlc.FactoryManager
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.RendererItem
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.interfaces.IMediaFactory
import org.videolan.libvlc.util.AndroidUtil
import org.videolan.medialibrary.MLServiceLocator
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.resources.AndroidDevices
import org.videolan.resources.AppContextProvider
import org.videolan.resources.EXIT_PLAYER
import org.videolan.resources.PLAYLIST_TYPE_AUDIO
import org.videolan.resources.PLAYLIST_TYPE_VIDEO
import org.videolan.resources.PLAY_FROM_SERVICE
import org.videolan.resources.VLCInstance
import org.videolan.resources.VLCOptions
import org.videolan.resources.util.VLCCrashHandler
import org.videolan.tools.AUDIO_DELAY_GLOBAL
import org.videolan.tools.AUDIO_RESUME_PLAYBACK
import org.videolan.tools.AUDIO_SHUFFLING
import org.videolan.tools.AUDIO_STOP_AFTER
import org.videolan.tools.AppScope
import org.videolan.tools.DAV1D_THREAD_NUMBER
import org.videolan.tools.HTTP_USER_AGENT
import org.videolan.tools.KEY_ALWAYS_FAST_SEEK
import org.videolan.tools.KEY_SUBTITLE_PREFERRED_LANGUAGE
import org.videolan.tools.KEY_SUBTITLES_AUTOLOAD
import org.videolan.vlc.getAllTracks
import org.videolan.vlc.util.LocaleUtil
import org.videolan.vlc.util.LocaleUtil.localeEquivalent
import org.videolan.tools.KEY_AUDIO_CONFIRM_RESUME
import org.videolan.tools.KEY_AUDIO_FORCE_SHUFFLE
import org.videolan.tools.KEY_AUDIO_LAST_PLAYLIST
import org.videolan.tools.KEY_CURRENT_AUDIO
import org.videolan.tools.KEY_CURRENT_AUDIO_RESUME_ARTIST
import org.videolan.tools.KEY_CURRENT_AUDIO_RESUME_THUMB
import org.videolan.tools.KEY_CURRENT_AUDIO_RESUME_TITLE
import org.videolan.tools.KEY_CURRENT_MEDIA
import org.videolan.tools.KEY_CURRENT_MEDIA_IS_AUDIO
import org.videolan.tools.KEY_CURRENT_MEDIA_RESUME
import org.videolan.tools.KEY_DAN_IMAGES_ENABLED
import org.videolan.tools.KEY_INCOGNITO
import org.videolan.tools.KEY_INCOGNITO_DNO
import org.videolan.tools.KEY_INCOGNITO_PLAYBACK_SPEED_AUDIO_GLOBAL_VALUE
import org.videolan.tools.KEY_INCOGNITO_PLAYBACK_SPEED_VIDEO_GLOBAL_VALUE
import org.videolan.tools.KEY_MEDIA_LAST_PLAYLIST
import org.videolan.tools.KEY_MEDIA_LAST_PLAYLIST_RESUME
import org.videolan.tools.KEY_PLAYBACK_SPEED_AUDIO_GLOBAL
import org.videolan.tools.KEY_PLAYBACK_SPEED_AUDIO_GLOBAL_VALUE
import org.videolan.tools.KEY_PLAYBACK_SPEED_VIDEO_GLOBAL
import org.videolan.tools.KEY_PLAYBACK_SPEED_VIDEO_GLOBAL_VALUE
import org.videolan.tools.KEY_PLAYLIST_MODE_DUMMY
import org.videolan.tools.KEY_SAVE_INDIVIDUAL_AUDIO_DELAY
import org.videolan.tools.KEY_VIDEO_APP_SWITCH
import org.videolan.tools.KEY_VIDEO_CONFIRM_RESUME
import org.videolan.tools.PLAYBACK_HISTORY
import org.videolan.tools.POPUP_FORCE_LEGACY
import org.videolan.tools.POSITION_IN_AUDIO_LIST
import org.videolan.tools.POSITION_IN_MEDIA
import org.videolan.tools.POSITION_IN_MEDIA_LIST
import org.videolan.tools.POSITION_IN_SONG
import org.videolan.tools.SLEEP_TIMER_DEFAULT_INTERVAL
import org.videolan.tools.SLEEP_TIMER_DEFAULT_RESET_INTERACTION
import org.videolan.tools.SLEEP_TIMER_DEFAULT_WAIT
import org.videolan.tools.Settings
import org.videolan.tools.VIDEO_PAUSED
import org.videolan.tools.VIDEO_RESUME_PLAYBACK
import org.videolan.tools.VIDEO_SPEED
import org.videolan.tools.isAppStarted
import org.videolan.tools.putSingle
import org.videolan.vlc.BuildConfig
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.R
import org.videolan.vlc.gui.browser.BaseBrowserFragment
import org.videolan.vlc.gui.helpers.AudioUtil
import org.videolan.vlc.gui.helpers.BitmapUtil
import org.videolan.vlc.gui.video.VideoPlayerActivity
import org.videolan.vlc.util.DanBigImageOpener
import org.videolan.vlc.util.FileUtils
import org.videolan.vlc.util.ThumbnailsProvider
import org.videolan.vlc.util.awaitMedialibraryStarted
import org.videolan.vlc.util.isSchemeFD
import org.videolan.vlc.util.isSchemeHttpOrHttps
import org.videolan.vlc.util.isSchemeStreaming
import org.videolan.vlc.util.setResumeProgram
import org.videolan.vlc.util.updateNextProgramAfterThumbnailGeneration
import org.videolan.vlc.util.updateWithMLMeta
import org.videolan.vlc.util.validateLocation
import java.security.SecureRandom
import java.util.Calendar
import java.util.Stack
import kotlin.math.max

private const val TAG = "VLC/PlaylistManager"
private const val PREVIOUS_LIMIT_DELAY = 5000L
private const val PLAYLIST_AUDIO_REPEAT_MODE_KEY = "audio_repeat_mode"

class PlaylistManager(val service: PlaybackService) : MediaWrapperList.EventListener, IMedia.EventListener, CoroutineScope {
    private var endReachedFor: String? = null
    override val coroutineContext = Dispatchers.Main.immediate + SupervisorJob()

    companion object {
        val showAudioPlayer = MutableLiveData<Boolean>().apply { value = false }
        val currentPlayedMedia = MutableLiveData<MediaWrapper?>().apply { value = null }
        val playingState = MutableLiveData<Boolean>().apply { value = false }
        // The playback will periodically modify the media by saving its meta
        // When playing audio, it will have no impact on UI but will trigger the media modified ML callback
        // On slow devices, it will trigger an unwanted "refresh animation". This flag prevents it
        var skipMediaUpdateRefresh = false
        private val mediaList = MediaWrapperList()
        fun hasMedia() = mediaList.size() != 0
        // Dan (ANALIZA PLAYLIST, fix afisare initiala, 2026-09-22): valoarea de start se citeste
        // direct din setari, nu ramane pe implicit (NONE/false) - altfel orice ecran care
        // colecteaza acest flow INAINTE ca PlaybackService/PlaylistManager sa existe (ex. ecranul
        // Playlist deschis fara sa fi rulat inca nicio piesa in sesiunea curenta) arata starea
        // gresita pana la prima redare.
        val repeating = MutableStateFlow(Settings.getInstance(AppContextProvider.appContext).getInt(PLAYLIST_AUDIO_REPEAT_MODE_KEY, PlaybackStateCompat.REPEAT_MODE_NONE))
        val shuffling = MutableStateFlow(Settings.getInstance(AppContextProvider.appContext).getBoolean(AUDIO_SHUFFLING, false))

        // Dan (ANALIZA PLAYLIST, fix control fara sesiune activa, 2026-09-22): apasarea pe
        // shuffle/repeat din ecrane fara player deschis (Playlist, inainte sa fi rulat ceva in
        // sesiunea curenta) NU are unde sa trimita comanda - PlaybackService.instance e null,
        // deci instance?.shuffle() nu facea nimic, tacut. Daca serviciul exista, comanda merge
        // la controlorul real (PlaylistManager); altfel se scrie direct preferinta persistata +
        // valoarea afisata, ca urmatoarea redare sa porneasca cu modul ales acum.
        fun setShuffle(on: Boolean) {
            val pm = PlaybackService.instance?.playlistManager
            if (pm != null) {
                pm.setShuffle(on)
            } else {
                shuffling.value = on
                Settings.getInstance(AppContextProvider.appContext).putSingle(AUDIO_SHUFFLING, on)
            }
        }

        fun setRepeatType(repeatType: Int) {
            val pm = PlaybackService.instance?.playlistManager
            if (pm != null) {
                pm.setRepeatType(repeatType)
            } else {
                repeating.value = repeatType
                Settings.getInstance(AppContextProvider.appContext).putSingle(PLAYLIST_AUDIO_REPEAT_MODE_KEY, repeatType)
            }
        }
        var playingAsAudio = false
        // Setat de MediaListActivity, doar la deschiderea unui video din Playlist cu preferinta
        // video_action_switch pe PIP2 ("4"), inainte de a incarca media. Legat de id-ul media-ului
        // care l-a armat (nu un simplu boolean) ca sa nu "scape" pe un video neinrudit deschis
        // ulterior din Folder/History. Ramane armat pana cand VideoPlayerActivity chiar reuseste
        // sa apeleze switchToPopup() (clearAutoPiP() explicit) - NU se consuma la prima verificare
        // esuata, ca sa poata fi reincercat din urmatoarea ancora (handleVout/onPlaying/onResume);
        // playIndex() (mai jos) il invalideaza daca porneste alt media neinrudit.
        private var pendingAutoPiPMediaId = -1L
        fun armAutoPiP(mediaId: Long) { pendingAutoPiPMediaId = mediaId }
        fun isAutoPiPArmed(mediaId: Long): Boolean = pendingAutoPiPMediaId == mediaId
        fun clearAutoPiP() { pendingAutoPiPMediaId = -1L }

        /** Dan (2026-12-25): stream (IPTV) cu cererea "intra in PIP" pusa - PIP-ul de sistem. */
        fun danStreamAutoPiPArmed(mw: MediaWrapper): Boolean = danIsStream(mw) && isAutoPiPArmed(mw.id)
        fun danIsStream(mw: MediaWrapper): Boolean = mw.type == MediaWrapper.TYPE_STREAM
                || mw.uri?.scheme?.lowercase() in org.videolan.vlc.gui.helpers.DAN_STREAM_SCHEMES
        /** Pus de comutarea HW/SW (reincarca acelasi stream pe ecran intreg) - reincarcarea nu cere PIP. Se consuma o data. */
        var danSkipStreamAutoPiPOnce = false
        // Setat de MediaListActivity la pornirea oricarei redari (click sau "Play" pe playlist
        // intreg) cat timp video_action_switch e "4" sau "5" (PIP2/Auto) - tine cont de intreaga
        // sesiune de playlist, nu doar de primul track. Necesar pentru cazul playlist audio -> se
        // termina natural -> avanseaza singur (playIndex "first video" mai jos) la un video, fara
        // sa treaca deloc prin click-ul din MediaListActivity care ar arma altfel pendingAutoPiPMediaId.
        // Resetat in stop() la un stop real. Risc cunoscut si acceptat: daca utilizatorul navigheaza
        // in Folder/History fara sa opreasca explicit playlist-ul (ex. PIP inca activ), flag-ul poate
        // "supravietui" gresit pe urmatoarea deschidere - acceptat, se leaga de Bug 1 deja cunoscut.
        var autoPiPPlaylistSession = false
        // Setat de VideoPlayerActivity, doar cand un video chiar a intrat in PIP prin optiunea
        // "Auto" ("5", doar-din-Playlist). Spre deosebire de pendingAutoPiPMediaId (cerere unica,
        // consumata la intrare), asta ramane setat cat timp media ruleaza, ca BACK/onUserLeaveHint
        // sa poata reintra in PIP dupa un expand (Activity-ul poate fi recreat de sistem la acel
        // moment, deci nu se poate tine minte doar la nivel de instanta Activity). Invalidat in
        // playIndex() (mai jos) daca porneste alt media neinrudit.
        private var autoPiPSessionMediaId = -1L
        fun markAutoPiPSession(mediaId: Long) { autoPiPSessionMediaId = mediaId }
        fun isAutoPiPSession(mediaId: Long): Boolean = autoPiPSessionMediaId == mediaId

        // Dan: mod "izolat" din Setari/Interfata/Liste de redare. Punctele care pornesc redarea unui
        // playlist salvat (MediaUtils.openPlaylist, ramurile de playlist din MediaListActivity)
        // armeaza aici id + nume chiar inainte de service.load(); load() il preia o singura data.
        // Acelasi tipar ca autoPiPPlaylistSession de mai sus.
        @Volatile
        private var pendingPlaylistContext: Pair<Long, String>? = null
        /** Dan (2026-12-12): piesa care si-a salvat pozitia in playlist (danPlResume) - id-ul ei, sau -1. Cardul
         *  playlistului din History porneste de la ea. */
        fun danPlResumeTrackId(playlistId: Long): Long = try {
            AppContextProvider.appContext.getSharedPreferences("dan_playlist_resume", android.content.Context.MODE_PRIVATE)
                    .getString("pl_$playlistId", null)?.substringBefore(':')?.toLongOrNull() ?: -1L
        } catch (e: Exception) { -1L }

        fun danPlResumeForget(playlistId: Long) =
                AppContextProvider.appContext.getSharedPreferences("dan_playlist_resume", android.content.Context.MODE_PRIVATE)
                        .edit { remove("pl_$playlistId") }

        fun armPlaylistContext(id: Long, title: String?) {
            pendingPlaylistContext = if (id > 0L) id to (title ?: "") else null
        }

        // Dan: utilizatorul a eliminat / resetat cardul unui playlist izolat cat timp playlistul
        // inca ruleaza -> cardul sintetic NU trebuie re-creat de sesiunea curenta.
        // Se invalideaza la urmatorul load() armat pentru alt playlist sau la incheierea sesiunii.
        @Volatile
        private var isolatedRemovedPlaylistId = -1L
        fun invalidateIsolatedCard(playlistId: Long) { if (playlistId > 0L) isolatedRemovedPlaylistId = playlistId }

        // Dan: cardul sintetic al unui playlist izolat = un fisier real (0 octeti) sub filesDir/<DIR>/<id>.
        // Schema "playlist://" era respinsa de medialibrary (media nepersistata). Detectia se face pe cale.
        private const val SYNTH_PLAYLIST_DIR = "dan_isolated_playlists"
        fun syntheticPlaylistMrl(playlistId: Long): String {
            val dir = java.io.File(AppContextProvider.appContext.filesDir, SYNTH_PLAYLIST_DIR).apply { mkdirs() }
            val f = java.io.File(dir, playlistId.toString())
            if (!f.exists()) runCatching { f.createNewFile() }
            return android.net.Uri.fromFile(f).toString()
        }
        fun isSyntheticPlaylistCard(uri: android.net.Uri?): Boolean = uri?.path?.contains("/$SYNTH_PLAYLIST_DIR/") == true

        /** Dan (2026-12-19): bucata unui film DVD - VTS_<titlu>_<n>.VOB, n 1..9 (0 = meniul, neatins). */
        val DAN_DVD_VOB = Regex("^VTS_(\\d\\d)_([1-9])\\.VOB$", RegexOption.IGNORE_CASE)

        /** Lista bucatilor 2..9 (adrese separate prin virgula) pentru VTS_xx_1.VOB, altfel null. */
        fun danDvdVobParts(uri: android.net.Uri?): String? {
            val name = uri?.lastPathSegment ?: return null
            val m = DAN_DVD_VOB.matchEntire(name) ?: return null
            if (m.groupValues[2] != "1") return null
            val s = uri.toString()
            val base = s.substringBeforeLast('/').replace(",", "%2C")
            val enc = s.substringAfterLast('/')           // numele asa cum e in adresa
            val dot = enc.lastIndexOf('.')
            if (dot < 1) return null
            return (2..9).joinToString(",") { n -> "$base/${enc.substring(0, dot - 1)}$n${enc.substring(dot)}" }
        }
        fun syntheticPlaylistCardId(uri: android.net.Uri?): Long? =
            if (isSyntheticPlaylistCard(uri)) uri?.lastPathSegment?.toLongOrNull() else null


        // Dan: imaginea PROPRIE a cardului de playlist izolat - copie INDEPENDENTA (fisier separat,
        // nu referinta) a thumbnail-ului primei piese redate, facuta O SINGURA DATA. De-acum cardul
        // nu mai urmareste piesa sursa: daca piesa primeste alt thumbnail, e decuplata, sau apare
        // separat in istoric, imaginea playlistului NU se schimba. Pana cand copia exista, cardul
        // ramane pe imaginea generica fixa (fallback) - vezi DanTvFragment.onBindViewHolder.
        private const val SYNTH_THUMB_DIR = "dan_isolated_playlists_thumbs"
        private fun syntheticPlaylistThumbFile(playlistId: Long) =
            java.io.File(java.io.File(AppContextProvider.appContext.filesDir, SYNTH_THUMB_DIR).apply { mkdirs() }, "$playlistId.jpg")
        // Folosit de DanTvFragment la bind: null = inca nu exista copie -> arata imaginea generica.
        fun syntheticPlaylistThumbPath(playlistId: Long): String? {
            val f = syntheticPlaylistThumbFile(playlistId)
            return if (f.exists() && f.length() > 0L) f.absolutePath else null
        }
        // Dan: id-ul piesei a carei aparitie de thumbnail o asteptam pentru copia playlistului <pid>,
        // persistat (SharedPrefs) - supravietuieste inchiderii sesiunii de redare, ca thumbReadyObserver
        // din MainTvModel sa poata prelua captura mai tarziu (chiar daca userul a iesit deja din card).
        private fun pendingThumbSourceKey(playlistId: Long) = "isolated_thumb_source_$playlistId"
        fun pendingThumbSourceMediaId(playlistId: Long): Long =
            Settings.getInstance(AppContextProvider.appContext).getLong(pendingThumbSourceKey(playlistId), -1L)

        /**
         * Incearca sa creeze copia proprie a cardului playlistului [playlistId] din thumbnail-ul lui
         * [sourceTrack]. Idempotent: daca o copie exista deja, nu face nimic (nu o suprascrie).
         * Daca piesa n-are inca thumbnail, retine doar id-ul ei ca "sursa asteptata" - apelantul
         * (load() la deschidere, sau thumbReadyObserver mai tarziu) va reincerca cand devine gata.
         */
        fun maybeCaptureSyntheticThumbnail(playlistId: Long, sourceTrack: MediaWrapper?) {
            // Dan (2026-11-23): copia se face acum la afisarea cardului, la latimea History (vezi
            // DanHistoryThumbs.playlistThumbnail). Aici se retine doar piesa-sursa - MEREU, nu doar
            // cand lipseste poza, si doar prima (copia ramane independenta de piesele redate dupa).
            if (playlistId <= 0L || sourceTrack == null || sourceTrack.id <= 0L) return
            // Dan (2026-11-24): piesa-sursa ramane fixa DOAR dupa ce cardul are poza. Cat e inca
            // generic, sursa devine piesa cu care porneste redarea acum - altfel o sursa fara poza
            // (sunet fara coperta, poza esuata) lasa cardul generic pentru totdeauna.
            if (pendingThumbSourceMediaId(playlistId) > 0L && org.videolan.vlc.util.DanHistoryThumbs.hasPlaylistCopy(playlistId)) return
            if (pendingThumbSourceMediaId(playlistId) == sourceTrack.id) return
            Settings.getInstance(AppContextProvider.appContext).putSingle(pendingThumbSourceKey(playlistId), sourceTrack.id)
            // Dan (2026-11-24): cardul playlistului e deja desenat cu sursa veche - redesenare.
            org.videolan.vlc.util.DanHistoryThumbs.notifyCardsChanged()
        }

        /**
         * Sterge copia proprie a imaginii cardului + orice "sursa asteptata" retinuta pentru
         * playlistul [playlistId]. Apelata la Reset - urmatoarea redare captureaza din nou, de la
         * orice piesa porneste playlistul de-acum. Pana la noua captura, cardul revine pe imaginea
         * generica fixa (fallback), exact ca la un playlist niciodata redat.
         */
        fun clearSyntheticPlaylistThumbnail(playlistId: Long) {
            if (playlistId <= 0L) return
            runCatching { syntheticPlaylistThumbFile(playlistId).delete() }
            runCatching { org.videolan.vlc.util.DanHistoryThumbs.removePlaylist(playlistId) }
            Settings.getInstance(AppContextProvider.appContext).edit { remove(pendingThumbSourceKey(playlistId)) }
        }

        // Dan: serializeaza scrierile detasate ale cardului sintetic (getMedia/addMedia/markAsPlayed)
        // intre ele - doua deschideri rapide de playlisturi izolate nu trebuie sa se intrepatrunda.
        // Vezi Tema/PLANURI/Card-playlist-izolat-instant-open-2026-09-13.md, Commit A.
        private val isolatedSyncMutex = Mutex()

        // Dan: expune acelasi mutex si pentru alte operatii care ating cardul sintetic din afara
        // load() (ex. MediaUtils.resetPlaylist) - elimina cursa in care Reset-ul (removeExternalMedia
        // pe cardul vechi) si o redare noua (getMedia/addMedia pe acelasi playlistId) ar rula
        // concurent, fara ordine garantata. Vezi Fix 4, Tema/PLANURI/Card-playlist-izolat-regresii-
        // 2026-09-13-analiza-profunda.md.
        suspend fun <T> withIsolatedCardLock(block: suspend () -> T): T = isolatedSyncMutex.withLock { block() }
    }

    private val medialibrary by lazy(LazyThreadSafetyMode.NONE) { Medialibrary.getInstance() }
    val player by lazy(LazyThreadSafetyMode.NONE) { PlayerController(service.applicationContext) }
    private val settings by lazy(LazyThreadSafetyMode.NONE) { Settings.getInstance(service) }
    private val ctx by lazy(LazyThreadSafetyMode.NONE) { service.applicationContext }
    var currentIndex = -1
        set(value) {
            field = value
            currentPlayedMedia.postValue(mediaList.getMedia(value))
        }
    private var nextIndex = -1
    private var prevIndex = -1
    private var previous = Stack<Int>()
    var stopAfter = -1
    // Dan (ANALIZA PLAYLIST, fix blocaj shuffle, 2026-09-22): pornea mereu de la false, indiferent
    // ce valoare avea deja fluxul din companion (ex. scrisa de PlaylistManager.setShuffle() de mai
    // sus, inainte sa existe o instanta reala). La crearea instantei, cele doua ajungeau
    // desincronizate - o apasare care credea ca schimba starea gasea shuffling==on deja (fals) si
    // se oprea din start (vezi "if (shuffling == on) return" mai jos), butonul ramanea blocat.
    // Dan (2026-09-26): starea se SALVEAZA, nu mai traieste doar cat procesul. Shuffle apasat din
    // player ajungea doar aici, in memorie; in setari scria numai scurtatura din companion (ecrane
    // fara player deschis, vezi setShuffle() de mai sus). La orice repornire a procesului - inclusiv
    // la fiecare reinstalare - load() citea AUDIO_SHUFFLING, unde nu scrisese nimeni, si gasea
    // shuffle-ul stins.
    var shuffling: Boolean = PlaylistManager.shuffling.value
        set(value) {
            field = value
            settings.putSingle(AUDIO_SHUFFLING, value)
            AppScope.launch {
                PlaylistManager.shuffling.emit(value)
            }
        }
    var videoBackground = false
        private set(value) {
            field = value
            if (!value) {
                danPipMinimized = false
                service.danStopBackgroundKeys()   // Dan (2026-12-30)
                danMinimizedAsSound.forEach { it.removeFlags(MediaWrapper.MEDIA_FORCE_AUDIO) }
                danMinimizedAsSound.clear()
            }
        }
    /** Dan (2026-12-29): telefon/tableta - fereastra PIP ascunsa cu linia: nu reapare la piesa urmatoare. */
    var danPipMinimized = false
        private set

    fun danMinimizePip() {
        videoBackground = true
        danPipMinimized = true
        getCurrentMedia()?.let { danMarkMinimized(it) }
    }

    /* Dan (2026-12-30): DOAR TV, "fundal" din meniul PIP - piesele trecute pe "doar sunet" din cauza asta (nu cele alese de
     * utilizator ca audio); la revenire redevin filme, altfel "anterior" / repetarea le-ar reda fara imagine. */
    private val danMinimizedAsSound = ArrayList<MediaWrapper>()
    private fun danMarkMinimized(mw: MediaWrapper) {
        if (AndroidDevices.isTv && danPipMinimized && !mw.hasFlag(MediaWrapper.MEDIA_FORCE_AUDIO)) danMinimizedAsSound.add(mw)
    }

    /** Dan (2026-12-30): gata cu "fundal" din PIP -> din nou dupa setarea "Mod fundal/PIP" */
    fun danEndMinimized() { videoBackground = false }

    // Dan (2026-12-30): TV, alta piesa aleasa cat merge "fundal" -> porneste dupa setare, nu tot doar cu sunet (playIndex)
    private var danFreshAfterMinimized = false
    var isBenchmark = false
    var isHardware = false
    var browserAudioActive = false
    private var preBrowserVolume = -1
    private var parsed = false
    var savedTime = 0L
    private var random = SecureRandom()
    private var newMedia = false
    // Dan (2026-12-01): durata nescrisa la pornire (playerul n-o stia inca - ex. .mpg) -> o a doua si ultima
    // incercare dupa ~5 s de redare. 0 = nimic de reincercat.
    private var danDurationRetryId = 0L
    private var danDurationRetryAt = 0L
    private var danDurationRetryUri: String? = null
    /* Dan: pozitia de reluare aplicata prin setTime(fast) DUPA ce playerul e seekable, in loc
     * de :start-time (care face preroll exact + desincronizeaza ceasul -> ~30s de catch-up
     * dupa fiecare comutare HW/SW). setTime reseteaza ceasul la punctul de aterizare. */
    private var pendingResumeSeekMs = 0L
    @Volatile
    private var expanding = false
    private var entryUrl : String? = null
    // Dan: mod "izolat" Liste de redare. curPlaylistId>0 => redare de playlist izolat in curs.
    // isolatedTrackIds = id-urile tuturor pieselor playlist-ului; isolatedMarkedMediaId = piesa care
    // tine cardul unic (prima redata) si primeste markerul "<id>|<nume>" in META_APPLICATION_SPECIFIC.
    // O piesa cu id in set dar != cea marcata NU se salveaza in istoricul nativ. Totul agnostic la
    // tipul fisierului / codec / HW-SW. Vezi isolatedSuppressed() si blocul din load().
    private var curPlaylistId = -1L
    private var curPlaylistTitle = ""
    private var isolatedMarkedMediaId = -1L
    private var isolatedTrackIds: Set<Long> = emptySet()
    // Dan: piese ale playlist-ului izolat pe care utilizatorul le-a adaugat EXPLICIT in istoric cu
    // butonul "Adauga in istoric" -> nu mai sunt suprimate (progres/playcount se salveaza normal,
    // au reluare proprie). Strict de sesiune. Vezi snapshotCurrentToHistory() / isolatedSuppressed().
    @Volatile
    private var isolatedHistoryAddedIds: Set<Long> = emptySet()
    // Dan (2026-12-24): mod "izolat" si pentru un FISIER de playlist (.m3u .pls .xspf ... fara .ifo) deschis direct -
    // adresele pieselor desfacute din el (expand). Ele nu intra in istoric (nici pozitie, nici redat); in istoric
    // ramane doar fisierul. Se pastreaza la reincarcarea aceleiasi liste (HW/SW), se goleste la orice alt load().
    @Volatile
    private var danFileListUris: Set<String> = emptySet()
    private fun danFileListSuppressed(mw: MediaWrapper?) = mw?.uri?.toString()?.let { it in danFileListUris } == true
    // Dan: buton "Incognito" din HUD playerului video (si meniul din dreapta al playerului audio) -
    // strict de sesiune, doar pentru piesa curenta in redare, nu se persista, dispare la stop().
    // Nu atinge KEY_INCOGNITO (modul incognito global, existent, persistent). Urmarit dupa URI (nu
    // id) ca sa mearga si la un film deschis prima data, care inca n-are id in medialibrary.
    // Vezi toggleIncognitoTrack()/incognitoSuppressed().
    private var incognitoMediaUri: String? = null
    // Dan (2026-11-17): filmele DNO (cu "Incognito DNO") pe care s-a apasat "Adauga in istoric" -
    // doar pentru ele saveMediaMeta salveaza pozitia (vezi saveMediaMeta). In memorie, dupa URI.
    private var dnoHistoryAddedUris: Set<String> = emptySet()
    // Indexul pentru care playIndex() tocmai a pornit el insusi VideoPlayerActivity (ramura
    // "first video" de mai jos). Activitatea isi face bootstrap-ul si apeleaza din nou playIndex()
    // pentru acelasi index, de data asta cu suprafetele deja atasate - deci isVideoPlaying=true,
    // ceea ce ar declansa inutil relansarea PiP-TV pentru un player care e deja in fata (fatal la
    // surse SMB, unde relansarea nimereste in mijlocul deschiderii native a input-ului).
    private var pendingPlayerLaunchIndex = -1
    val abRepeat by lazy(LazyThreadSafetyMode.NONE) { MutableLiveData<ABRepeat>().apply { value = ABRepeat() } }
    val abRepeatOn by lazy(LazyThreadSafetyMode.NONE) { MutableLiveData<Boolean>().apply { value = false } }
    val videoStatsOn by lazy(LazyThreadSafetyMode.NONE) { MutableLiveData<Boolean>().apply { value = false } }
    val delayValue by lazy(LazyThreadSafetyMode.NONE) { MutableLiveData<DelayValues>().apply { value = DelayValues() } }
    val waitForConfirmation by lazy(LazyThreadSafetyMode.NONE) { MutableLiveData<WaitConfirmation?>().apply { value = null } }
    val waitForConfirmationAudio by lazy(LazyThreadSafetyMode.NONE) { MutableLiveData<WaitConfirmation?>().apply { value = null } }
    private var lastPrevious = -1L

    private val mediaFactory = FactoryManager.getFactory(IMediaFactory.factoryId) as IMediaFactory
    lateinit var videoResumeStatus: ResumeStatus
    lateinit var audioResumeStatus: ResumeStatus

    fun hasCurrentMedia() = isValidPosition(currentIndex)

    fun canRepeat() = mediaList.size() > 0

    fun hasPlaylist() = mediaList.size() > 1

    // Dan (ANALIZA PLAYLIST, Pas 5, 2026-09-22): pragul vechi (> 2) ascundea butonul de shuffle
    // si pe liste de 2 piese, desi are sens (alterneaza cele 2). Minimul real e 2 piese.
    fun canShuffle() = mediaList.size() > 1

    fun isValidPosition(position: Int) = position in 0 until mediaList.size()
    private var shouldDisableCookieForwarding: Boolean = false

    init {
        AppScope.launch { repeating.emit(settings.getInt(PLAYLIST_AUDIO_REPEAT_MODE_KEY, PlaybackStateCompat.REPEAT_MODE_NONE)) }
        resetResumeStatus()
    }

    fun resetResumeStatus() {
        val string = settings.getString(KEY_VIDEO_CONFIRM_RESUME, "0")
        videoResumeStatus = if (string == "2") ResumeStatus.ASK else if (string == "0") ResumeStatus.ALWAYS else ResumeStatus.NEVER
        val audio = settings.getString(KEY_AUDIO_CONFIRM_RESUME, "0")
        audioResumeStatus = if (audio == "2") ResumeStatus.ASK else if (audio == "0") ResumeStatus.ALWAYS else ResumeStatus.NEVER
        waitForConfirmation.postValue(null)
        waitForConfirmationAudio.postValue(null)
    }

    /**
     * Loads a selection of files (a non-user-supplied collection of media)
     * into the primary or "currently playing" playlist.
     *
     * @param mediaPathList A list of locations to load
     * @param position The position to start playing at
     */
    @MainThread
    fun loadLocations(mediaPathList: List<String>, position: Int) {
        if (BuildConfig.BETA) {
            Log.d(TAG, "loadLocations with values: ", Exception("Call stack"))
            mediaPathList.forEach {
                try {
                    Log.d(TAG, "Media location: $it")
                } catch (e: NullPointerException) {
                    Log.d(TAG, "Media crash", e)
                }
            }
        }
        launch {
            val mediaList = ArrayList<MediaWrapper>()
            withContext(Dispatchers.IO) {
                for (location in mediaPathList) {
                    var mediaWrapper = medialibrary.getMedia(location)
                    if (mediaWrapper === null) {
                        if (!location.validateLocation()) {
                            Log.w(TAG, "Invalid location $location")
                            service.showToast(if (location.toUri().scheme == "missing")service.resources.getString(R.string.missing_location) else service.resources.getString(R.string.invalid_location,  location), Toast.LENGTH_SHORT)
                            continue
                        }
                        Log.v(TAG, "Creating on-the-fly Media object for $location")
                        mediaWrapper = MLServiceLocator.getAbstractMediaWrapper(location.toUri())
                        if (BuildConfig.BETA) Log.d(TAG, "Adding $mediaWrapper to the queue")
                        mediaList.add(mediaWrapper)
                    } else {
                        if (BuildConfig.BETA) Log.d(TAG, "Adding $mediaWrapper to the queue")
                        mediaList.add(mediaWrapper)
                    }
                }
            }
            load(mediaList, position)
        }
    }

    @MainThread
    suspend fun load(list: List<MediaWrapper>, position: Int, mlUpdate: Boolean = false, avoidErasingStop:Boolean = false) {
        if (org.videolan.tools.DanDiag.ENABLED) Log.i(TAG, "DIAG load: entry list.size=${list.size} position=$position mlUpdate=$mlUpdate previousListSize=${mediaList.size()}", Exception("DIAG call stack"))
        // Dan: mod "izolat" - reincarcare INTERNA (forceSW / comutare HW-SW): exact aceeasi lista, in
        // aceeasi ordine, aceeasi pozitie ca cea deja incarcata. Se calculeaza AICI, inainte de
        // replaceWith(). Doar in acest caz contextul de playlist izolat se pastreaza fara re-armare;
        // orice alt load() ne-armat (rasfoire folder, alt film, chiar cu piese identice) incheie
        // izolarea - vezi analiza regresiei "History normal" (Tema/CITESTE BUILD.md Axioma 9).
        // Comparatie pe URI, nu pe id: o piesa a playlistului inca neindexata in medialibrary are
        // id==0 si rupea detectia -> la comutarea HW/SW piesa iesea din izolare si intra in istoric.
        val isInternalReload = curPlaylistId > 0L && position == currentIndex && list.size == mediaList.size() &&
                list.indices.all { list[it].uri == mediaList.getMedia(it)?.uri }
        val danKeepFileList = danFileListUris.isNotEmpty() && list.size == mediaList.size() &&
                list.indices.all { list[it].uri == mediaList.getMedia(it)?.uri }
        saveMediaList()
        savePosition()
        mediaList.removeEventListener(this@PlaylistManager)
        previous.clear()
        danFreshAfterMinimized = AndroidDevices.isTv && danPipMinimized
        videoBackground = false
        if (BuildConfig.BETA) {
            Log.d(TAG, "load with values: ", Exception("Call stack"))
            list.forEach {
                try {
                    Log.d(TAG, "Media location: ${it.uri}")
                } catch (e: NullPointerException) {
                    Log.d(TAG, "Media crash", e)
                }
            }
        }
        mediaList.replaceWith(list)
        if (!danKeepFileList) danFileListUris = emptySet()
        if (!hasMedia()) {
            Log.w(TAG, "Warning: empty media list, nothing to play !")
            return
        }
        currentIndex = if (isValidPosition(position)) position else 0

        // Dan: mod "izolat" Liste de redare - preia contextul armat, capteaza apartenenta pieselor
        // si scrie markerul pe prima piesa SINCRON, inainte de redare (independent de tip/codec).
        // Un load() ne-armat cu EXACT aceleasi piese (reincarcarea listei la forceSW / comutare
        // HW-SW) pastreaza contextul; orice alt load() ne-armat il incheie.
        run {
            val plContext = pendingPlaylistContext
            pendingPlaylistContext = null
            when {
                plContext != null && plContext.first > 0L && playlistIsolated() -> {
                    val plId = plContext.first
                    val plTitle = plContext.second
                    curPlaylistId = plId
                    curPlaylistTitle = plTitle
                    isolatedTrackIds = list.mapNotNull { it.id.takeIf { id -> id > 0L } }.toHashSet()
                    // Dan: cele de mai jos sunt sincrone (fara ML) - trebuie sa se intample INAINTE de
                    // playIndex(), altfel o apasare pe "Adauga in istoric" in prima secunda (inainte ca
                    // scrierea detasata de mai jos sa apuce sa ruleze) ar fi stearsa cand coroutina
                    // ajunge sa goleasca isolatedHistoryAddedIds. Vezi Commit A din
                    // Tema/PLANURI/Card-playlist-izolat-instant-open-2026-09-13.md.
                    isolatedHistoryAddedIds = emptySet()
                    // Dan: un load() cu context ARMAT (pendingPlaylistContext, setat de
                    // MediaUtils.openPlaylist) e prin definitie o redare noua, deliberata - NU
                    // poate fi "sesiunea in care s-a sters cardul". Nu mai blocam crearea cardului
                    // pe baza lui isolatedRemovedPlaylistId aici (bloca gresit chiar PRIMA redare
                    // noua dupa Elimina/Reseteaza - vezi Tema/PLANURI/Card-playlist-izolat-regresii-
                    // 2026-09-13-analiza-profunda.md, Fix 1). Se reseteaza oricum, ca flag-ul sa nu
                    // ramana agatat dintr-o invalidare anterioara. Protectia legitima ramane DOAR
                    // re-verificarea din interiorul launch-ului de mai jos (fereastra noua, deschisa
                    // de detasarea din Commit A: invalidare care se intampla CAT TIMP acest load()
                    // e in curs de creare a cardului).
                    isolatedRemovedPlaylistId = -1L
                    val startIndex = currentIndex
                    // Dan: cardul playlistului = o intrare SINTETICA proprie in istoric (media
                    // EXTERNAL -> HISTORY_TYPE_LOCAL), NU una din piese. Asa butonul "Adauga in
                    // istoric" merge si pe prima piesa, iar prima piesa are card propriu.
                    // DETASAT (launch, nu withContext): load()->playIndex nu mai asteapta dupa
                    // getMedia/addMedia/markAsPlayed - "primul open" nu mai e blocat de un ML ocupat.
                    launch(Dispatchers.IO) {
                        isolatedSyncMutex.withLock {
                            // MRL = un fisier real (0 octeti) sub filesDir - schema "playlist://" era
                            // respinsa de medialibrary (addExternalMrl -> rollback -> media nepersistata).
                            val synthMrl = syntheticPlaylistMrl(plId)
                            var synth = medialibrary.getMedia(synthMrl)
                            if (synth == null) {
                                synth = medialibrary.addMedia(synthMrl, -1L)?.also {
                                    it.rename(plTitle)
                                    it.setStringMeta(MediaWrapper.META_APPLICATION_SPECIFIC, "$plId|$plTitle")
                                }
                            }
                            // Cardul a putut fi eliminat/resetat cat timp interogarea ML de mai sus
                            // a durat (fereastra noua, deschisa de detasare) - nu-l re-invia daca da.
                            if (plId == isolatedRemovedPlaylistId) return@withLock
                            if (synth != null && synth.id > 0L) {
                                isolatedMarkedMediaId = synth.id
                                if (!settings.getBoolean(KEY_INCOGNITO, false)) synth.markAsPlayed()
                                // Curata un marker vechi lasat pe o piesa reala (versiunea anterioara
                                // punea markerul pe list[currentIndex]) - altfel s-ar vedea doua
                                // carduri pt acelasi playlist. DOAR candidatii posibili (index 0 +
                                // startIndex), nu toata lista.
                                setOf(list.getOrNull(0), list.getOrNull(startIndex)).filterNotNull().forEach { m ->
                                    if (m.id > 0L && m.id != synth.id &&
                                        m.getMetaString(MediaWrapper.META_APPLICATION_SPECIFIC)?.substringBefore('|')?.toLongOrNull() == plId)
                                        m.setStringMeta(MediaWrapper.META_APPLICATION_SPECIFIC, "")
                                }
                                // Dan: imaginea proprie a cardului - vezi maybeCaptureSyntheticThumbnail.
                                // Daca prima piesa n-are inca thumbnail, ramane pe generica pana cand
                                // thumbReadyObserver (MainTvModel) reincearca la aparitia lui.
                                maybeCaptureSyntheticThumbnail(plId, list.getOrNull(startIndex))
                            } else {
                                // addMedia a esuat -> fallback la comportamentul vechi (marker pe head),
                                // doar pentru sesiunea curenta.
                                Log.w(TAG, "isolated: addMedia('$synthMrl') a esuat -> fallback marker pe head")
                                val head = list.getOrNull(startIndex)
                                isolatedMarkedMediaId = head?.id ?: -1L
                                if (head != null && head.id > 0L && !settings.getBoolean(KEY_INCOGNITO, false)) {
                                    head.setStringMeta(MediaWrapper.META_APPLICATION_SPECIFIC, "$plId|$plTitle")
                                    head.markAsPlayed()
                                }
                            }
                        }
                    }
                }
                plContext == null && isInternalReload -> {
                    // reincarcare interna (forceSW / comutare HW-SW) - contextul si piesa marcata
                    // raman neschimbate. Orice alt load() ne-armat cade pe ramura urmatoare.
                }
                else -> {
                    curPlaylistId = -1L
                    curPlaylistTitle = ""
                    isolatedTrackIds = emptySet()
                    isolatedMarkedMediaId = -1L
                    isolatedRemovedPlaylistId = -1L
                    isolatedHistoryAddedIds = emptySet()
                    incognitoMediaUri = null
                    // Curatam un marker vechi DOAR la o redare cu adevarat single (o piesa in lista) -
                    // nu la o lista intreaga, ca sa nu stergem markerul piesei-card.
                    val starting = list.getOrNull(currentIndex)
                    if (list.size <= 1 && starting != null && starting.id > 0L) withContext(Dispatchers.IO) {
                        val existing = starting.getMetaString(MediaWrapper.META_APPLICATION_SPECIFIC)
                        if (!existing.isNullOrEmpty()) starting.setStringMeta(MediaWrapper.META_APPLICATION_SPECIFIC, "")
                    }
                }
            }
        }

        // Add handler after loading the list
        mediaList.addEventListener(this@PlaylistManager)
        val instance = Settings.getInstance(AppContextProvider.appContext)
        if (!avoidErasingStop) instance.putSingle(AUDIO_STOP_AFTER, -1)
        stopAfter = instance.getInt(AUDIO_STOP_AFTER, -1)
        if (stopAfter < position) stopAfter = -1
        clearABRepeat()
        player.setRate(1.0f, false)
        // Dan (ANALIZA PLAYLIST, Pas 1, 2026-09-22): modul repeat se citeste O SINGURA DATA aici,
        // la incarcarea unei liste NOI - nu la fiecare piesa (vezi mai jos, scos din playIndex()).
        // Altfel "repeat lista" pus manual se resetea singur la urmatoarea piesa cu alt tip
        // (video/audio), fiindca playIndex() ruleaza si la next()/previous(), nu doar la load().
        setRepeatTypeFromSettings()
        playIndex(currentIndex)
        service.onPlaylistLoaded()
        if (mlUpdate) {
            if (org.videolan.tools.DanDiag.ENABLED) Log.i(TAG, "DIAG load: mlUpdate=true, about to replaceWith(...updateWithMLMeta()) - drops any in-memory-only flags (e.g. MEDIA_FROM_START) on the old objects")
            service.awaitMedialibraryStarted()
            mediaList.replaceWith(withContext(Dispatchers.IO) { mediaList.copy.updateWithMLMeta() })
            getCurrentMedia()?.let { refreshTrackMeta(it) }
            if (BuildConfig.BETA) {
                Log.d(TAG, "load after ml update with values: ")
                mediaList.copy.forEach { Log.d(TAG, "Media location: ${it.uri}") }
            }
            service.onMediaListChanged()
            service.showNotification()
        }
        if (settings.getBoolean(KEY_AUDIO_FORCE_SHUFFLE, false) && getCurrentMedia()?.type == MediaWrapper.TYPE_AUDIO && !shuffling && canShuffle()) shuffle()
        if (settings.getLong(SLEEP_TIMER_DEFAULT_INTERVAL, -1L) != -1L) {
            service.waitForMediaEnd = settings.getBoolean(SLEEP_TIMER_DEFAULT_WAIT, false)
            service.resetOnInteraction = settings.getBoolean(SLEEP_TIMER_DEFAULT_RESET_INTERACTION, false)
            val sleepTime = Calendar.getInstance()
            sleepTime.timeInMillis += settings.getLong(SLEEP_TIMER_DEFAULT_INTERVAL, -1L)
            sleepTime.set(Calendar.SECOND, 0)
            service.setSleepTimer(sleepTime)
        }
    }

    @Volatile
    private var loadingLastPlaylist = false
    fun loadLastPlaylist(type: Int = PLAYLIST_TYPE_AUDIO) : Boolean {
        if (loadingLastPlaylist) return true
        loadingLastPlaylist = true
        val currentMediaKey = when (type) {
            PLAYLIST_TYPE_AUDIO -> KEY_CURRENT_AUDIO
            PLAYLIST_TYPE_VIDEO -> KEY_CURRENT_MEDIA
            else -> KEY_CURRENT_MEDIA_RESUME
        }
        val locationsKey = when (type) {
            PLAYLIST_TYPE_AUDIO -> KEY_AUDIO_LAST_PLAYLIST
            PLAYLIST_TYPE_VIDEO -> KEY_MEDIA_LAST_PLAYLIST
            else -> KEY_MEDIA_LAST_PLAYLIST_RESUME
        }
        val audio = type == PLAYLIST_TYPE_AUDIO
        val currentMedia = settings.getString(currentMediaKey, "")
        if (currentMedia.isNullOrEmpty()) {
            loadingLastPlaylist = false
            return false
        }
        val locations = settings.getString(locationsKey, null)
                ?.split(" ".toRegex())?.dropLastWhile { it.isEmpty() }?.toTypedArray()
        if (locations.isNullOrEmpty()) {
            loadingLastPlaylist = false
            return false
        }
        launch {
            val playList = withContext(Dispatchers.Default) {
                locations.asSequence().mapTo(ArrayList(locations.size)) {
                    MLServiceLocator.getAbstractMediaWrapper(it.toUri())
                }
            }
            // load playlist
            // Dan (ANALIZA PLAYLIST, Pas 2, 2026-09-22): O SINGURA cheie (AUDIO_SHUFFLING), la fel
            // ca la repeat - shuffle-ul e legat de SESIUNEA de redare, nu de tipul piesei curente.
            // MEDIA_SHUFFLING nu se mai citeste/scrie nicaieri.
            shuffling = settings.getBoolean(AUDIO_SHUFFLING, false)
            val position = max(0, settings.getInt(if (audio) POSITION_IN_AUDIO_LIST else POSITION_IN_MEDIA_LIST, 0))
            savedTime = settings.getLong(if (audio) POSITION_IN_SONG else POSITION_IN_MEDIA, -1)
            if (!audio && position < playList.size && settings.getBoolean(VIDEO_PAUSED, false)) {
                playList[position].addFlags(MediaWrapper.MEDIA_PAUSED)
            }
            if (audio && position < playList.size) playList[position].addFlags(MediaWrapper.MEDIA_FORCE_AUDIO)
            load(playList, position, mlUpdate = true, avoidErasingStop = true)
            loadingLastPlaylist = false
            if (!audio) {
                val rate = settings.getFloat(VIDEO_SPEED, player.getRate())
                if (rate != 1.0f) player.setRate(rate, false)
            }
        }
        return true
    }

    fun play() {
        if (hasMedia()) player.play()
    }

    fun pause() {
        if (player.pause()) {
            savePosition()
            launch {
                //needed to save the current media in audio mode when it's a video played as audio
                saveCurrentMedia()
                saveMediaList()
            }
            if (getCurrentMedia()?.isPodcast == true) saveMediaMeta()
        }
    }

    @MainThread
    fun next(force : Boolean = false) {
        if (org.videolan.tools.DanDiag.ENABLED) Log.i(TAG, "DIAG next: called force=$force currentIndex=$currentIndex nextIndex=$nextIndex size=${mediaList.size()} repeating=${repeating.value}")
        mediaList.getMedia(currentIndex)?.let {
            if (it.type == MediaWrapper.TYPE_VIDEO || it.isPodcast) saveMediaMeta()
        }
        val size = mediaList.size()
        if (force || repeating.value != PlaybackStateCompat.REPEAT_MODE_ONE) {
            previous.push(currentIndex)
            currentIndex = nextIndex
            if (size == 0 || currentIndex < 0 || currentIndex >= size) {
                if (org.videolan.tools.DanDiag.ENABLED) Log.w(TAG, "DIAG next: Warning: invalid next index, aborted ! currentIndex=$currentIndex size=$size")
                stop()
                return
            }
            videoBackground = videoBackground || (!player.isVideoPlaying() && player.canSwitchToVideo())
        }
        if (org.videolan.tools.DanDiag.ENABLED) Log.i(TAG, "DIAG next: launching playIndex(${currentIndex}) uri=${mediaList.getMedia(currentIndex)?.uri}")
        launch { playIndex(currentIndex) }
    }

    fun restart() {
        val isPlaying = player.isPlaying() && isAudioList()
        stop()
        if (isPlaying) PlaybackService.loadLastAudio(service)
    }

    @MainThread
    fun restartCurrentMedia() {
        if (org.videolan.tools.DanDiag.INST) Log.i("DIAG_INST", "restartCurrentMedia: lista=${mediaList.size()} -> ${if (mediaList.size() == 0) "player.restart (motor nou)" else "reincarcare pe playerul vechi"}")
        if (mediaList.size() == 0) {
            // Nimic in redare: MediaPlayer-ul persistent din PlayerController poate fi inca legat
            // de o instanta LibVLC veche (dupa un VLCInstance.restart() declansat de o schimbare de
            // setare din ecranele de preferinte). playIndex() ar fi oricum no-op pe lista goala, asa
            // ca in schimb re-cream MediaPlayer-ul pe instanta LibVLC curenta - astfel PRIMUL film
            // deschis dupa schimbare foloseste optiunile noi de instanta (ex. --freetype-* pentru
            // subtitrari). NU inchide activitatea (player.restart() != PlaylistManager.stop()) si nu
            // se declanseaza la deschiderile normale de film (restartCurrentMedia e apelat exclusiv
            // din traseul de restart-din-setari). Cazul "film in redare" ramane neschimbat mai jos.
            player.restart()
            return
        }
        val currentTime = player.getCurrentTime()
        savedTime = currentTime
        launch { playIndex(currentIndex, forceRestart = true) }
    }

    fun stop(systemExit: Boolean = false, video: Boolean = false) {
        if (org.videolan.tools.DanDiag.INST) Log.i("DIAG_INST", "PlaylistManager.stop systemExit=$systemExit", Throwable("cine"))
        if (org.videolan.tools.DanDiag.ENABLED) Log.i(TAG, "DIAG stop: systemExit=$systemExit video=$video currentIndex=$currentIndex size=${mediaList.size()}", Exception("DIAG stop call stack"))
        autoPiPPlaylistSession = false
        clearABRepeat()
        if (stopAfter != -1) Settings.getInstance(AppContextProvider.appContext).putSingle(AUDIO_STOP_AFTER, stopAfter)
        stopAfter = -1
        videoBackground = false
        val job = getCurrentMedia()?.let {
            savePosition(video = video)
            launch(start = CoroutineStart.UNDISPATCHED) {
                saveMediaMeta().join()
                // Dan: DUPA salvarea finala (care inca trebuie sa respecte izolarea/incognito-piesa),
                // curata starea - altfel curPlaylistId / incognitoMediaUri / pendingPlaylistContext /
                // isolatedRemovedPlaylistId se scurg in redarea urmatoare pana cand ramura else din load()
                // ruleaza. incognito-piesa e strict de sesiune -> dispare la stop().
                clearIsolatedIncognitoState()
                if (AndroidDevices.isAndroidTv && AndroidUtil.isOOrLater && video) {
                    setResumeProgram(service.applicationContext, it)
                    updateNextProgramAfterThumbnailGeneration(service, service.applicationContext, it)
                }
            }
        }
        // Fara media curenta: nu e nimic de salvat, curata direct (job de mai sus nu se creeaza).
        if (job == null) clearIsolatedIncognitoState()
        service.setSleepTimer(null)
        mediaList.removeEventListener(this)
        previous.clear()
        currentIndex = -1
        if (systemExit) player.release()
        else player.restart()
        mediaList.clear()
        showAudioPlayer.value = false
        service.onPlaybackStopped(systemExit)
        //Close video player if started
        LocalBroadcastManager.getInstance(ctx).sendBroadcast(Intent(EXIT_PLAYER))
        if (systemExit) launch(start = CoroutineStart.UNDISPATCHED) {
            job?.join()
            cancel()
            player.cancel()
        }
        playingState.value = false
    }

    @MainThread
    fun previous(force: Boolean) {
        mediaList.getMedia(currentIndex)?.let { if (it.type == MediaWrapper.TYPE_VIDEO) saveMediaMeta() }
        if (hasPrevious() &&
                ((force || !player.seekable || (player.getCurrentTime() < PREVIOUS_LIMIT_DELAY) || (lastPrevious != -1L && System.currentTimeMillis() - lastPrevious < PREVIOUS_LIMIT_DELAY)))) {
            val size = mediaList.size()
            currentIndex = prevIndex
            if (previous.size > 0) previous.pop()
            if (size == 0 || prevIndex < 0 || currentIndex >= size) {
                Log.w(TAG, "Warning: invalid previous index, aborted !")
                player.stop()
                return
            }
            launch { playIndex(currentIndex) }
            lastPrevious = -1L
        } else {
            player.setPosition(0F)
            lastPrevious = System.currentTimeMillis()
        }
    }

    // Dan (ANALIZA PLAYLIST, Pas 3, 2026-09-22): API explicit, ca la setRepeatType() - nu mai
    // inverseaza orbeste. Doua comenzi "shuffle" venite din locuri diferite (telecomanda + PIP)
    // odata cereau amandoua un toggle si puteau anula una pe alta; setShuffle(on) e idempotent -
    // a doua comanda cu aceeasi valoare nu mai face nimic.
    @MainThread
    fun setShuffle(on: Boolean) {
        if (shuffling == on) return
        if (shuffling) previous.clear()
        shuffling = on
        savePosition()
        launch { determinePrevAndNextIndices() }
    }

    // Dan (ANALIZA PLAYLIST, Pas 3, 2026-09-22): ramane doar scurtatura de UI (butonul de
    // shuffle) - orice alt apelant nou ar trebui sa cheme setShuffle(on) direct.
    @MainThread
    fun shuffle() {
        setShuffle(!shuffling)
    }

    /**
     * Will set the repeating variable from the value that has been saved in settings
     */
    // Dan (ANALIZA PLAYLIST, fix intarziere, 2026-09-22): NU mai lanseaza un coroutine SEPARAT
    // (AppScope.launch) - de cand se apeleaza o singura data, din load() (Pas 1), acel coroutine
    // separat putea rula DUPA ce playIndex() pornea deja player-ul, asa ca UI-ul arata scurt
    // valoarea veche/default inainte sa "sara" la cea corecta (intarzierea vazuta pe device).
    // load() e deja suspend - emit() direct, in acelasi coroutine, elimina cursa.
    // Dan (ANALIZA PLAYLIST, Pas 2, 2026-09-22): O SINGURA cheie (PLAYLIST_AUDIO_REPEAT_MODE_KEY,
    // pastrata ca atare - era deja implicita in init{}), NU mai depinde de tipul piesei curente.
    // PLAYLIST_VIDEO_REPEAT_MODE_KEY nu se mai citeste/scrie nicaieri - modul e legat de SESIUNEA
    // de redare (playlist/folder/etc.), nu de tipul fiecarei piese.
    private suspend fun setRepeatTypeFromSettings() {
        repeating.emit(settings.getInt(PLAYLIST_AUDIO_REPEAT_MODE_KEY, PlaybackStateCompat.REPEAT_MODE_NONE))
    }

    // Dan (ANALIZA PLAYLIST, Pas 2, 2026-09-22): scriere directa, sincrona, pe repeating.value -
    // nu mai trece prin AppScope.launch { emit(...) } urmat de citirea repeating.value pe linia
    // urmatoare, care putea citi valoarea VECHE (cursa: emit() e async, linia de dedesubt rula
    // imediat). O SINGURA cheie (PLAYLIST_AUDIO_REPEAT_MODE_KEY), la fel ca la citire.
    @MainThread
    fun setRepeatType(repeatType: Int) {
        repeating.value = repeatType
        settings.putSingle(PLAYLIST_AUDIO_REPEAT_MODE_KEY, repeatType)
        savePosition()
        launch { determinePrevAndNextIndices() }
    }

    fun setRenderer(item: RendererItem?) {
        player.setRenderer(item)
        showAudioPlayer.value = PlayerController.playbackState != PlaybackStateCompat.STATE_STOPPED && (item !== null || !player.isVideoPlaying())
    }

    suspend fun playIndex(index: Int, flags: Int = 0, forceResume:Boolean = false, forceRestart:Boolean = false) {
        org.videolan.vlc.util.DanMediaOpen.onOpen()   // Dan (2026-12-25): wallpaper - efortul deschiderii nu se numara
        if (org.videolan.tools.DanDiag.ENABLED) Log.i(TAG, "DIAG playIndex: entry index=$index uri=${mediaList.getMedia(index)?.uri} size=${mediaList.size()}")
        if (danFreshAfterMinimized) danFreshAfterMinimized = false
        else videoBackground = videoBackground || (!player.isVideoPlaying() && player.canSwitchToVideo())
        if (mediaList.size() == 0) {
            Log.w(TAG, "Warning: empty media list, nothing to play !")
            return
        }
        currentIndex = if (isValidPosition(index)) {
            index
        } else {
            Log.w(TAG, "Warning: index $index out of bounds")
            0
        }

        val mw = mediaList.getMedia(index) ?: return
        // Dan (2026-12-21): "Total" ("6") - orice deschidere (file manager, History, playlist, carduri) direct in fereastra PIP,
        // ca o sesiune de playlist cu PIP. Filmele din afara (DNO / alta aplicatie) - nu (raman ca acum; PIP doar manual din player).
        if (settings.getString(KEY_VIDEO_APP_SWITCH, "0") == "6"
                && !mw.hasFlag(MediaWrapper.MEDIA_DIRECT_NETWORK_OPEN) && !mw.hasFlag(MediaWrapper.MEDIA_EXTERNAL_FALLBACK_OPEN))
            autoPiPPlaylistSession = true
        val mediaFromMl = medialibrary.getMedia(mw.uri)
        // Dan: nu suprascrie un mw.time pus DEJA de apelant (toggleHW()/forceSW() seteaza timpul
        // live exact chiar inainte de a reincarca) cu valoarea din DB - aceasta poate fi un "fast
        // seek" imprecis aterizat departe de tinta (MPEG cu keyframe rare) sau poate fi -1 daca
        // nativul tocmai a resetat progresul ("aproape de inceput" - Media.cpp computePositionType,
        // frecvent pe clipuri scurte). Fara garda, fiecare comutare HW/SW acumula eroarea sau
        // sarea la 0. Pentru o deschidere normala mw.time e oricum 0 la constructie, deci
        // comportamentul ramane neschimbat.
        if (mediaFromMl != null && mw.time <= 0L)
            mw.time = mediaFromMl.time

        // Dan: aplica preferinta HW/SW salvata (META_FORCE_SW), DOAR la o deschidere cu adevarat
        // noua - daca apelantul (toggleHW()/forceSW()) a pus deja un flag HW/SW pe acest mw chiar
        // inainte de reincarcare, nu-l suprascriem (acelasi motiv ca la garda de mw.time de mai
        // sus: salvarea in DB e asincrona, poate sa nu se fi terminat inca). Nu atinge pragurile/
        // criteriile CodecHardwareManager - doar seteaza flag-ul de intrare, la fel cum face
        // toggleHW()/forceSW() manual; verificarea de prag de la Vout ramane neschimbata si tot
        // poate forta SW ulterior, independent, daca fisierul chiar o cere.
        if (mediaFromMl != null && !mw.hasFlag(MediaWrapper.MEDIA_NO_HWACCEL) && !mw.hasFlag(0x800)) {
            // Dan (2026-12-13): 1 = SW ales din buton, 2 = HW ales din buton (criteriul suprem, :dan-hw-override); 0 = criteriile
            when (mediaFromMl.getMetaLong(MediaWrapper.META_FORCE_SW)) {
                1L -> mw.addFlags(MediaWrapper.MEDIA_NO_HWACCEL)
                2L -> mw.addFlags(0x800)
            }
        }

        val isInCustomPiP: Boolean = service.isInPiPMode.value ?: false
        // Dan (2026-12-25): PIP-ul de SISTEM si pentru streamuri (IPTV) - la PRIMA deschidere merg pe drumul filmelor (ramura
        // "Start VideoPlayer" de mai jos): intai playerul gol, PIP la "Opening", apoi redarea. Inainte streamul pornea ca sunet
        // si playerul se deschidea peste redare, pe ecran intreg. Cu PIP-ul deja deschis ramane in el (danStaysInPip).
        // Fereastra proprie (bifa pusa), audio, comutarea HW/SW si playerul deja pe ecran intreg - neschimbate.
        val danSkipStreamPip = danSkipStreamAutoPiPOnce
        danSkipStreamAutoPiPOnce = false
        val danStreamAsFilm = autoPiPPlaylistSession && !danSkipStreamPip && mw.type != MediaWrapper.TYPE_VIDEO && danIsStream(mw)
                && !settings.getBoolean(POPUP_FORCE_LEGACY, true) && AndroidDevices.hasPiP && AndroidDevices.pipAllowed
                && !service.isPlayingPopup && !isInCustomPiP && !player.isVideoPlaying() && !player.hasRenderer
                && !service.fullscreenAudioPlayerVisible && !videoBackground && isAppStarted()
                && pendingPlayerLaunchIndex != currentIndex
                && !mw.hasFlag(MediaWrapper.MEDIA_FORCE_AUDIO)
                && !mw.hasFlag(MediaWrapper.MEDIA_DIRECT_NETWORK_OPEN) && !mw.hasFlag(MediaWrapper.MEDIA_EXTERNAL_FALLBACK_OPEN)
        val danStaysInPip = isInCustomPiP && !service.isPlayingPopup && danIsStream(mw) && player.isVideoPlaying()
        // Dan (2026-09-27): fereastra PROPRIE nu se mai inchide la o piesa fara imagine.
        // Inainte se inchidea fiindca nu avea ce arata - acum trece pe mod poza: coperta piesei,
        // altfel ic_song_big (vezi PopupManager.updateAudioCover()). Suprafata video ramane
        // atasata, poza se deseneaza peste ea, deci nu se re-ataseaza nimic.
        // PIP-ul de SISTEM ramane neschimbat: acolo nu avem ce desena, fereastra e a activitatii.
        if (mw.type != MediaWrapper.TYPE_VIDEO && isInCustomPiP) {
            if (service.isPlayingPopup || danStaysInPip) {
                // nimic: fereastra ramane deschisa, in mod poza (streamul: in PIP-ul de sistem, pe aceeasi suprafata)
            } else {
                // PIP real (sistem): activitatea e inca vie, EXIT_PLAYER ajunge la ea normal.
                // Inchide fereastra PIP (acelasi EXIT_PLAYER deja folosit de stop(), fara
                // restul efectelor lui stop()) si asteapta efectiv inchiderea (isInPiPMode ->
                // false in VideoPlayerActivity.onStop()) inainte de a continua - nu doar
                // trimitem comanda si continuam in paralel.
                LocalBroadcastManager.getInstance(ctx).sendBroadcast(Intent(EXIT_PLAYER))
                withTimeoutOrNull(1500) { service.isInPiPMode.asFlow().first { !it } }
            }
        }
        if (mw.type == MediaWrapper.TYPE_VIDEO && !isAppStarted() && !isInCustomPiP) videoBackground = true
        val isVideoPlaying = mw.type == MediaWrapper.TYPE_VIDEO && player.isVideoPlaying()
        // Consumat neconditionat: orice alt playIndex() invalideaza lansarea in curs.
        val selfLaunchedPlayer = pendingPlayerLaunchIndex == currentIndex
        pendingPlayerLaunchIndex = -1
        // Acelasi principiu pentru pendingAutoPiPMediaId (PIP2): daca media care porneste acum nu
        // e cea care a armat cererea, invalideaz-o - nu trebuie sa "sara" pe un video neinrudit.
        if (pendingAutoPiPMediaId != -1L && pendingAutoPiPMediaId != mw.id) pendingAutoPiPMediaId = -1L
        if (autoPiPSessionMediaId != -1L && autoPiPSessionMediaId != mw.id) {
            // Daca suntem inca intr-o fereastra PIP reala (comutare intre 2 video-uri din
            // playlist, ramanand in PIP), propaga marcajul de sesiune pe noul media - altfel
            // BACK dupa un expand ulterior nu ar mai reintra in PIP pentru al doilea video.
            // Daca NU mai suntem in PIP (sesiunea chiar s-a incheiat), invalideaza normal.
            autoPiPSessionMediaId = if (isInCustomPiP) mw.id else -1L
        }
        // Dan (ANALIZA PLAYLIST, Pas 1, 2026-09-22): NU se mai apeleaza setRepeatTypeFromSettings()
        // aici - playIndex() ruleaza la FIECARE piesa (inclusiv next()/previous()), rescriind
        // modul dupa tipul piesei curente si stergand "repeat lista" pus manual. Citirea unica
        // s-a mutat in load(), la incarcarea unei liste NOI (vezi acolo).
        if (!videoBackground && (isVideoPlaying || danStaysInPip)) mw.addFlags(MediaWrapper.MEDIA_VIDEO)
        if (videoBackground) {
            danMarkMinimized(mw)
            mw.addFlags(MediaWrapper.MEDIA_FORCE_AUDIO)
        }
        if (isBenchmark) mw.addFlags(MediaWrapper.MEDIA_BENCHMARK)
        parsed = false
        player.switchToVideo = false
        if (mw.uri.scheme == "content") withContext(Dispatchers.IO) { MediaUtils.retrieveMediaTitle(mw) }

        if ((mw.type != MediaWrapper.TYPE_VIDEO && !danStreamAsFilm) || isVideoPlaying || player.hasRenderer
                || mw.hasFlag(MediaWrapper.MEDIA_FORCE_AUDIO)) {
            var uri = withContext(Dispatchers.IO) { FileUtils.getUri(mw.uri) }
            if (uri == null) {
                if (org.videolan.tools.DanDiag.ENABLED) Log.w(TAG, "DIAG playIndex: FileUtils.getUri returned null for mw.uri=${mw.uri}, skipping media")
                skipMedia()
                return
            }
            // Dan (2026-09-27): o imagine mai mare decat ecranul se deschide dintr-o copie
            // micsorata, pusa in cache-ul temporar. Ecranul nu poate arata mai mult, iar cadrul
            // de ~88 MB al unei poze de 22 de megapixeli era cauza ecranului negru. Pentru orice
            // altceva - film, sunet, imagine care incape - functia intoarce null si nu se schimba
            // absolut nimic.
            withContext(Dispatchers.IO) { DanBigImageOpener.substitute(ctx, uri!!) }?.let {
                uri = it
            }
            //PiP TV - skipped for media resolved via Direct Network Open, or for a fresh
            //external "Open with" that fell back to the standard indirect open after Direct
            //Network Open failed to resolve it (MEDIA_EXTERNAL_FALLBACK_OPEN): on both flows
            //the video surface is already attached by VideoPlayerActivity's own bootstrap
            //before this very first playIndex() call, making isVideoPlaying a false positive
            //here and triggering a redundant self-relaunch that interrupts the native input
            //mid-open. Every other caller (real PiP resume, playlist advance, etc.) is
            //unaffected.
            //Also skipped when already in a real PiP window (isInCustomPiP) - any
            //startActivity() targeting this singleTask activity was confirmed on-device to
            //exit PiP regardless of launch-bounds options, so the only way to keep an
            //automatic playlist/folder advance in PiP is to not call it at all. Playback
            //(player.startPlayback/setSlaves below) is unaffected either way.
            //Also skipped when this very playIndex() is the call-back of the "first video"
            //branch below (selfLaunchedPlayer): the player we would relaunch is the one that
            //just called us, it is already in the foreground, and the extra startActivity()
            //lands in the middle of the native input open - fatal for SMB/network sources,
            //where that open takes real wall-clock time (confirmed on-device: 1.5s in, the
            //relaunch cancels the in-flight SMB read, libVLC sees a false EOF and stops).
            if (!isBenchmark && AndroidDevices.isTv && isVideoPlaying && !isInCustomPiP && !selfLaunchedPlayer && !mw.hasFlag(MediaWrapper.MEDIA_DIRECT_NETWORK_OPEN) && !mw.hasFlag(MediaWrapper.MEDIA_EXTERNAL_FALLBACK_OPEN)) {
                VideoPlayerActivity.startOpened(ctx, mw.uri, currentIndex)
            }
            val title = mw.getMetaLong(MediaWrapper.META_TITLE)
            if (title > 0) uri = "$uri#$title".toUri()

            val start: Long
            if (isVideoPlaying) {
                start = if (forceRestart
                    || videoResumeStatus == ResumeStatus.NEVER) 0L else getStartTime(mw)
                if (!forceResume && videoResumeStatus == ResumeStatus.ASK && start > 0 && isAppStarted()) {
                    waitForConfirmation.postValue(WaitConfirmation(mw.title, index, flags))
                    return
                }
            } else {
                start = if (forceRestart
                    || audioResumeStatus == ResumeStatus.NEVER) 0L else getStartTime(mw)
                if (!forceResume && audioResumeStatus == ResumeStatus.ASK && start > 0 && isAppStarted()) {
                    val confirmation = WaitConfirmation(mw.title, index, flags)
                    waitForConfirmationAudio.postValue(confirmation)
                    return
                }
            }
            //todo restore position as well when we move to VLC 4.0
            val media = mediaFactory.getFromUri(VLCInstance.getInstance(service), uri)
            // Dan (2026-12-19): film DVD in bucati (VTS_xx_1.VOB) -> motorul le citeste lipite, ca un singur film
            // (mecanismul VLC input-list / concat; bucatile care lipsesc sunt sarite). DOAR filmele deschise cu "Deschide ca DVD".
            if (org.videolan.vlc.util.DanDvdFolder.isWhole(service, uri)) {
                danDvdVobParts(uri)?.let { media.addOption(":input-list=$it") }
                // titlul afisat in player = numele folderului (doar in memorie; titlul salvat al fisierului neatins)
                org.videolan.vlc.util.DanDvdFolder.title(service, uri)?.let { mw.title = it }
                // subtitrarea cu numele folderului (gasita la "Deschide ca DVD")
                val danDvdSub = org.videolan.vlc.util.DanDvdFolder.subtitle(service, uri)
                danDvdSub?.let {
                    media.addSlave(org.videolan.libvlc.interfaces.IMedia.Slave(org.videolan.libvlc.interfaces.IMedia.Slave.Type.Subtitle, 4, it))
                }
                // Dan (2026-12-24): fara subtitrare memorata (ex. pornit din History) - folderul se citeste in fundal, filmul
                // porneste imediat; subtitrarea gasita se ataseaza filmului care ruleaza si se tine minte
                if (danDvdSub == null) launch(Dispatchers.IO) {
                    val folder = org.videolan.vlc.util.DanDvdFolder.folderOfPart(uri ?: return@launch) ?: return@launch
                    val dvd = org.videolan.vlc.util.DanDvdFolder.detect(service, folder) ?: return@launch
                    val sub = dvd.subtitle ?: return@launch
                    if (android.net.Uri.decode(dvd.part1.toString()) != android.net.Uri.decode(uri.toString())) return@launch
                    org.videolan.vlc.util.DanDvdFolder.remember(service, dvd)
                    withContext(Dispatchers.Main) { if (getCurrentMedia() === mw) player.addSubtitleTrack(sub, true) }
                }
            }
            //fixme workaround to prevent the issue described in https://code.videolan.org/videolan/vlc-android/-/issues/2106
            if (shouldDisableCookieForwarding) {
                shouldDisableCookieForwarding = false
                media.addOption(":no-http-forward-cookies")
            }
            settings.getString(HTTP_USER_AGENT, null)?.let {
                 media.addOption(":http-user-agent=$it")
            }
            val dav1dThreadNumber = settings.getString(DAV1D_THREAD_NUMBER, "") ?: ""
            if (dav1dThreadNumber.isNotEmpty() && dav1dThreadNumber.toInt() >= 1) {
                media.addOption(":dav1d-thread-frames=$dav1dThreadNumber")
            }
            //todo in VLC 4.0, this should be done by using libvlc_media_player_set_time instead of start-time
            if (start > 0L) {
                // Dan Player Universal: NU :start-time la reluare. Seek-ul exact de la deschidere
                // face ~2.8s preroll HEVC + audio termina preroll-ul inaintea video-ului -> ceasul
                // master (audio) avanseaza cat timp video-ul prerolleaza -> lag de recuperat ->
                // ~30s de artefacte/catch-up dupa fiecare comutare HW/SW (care e restart complet).
                // In schimb: setTime(start, fast) dupa ce playerul devine seekable (mai jos) ->
                // reseteaza ceasul la punctul real de aterizare -> zero catch-up. Cost: flash
                // scurt de frame 0 la pornire. Pornirea de la 0 nu e afectata.
                pendingResumeSeekMs = start
            } else {
                pendingResumeSeekMs = 0L
                media.addOption(":start-time=0")
            }
            media.addOption(":no-sout-chromecast-video")
            VLCOptions.setMediaOptions(media, ctx, flags or mw.flags, PlaybackService.hasRenderer(), mw)
            /* keeping only video during benchmark */
            if (isBenchmark) {
                media.addOption(":no-audio")
                media.addOption(":no-spu")
                if (isHardware) {
                    media.addOption(":codec=mediacodec_ndk,mediacodec_jni,none")
                    isHardware = false
                }
            }
            media.setEventListener(this@PlaylistManager)
            service.danPipBeforeNextFilm()   // Dan (2026-12-05): PIP SDR - fereastra pe drumul original (cu garda HDR) INAINTE de filmul urmator
            // Dan (2026-12-12): PIP - negrul din rama pus INAINTE ca imaginea veche sa fie scoasa (film nou / repetare): pana acum
            // venea abia la "Opening", ~90 ms dupa (dovedit Streamer .253) -> rama goala, se vedea prin ea. Fara PIP / audio = nimic.
            service.danPipVideoStopping()
            danPlResumeStart(mw)
            player.startPlayback(media, mediaplayerEventListener, start)
            player.setSlaves(media, mw)
            if (browserAudioActive) player.setVolume(0)
            newMedia = true
            determinePrevAndNextIndices()
            service.onNewPlayback()
            // Dan (2026-09-27): veriga care lipsea la PIP audio.
            //
            // showPopupDirect() de mai jos e pe ramura CEALALTA, cea pentru video. O piesa audio
            // intra mereu pe ramura asta, deci nu ajungea niciodata la fereastra: prima
            // deschidere dintr-un playlist cu Auto pornit sarea pe ecranul intreg
            // (AudioPlayerActivity), si doar daca fereastra era DEJA deschisa piesa ramanea in ea.
            //
            // Aceleasi conditii ca la video, niciuna in plus: sesiune de playlist cu Auto armata,
            // fereastra inca nedeschisa, motorul propriu activ, permisiunea de suprapunere data.
            // Dan (2026-11-20): si NU peste un ecran intreg - nici cand playerul video tine deja
            // suprafata (crash "Can't set view when already attached"), nici peste playerul audio
            // (piesa schimbata din el ramane in el).
            if (mw.type != MediaWrapper.TYPE_VIDEO && autoPiPPlaylistSession && !danPipMinimized
                    && !service.isPlayingPopup && !isInCustomPiP && !player.isVideoPlaying()
                    && !service.fullscreenAudioPlayerVisible
                    && settings.getBoolean(POPUP_FORCE_LEGACY, true)
                    && org.videolan.vlc.util.Permissions.canDrawOverlays(ctx)) {
                clearAutoPiP()
                markAutoPiPSession(mw.id)
                // Fara startPlaybackOnSurfaceReady: redarea a pornit deja mai sus, fereastra doar
                // se ataseaza peste ea. showPopupDirect() ar cere o repornire inutila.
                service.showPopupOverCurrent()
            }
        } else { //Start VideoPlayer for first video, it will trigger playIndex when ready.
            if (player.isPlaying()) player.stop()
            // Sesiune de playlist cu Auto/PIP2 activ (armat de MediaListActivity la pornire) -
            // armeaza si aici, centralizat, ca sa acopere si avansul natural intre track-uri
            // (next(), ex. audio se termina -> urmeaza un video), nu doar click-ul initial.
            if (autoPiPPlaylistSession) armAutoPiP(mw.id)
            pendingPlayerLaunchIndex = currentIndex
            // Dan - Obiectiv PIP nativ VLC, punctul 1: cu motorul propriu activ SI sesiunea deja
            // armata pentru Auto/PIP2 (deci acest video e oricum destinat ferestrei proprii, nu
            // unei deschideri normale), deschidem direct fereastra proprie - fara trecerea prin
            // fullscreen. Acelasi mecanism ca la VideoPlayerActivity mai jos (suprafata atasata ->
            // onSurfacesCreated() re-apeleaza playIndex() cu areViewsAttached()==true, ceea ce
            // schimba decizia de mai sus de la "lanseaza" la "reda efectiv") - doar ca sursa
            // suprafetei e fereastra proprie (PopupManager), nu VideoPlayerActivity.
            // canDrawOverlays: fara aceasta garda, addView() pe fereastra proprie arunca
            // SecurityException pe device fara permisiunea de overlay (nu mai trece prin
            // VideoPlayerActivity.switchToPopup(), care azi face exact aceasta verificare) -
            // cazul de fallback (fara permisiune) ramane pe calea veche, deja seteaza permisiunea
            // corect data viitoare cand utilizatorul trece manual prin player.
            // Dan (2026-11-20): nu peste playerul audio pe tot ecranul - filmul merge atunci in
            // playerul video pe tot ecranul (ramura de mai jos), nu in fereastra peste playerul audio.
            if (autoPiPPlaylistSession && !service.isPlayingPopup && !service.fullscreenAudioPlayerVisible && settings.getBoolean(POPUP_FORCE_LEGACY, true) && org.videolan.vlc.util.Permissions.canDrawOverlays(ctx)) {
                // Dan - Obiectiv PIP nativ VLC, punctul 2a (fix): singurii consumatori ai
                // pendingAutoPiPMediaId (armat mai sus) sunt in VideoPlayerActivity.
                // tryConsumeAutoPiP() - calea directa il ocoleste complet, deci cererea ramane
                // armata la nesfarsit. La prima extindere spre fullscreen ulterioara,
                // VideoPlayerActivity ar gasi cererea inca armata si s-ar auto-anula inapoi in
                // fereastra (switchToPopup() din tryConsumeAutoPiP()). Deschiderea directa a
                // ferestrei ESTE consumarea cererii - markAutoPiPSession e obligatoriu, altfel se
                // pierde "BACK din player reintra in PIP".
                clearAutoPiP()
                markAutoPiPSession(mw.id)
                service.showPopupDirect()
            } else {
                VideoPlayerActivity.startOpened(ctx, mw.uri, currentIndex)
            }
        }
    }

    private fun skipMedia() {
        if (currentIndex != nextIndex) next()
        else stop()
    }

    fun onServiceDestroyed() {
        player.release()
    }

    fun setBrowserAudio(enable: Boolean) {
        if (browserAudioActive == enable) return
        browserAudioActive = enable
        if (enable) {
            preBrowserVolume = player.getVolume()
            player.setVolume(0)
        } else {
            player.setVolume(if (preBrowserVolume >= 0) preBrowserVolume else 100)
            preBrowserVolume = -1
        }
    }

    @MainThread
    fun switchToVideo(): Boolean {
        val media = getCurrentMedia()
        if (media === null || media.hasFlag(MediaWrapper.MEDIA_FORCE_AUDIO) || !player.canSwitchToVideo())
            return false
        val hasRenderer = player.hasRenderer
        videoBackground = false
        showAudioPlayer.postValue(false)
        if (player.isVideoPlaying() && !hasRenderer) {//Player is already running, just send it an intent
            player.setVideoTrackEnabled(true)
            // Dan (2026-12-25): canal schimbat in PIP-ul de sistem - playerul ramane in fereastra, neatins (ca la filme)
            if (service.isInPiPMode.value == true && !service.isPlayingPopup && danIsStream(media)) return true
            LocalBroadcastManager.getInstance(service).sendBroadcast(
                    VideoPlayerActivity.getIntent(PLAY_FROM_SERVICE,
                            media, false, currentIndex))
        } else if (!player.switchToVideo) { //Start the video player
            VideoPlayerActivity.startOpened(AppContextProvider.appContext, media.uri, currentIndex)
            if (!hasRenderer) player.switchToVideo = true
        }
        return true
    }

    fun setVideoTrackEnabled(enabled: Boolean) {
        if (!hasMedia() || !player.isPlaying()) return
        if (enabled) getCurrentMedia()?.addFlags(MediaWrapper.MEDIA_VIDEO)
        else getCurrentMedia()?.removeFlags(MediaWrapper.MEDIA_VIDEO)
        if (!enabled) service.danPipVideoStopping()   // Dan (2026-12-06): PIP - negrul din rama revine imediat
        player.setVideoTrackEnabled(enabled)
    }

    fun hasPrevious() = prevIndex != -1

    fun hasNext() = nextIndex != -1

    @MainThread
    override fun onItemAdded(index: Int, mrl: String) {
        if (BuildConfig.DEBUG) Log.i(TAG, "CustomMediaListItemAdded")
        if (currentIndex >= index && !expanding) ++currentIndex
        addUpdateActor.trySend(Unit)
    }

    @OptIn(ObsoleteCoroutinesApi::class)
    private val addUpdateActor = actor<Unit>(capacity = Channel.CONFLATED) {
        for (update in channel) {
            determinePrevAndNextIndices()
            executeUpdate()
            saveMediaList()
        }
    }

    @MainThread
    override fun onItemRemoved(index: Int, mrl: String) {
        if (BuildConfig.DEBUG) Log.i(TAG, "CustomMediaListItemDeleted")
        val currentRemoved = currentIndex == index
        if (currentIndex >= index && !expanding) --currentIndex
        launch {
            determinePrevAndNextIndices()
            if (currentRemoved && !expanding) {
                when {
                    nextIndex != -1 -> next()
                    currentIndex != -1 -> playIndex(currentIndex, 0)
                    else -> stop()
                }
            }
            executeUpdate()
            saveMediaList()
        }
    }

    private fun executeUpdate() {
        service.executeUpdate(true)
    }

    private fun playlistIsolated() = settings.getString(KEY_PLAYLIST_MODE_DUMMY, "normal") == "isolated"

    // Dan: reseteaza starea "mod izolat" + "incognito-piesa". Ramura else din load() curata deja
    // aceleasi campuri inline pentru pornirea urmatoare; aici acoperim oprirea fara un load() ulterior
    // (Back din player, oprire din notificare, stopAfter) - vezi apelul din stop().
    private fun clearIsolatedIncognitoState() {
        curPlaylistId = -1L
        curPlaylistTitle = ""
        isolatedTrackIds = emptySet()
        isolatedMarkedMediaId = -1L
        isolatedHistoryAddedIds = emptySet()
        incognitoMediaUri = null
        isolatedRemovedPlaylistId = -1L
        pendingPlaylistContext = null
    }

    // Dan: mod "izolat" Liste de redare - true => piesa NU trebuie sa intre separat in istoricul
    // nativ. Cardul playlistului e o intrare sintetica proprie (nu o piesa), deci TOATE piesele
    // reale ale playlistului izolat se suprima. Agnostic la tip, folosit identic in saveMediaMeta
    // si savePlaycount. In "normal" curPlaylistId nu e > 0.
    private fun isolatedSuppressed(mediaId: Long): Boolean {
        if (curPlaylistId <= 0L || mediaId !in isolatedTrackIds) return false
        if (mediaId in isolatedHistoryAddedIds) return false
        return true
    }

    private fun incognitoSuppressed(mw: MediaWrapper?) = incognitoMediaUri != null && mw?.uri?.toString() == incognitoMediaUri

    /* Dan (2026-09-27): bifa "Imagine" din Istoric redare, debifata - o poza redata NU mai intra
     * in istoric. Se opreste la scriere, ca la incognito, nu se ascunde la citire: ce e deja in
     * istoric ramane acolo, vizibil si de sters de utilizator daca vrea. Deschiderea pozei nu e
     * atinsa - se redau exact ca pana acum. */
    private fun danImagesSuppressed(mw: MediaWrapper?) = mw != null
            && !Settings.getInstance(AppContextProvider.appContext).getBoolean(KEY_DAN_IMAGES_ENABLED, false)
            && ThumbnailsProvider.isImageFile(mw.uri)

    // Dan: fisiere care NU trebuie sa ajunga in istoric daca sunt deschise ca media - subtitrari
    // si fisiere text (.srt/.txt/.ass/.vtt/.sub...), toate ajung TYPE_SUBTITLE prin defineType().
    // Playlist-urile (.m3u = TYPE_PLAYLIST) si stream-urile raman eligibile - se expandeaza corect.
    private fun isNotHistoryEligible(mw: MediaWrapper?) = mw?.type == MediaWrapper.TYPE_SUBTITLE

    /**
     * Buton "Incognito" - doar pentru piesa curenta in redare. La activare scoate piesa ACUM din
     * istoric (daca deja e acolo) si blocheaza saveMediaMeta/savePlaycount pentru ea cat timp e
     * activ; se dezactiveaza fie la un nou apas pe buton, fie automat la stop() (nu se persista
     * niciodata). Urmarita dupa URI, deci merge si la un film abia deschis (id inca 0). Nu atinge
     * KEY_INCOGNITO (modul incognito global existent).
     * @return noua stare (true = tocmai activat).
     */
    fun toggleIncognitoTrack(): Boolean {
        val current = getCurrentMedia() ?: return false
        val uri = current.uri?.toString() ?: return false
        val activate = incognitoMediaUri != uri
        incognitoMediaUri = if (activate) uri else null
        launch(Dispatchers.IO) {
            val m = medialibrary.findMedia(current) ?: return@launch
            // Dezactivare: readauga imediat in istoric (simetric cu removeFromHistory de la activare).
            // Altfel piesa reintra doar cand mai ruleaza un saveMediaMeta - des pe video, aproape
            // niciodata pe audio pana la finalul piesei.
            if (activate) m.removeFromHistory()
            else if (!settings.getBoolean(KEY_INCOGNITO, false) && !isNotHistoryEligible(current)) m.markAsPlayed()
        }
        return activate
    }

    fun isIncognitoTrack(): Boolean = incognitoMediaUri != null && getCurrentMedia()?.uri?.toString() == incognitoMediaUri

    /**
     * True cat timp ruleaza un playlist izolat -> UI inlocuieste butonul incognito cu butonul
     * "Adauga in istoric" (dreptunghi + punct).
     */
    fun isolatedPlaybackActive(): Boolean = curPlaylistId > 0L && playlistIsolated()

    /**
     * Dan (2026-11-16): film deschis prin DNO (file manager strain) cu "Incognito DNO" activ - nu
     * intra singur in istoric (vezi savePlaycount), deci butonul incognito n-are rost aici. Doar
     * citeste flag-ul DNO si cheia incognito_dno; nu scrie nimic in ele.
     */
    private fun dnoIncognitoFor(mw: MediaWrapper?): Boolean = mw != null
            && mw.hasFlag(MediaWrapper.MEDIA_DIRECT_NETWORK_OPEN)
            && settings.getBoolean(KEY_INCOGNITO_DNO, false)

    /** True => UI arata "Adauga in istoric" in locul butonului incognito. */
    fun addToHistoryButtonMode(): Boolean = isolatedPlaybackActive() || dnoIncognitoFor(getCurrentMedia())

    /**
     * Butonul "Adauga in istoric" din redarea de playlist izolat. Proces STRICT PARALEL: doar
     * scrie un card in istoricul nativ pentru piesa curenta (adresa + poza, via markAsPlayed).
     * NU atinge mediaList / currentIndex / curPlaylistId / starea de izolare / redarea / PIP /
     * navigarea - nimic. Idempotent (re-apasarea doar urca data). Respecta doar incognito-ul global.
     */
    fun snapshotCurrentToHistory() {
        val current = getCurrentMedia() ?: return
        if (settings.getBoolean(KEY_INCOGNITO, false)) return
        if (dnoIncognitoFor(current)) current.uri?.toString()?.let { dnoHistoryAddedUris = dnoHistoryAddedUris + it }
        launch(Dispatchers.IO) {
            var m = medialibrary.findMedia(current) ?: return@launch
            // Dan (2026-11-16): filmul DNO cu "Incognito DNO" nu a fost adaugat in biblioteca
            // (savePlaycount se opreste inainte) - il adaugam aici, exact ca istoricul normal.
            // Dupa asta saveMediaMeta il gaseste si ii salveaza pozitia de redare.
            if (m.id == 0L && dnoIncognitoFor(current)) {
                m = (if (current.type == MediaWrapper.TYPE_STREAM || isSchemeStreaming(current.uri.scheme)) {
                    medialibrary.addStream(entryUrl ?: current.uri.toString(), current.title)
                } else {
                    medialibrary.addMedia(current.uri.toString(), current.length)
                }) ?: return@launch
                if (m.title != current.title) m.rename(current.title)
            }
            m.markAsPlayed()
            // Piesa adaugata explicit -> nu o mai suprima (are card + reluare proprie de acum).
            // Protectia fata de MediaUtils.resetPlaylist() e acum STRUCTURALA (piesa are propria
            // intrare in istoric, via markAsPlayed de mai sus), nu un marker separat - vezi
            // Tema/PLANURI/Card-playlist-izolat-regresii-2026-09-13-analiza-profunda.md, Fix 3.
            if (m.id > 0L) isolatedHistoryAddedIds = isolatedHistoryAddedIds + m.id
        }
    }

    fun saveMediaMeta(end:Boolean = false) = launch(start = CoroutineStart.UNDISPATCHED) outerLaunch@ {
        if (endReachedFor != null && endReachedFor == getCurrentMedia()?.uri.toString() && !end) return@outerLaunch
        val titleIdx = player.getTitleIdx()
        val currentMedia = getCurrentMedia() ?: return@outerLaunch
        if (currentMedia.uri.scheme.isSchemeFD()) return@outerLaunch
        if (isNotHistoryEligible(currentMedia)) return@outerLaunch
        if (Settings.getInstance(AppContextProvider.appContext).getBoolean(KEY_INCOGNITO, false)) return@outerLaunch
        // Dan (2026-11-17, fix): "Incognito DNO" si aici, nu doar in savePlaycount. Orice salvare
        // de pozitie (setLastTime/setLastPosition) scrie in biblioteca si last_played_date
        // (medialibrary Media.cpp, setLastPositionAndTime) - deci un film DNO deja in biblioteca
        // (ex. dintr-un playlist) intra in istoric. Exceptie: filmele pe care s-a apasat
        // "Adauga in istoric" - acolo pozitia se salveaza, la cerere.
        if (dnoIncognitoFor(currentMedia) && (currentMedia.uri?.toString() ?: "") !in dnoHistoryAddedUris) return@outerLaunch
        //Save progress
        val time = player.mediaplayer.time
        val length = player.getLength()
        val canSwitchToVideo = player.canSwitchToVideo()
        launch(Dispatchers.IO) innerLaunch@ {
            val media = if (entryUrl != null) medialibrary.getMedia(entryUrl) else medialibrary.findMedia(currentMedia) ?: return@innerLaunch
            if (showAudioPlayer.value != true) BaseBrowserFragment.needRefresh.postValue(true)
            if (media.id == 0L) return@innerLaunch
            // Dan (2026-12-09): playlist izolat - ultima piesa video redata isi tine pozitia in fisierul propriu
            // (danPlResume), separat de biblioteca si de istoric. Una pe playlist.
            // Dan (2026-12-12): si piesele AUDIO (inainte doar video) - cardul playlistului reia ultima piesa redata.
            // Dan (2026-12-30): locul 0 = piesa n-a apucat sa porneasca (server oprit) -> nu se atinge nimic; se sterge doar la capat.
            if ((end || time > 0L) && curPlaylistId > 0L && !incognitoSuppressed(currentMedia) && !danImagesSuppressed(currentMedia))
                danPlResumeSave(curPlaylistId, media.id, if (end) 0L else time)
            if (isolatedSuppressed(media.id) || incognitoSuppressed(currentMedia) || danImagesSuppressed(currentMedia) || danFileListSuppressed(currentMedia)) return@innerLaunch
            if (titleIdx > 0) media.setLongMeta(MediaWrapper.META_TITLE, titleIdx.toLong())
            //checks if the [MediaPlayer] has not been reset in the meantime to prevent saving 0
            if (time != 0L || player.isPlaying())
                if (media.type == MediaWrapper.TYPE_VIDEO || canSwitchToVideo || media.isPodcast) {
                    if (length == 0L) {
                        media.time = -1L
                        media.position = player.lastPosition
                        medialibrary.setLastPosition(media.id, if (end) 1F else media.position)
                        if (org.videolan.tools.DanDiag.ENABLED) Log.i(TAG, "DIAG saveMediaMeta: uri=${media.uri} end=$end length=0 -> setLastPosition(${if (end) 1F else media.position})")
                    } else {
                        //todo verify that this info is persisted in DB
                        if (media.length <= 0 && length > 0) media.length = length
                        try {
                            val setTimeResult = medialibrary.setLastTime(media.id, if (end) length else time)
                            if (org.videolan.tools.DanDiag.ENABLED) Log.i(TAG, "DIAG saveMediaMeta: uri=${media.uri} end=$end time=$time length=$length setLastTime(${if (end) length else time})=$setTimeResult")
                            when (setTimeResult) {
                                Medialibrary.ML_SET_TIME_ERROR -> {
                                }
                                Medialibrary.ML_SET_TIME_END, Medialibrary.ML_SET_TIME_BEGIN -> media.time = 0
                                Medialibrary.ML_SET_TIME_AS_IS -> {
                                    media.time = time
                                    // the Medialibrary sometimes doesn't have the media's length,
                                    // and won't know that the file has ended. This forces the ML
                                    // to mark the file as finished and reset it's time. "end" (the
                                    // caller telling us EndReached actually fired) is checked
                                    // directly rather than relying solely on time == length - the
                                    // captured player position rarely lands exactly on length
                                    // (observed ~300ms short on a real EndReached), so that
                                    // comparison alone silently never reset the position.
                                    if (end || time == length) {
                                        medialibrary.setLastTime(media.id, 0)
                                        media.seen = 1L
                                        media.playCount += 1
                                        media.time = 0
                                    }
                                }
                            }
                        } catch (e: NullPointerException) {
                            VLCCrashHandler.saveLog(e, "NullPointerException in PlaylistManager saveMediaMeta")
                        }
                    }
                } else {
                    if (org.videolan.tools.DanDiag.ENABLED) Log.i(TAG, "DIAG saveMediaMeta: uri=${media.uri} type=${media.type} canSwitchToVideo=$canSwitchToVideo isPodcast=${media.isPodcast} -> SKIPPED (not video/switchable/podcast), no DB reset")
                }
            else if (org.videolan.tools.DanDiag.ENABLED) Log.i(TAG, "DIAG saveMediaMeta: uri=${media.uri} SKIPPED entirely - time=$time isPlaying=${player.isPlaying()}")
            if (media.type != MediaWrapper.TYPE_VIDEO && !canSwitchToVideo && !media.isPodcast) skipMediaUpdateRefresh = true

        }
    }

    /**
     * Dan (2026-11-23): alegerea automata a subtitrarii - regula UNICA pentru toate filmele video
     * (local, retea, DNO, ecran intreg, PIP, pornire din Home). Ruleaza in serviciu, la fiecare pista
     * de subtitrare noua (ESAdded) - inainte era doar in VideoPlayerActivity si un film pornit direct
     * in PIP ramanea fara subtitrare (dovedit pe Sony, Antz). Plan: Tema/PLANURI/Subtitrare-automata-
     * regula-unica-plan-2026-11-23.md. Ordinea (stabilita de Dan):
     *  0. alegerea MANUALA salvata pt. acest film (META_SUBTITLE_TRACK, scrisa doar din meniu prin
     *     setSpuTrack()), inclusiv "fara subtitrare" - ramane pana la urmatoarea schimbare;
     *  1. EXTERNA, mereu prioritara: nume identic cu filmul > numele filmului + cod de limba > restul.
     *     Externa se recunoaste sigur: pista are ca nume fisierul de subtitrare (demux/subtitle.c);
     *  2. interna in limba preferata din Setari (goala -> limba sistemului);
     *  3. interna in engleza;
     *  4. prima interna ne-fortata;
     *  5. pista "fortata" (doar replicile in alta limba) - doar daca nu e nimic altceva.
     * "Incarcare automata subtitrari" oprita -> nimic. Alegerea AUTOMATA NU se salveaza ca manuala.
     */
    private fun autoSelectSubtitle() {
        val mw = getCurrentMedia() ?: return
        if (mw.type == MediaWrapper.TYPE_AUDIO) return
        if (!settings.getBoolean(KEY_SUBTITLES_AUTOLOAD, true)) return
        launch(Dispatchers.IO) {
            val media = medialibrary.findMedia(mw)
            val savedSpuTrack = media.getMetaString(MediaWrapper.META_SUBTITLE_TRACK) ?: "0"
            val tracks = player.getSpuTracks()?.filter { it.getId() != "-1" } ?: emptyList()
            val chosen: String? = if (savedSpuTrack != "0") savedSpuTrack else {
                val allTracks = player.mediaplayer.media?.let { m -> m.getAllTracks().also { m.release() } } ?: emptyList()
                chooseSubtitleTrack(mw, tracks, allTracks)
            }
            if (chosen == null) return@launch
            withContext(Dispatchers.Main) {
                if (getCurrentMedia() !== mw) return@withContext
                player.setSpuTrack(chosen)   // NU setSpuTrack() al nostru - acela salveaza ca manuala
            }
        }
    }

    private val subtitleFileRegex = Regex("""\.(srt|ass|ssa|sub|vtt|smi|sami|idx|txt|ttml|dfxp|usf|jss|psb|rt|mpl2|aqt|pjs|mks)(\s|$)""", RegexOption.IGNORE_CASE)

    private fun chooseSubtitleTrack(mw: MediaWrapper, tracks: List<org.videolan.vlc.gui.dialogs.adapters.VlcTrack>,
                                    allTracks: List<IMedia.Track>): String? {
        if (tracks.isEmpty()) return null
        // 1. externe: numele pistei = numele fisierului (eventual urmat de " - [Limba]")
        val filmBase = mw.fileName.substringBeforeLast('.').trim()
        val externals = tracks.filter { subtitleFileRegex.containsMatchIn(it.getName()) }
        if (externals.isNotEmpty()) {
            fun rank(name: String): Int {
                val file = name.substringBefore(" - [").trim()
                val base = file.substringBeforeLast('.')
                return when {
                    base.equals(filmBase, ignoreCase = true) -> 3
                    base.startsWith("$filmBase.", ignoreCase = true) -> 2
                    else -> 1
                }
            }
            return externals.maxByOrNull { rank(it.getName()) }?.getId()
        }
        // interne
        val internals = tracks
        fun lang(t: org.videolan.vlc.gui.dialogs.adapters.VlcTrack) =
                LocaleUtil.getLocaleFromVLC(allTracks.find { it.id.toString() == t.getId() }?.language ?: "")
        fun isForced(t: org.videolan.vlc.gui.dialogs.adapters.VlcTrack) = t.getName().contains("forced", ignoreCase = true)
        val normal = internals.filterNot { isForced(it) }
        val preferred = settings.getString(KEY_SUBTITLE_PREFERRED_LANGUAGE, "").takeUnless { it.isNullOrEmpty() }
                ?: java.util.Locale.getDefault().language
        val prefEq = preferred.localeEquivalent()
        normal.firstOrNull { lang(it) in prefEq }?.let { return it.getId() }          // 2
        val enEq = "en".localeEquivalent()
        normal.firstOrNull { lang(it) in enEq }?.let { return it.getId() }            // 3
        normal.firstOrNull()?.let { return it.getId() }                                // 4
        return internals.firstOrNull()?.getId()                                         // 5 (fortata)
    }

    fun setSpuTrack(index: String) {
        if (!player.setSpuTrack(index)) return
        val media = getCurrentMedia() ?: return
        if (media.id != 0L) launch(Dispatchers.IO) { media.setStringMeta(MediaWrapper.META_SUBTITLE_TRACK, index) }
    }

    fun setAudioDelay(delay: Long) {
        if (!player.setAudioDelay(delay)) return
        val media = getCurrentMedia() ?: return
        if (media.id != 0L && settings.getBoolean(KEY_SAVE_INDIVIDUAL_AUDIO_DELAY, true)) {
            launch(Dispatchers.IO) { media.setLongMeta(MediaWrapper.META_AUDIODELAY, player.getAudioDelay()) }
        }
    }

    fun setSpuDelay(delay: Long) {
        if (!player.setSpuDelay(delay)) return
        val media = getCurrentMedia() ?: return
        if (media.id != 0L) launch(Dispatchers.IO) { media.setLongMeta(MediaWrapper.META_SUBTITLE_DELAY, player.getSpuDelay()) }
    }

    // Dan: salveaza ultima alegere HW/SW facuta explicit (toggleHW()/forceSW()), ca sa fie
    // reaplicata la urmatoarea deschidere a ACESTUI media (vezi playIndex() mai jos). Nu atinge
    // pragurile/criteriile CodecHardwareManager - doar persista intentia utilizatorului.
    fun setForceSW(forced: Boolean) {
        val media = getCurrentMedia() ?: return
        // Dan (2026-12-13): HW din buton se pastreaza si el (2)
        // Dan (2026-12-21): la PRIMA redare filmul din redare are id 0 (intrarea din biblioteca e creata de savePlaycount
        // pe alt obiect) -> apasarea nu se salva. Acum intrarea se cauta dupa adresa, ca la salvarea pozitiei
        // (saveMediaMeta). Doar apasarea butonului ajunge aici - deciziile automate nu se scriu.
        launch(Dispatchers.IO) {
            val ml = if (media.id != 0L) media else medialibrary.findMedia(media)
            if (ml != null && ml.id != 0L) ml.setLongMeta(MediaWrapper.META_FORCE_SW, if (forced) 1L else 2L)
        }
    }

    private fun loadMediaMeta(media: MediaWrapper) {
        if (player.canSwitchToVideo()) {
            val savedDelay = media.getMetaLong(MediaWrapper.META_AUDIODELAY)
            val globalDelay = Settings.getInstance(AppContextProvider.appContext).getLong(AUDIO_DELAY_GLOBAL, 0L)
            if (savedDelay == 0L && globalDelay != 0L) {
                player.setAudioDelay(globalDelay)
            } else if (settings.getBoolean(KEY_SAVE_INDIVIDUAL_AUDIO_DELAY, true)) {
                player.setAudioDelay(savedDelay)
            }
            val abStart = if (settings.getBoolean(PLAYBACK_HISTORY, true))  media.getMetaLong(MediaWrapper.META_AB_REPEAT_START) else 0L
            if (abStart != 0L) {
                abRepeatOn.value = true
                val abStop = media.getMetaLong(MediaWrapper.META_AB_REPEAT_STOP)
                abRepeat.postValue(ABRepeat(abStart, if (abStop == 0L) -1L else abStop))
            }
            player.setSpuTrack(media.getMetaLong(MediaWrapper.META_SUBTITLE_TRACK).toString())
            player.setSpuDelay(media.getMetaLong(MediaWrapper.META_SUBTITLE_DELAY))
        }
        restoreSpeed(media)
    }

    /**
     * Restore the playback speed of the current media.
     *
     * @param media
     */
    fun restoreSpeed(media: MediaWrapper) {
        val incognitoMode = settings.getBoolean(KEY_INCOGNITO, false)
        val playbackSpeedModeAll = settings.getBoolean(if (player.isVideoPlaying()) KEY_PLAYBACK_SPEED_VIDEO_GLOBAL else KEY_PLAYBACK_SPEED_AUDIO_GLOBAL, false)
        val playbackRate = when {
            incognitoMode && playbackSpeedModeAll -> settings.getFloat(if (player.isVideoPlaying()) KEY_INCOGNITO_PLAYBACK_SPEED_VIDEO_GLOBAL_VALUE else KEY_INCOGNITO_PLAYBACK_SPEED_AUDIO_GLOBAL_VALUE, 1.0f)
            //restore all
            playbackSpeedModeAll -> settings.getFloat(if (player.isVideoPlaying()) KEY_PLAYBACK_SPEED_VIDEO_GLOBAL_VALUE else KEY_PLAYBACK_SPEED_AUDIO_GLOBAL_VALUE, 1.0f)
            incognitoMode -> 1F
            //restore one
            else -> try {
                media.getMetaString(MediaWrapper.META_SPEED).toFloat()
            } catch (e: Exception) {
                1F
            }
        }
        player.setRate(playbackRate, false)
    }

    @Synchronized
    fun saveCurrentMedia(forceVideo:Boolean = false) {
        if (settings.getBoolean(KEY_INCOGNITO, false)) return
        val media = getCurrentMedia() ?: return
        val isAudio = isAudioList() || forceVideo
        settings.putSingle(KEY_CURRENT_MEDIA_IS_AUDIO, isAudio)

        if (media.uri.scheme.isSchemeFD()) {
            if (isAudio) {
                settings.putSingle(KEY_CURRENT_AUDIO_RESUME_TITLE, "")
                settings.putSingle(KEY_CURRENT_AUDIO_RESUME_ARTIST, "")
                settings.putSingle(KEY_CURRENT_AUDIO_RESUME_THUMB, "")
            }
            return
        }
        val saveAudioPlayQueue = settings.getBoolean(AUDIO_RESUME_PLAYBACK, true)
        val saveVideoPlayQueue = settings.getBoolean(VIDEO_RESUME_PLAYBACK, true)
        if (!isAudio && saveVideoPlayQueue) {
            settings.putSingle(KEY_CURRENT_MEDIA_RESUME, media.location)
            // !player.isVideoPlaying means that there are no view attached, but if the media is a
            // video then it must have been played as Audio
            if (Settings.getInstance(ctx).getString(KEY_VIDEO_APP_SWITCH, "0").let { it == "1" || it == "3" } || !player.isVideoPlaying()) {
                settings.putSingle(KEY_CURRENT_AUDIO_RESUME_TITLE, media.title ?: "")
                settings.putSingle(KEY_CURRENT_AUDIO_RESUME_ARTIST, media.artistName ?: "")
                settings.putSingle(KEY_CURRENT_AUDIO_RESUME_THUMB, media.artworkURL ?: "")
            }
            settings.putSingle(KEY_CURRENT_MEDIA, media.location)
        }
        if (isAudio && saveAudioPlayQueue) {
            settings.putSingle(KEY_CURRENT_MEDIA_RESUME, media.location)
            settings.putSingle(KEY_CURRENT_AUDIO, media.location)
            settings.putSingle(KEY_CURRENT_AUDIO_RESUME_TITLE, media.title ?: "")
            settings.putSingle(KEY_CURRENT_AUDIO_RESUME_ARTIST, media.artistName ?: "")
            settings.putSingle(KEY_CURRENT_AUDIO_RESUME_THUMB, media.artworkURL ?: "")
        }
    }

    suspend fun saveMediaList(forceVideo:Boolean = false) {
        if (settings.getBoolean(KEY_INCOGNITO, false)) return
        val currentMedia = getCurrentMedia() ?: return
        if (currentMedia.uri.scheme.isSchemeFD()) return
        val locations = StringBuilder()
        val isAudio = isAudioList() || forceVideo
        withContext(Dispatchers.Default) {
            val list = mediaList.copy.takeIf { it.isNotEmpty() } ?: return@withContext
            for (mw in list) locations.append(" ").append(mw.uri.toString())
            //We save a concatenated String because putStringSet is APIv11.
            if (isAudio) {
                if (settings.getBoolean(AUDIO_RESUME_PLAYBACK, true)) {
                    settings.putSingle(KEY_MEDIA_LAST_PLAYLIST_RESUME, locations.toString().trim())
                    settings.putSingle(KEY_AUDIO_LAST_PLAYLIST, locations.toString().trim())
                }
            } else {
                if (settings.getBoolean(VIDEO_RESUME_PLAYBACK, true)) {
                    settings.putSingle(KEY_MEDIA_LAST_PLAYLIST_RESUME, locations.toString().trim())
                    settings.putSingle(KEY_MEDIA_LAST_PLAYLIST, locations.toString().trim())
                }
            }
        }
    }

    override fun onItemMoved(indexBefore: Int, indexAfter: Int, mrl: String) {
        if (BuildConfig.DEBUG) Log.i(TAG, "CustomMediaListItemMoved")
        when (currentIndex) {
            indexBefore -> {
                currentIndex = indexAfter
                if (indexAfter > indexBefore)
                    --currentIndex
            }
            in indexAfter until indexBefore -> ++currentIndex
            in (indexBefore + 1) until indexAfter -> --currentIndex
        }

        // If we are in random mode, we completely reset the stored previous track
        // as their indices changed.
        previous.clear()
        addUpdateActor.trySend(Unit)
    }

    private suspend fun determinePrevAndNextIndices(expand: Boolean = false) {
        val media = getCurrentMedia()
        if (expand && media !== null) {
            expanding = true
            nextIndex = expand(media.type == MediaWrapper.TYPE_STREAM, media.hasFlag(MediaWrapper.MEDIA_NO_PARSE))
            expanding = false
        } else {
            nextIndex = -1
        }
        prevIndex = -1

        if (nextIndex == -1) {
            // No subitems; play the next item.
            val size = mediaList.size()
            // Dan (ANALIZA PLAYLIST, Pas 5, 2026-09-22): nu se mai stinge tacut shuffle-ul la
            // liste mici (limita veche era > 2) - la cerere, ramane pornit chiar si pe 2 piese
            // (efectul e doar alternarea lor). Singura limita ramasa e de siguranta, nu de UX:
            // sub 2 piese nu exista ce sa alegi random - la o singura piesa, random.nextInt(size)
            // mai jos ar intra in bucla infinita (nextIndex == currentIndex mereu).
            //
            // Dan (2026-09-26): limita NU mai stinge shuffle-ul, doar sare peste alegerea
            // aleatoare cat timp lista are o singura piesa. Stingerea era o masura interna de
            // siguranta, nu o alegere a utilizatorului; de cand starea se persista (vezi setter-ul
            // lui shuffling), scria "stins" in setari la orice lista de o piesa sau goala o clipa,
            // asa ca shuffle-ul aparea pornit la intrare si se stingea singur imediat dupa.
            if (shuffling && size > 1) {
                if (!previous.isEmpty()) {
                    prevIndex = previous.peek()
                    while (!isValidPosition(prevIndex)) {
                        previous.removeAt(previous.size - 1)
                        if (previous.isEmpty()) {
                            prevIndex = -1
                            break
                        }
                        prevIndex = previous.peek()
                    }
                }
                // If we've played all songs already in shuffle, then either
                // reshuffle or stop (depending on RepeatType).
                if (previous.size + 1 == size) {
                    if (repeating.value == PlaybackStateCompat.REPEAT_MODE_NONE) {
                        nextIndex = -1
                        return
                    } else {
                        previous.clear()
                    }
                }
                // Find a new index not in previous.
                do {
                    nextIndex = random.nextInt(size)
                } while (nextIndex == currentIndex || previous.contains(nextIndex))
            } else {
                // normal playback
                if (currentIndex > 0) prevIndex = currentIndex - 1
                nextIndex = when {
                    currentIndex + 1 < size -> currentIndex + 1
                    repeating.value == PlaybackStateCompat.REPEAT_MODE_NONE -> -1
                    else -> 0
                }
            }
        }
        if (org.videolan.tools.DanDiag.ENABLED) Log.i(TAG, "DIAG determinePrevAndNextIndices: expand=$expand currentIndex=$currentIndex -> nextIndex=$nextIndex prevIndex=$prevIndex shuffling=$shuffling repeating=${repeating.value} size=${mediaList.size()}")
    }

    fun previousTotalTime(): Long {
        val index = currentIndex
        val copy = mediaList.copy
        return when {
            copy.size == 0 || index < 0 -> {
                0
            }
            shuffling -> {
                copy.asSequence()
                        .filterIndexed { prevIndex, _ -> previous.contains(prevIndex) }
                        .map { it.length }
                        .sum()
            }
            else -> {
                copy.asSequence()
                        .take(index)
                        .map { it.length }
                        .sum()
            }
        }
    }

    /**
     * Expand the current media.
     * @return the index of the media was expanded, and -1 if no media was expanded
     */
    @MainThread
    private suspend fun expand(updateHistory: Boolean, skipNextParsing:Boolean = false): Int {
        entryUrl = null
        if (BuildConfig.BETA) Log.d(TAG, "expand with values: ", Exception("Call stack"))
        val index = currentIndex
        val expandedMedia = getCurrentMedia()
        val stream = expandedMedia?.type == MediaWrapper.TYPE_STREAM
        val ml = player.expand()
        var ret = -1

        if (ml != null && ml.count > 0) {
            val mrl = if (updateHistory) expandedMedia?.location else null
            // Dan (2026-12-24): regula UNITARA - ce se desface dintr-o piesa mosteneste regula ei: fisier de playlist cu
            // "izolat", piesa unui playlist izolat (link YouTube / redirectionare -> adresa noua, alt numar in biblioteca)
            // sau ceva deja desfacut dintr-una din ele -> izolat (fara istoric). Altfel - istoric normal.
            val danFromFile = expandedMedia != null && (
                    (org.videolan.vlc.util.DanPlaylistFile.isPlaylistFile(expandedMedia) && playlistIsolated()) ||
                    (expandedMedia.id > 0L && isolatedSuppressed(expandedMedia.id)) ||
                    danFileListSuppressed(expandedMedia))
            val danChildUris = HashSet<String>()
            mediaList.removeEventListener(this)
            mediaList.remove(index)
            for (i in 0 until ml.count) {
                val child = ml.getMediaAt(i)
                //fixme workaround to prevent the issue described in https://code.videolan.org/videolan/vlc-android/-/issues/2106
                if (isSchemeHttpOrHttps(child.uri.scheme) && child.uri.authority?.endsWith(".youtube.com") == true) {
                    shouldDisableCookieForwarding = true
                }
                if (!skipNextParsing)
                    withContext(Dispatchers.IO) { child.parse() }
                if (BuildConfig.BETA)  Log.d(TAG, "inserting: ${child.uri}")
                mediaList.insert(index + i, MLServiceLocator.getAbstractMediaWrapper(child).apply {
                    if (skipNextParsing)
                        addFlags(MediaWrapper.MEDIA_NO_PARSE)
                    if (danFromFile) uri?.toString()?.let { danChildUris.add(it) }
                })
                child.release()
            }
            mediaList.addEventListener(this)
            if (danFromFile) danFileListUris = danFileListUris + danChildUris
            addUpdateActor.trySend(Unit)
            service.onMediaListChanged()
            if (mrl !== null && ml.count == 1) {
                getCurrentMedia()?.apply {
                    AppScope.launch(Dispatchers.IO) {
                        if (stream) {
                            type = MediaWrapper.TYPE_STREAM
                            entryUrl = mrl
                            medialibrary.getMedia(mrl)?.run { if (id > 0) medialibrary.removeExternalMedia(id) }
                        } else if (!uri.scheme.isSchemeFD()) {
                            medialibrary.addToHistory(mrl, title)
                        }
                    }
                }
            }
            ret = index
        }
        ml?.release()
        return ret
    }

    /* Dan: aplica pozitia de reluara prin setTime(fast) de indata ce playerul e seekable.
     * Apelat din Playing si SeekableChanged - primul care prinde seekable=true face seek-ul,
     * ceilalti sunt no-op (pendingResumeSeekMs deja 0). setTime reseteaza ceasul master la
     * punctul de aterizare -> fara lag de recuperat (vs :start-time). */
    private fun applyPendingResumeSeek() {
        val t = pendingResumeSeekMs
        if (t > 0L && player.seekable) {
            pendingResumeSeekMs = 0L
            player.setTime(t, true)
        }
    }

    fun getCurrentMedia() = mediaList.getMedia(currentIndex)

    fun getPrevMedia() = if (isValidPosition(prevIndex)) mediaList.getMedia(prevIndex) else null

    fun getNextMedia() = if (isValidPosition(nextIndex)) mediaList.getMedia(nextIndex) else null

    fun getMedia(position: Int) = mediaList.getMedia(position)

    /* Dan (2026-12-09): pozitia ultimei piese redate din fiecare playlist izolat - fisier de setari propriu
     * (Android il tine in memorie si il scrie in fundal), cheie = id-ul playlistului, valoare = "idPiesa:ms".
     * Nu atinge biblioteca / istoricul. Sfarsitul piesei sterge intrarea. */
    private fun danPlResumePrefs() = AppContextProvider.appContext.getSharedPreferences("dan_playlist_resume", android.content.Context.MODE_PRIVATE)

    private fun danPlResumeSave(playlistId: Long, mediaId: Long, timeMs: Long) {
        try {
            val p = danPlResumePrefs()
            // la capat cu "repeta piesa" aceeasi piesa porneste din nou -> ramane tinuta minte, de la inceput
            if (timeMs > 0L || repeating.value == PlaybackStateCompat.REPEAT_MODE_ONE) p.edit { putString("pl_$playlistId", "$mediaId:$timeMs") }
            else if (p.getString("pl_$playlistId", null)?.substringBefore(':') == mediaId.toString()) p.edit { remove("pl_$playlistId") }
        } catch (e: Exception) { Log.w(TAG, "danPlResumeSave", e) }
    }

    /** Dan (2026-12-30): piesa dinainte s-a terminat (locul ei e sters) -> playlistul tine minte piesa asta, de la inceput,
     *  chiar daca nu apuca sa porneasca. Un loc deja salvat nu se atinge. */
    private fun danPlResumeStart(mw: MediaWrapper) {
        if (curPlaylistId <= 0L || mw.id <= 0L || incognitoSuppressed(mw) || danImagesSuppressed(mw)) return
        if (Settings.getInstance(AppContextProvider.appContext).getBoolean(KEY_INCOGNITO, false)) return
        val p = danPlResumePrefs()
        val old = p.getString("pl_$curPlaylistId", null)
        // endReachedFor: stergerea piesei terminate vine de pe alt fir, poate dupa momentul asta (sterge doar piesa ei)
        if (old == null || (endReachedFor != null && old.substringBefore(':') != mw.id.toString()))
            p.edit { putString("pl_$curPlaylistId", "${mw.id}:0") }
    }

    private fun danPlResumeGet(playlistId: Long, mediaId: Long): Long {
        if (playlistId <= 0L || mediaId <= 0L) return 0L
        return try {
            val v = danPlResumePrefs().getString("pl_$playlistId", null) ?: return 0L
            if (v.substringBefore(':') == mediaId.toString()) v.substringAfter(':').toLongOrNull()?.coerceAtLeast(0L) ?: 0L else 0L
        } catch (e: Exception) { 0L }
    }

    private fun getStartTime(mw: MediaWrapper) : Long {
        val hadFromStart = mw.hasFlag(MediaWrapper.MEDIA_FROM_START)
        val start = when {
            mw.hasFlag(MediaWrapper.MEDIA_FROM_START) -> {
                mw.removeFlags(MediaWrapper.MEDIA_FROM_START)
                0L
            }
            mw.time <= 0L -> when {
                savedTime > 0L -> savedTime
                else -> danPlResumeGet(curPlaylistId, mw.id)
            }
            else -> mw.time
        }
        if (org.videolan.tools.DanDiag.ENABLED) Log.i(TAG, "DIAG getStartTime: uri=${mw.uri} identityHash=${System.identityHashCode(mw)} hadFromStart=$hadFromStart mw.time=${mw.time} savedTime=$savedTime -> start=$start")
        savedTime = 0L
        return start
    }

    @Synchronized
    private fun savePosition(reset: Boolean = false, video: Boolean = false) {
        if (settings.getBoolean(KEY_INCOGNITO, false)) return
        if (!hasMedia()) return
        settings.edit {
            val audio = !video && isAudioList()
            putBoolean(AUDIO_SHUFFLING, shuffling)
            putInt(if (audio) POSITION_IN_AUDIO_LIST else POSITION_IN_MEDIA_LIST, if (reset) 0 else currentIndex)
            putLong(if (audio) POSITION_IN_SONG else POSITION_IN_MEDIA, if (reset) 0L else player.getCurrentTime())
            if (!audio) {
                putFloat(VIDEO_SPEED, player.getRate())
            }
            //we reached the end. The next proposed media should be the first of the list
            if (reset) {
                val media = getMediaList()[0]
                if(audio && settings.getBoolean(AUDIO_RESUME_PLAYBACK, true)) putString(KEY_CURRENT_AUDIO, media.location)
            }
        }
    }

    /**
     * Append to the current existing playlist
     */
    @MainThread
    suspend fun append(list: List<MediaWrapper>, index: Int = 0) {
        if (BuildConfig.BETA) Log.d(TAG, "append with values: ", Exception("Call stack"))
        if (!hasCurrentMedia()) {
            launch { load(list, index, mlUpdate = true) }
            return
        }
        val newList = withContext(Dispatchers.IO) { list.updateWithMLMeta() }
        mediaList.removeEventListener(this)
        for (media in newList) mediaList.add(media)
        if (BuildConfig.BETA) newList.forEach {
            try {
                Log.d(TAG, "Media location: ${it.uri}")
            } catch (e: NullPointerException) {
                Log.d(TAG, "Media crash", e)
            }
        }
        mediaList.addEventListener(this)
        addUpdateActor.trySend(Unit)
        if (settings.getBoolean(KEY_AUDIO_FORCE_SHUFFLE, false) && getCurrentMedia()?.type == MediaWrapper.TYPE_AUDIO  && !shuffling && canShuffle()) shuffle()
    }

    /**
     * Insert into the current existing playlist
     */

    @MainThread
    fun insertNext(list: List<MediaWrapper>) {
        if (BuildConfig.BETA) Log.d(TAG, "insertNext with values: ", Exception("Call stack"))
        if (BuildConfig.BETA) list.forEach { Log.d(TAG, "Media location: ${it.uri}") }
        if (!hasCurrentMedia()) {
            launch { load(list, 0) }
            return
        }
        val startIndex = currentIndex + 1
        for ((index, mw) in list.withIndex()) mediaList.insert(startIndex + index, mw)
    }

    /**
     * Move an item inside the playlist.
     */
    @MainThread
    fun moveItem(positionStart: Int, positionEnd: Int) = mediaList.move(positionStart, positionEnd)

    @MainThread
    fun insertItem(position: Int, mw: MediaWrapper) {
        if (BuildConfig.BETA) Log.d(TAG, "insertItem with values: ", Exception("Call stack"))
        if (BuildConfig.BETA) Log.d(TAG, "Media location: ${mw.uri}")
        mediaList.insert(position, mw)
    }


    @MainThread
    fun remove(position: Int) = mediaList.remove(position)

    @MainThread
    fun removeLocation(location: String) = mediaList.remove(location)

    fun getMediaListSize()= mediaList.size()

    fun getMediaList(): List<MediaWrapper> = mediaList.copy

    fun setABRepeatValue(media: MediaWrapper?, time: Long) {
        val value = abRepeat.value ?: ABRepeat()
        when {
            value.start == -1L -> {
                value.start = time
            }
            value.start > time && time > -1 -> {
                value.stop = value.start
                value.start = time
            }
            else -> {
                value.stop = time
            }
        }
        if (settings.getBoolean(PLAYBACK_HISTORY, true)) {
            media?.setLongMeta(MediaWrapper.META_AB_REPEAT_START, value.start)
            media?.setLongMeta(MediaWrapper.META_AB_REPEAT_STOP, value.stop)
        }
        abRepeat.value = value
    }

    fun setDelayValue(time: Long, start: Boolean) {
        val value = delayValue.value ?: DelayValues()
        if (start) value.start = time else value.stop = time
        delayValue.value = value
    }

    fun resetDelayValues() {
        delayValue.postValue(DelayValues())
    }

    fun resetABRepeatValues(media: MediaWrapper?) {
        abRepeat.value = ABRepeat()
        media?.setLongMeta(MediaWrapper.META_AB_REPEAT_START, 0L)
        media?.setLongMeta(MediaWrapper.META_AB_REPEAT_STOP, 0L)
    }

    fun toggleABRepeat() {
        abRepeatOn.value = !abRepeatOn.value!!
        if (abRepeatOn.value == false) {
            abRepeat.value = ABRepeat()
        }
    }

    fun toggleStats() {
        videoStatsOn.value = !videoStatsOn.value!!
    }

    fun clearABRepeat() {
        abRepeat.value = abRepeat.value?.apply {
            start = -1L
            stop = -1L
        }
        abRepeatOn.value = false
    }

    override fun onEvent(event: IMedia.Event) {
        var update = true
        when (event.type) {
            IMedia.Event.MetaChanged -> {
                /* Update Meta if file is already parsed */
                if (parsed && player.updateCurrentMeta(event.metaId, getCurrentMedia())) service.onMediaListChanged()
                if (BuildConfig.DEBUG) Log.i(TAG, "Media.Event.MetaChanged: " + event.metaId)
            }
            IMedia.Event.ParsedChanged -> {
                if (BuildConfig.DEBUG) Log.i(TAG, "Media.Event.ParsedChanged")
                player.updateCurrentMeta(-1, getCurrentMedia())
                parsed = true
                // Dan (2026-11-27): DIAG_ART TEMPORAR - coperta gasita la redare (fisier audio)
                getCurrentMedia()?.takeIf { org.videolan.tools.DanDiag.ART && ThumbnailsProvider.danIsAudioName(it) }?.let {
                    Log.i("DIAG_ART", "REDARE parsat '${it.title}' id=${it.id} tip=${it.type} art=${it.artworkMrl}")
                }
                // Dan (2026-11-27): coperta gasita la redare -> miniatura piesei in biblioteca
                // (History, file manager, playlisturi o citesc de acolo). Doar audio.
                getCurrentMedia()?.takeIf { it.type == MediaWrapper.TYPE_AUDIO }?.let { cur ->
                    launch(Dispatchers.IO) { ThumbnailsProvider.danSaveAudioCover(cur) }
                }
            }
            else -> update = false
        }
        if (update) {
            service.onMediaEvent(event)
            if (parsed) {
                service.notifyTrackChanged()
                service.showNotification()
            }
        }
    }

    /* Dan (2026-12-25): canal TV (stream) pornit -> dupa 10 s cu imagine, poza lui automata (ThumbnailsProvider.danStreamThumbnail).
     * Doar daca acelasi canal merge inca (la schimbari rapide de canal nu se cere nimic); radioul (fara pista video) iese. */
    private var danStreamThumbJob: Job? = null
    private fun danStreamThumbLater(mw: MediaWrapper) {
        danStreamThumbJob?.cancel()
        if (!ThumbnailsProvider.danStreamThumbWanted(mw)) return
        val uri = mw.uri
        danStreamThumbJob = launch {
            delay(10_000L)
            if (getCurrentMedia()?.uri != uri || !player.isPlaying() || player.getVideoTracksCount() <= 0) return@launch
            // cererea pornita se termina si daca se schimba canalul intre timp
            AppScope.launch(Dispatchers.IO) { ThumbnailsProvider.danStreamThumbnail(mw) }
        }
    }

    private val mediaplayerEventListener = object : MediaPlayerEventListener {
        private var lastTimeMetaSaved = 0L

        override suspend fun onEvent(event: MediaPlayer.Event) {
            when (event.type) {
                MediaPlayer.Event.Playing -> {
                    val mw = withContext(Dispatchers.IO) {
                        getCurrentMedia()?.let {
                            medialibrary.findMedia(it).apply {
                                if (type == -1) type = it.type
                            }
                        }
                    } ?: return
                    // Dan (2026-11-24): "Miniaturi la deschidere" - miniatura filmului redat, imediat.
                    if (newMedia) launch(Dispatchers.IO) { org.videolan.vlc.util.ThumbnailsProvider.danThumbnailOnOpen(mw) }
                    if (newMedia) danStreamThumbLater(mw)
                    if (newMedia) {
                        loadMediaMeta(mw)
                        mw.length = player.getLength()
                        if (mw.id != 0L && mw.length > 0) medialibrary.setDuration(mw.id, mw.length)
                        danDurationRetryId = if (mw.id != 0L && mw.length <= 0) mw.id else 0L
                        danDurationRetryAt = System.currentTimeMillis() + 5000L
                        danDurationRetryUri = getCurrentMedia()?.uri?.toString()
                        saveMediaList()
                        savePosition()
                        saveCurrentMedia()
                        newMedia = false
                        // Dan (2026-12-30): piesa a pornit din nou dupa ce ajunsese la capat (repeta piesa) -> locul ei se salveaza iar.
                        // Marcajul de capat ramanea pus: playlistul uita piesa si pornea de la prima.
                        endReachedFor = null
                        // Dan: throttle-ul saveMediaMeta e per-sesiune, nu per-media. La o piesa noua
                        // il resetam ca primul TimeChanged (~250 ms) sa scrie last_played_date imediat
                        // -> cardul din istoric apare la ~1 s (deschidere), nu dupa <=5 s.
                        lastTimeMetaSaved = 0L
                        if (player.hasRenderer || !player.isVideoPlaying()) showAudioPlayer.value = true
                        savePlaycount(mw)
                        if (mw.title == mw.fileName || (mw.type == MediaWrapper.TYPE_STREAM && (mw.title != player.mediaplayer.media?.getMeta(IMedia.Meta.Title, true) || mw.artistName != player.mediaplayer.media?.getMeta(IMedia.Meta.Artist, true)))) {
                            // used for initial metadata update. We avoid the metadata load when the initial MediaPlayer.Event.ESSelected is sent to avoid race conditions
                            refreshTrackMeta(mw)
                        }
                    }
                    playingState.value = true
                    applyPendingResumeSeek()
                    // Dan (2026-09-26): o IMAGINE deschisa sta pe pauza, nu avanseaza singura.
                    // Modulul "image" din VLC arata poza o durata fixa (10 s implicit) si apoi
                    // trece mai departe - masurat pe device: deschideri in lant la ~1,3 s, ca un
                    // diaporama. Dan vrea sa ramana pe ea si sa dea el mai departe. Pauza opreste
                    // si numaratoarea, deci poza nu mai expira.
                }
                MediaPlayer.Event.EndReached -> {
                    clearABRepeat()
                    getCurrentMedia()?.let {
                        it.addFlags(MediaWrapper.MEDIA_FROM_START)
                        if (org.videolan.tools.DanDiag.ENABLED) Log.i(TAG, "DIAG EndReached: added MEDIA_FROM_START to uri=${it.uri} identityHash=${System.identityHashCode(it)} confirmedSet=${it.hasFlag(MediaWrapper.MEDIA_FROM_START)}")
                    }
                    if (currentIndex != nextIndex) {
                        endReachedFor = getCurrentMedia()?.uri.toString()
                        saveMediaMeta(true)
                        if (isBenchmark) player.setPreviousStats()
                        if (nextIndex == -1) savePosition(reset = true)
                    }
                    if (stopAfter == currentIndex) {
                        if (BuildConfig.DEBUG) Log.d("AUDIO_STOP_AFTER", "reset")
                        stopAfter = -1
                        stop()
                    } else {
                        if (isBenchmark) player.setCurrentStats()
                        determinePrevAndNextIndices(true)
                        if (!hasNext()) getCurrentMedia()?.let {
                            if (AndroidDevices.isAndroidTv && AndroidUtil.isOOrLater && !isAudioList()) {
                                setResumeProgram(service.applicationContext, it)
                                updateNextProgramAfterThumbnailGeneration(service, service.applicationContext, it)
                            }
                        }
                        next()
                    }
                }
                MediaPlayer.Event.EncounteredError -> {
                    val location = try {
                        getCurrentMedia()?.location
                    } catch (e: NullPointerException) {
                        null
                    }
                    if (org.videolan.tools.DanDiag.ENABLED) Log.w(TAG, "DIAG EncounteredError: Invalid location $location currentIndex=$currentIndex nextIndex=$nextIndex")

                    service.showToast(if (location != null && location.toUri().scheme == "missing") service.getString(R.string.missing_location) else service.getString(R.string.invalid_location, location
                            ?: ""), Toast.LENGTH_SHORT, true)
                    if (location != null) PlaybackService.lastError.postValue(location)
                    if (currentIndex != nextIndex) next() else stop()
                }
                MediaPlayer.Event.TimeChanged -> {
                    abRepeat.value?.let {
                        val fastSeek = settings.getBoolean(KEY_ALWAYS_FAST_SEEK, false)
                        if (it.stop != -1L && player.getCurrentTime() > it.stop) service.setTime(it.start, false)
                        if ((fastSeek && player.getCurrentTime() < it.start - 30000L)
                            || (!fastSeek && player.getCurrentTime() < it.start))
                            service.setTime(it.start, false)
                    }
                    if (player.getCurrentTime() % 10 == 0L) savePosition()
                    val now = System.currentTimeMillis()
                    if (danDurationRetryId != 0L && now >= danDurationRetryAt) {
                        // Dan (2026-12-01): a doua si ultima incercare de a scrie durata (vezi danDurationRetryId)
                        val id = danDurationRetryId
                        danDurationRetryId = 0L
                        val len = player.getLength()
                        if (len > 0 && getCurrentMedia()?.uri?.toString() == danDurationRetryUri) medialibrary.setDuration(id, len)
                    }
                    if (now - lastTimeMetaSaved > 5000L){
                        lastTimeMetaSaved = now
                        saveMediaMeta()
                    }
                }
                MediaPlayer.Event.SeekableChanged -> {
                    if (event.seekable) {
                        applyPendingResumeSeek()
                        getCurrentMedia()?.let { media ->
                            restoreSpeed(media)
                        }
                    }
                }
                MediaPlayer.Event.ESAdded -> {
                    if (event.esChangedType == IMedia.Track.Type.Text) autoSelectSubtitle()
                }
                MediaPlayer.Event.ESSelected -> {
                    // Dan (2026-12-10): subtitrare aleasa / scoasa -> stratul gol din PIP doar la filmele cu subtitrare
                    if (event.esChangedType == IMedia.Track.Type.Text) org.videolan.vlc.gui.video.DanSurfaceLayer.onSpuChanged()
                    getCurrentMedia()?.let { media ->
                        if (player.isPlaying()) {
                            if (media.type == MediaWrapper.TYPE_STREAM && (media.title != player.mediaplayer.media?.getMeta(IMedia.Meta.Title, true) || media.artistName != player.mediaplayer.media?.getMeta(IMedia.Meta.Artist, true))) {
                                refreshTrackMeta(media)
                            }
                        }
                    }
                }
            }
            service.onMediaPlayerEvent(event)
        }
    }

    /**
     * Refresh the track meta as the title and then updates the player
     * Useful for web radios changing the metadata during playback
     * @param mw: The [MediaWrapper] to be updated
     */
    private fun refreshTrackMeta(mw: MediaWrapper) {
        mw.updateMeta(player.mediaplayer)
        service.onMediaListChanged()
        service.showNotification()
    }

    private suspend fun savePlaycount(mw: MediaWrapper) {
        val sp = Settings.getInstance(AppContextProvider.appContext)
        if (sp.getBoolean(KEY_INCOGNITO, false)) return
        // Dan: fisierele de subtitrare/text (.srt/.txt/.ass/.vtt...) deschise accidental ca media
        // NU trebuie sa intre in istoric. Playlist-urile (.m3u etc.) si stream-urile raman neatinse.
        if (isNotHistoryEligible(mw)) return
        // Dan: modul "DNO" din butonul incognito - filmele deschise extern prin DNO (flag pus de
        // DirectNetworkOpenResolver) nu ajung in istoric. Nu atinge functia DNO in sine.
        if (mw.hasFlag(MediaWrapper.MEDIA_DIRECT_NETWORK_OPEN) && sp.getBoolean(KEY_INCOGNITO_DNO, false)) return
        var currentMedia = mw
        if (settings.getBoolean(PLAYBACK_HISTORY, true) && !mw.uri.scheme.isSchemeFD()) withContext(Dispatchers.IO) {
            var id = mw.id
            if (id == 0L) {
                var internalMedia = medialibrary.findMedia(mw)
                if (internalMedia != null && internalMedia.id != 0L) {
                    id = internalMedia.id
                } else {
                    internalMedia = if (mw.type == MediaWrapper.TYPE_STREAM || isSchemeStreaming(mw.uri.scheme)) {
                        medialibrary.addStream(entryUrl ?: mw.uri.toString(), mw.title)
                    } else {
                        medialibrary.addMedia(mw.uri.toString(), mw.length)
                    }
                    if (internalMedia != null) {
                        currentMedia = internalMedia
                        id = internalMedia.id
                        getCurrentMedia()?.let { currentMedia -> if (internalMedia.title != currentMedia.title) internalMedia.rename(currentMedia.title) }
                    }
                }
            }
            // Dan: mod "izolat" Liste de redare - piesele playlist-ului, altele decat cea marcata, nu
            // se marcheaza ca redate (nu intra separat in istoric). Pe id-ul local, nu currentMedia.id.
            if ((id != 0L && isolatedSuppressed(id)) || incognitoSuppressed(mw) || danImagesSuppressed(mw) || danFileListSuppressed(mw)) return@withContext
            val canSwitchToVideo = player.canSwitchToVideo()
            /*
             * Because progress isn't saved for non podcast audio (ie. saveMediaMeta), it is
             * necessary to mark the media as played to add them to history and increment their
             * playcount.
             */
            if (id != 0L && currentMedia.type != MediaWrapper.TYPE_VIDEO && !canSwitchToVideo && !currentMedia.isPodcast) {
                currentMedia.markAsPlayed()
            }
        }
    }

    internal fun isAudioList() = !player.isVideoPlaying() && mediaList.isAudioList
}

class ABRepeat(var start: Long = -1L, var stop: Long = -1L)
class DelayValues(var start: Long = -1L, var stop: Long = -1L)
class WaitConfirmation(val title: String, val index: Int, val flags: Int, var used: Boolean = false)
enum class ResumeStatus {
    ALWAYS, ASK, NEVER
}