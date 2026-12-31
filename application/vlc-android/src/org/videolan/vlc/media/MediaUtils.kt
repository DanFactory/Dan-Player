package org.videolan.vlc.media

import android.app.Activity
import android.app.ProgressDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import androidx.annotation.WorkerThread
import androidx.appcompat.app.AppCompatActivity
import androidx.collection.SimpleArrayMap
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ObsoleteCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.actor
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.libvlc.util.AndroidUtil
import org.videolan.medialibrary.MLServiceLocator
import org.videolan.medialibrary.Tools
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.medialibrary.interfaces.media.Album
import org.videolan.medialibrary.interfaces.media.Artist
import org.videolan.medialibrary.interfaces.media.Folder
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.medialibrary.interfaces.media.Playlist
import org.videolan.medialibrary.interfaces.media.VideoGroup
import org.videolan.medialibrary.media.MediaLibraryItem
import org.videolan.resources.ACTION_OPEN_CONTENT
import org.videolan.resources.AppContextProvider
import org.videolan.resources.CONTENT_PREFIX
import org.videolan.resources.EXTRA_CONTENT_ID
import org.videolan.resources.MEDIALIBRARY_PAGE_SIZE
import org.videolan.resources.VLCOptions
import org.videolan.resources.interfaces.IMediaContentResolver
import org.videolan.resources.interfaces.ResumableList
import org.videolan.resources.util.getFromMl
import org.videolan.tools.AppScope
import org.videolan.tools.Settings
import org.videolan.tools.localBroadcastManager
import org.videolan.tools.markBidi
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.R
import org.videolan.vlc.gui.DialogActivity
import org.videolan.vlc.gui.dialogs.SubtitleDownloaderDialogFragment
import org.videolan.vlc.providers.medialibrary.FoldersProvider
import org.videolan.vlc.providers.medialibrary.MedialibraryProvider
import org.videolan.vlc.providers.medialibrary.VideoGroupsProvider
import org.videolan.vlc.util.FileUtils
import org.videolan.vlc.util.Permissions
import org.videolan.vlc.util.TextUtils
import org.videolan.vlc.util.generateResolutionClass
import org.videolan.vlc.util.isOTG
import org.videolan.vlc.util.isSD
import org.videolan.vlc.util.isSchemeStreaming
import org.videolan.vlc.repository.SlaveRepository
import org.videolan.vlc.util.ThumbnailsProvider
import java.io.File
import java.security.SecureRandom
import java.util.LinkedList
import kotlin.math.min

private const val TAG = "VLC/MediaUtils"

private typealias MediaContentResolver = SimpleArrayMap<String, IMediaContentResolver>

object MediaUtils {
    fun getSubs(activity: FragmentActivity, media: MediaWrapper) {
        if (activity is AppCompatActivity) showSubtitleDownloaderDialogFragment(activity, media.uri, media.title)
        else {
            val intent = Intent(activity, DialogActivity::class.java).setAction(DialogActivity.KEY_SUBS_DL)
            intent.putExtra(DialogActivity.EXTRA_MEDIA, media)
            ContextCompat.startActivity(activity, intent, null)
        }
    }


    fun showSubtitleDownloaderDialogFragment(activity: FragmentActivity, mediaUris: Uri, mediaTitles:String) {
        SubtitleDownloaderDialogFragment.newInstance(mediaUris, mediaTitles).show(activity.supportFragmentManager, "Subtitle_downloader")
    }


    fun deleteItem(activity:FragmentActivity, item: MediaLibraryItem, onDeleteFailed:(MediaLibraryItem)->Unit) {
        val deletionAction = when (item) {
            is MediaWrapper, is Album -> Runnable {
                activity.lifecycleScope.launchWhenStarted {
                    if (!deleteMedia(item, null)) onDeleteFailed.invoke(item)
                }
            }
            is Playlist -> Runnable { deletePlaylist(item) }
            else -> Runnable { onDeleteFailed.invoke(item) }
        }

        if (item is MediaWrapper) {
            if (Permissions.checkWritePermission(activity, item, deletionAction)) deletionAction.run()
        } else {
            deletionAction.run()
        }
    }

    suspend fun deleteMedia(mw: MediaLibraryItem, failCB: Runnable? = null) = withContext(Dispatchers.IO) {
        val foldersToReload = LinkedList<String>()
        val mediaPaths = LinkedList<String>()
        for (media in mw.tracks) {
            val path = media.uri.path
            val parentPath = FileUtils.getParent(path)
            if (FileUtils.deleteFile(media.uri)) parentPath?.let {
                if (media.id > 0L && !foldersToReload.contains(it)) {
                    foldersToReload.add(it)
                }
                mediaPaths.add(media.location)
            }
        }
        val mediaLibrary = Medialibrary.getInstance()
        for (folder in foldersToReload) mediaLibrary.reload(folder)
        if (mw is Album) {
            foldersToReload.forEach {
                if (File(it).list().isNullOrEmpty()) {
                    FileUtils.deleteFile(it)
                }
            }
        }
        if (mediaPaths.isEmpty()) {
            failCB?.run()
            false
        } else true
    }

    fun loadlastPlaylist(context: Context?, type: Int) {
        if (context == null) return
        SuspendDialogCallback(context) { service -> service.loadLastPlaylist(type) }
    }

    fun appendMedia(context: Context?, media: List<MediaWrapper>?) {
        if (media == null || media.isEmpty() || context == null) return
        SuspendDialogCallback(context) { service ->
            service.append(media)
            context.let {
                if (it is Activity) {
                    val text = context.resources.getQuantityString(R.plurals.tracks_appended, media.size, media.size)
                    Snackbar.make(it.findViewById(android.R.id.content), text, Snackbar.LENGTH_LONG).show()
                }
            }
        }
    }

    fun appendMedia(context: Context?, media: MediaWrapper?) {
        if (media != null) appendMedia(context, arrayListOf(media))
    }

    fun appendMedia(context: Context, array: Array<MediaWrapper>) = appendMedia(context, array.asList())

    fun insertNext(context: Context?, media: Array<MediaWrapper>?) {
        if (media == null || context == null) return
        SuspendDialogCallback(context) { service ->
            service.insertNext(media)
            context.let {
                if (it is Activity) {
                    val text = context.resources.getQuantityString(R.plurals.tracks_inserted, media.size, media.size)
                    Snackbar.make(it.findViewById(android.R.id.content), text, Snackbar.LENGTH_LONG).show()
                }
            }
        }
    }

    fun insertNext(context: Context?, media: MediaWrapper?) {
        if (media == null || context == null) return
        insertNext(context, arrayOf(media))
    }

    fun openMedia(context: Context?, media: MediaWrapper?) {
        if (media == null || context == null) return
        // Dan: cardul sintetic al unui playlist izolat nu se reda ca media - orice cerere de redare
        // a lui = deschide playlistul. Plasa de siguranta; caile normale (click pe card, "Redare"
        // din detalii) folosesc deja openPlaylist().
        PlaylistManager.syntheticPlaylistCardId(media.uri)?.let { openPlaylist(context, it, 0, resumeLast = true); return }
        SuspendDialogCallback(context) { service -> service.load(media) }
    }

    fun openMediaNoUi(ctx: Context, id: Long) = AppScope.launch {
        val media = ctx.getFromMl { getMedia(id) }
        openMediaNoUi(ctx, media)
    }

    fun openMediaNoUi(ctx: Context, uri: Uri) = AppScope.launch {
        var media = ctx.getFromMl { getMedia(uri) }
        if (media == null)
            media = MLServiceLocator.getAbstractMediaWrapper(uri)
        openMediaNoUi(ctx, media)
    }
    fun openMediaNoUi(context: Context?, media: MediaWrapper?) {
        if (media == null || context == null) return
        object : BaseCallBack(context) {
            override fun onServiceReady(service: PlaybackService) {
                service.load(media)
            }
        }
    }

    fun playTracks(context: Context, item: MediaLibraryItem, position: Int, shuffle:Boolean = false) = context.scope.launch {
        openList(context, withContext(Dispatchers.IO) { item.tracks }.toList(), position, shuffle)
    }

    fun playTracks(context: Context, provider: MedialibraryProvider<MediaWrapper>, position: Int, shuffle: Boolean = false) = context.scope.launch {
        provider.loadPagedList(context, {
                provider.pagedList.value ?: listOf()
            }, { list, _ ->
           openList(context, list, position, shuffle)
        })
    }

    fun playAlbums(context: Context?, provider: MedialibraryProvider<Album>, position: Int, shuffle: Boolean) = context?.scope?.launch {
        provider.loadPagedList(context, {
            mutableListOf<MediaWrapper>().apply {
                for (album in provider.getAll()) album.tracks?.let { addAll(it) }
            }
        }, { l, service ->
            l.takeIf { l.isNotEmpty() }?.let { list ->
                service.load(list, if (shuffle) SecureRandom().nextInt(list.size) else position)
                if (shuffle && !service.isShuffling) service.shuffle()
            }
        })
    }

    fun playAll(context: Activity?, provider: MedialibraryProvider<MediaWrapper>, position: Int, shuffle: Boolean, forceAudio: Boolean = false) = context?.scope?.launch {
        provider.loadPagedList(context, {
            provider.getAll().toList()
        }, { l, service ->
            if (forceAudio) l[position].addFlags(MediaWrapper.MEDIA_FORCE_AUDIO)
            l.takeIf { l.isNotEmpty() }?.let { list ->
                service.load(list, if (shuffle) SecureRandom().nextInt(min(list.size, MEDIALIBRARY_PAGE_SIZE)) else position)
                if (shuffle && !service.isShuffling) service.shuffle()
            }
        })
    }

    fun playAllTracks(context: Context?, provider: VideoGroupsProvider, mediaToPlay: MediaWrapper?, shuffle: Boolean, forceAudio: Boolean = false) = context?.scope?.launch {
        provider.loadPagedList(context, {
            provider.getAll().flatMap {
                it.media(Medialibrary.SORT_DEFAULT, false, Settings.includeMissing, false, it.mediaCount(), 0).toList()
            }
        }, {l, service ->
            if (forceAudio) l[l.indexOf(mediaToPlay)].addFlags(MediaWrapper.MEDIA_FORCE_AUDIO)
            l.takeIf { l.isNotEmpty() }?.let { list ->
                service.load(list, if (shuffle) SecureRandom().nextInt(min(list.size, MEDIALIBRARY_PAGE_SIZE)) else list.indexOf(mediaToPlay))
                if (shuffle && !service.isShuffling) service.shuffle()
            }
        })
    }

    fun playAllTracks(context: Context?, provider: FoldersProvider, position: Int, shuffle: Boolean, forceAudio: Boolean = false) = context?.scope?.launch {
        SuspendDialogCallback(context) { service ->
            val count = withContext(Dispatchers.IO) { provider.getTotalCount() }
            fun play(list: List<MediaWrapper>) {
                if (forceAudio) list[position].addFlags(MediaWrapper.MEDIA_FORCE_AUDIO)

                service.load(list, if (shuffle) SecureRandom().nextInt(min(count, MEDIALIBRARY_PAGE_SIZE)) else position)
                if (shuffle && !service.isShuffling) service.shuffle()
            }
            when (count) {
                0 -> return@SuspendDialogCallback
                in 1..MEDIALIBRARY_PAGE_SIZE -> play(withContext(Dispatchers.IO) {
                    provider.getAll().flatMap {
                        it.media(provider.type, Medialibrary.SORT_DEFAULT, false, Settings.includeMissing, false, it.mediaCount(provider.type), 0).toList()
                    }
                })
                else -> {
                    var index = 0
                    while (index < count) {
                        val pageCount = min(MEDIALIBRARY_PAGE_SIZE, count - index)
                        val list = withContext(Dispatchers.IO) {
                            provider.getPage(pageCount, index).flatMap {
                                it.media(provider.type, Medialibrary.SORT_DEFAULT, false, Settings.includeMissing, false, it.mediaCount(provider.type), 0).toList()
                            }
                        }
                        if (index == 0) play(list)
                        else service.append(list)
                        index += pageCount
                    }
                }
            }
        }
    }

    @JvmOverloads
    fun openList(context: Context?, list: List<MediaWrapper>, position: Int, shuffle: Boolean = false) {
        if (list.isEmpty() || context == null) return
        SuspendDialogCallback(context) { service ->
            val realPos = if (shuffle) SecureRandom().nextInt(list.size)
            else position
            service.load(list, realPos)
            if (shuffle && !service.isShuffling) service.shuffle()
        }
    }

    /**
     * Dan (2026-12-12): resumeLast = cardul playlistului din History - porneste de la piesa care si-a salvat pozitia
     * (PlaylistManager.danPlResumeTrackId), la pozitia ei; fara salvare -> prima piesa. fromStart = "Redare de la inceput"
     * din meniul cardului - prima piesa, de la 0 (pozitia salvata nu se foloseste).
     */
    @JvmOverloads
    fun openPlaylist(context: Context?, playlistId: Long, position: Int = 0, shuffle: Boolean = false,
                     resumeLast: Boolean = false, fromStart: Boolean = false) {
        if (playlistId == -1L || context == null) return
        SuspendDialogCallback(context) { service ->
            fun danLoad(tracks: List<MediaWrapper>) {
                var pos = position
                if (fromStart) {
                    // Dan (2026-12-20): de la piesa ceruta (cardul din History cere 0 = prima, ca inainte)
                    pos = if (position in tracks.indices) position else 0
                    tracks.getOrNull(pos)?.addFlags(MediaWrapper.MEDIA_FROM_START)
                } else if (resumeLast) {
                    val id = PlaylistManager.danPlResumeTrackId(playlistId)
                    val idx = if (id > 0L) tracks.indexOfFirst { it.id == id } else -1
                    if (idx >= 0) pos = idx
                }
                service.load(tracks, pos)
                if (shuffle && !service.isShuffling) service.shuffle()
            }
            // Dan (2026-12-11): cardul "media" izolat (TV) - lista refacuta de pe memoria interna
            if (playlistId == DanInternalMedia.ISOLATED_ID) {
                val tracks = context.getFromMl { DanInternalMedia.tracks() }
                if (tracks.isEmpty()) return@SuspendDialogCallback
                PlaylistManager.armPlaylistContext(playlistId, "media")
                danLoad(tracks.toList())
                return@SuspendDialogCallback
            }
           val playlist =  context.getFromMl { getPlaylist(playlistId, Settings.includeMissing, false) }
                ?: return@SuspendDialogCallback   // Dan: playlist sters -> nu crapa pe "Redare" din card
            // Dan: mod "izolat" Liste de redare - armeaza contextul chiar inainte de load().
            PlaylistManager.armPlaylistContext(playlistId, playlist.title)
            danLoad(playlist.getPagedTracks(playlist.getRealTracksCount(Settings.includeMissing, false), 0, Settings.includeMissing, false).toList())
        }
    }

    fun openUri(context: Context?, uri: Uri?) {
        if (uri == null || context == null) return
        SuspendDialogCallback(context) { service ->
            service.loadUri(uri)
        }
    }

    fun getMediaArtist(ctx: Context, media: MediaWrapper?): String = when {
        media == null -> getMediaString(ctx, R.string.unknown_artist)
        media.type == MediaWrapper.TYPE_VIDEO -> ""
        media.artistName != null -> media.artistName
        media.nowPlaying != null -> media.title
        isSchemeStreaming(media.uri.scheme) -> ""
        else -> getMediaString(ctx, R.string.unknown_artist)
    }

    fun getMediaReferenceArtist(ctx: Context, media: MediaWrapper?) = getMediaArtist(ctx, media)

    fun getMediaAlbumArtist(ctx: Context, media: MediaWrapper?) = media?.albumArtistName
            ?: getMediaString(ctx, R.string.unknown_artist)

    fun getMediaAlbum(ctx: Context, media: MediaWrapper?): String = when {
        media == null -> getMediaString(ctx, R.string.unknown_album)
        media.albumName != null -> media.albumName
        media.nowPlaying != null -> ""
        isSchemeStreaming(media.uri.scheme) -> ""
        else -> getMediaString(ctx, R.string.unknown_album)
    }

    fun getMediaGenre(ctx: Context, media: MediaWrapper?) = media?.genre
            ?: getMediaString(ctx, R.string.unknown_genre)

    fun getMediaSubtitle(media: MediaWrapper): String {
        val prefix = when {
            media.length <= 0L -> null
            media.type == MediaWrapper.TYPE_VIDEO -> Tools.millisToText(media.length)
            else -> Tools.millisToString(media.length)
        }
        val suffix = when {
            media.type == MediaWrapper.TYPE_VIDEO -> generateResolutionClass(media.width, media.height)
            media.length > 0L -> media.artistName
            isSchemeStreaming(media.uri.scheme) -> media.uri.toString()
            else -> media.artistName
        }
        return TextUtils.separatedString(prefix, suffix)
    }

    fun getDisplaySubtitle(ctx: Context, media: MediaWrapper): String? {
        val album = getMediaAlbum(ctx, media)
        val artist = getMediaArtist(ctx, media)
        val isAlbumUnknown = album == getMediaString(ctx, R.string.unknown_album)
        val isArtistUnknown = artist == getMediaString(ctx, R.string.unknown_artist)
        return if (!isArtistUnknown && !isAlbumUnknown) TextUtils.separatedString(artist.markBidi(), album.markBidi()) else null
    }

    fun getQueuePosition(mediaPosition: Int, mediaSize: Int, shortQueue: Boolean = false): String? {
        return when {
            shortQueue && mediaSize > 1 -> "${mediaPosition + 1}"
            mediaSize > 1 -> "${mediaPosition + 1} / $mediaSize"
            else -> null
        }
    }

    fun getMediaTitle(mediaWrapper: MediaWrapper) = mediaWrapper.title
            ?: FileUtils.getFileNameFromPath(mediaWrapper.location)

    fun getContentMediaUri(data: Uri) = try {
        AppContextProvider.appContext.contentResolver.query(data,
                arrayOf(MediaStore.Video.Media.DATA), null, null, null)?.use {
            val columnIndex = it.getColumnIndexOrThrow(MediaStore.Video.Media.DATA)
            if (it.moveToFirst()) AndroidUtil.PathToUri(it.getString(columnIndex)) ?: data else data
        }
    } catch (e: SecurityException) {
        data
    } catch (e: IllegalArgumentException) {
        data
    } catch (e: NullPointerException) {
        data
    }

    private fun getMediaString(ctx: Context?, id: Int): String {
        return ctx?.resources?.getString(id)
                ?: when (id) {
                    R.string.unknown_artist -> "Unknown Artist"
                    R.string.unknown_album -> "Unknown Album"
                    R.string.unknown_genre -> "Unknown Genre"
                    else -> ""
                }
    }

    @Suppress("LeakingThis")
    private abstract class BaseCallBack(context: Context) {

        init {
            AppScope.launch {
                onServiceReady(PlaybackService.serviceFlow.filterNotNull().first())
            }
            PlaybackService.start(context)
        }

        abstract fun onServiceReady(service: PlaybackService)
    }

    class SuspendDialogCallback(context: Context, private val task: suspend (service: PlaybackService) -> Unit) {
        private lateinit var dialog: ProgressDialog
        var job: Job = Job()
        val scope = context.scope
        @OptIn(ObsoleteCoroutinesApi::class)
        val actor = scope.actor<Action>(capacity = Channel.UNLIMITED) {
            for (action in channel) when (action) {
                Connect -> {
                    val service = PlaybackService.instance
                    if (service != null) channel.trySend(Task(service, task))
                    else {
                        PlaybackService.start(context)
                        PlaybackService.serviceFlow.filterNotNull().first().let {
                            channel.trySend(Task(it, task))
                        }
                    }
                }
                Disconnect -> dismiss()
                is Task -> {
                    action.task.invoke(action.service)
                    job.cancel()
                    dismiss()
                }
            }
        }

        init {
            job = scope.launch {
                delay(300)
                dialog = ProgressDialog.show(
                        context,
                        "${context.applicationContext.getString(R.string.loading)}…",
                        context.applicationContext.getString(R.string.please_wait), true)
                dialog.setCancelable(true)
                dialog.setOnCancelListener { actor.trySend(Disconnect) }
            }
            actor.trySend(Connect)
        }

        private fun dismiss() {
            try {
                if (this::dialog.isInitialized && dialog.isShowing) dialog.dismiss()
                actor.close()
            } catch (ignored: IllegalArgumentException) {}
        }
    }

    fun retrieveMediaTitle(mw: MediaWrapper) = try {
        AppContextProvider.appContext.contentResolver.query(mw.uri, null, null, null, null)?.use {
            val nameIndex = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (nameIndex > -1 && it.count > 0) {
                it.moveToFirst()
                if (!it.isNull(nameIndex)) mw.title = it.getString(nameIndex)
            }
        }
    } catch (e: Exception) {
        Log.e(TAG, "retrieveMediaTitle: e: $e")
    }

    fun deletePlaylist(playlist: Playlist) = AppScope.launch(Dispatchers.IO) {
        playlist.delete()
        danPlaylistDeleted(playlist.id)
    }

    /** Dan (2026-12-30): playlist sters -> dispare si cardul lui din History, cu poza si locul ramas. Piesele nu se ating. */
    fun danPlaylistDeleted(playlistId: Long) {
        if (playlistId <= 0L) return
        PlaylistManager.invalidateIsolatedCard(playlistId)
        AppScope.launch(Dispatchers.IO) {
            PlaylistManager.withIsolatedCardLock {
                val ml = Medialibrary.getInstance()
                val mrl = PlaylistManager.syntheticPlaylistMrl(playlistId)
                ml.getMedia(mrl)?.takeIf { it.id > 0L }?.let { card ->
                    card.setStringMeta(MediaWrapper.META_APPLICATION_SPECIFIC, "")
                    // Dan (2026-12-30): randul NU se sterge din baza (removeExternalMedia): stergerea da eroare si firul se invarte la
                    // nesfarsit cu baza incuiata -> folderele raman la "Se incarca..." (dovedit pe Streamer). Gol si in afara istoricului ajunge.
                    card.removeFromHistory()
                }
                PlaylistManager.clearSyntheticPlaylistThumbnail(playlistId)
                PlaylistManager.danPlResumeForget(playlistId)
                mrl.toUri().path?.let { runCatching { java.io.File(it).delete() } }
            }
        }
    }

    // Dan (2026-09-28): Reset COMPLET pe film/audio individual - filmul arata ca si cum n-ar fi
    // fost deschis niciodata. Pe langa timp/pozitie/redari/poza/istoric (ce facea inainte) uita
    // si tot ce se memoreaza la redare. Valorile puse sunt exact cele pe care cititorii le trateaza
    // ca "nimic salvat" (nu exista stergere de metadata expusa din JNI):
    //  - pista subtitrare/audio/video "0" (VideoPlayerActivity ESAdded: "0" = nesalvat);
    //  - intarzieri, A-B, titlu DVD, HW/SW fortat = 0 (loadMediaMeta / playIndex: 0 = nesalvat);
    //  - viteza "1.0" (PlaybackSpeedDialog face toFloat() fara try - "" ar crapa);
    //  - subtitrarile memorate (SlaveRepository) - la urmatoarea deschidere din file manager
    //    externa se leaga si se memoreaza din nou, ca la un film nou;
    //  - copia proprie a miniaturii (disc + memorie).
    // Resetul pe playlist (resetPlaylist) NU e atins; markerul de playlist
    // (META_APPLICATION_SPECIFIC) ramane neatins.
    fun resetMedia(mw: MediaWrapper) = AppScope.launch(Dispatchers.IO) {
        val ml = Medialibrary.getInstance()
        ml.setLastTime(mw.id, 0L)
        ml.setLastPosition(mw.id, 0f)
        mw.setPlayCount(0)
        // Dan (2026-12-19): si durata (ca la un film nedeschis) - miniaturile se fac apoi ca la prima deschidere
        // (salt pe procent). Redarea o scrie din nou (PlaylistManager: medialibrary.setDuration).
        if (mw.id != 0L) ml.setDuration(mw.id, 0L)
        ThumbnailsProvider.removeAppThumbnail(mw)
        mw.removeThumbnail()
        mw.removeFromHistory()
        mw.setLongMeta(MediaWrapper.META_SUBTITLE_TRACK, 0L)
        mw.setLongMeta(MediaWrapper.META_SUBTITLE_DELAY, 0L)
        mw.setLongMeta(MediaWrapper.META_AUDIOTRACK, 0L)
        mw.setLongMeta(MediaWrapper.META_AUDIODELAY, 0L)
        mw.setLongMeta(MediaWrapper.META_VIDEOTRACK, 0L)
        mw.setLongMeta(MediaWrapper.META_AB_REPEAT_START, 0L)
        mw.setLongMeta(MediaWrapper.META_AB_REPEAT_STOP, 0L)
        mw.setLongMeta(MediaWrapper.META_TITLE, 0L)
        mw.setLongMeta(MediaWrapper.META_FORCE_SW, 0L)
        mw.setStringMeta(MediaWrapper.META_SPEED, "1.0")
        SlaveRepository.getInstance(AppContextProvider.appContext).deleteSlaves(mw.location)
        org.videolan.vlc.util.DanSubtitleCleanup.mediaLeft(mw.uri?.path)   // Dan (2026-12-28): si subtitrarea descarcata
    }

    // Dan: "Reseteaza" de pe cardul de playlist "izolat" din istoric - aduce playlistul la starea
    // initiala: pentru fiecare piesa reseteaza reluarea si contorul de redari, sterge markerul de
    // playlist izolat si o scoate din istoric. NU atinge:
    //  - durata pieselor (medialibrary.setDuration) -> timpul total afisat in mod A ramane;
    //  - thumbnail-ul pieselor (removeThumbnail) -> fisierul e partajat cu grila video / alte
    //    playlisturi si nu se regenereaza singur; stergerea lui lasa carduri goale peste tot.
    // cardMedia = media reala a cardului; e resetata si daca playlistul a fost sters intre timp
    // (getPlaylist null) sau daca piesa nu mai e in playlist.
    suspend fun resetPlaylist(playlistId: Long, cardMedia: MediaWrapper? = null) = withContext(Dispatchers.IO) {
        // Dan: serializat cu isolatedSyncMutex din PlaylistManager - garanteaza ordinea fata de o
        // redare noua a ACELUIASI playlist (creare card) care ar putea porni concurent. Vezi Fix 4,
        // Tema/PLANURI/Card-playlist-izolat-regresii-2026-09-13-analiza-profunda.md.
        PlaylistManager.withIsolatedCardLock {
        val ml = Medialibrary.getInstance()
        val tracks = if (playlistId == DanInternalMedia.ISOLATED_ID) DanInternalMedia.tracks().toList()   // Dan (2026-12-11): "media"
            else ml.getPlaylist(playlistId, Settings.includeMissing, false)
            ?.getTracks(Settings.includeMissing, false)?.toList() ?: emptyList()
        val all = if (cardMedia != null && cardMedia.id != 0L && tracks.none { it.id == cardMedia.id })
            tracks + cardMedia else tracks
        // Dan: un playlist izolat detine EXACT un rand de istoric - cardul lui sintetic. Redarea
        // izolata nu scrie NICIODATA piese in istoric (PlaylistManager.isolatedSuppressed), deci
        // orice piesa a playlistului care ARE totusi o intrare proprie in istoric a ajuns acolo
        // prin altceva (redare separata, browser, sau butonul "Adauga in istoric") - nu apartine
        // playlistului, reset-ul n-are voie s-o atinga (nici cardul, nici reluarea). Inlocuieste
        // markerul persistent DECOUPLED_TRACK_META (eliminat) - protectia e acum STRUCTURALA, nu
        // un marker separat care se putea pierde/suprascrie. Vezi Tema/PLANURI/Card-playlist-izolat-
        // regresii-2026-09-13-analiza-profunda.md, Fix 3.
        val ownHistoryIds = ml.history(Medialibrary.HISTORY_TYPE_LOCAL)
            .mapNotNullTo(HashSet()) { it?.id?.takeIf { id -> id != 0L } }
        for (mw in all) {
            if (mw.id == 0L) continue
            // Dan: cardul sintetic al playlistului izolat - se sterge complet, nu doar din istoric
            // (altfel ramane o intrare EXTERNAL orfana).
            if (PlaylistManager.isSyntheticPlaylistCard(mw.uri)) {
                ml.removeExternalMedia(mw.id)
                // Dan: sterge si copia proprie a imaginii cardului - altfel urmatoarea redare
                // gaseste fisierul vechi deja existent si nu mai captureaza thumbnail-ul noii
                // prime piese. Vezi PlaylistManager.maybeCaptureSyntheticThumbnail.
                PlaylistManager.clearSyntheticPlaylistThumbnail(playlistId)
                continue
            }
            val meta = mw.getMetaString(MediaWrapper.META_APPLICATION_SPECIFIC)
            // Dan: caz rar - addMedia() a esuat la crearea cardului sintetic, iar PlaylistManager
            // a pus marker-ul de playlist DIRECT pe piesa reala (fallback, vezi load()). Piesa aia
            // JOACA rolul cardului si trebuie curatata la reset, chiar daca are propriul istoric.
            val isFallbackCard = meta?.substringBefore('|')?.toLongOrNull() == playlistId
            // Dan: piesa cu istoric propriu (si care nu e cardul de fallback) ramane COMPLET
            // neatinsa - nici cardul din istoric, nici reluarea ei nu se ating.
            if (mw.id in ownHistoryIds && !isFallbackCard) continue
            // Dan: removeFromHistory() face intr-un singur UPDATE (+ un singur onHistoryChanged)
            // resetul complet: last_position=-1, last_time=-1, play_count=0, last_played_date=NULL.
            // setLastTime(0)/setLastPosition(0f)/setPlayCount(0) inainte erau redundante SI daunatoare:
            // setLastTime(0) cadea pe ramura "Begin" -> rescria last_played_date=now + emitea event,
            // repunand piesa in istoric si triplind rafala de refresh-uri (3N in loc de N) -> glitch
            // cu imagini alternative in card.
            mw.setStringMeta(MediaWrapper.META_APPLICATION_SPECIFIC, "")
            mw.removeFromHistory()
        }
        }
    }

    fun openMediaNoUiFromTvContent(context: Context, data: Uri?) = AppScope.launch {
        val id = data?.lastPathSegment ?: return@launch
        when {
            id.startsWith(CONTENT_PREFIX) -> {
                val intent = Intent(ACTION_OPEN_CONTENT).putExtra(EXTRA_CONTENT_ID, id)
                context.localBroadcastManager.sendBroadcast(intent)
            }
            else -> { //Media from medialib
                val mw = context.getFromMl {
                    val longId = id.substringAfter("_").toLong()
                    when {
                        id.startsWith("album_") -> getAlbum(longId)
                        id.startsWith("artist_") -> getArtist(longId)
                        else -> getMedia(longId)
                    }
                } ?: return@launch
                when (mw) {
                    is MediaWrapper -> openMediaNoUi(context, mw.uri)
                    is Album -> playAlbum(context, mw)
                    is Artist -> playArtist(context, mw)
                }
            }
        }
    }

    private fun playAlbum(context: Context?, album: Album) {
        if (context == null) return
        SuspendDialogCallback(context) { service ->
            album.tracks?.takeIf { it.isNotEmpty() }?.let { list ->
                service.load(list, 0)
            }
        }
    }

    private fun playArtist(context: Context?, artist: Artist) {
        if (context == null) return
        SuspendDialogCallback(context) { service ->
            artist.tracks?.takeIf { it.isNotEmpty() }?.let { list ->
                service.load(list, 0)
            }
        }
    }

    suspend fun useAsSoundFont(context: Context, uri:Uri) {
        withContext(Dispatchers.IO) {
            FileUtils.copyFile(File(uri.path), VLCOptions.getSoundFontFile(context))
        }
    }
}

fun Folder.isOTG(): Boolean {
    try {
        return mMrl.toUri().isOTG()
    } catch (_: Exception) {
    }
    return false
}
fun Folder.isSD(): Boolean {
    try {
        return mMrl.toUri().isSD()
    } catch (_: Exception) {
    }
    return false
}

@WorkerThread
fun Folder.getAll(type: Int = Folder.TYPE_FOLDER_VIDEO, sort: Int = Medialibrary.SORT_DEFAULT, desc: Boolean = false, includeMissing:Boolean = true, onlyFavorites:Boolean = false): List<MediaWrapper> {
    var index = 0
    val count = mediaCount(type)
    val all = mutableListOf<MediaWrapper>()
    while (index < count) {
        val pageCount = min(MEDIALIBRARY_PAGE_SIZE, count - index)
        val list = media(type, sort, desc, includeMissing, onlyFavorites, pageCount, index)
        all.addAll(list)
        index += pageCount
    }
    return all
}

@WorkerThread
fun VideoGroup.getAll(sort: Int = Medialibrary.SORT_DEFAULT, desc: Boolean = false,  includeMissing:Boolean = true, onlyFavorites:Boolean = false): List<MediaWrapper> {
    var index = 0
    val count = mediaCount()
    val all = mutableListOf<MediaWrapper>()
    while (index < count) {
        val pageCount = min(MEDIALIBRARY_PAGE_SIZE, count - index)
        val list = media(sort, desc, includeMissing, onlyFavorites, pageCount, index)
        all.addAll(list)
        index += pageCount
    }
    return all
}

@WorkerThread
fun Album.getAll(sort: Int = Medialibrary.SORT_DEFAULT, desc: Boolean = false,  includeMissing:Boolean = true, onlyFavorites:Boolean = false): List<MediaWrapper> {
    var index = 0
    val count = realTracksCount
    val all = mutableListOf<MediaWrapper>()
    while (index < count) {
        val pageCount = min(MEDIALIBRARY_PAGE_SIZE, count - index)
        val list = getPagedTracks(sort, desc, includeMissing, onlyFavorites, pageCount, index)
        all.addAll(list)
        index += pageCount
    }
    return all
}

@WorkerThread
fun Artist.getAll(sort: Int = Medialibrary.SORT_DEFAULT, desc: Boolean = false,  includeMissing:Boolean = true, onlyFavorites:Boolean = false): List<MediaWrapper> {
    var index = 0
    val count = tracksCount
    val all = mutableListOf<MediaWrapper>()
    while (index < count) {
        val pageCount = min(MEDIALIBRARY_PAGE_SIZE, count - index)
        val list = getPagedTracks(sort, desc, includeMissing, onlyFavorites, pageCount, index)
        all.addAll(list)
        index += pageCount
    }
    return all
}

fun List<MediaLibraryItem>.getAll(sort: Int = Medialibrary.SORT_DEFAULT, desc: Boolean = false, onlyFavorites:Boolean = false) = flatMap {
    when (it) {
        is VideoGroup -> it.getAll(sort, desc, onlyFavorites)
        is MediaWrapper -> listOf(it)
        else -> listOf()
    }
}

fun List<Folder>.getAll(type: Int = Folder.TYPE_FOLDER_VIDEO, sort: Int = Medialibrary.SORT_DEFAULT, desc: Boolean = false, onlyFavorites:Boolean = false) = flatMap {
    it.getAll(type, sort, desc, onlyFavorites)
}

suspend fun MediaContentResolver.getList(context: Context, id: String) : ResumableList {
    for ( i in 0 until size()) if (id.startsWith(keyAt(i))) return valueAt(i).getList(context, id)
    return null
}

private val Context.scope: CoroutineScope
    get() = (this as? CoroutineScope) ?: AppScope

open class Action
private object Connect : Action()
private object Disconnect : Action()
private class Task(val service: PlaybackService, val task: suspend (service: PlaybackService) -> Unit) : Action()
