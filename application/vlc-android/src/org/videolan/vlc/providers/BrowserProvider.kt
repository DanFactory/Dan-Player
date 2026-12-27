/*****************************************************************************
 * BrowserProvider.kt
 *****************************************************************************
 * Copyright © 2018 VLC authors and VideoLAN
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
 *****************************************************************************/

package org.videolan.vlc.providers

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.text.format.Formatter
import android.util.Log
import androidx.collection.SimpleArrayMap
import androidx.core.net.toUri
import androidx.lifecycle.MutableLiveData
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CompletionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.ObsoleteCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.channels.actor
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.libvlc.Media
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.MediaBrowser
import org.videolan.libvlc.util.MediaBrowser.EventListener
import org.videolan.medialibrary.MLServiceLocator
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.medialibrary.media.MediaLibraryItem
import org.videolan.medialibrary.media.Storage
import org.videolan.resources.VLCInstance
import org.videolan.resources.util.HeaderProvider
import org.videolan.tools.AppScope
import org.videolan.tools.BROWSER_SHOW_ONLY_MULTIMEDIA
import org.videolan.tools.CoroutineContextProvider
import org.videolan.tools.DependencyProvider
import org.videolan.tools.Settings
import org.videolan.tools.livedata.LiveDataset
import org.videolan.vlc.R
import org.videolan.vlc.util.ModelsHelper
import org.videolan.vlc.util.TextUtils
import org.videolan.vlc.util.ascComp
import org.videolan.vlc.util.descComp
import org.videolan.vlc.util.determineMaxNbOfDigits
import org.videolan.vlc.util.fileReplacementMarker
import org.videolan.vlc.util.folderReplacementMarker
import org.videolan.vlc.util.getFilenameAscComp
import org.videolan.vlc.util.getFilenameDescComp
import org.videolan.vlc.util.getTvAscComp
import org.videolan.vlc.util.getTvDescComp
import org.videolan.vlc.util.isBrowserMedia
import org.videolan.vlc.util.isMedia
import java.io.File

const val TAG = "VLC/BrowserProvider"

/* Dan (2026-12-13): ce NU listeaza cititorul cand se face un playlist din folder - pozele (toate formatele uzuale) +
 * fisierele auxiliare. Subtitrarile raman (se ignora si ele: nu intra in playlist). */
private const val DAN_PLAYLIST_IGNORE = "db,nfo,ini,sfv,txt,jpg,jpeg,ljpg,jfif,gif,png,apng,webp,heic,heif,avif,jxl,bmp,tga," +
        "tif,tiff,pgm,pgmyuv,pbm,pam,pnm,xpm,xcf,pcx,lbm,ico,svg,psd,raw,cr2,cr3,nef,arw,dng,orf,rw2,srt,sub,idx,ssa,ass,vtt,smi"

abstract class BrowserProvider(val context: Context, val dataset: LiveDataset<MediaLibraryItem>, val url: String?, var sort:Int, var desc:Boolean) : CoroutineScope, HeaderProvider() {

    override val coroutineContext = Dispatchers.Main.immediate + SupervisorJob()
    val loading = MutableLiveData<Boolean>().apply { value = false }

    var mediabrowser: MediaBrowser? = null

    val coroutineContextProvider: CoroutineContextProvider
    private var parsingJob : Job? = null
    private var discoveryJob : Job? = null

    private val foldersContentMap = SimpleArrayMap<MediaLibraryItem, MutableList<MediaLibraryItem>>()
    private var showOnlyMultimedia = Settings.getInstance(context).getBoolean(BROWSER_SHOW_ONLY_MULTIMEDIA, false)

    val descriptionUpdate = MutableLiveData<Pair<Int, String>>()
    internal val medialibrary = Medialibrary.getInstance()
    fun isComparatorAboutFilename() = when {
        Settings.showTvUi && sort == Medialibrary.SORT_ALPHA && desc -> false
        Settings.showTvUi && sort == Medialibrary.SORT_ALPHA && !desc -> false
        sort == Medialibrary.SORT_ALPHA && desc -> false
        sort == Medialibrary.SORT_ALPHA && !desc -> false
        (sort == Medialibrary.SORT_FILENAME || sort == Medialibrary.SORT_DEFAULT) && desc -> true
        else -> true
    }
    fun getComparator(nbOfDigits: Int): Comparator<MediaLibraryItem>? = when {
            Settings.showTvUi && sort in arrayOf(Medialibrary.SORT_ALPHA, Medialibrary.SORT_DEFAULT) && desc -> getTvDescComp(Settings.tvFoldersFirst)
            Settings.showTvUi && sort in arrayOf(Medialibrary.SORT_ALPHA, Medialibrary.SORT_DEFAULT) && !desc -> getTvAscComp(Settings.tvFoldersFirst)
            url != null && url.toUri().scheme == "upnp" -> null
            sort == Medialibrary.SORT_ALPHA && desc -> descComp
            sort == Medialibrary.SORT_ALPHA && !desc -> ascComp
            (sort == Medialibrary.SORT_FILENAME || sort == Medialibrary.SORT_DEFAULT) && desc -> getFilenameDescComp(nbOfDigits)
            else -> getFilenameAscComp(nbOfDigits)
        }

    init {
        registerCreator { CoroutineContextProvider() }
        coroutineContextProvider = get(this)
    }

    private val completionHandler : CompletionHandler = object : CompletionHandler {
        override fun invoke(cause: Throwable?) {
            if (mediabrowser != null) AppScope.launch(coroutineContextProvider.IO) { // use global scope because current is cancelled
                try {
                    mediabrowser?.release()
                } catch (e: IllegalStateException) {
                }
                mediabrowser = null
            }
        }
    }

    @OptIn(ObsoleteCoroutinesApi::class)
    private val browserActor = actor<BrowserAction>(capacity = Channel.UNLIMITED, onCompletion = completionHandler) {
        for (action in channel) if (isActive) {
            when (action) {
                is Browse -> browseImpl(action.url)
                BrowseRoot -> browseRootImpl()
                Refresh -> {
                    if (url != null) refreshImpl()
                    else browseImpl()
                }
                is ParseSubDirectories -> parseSubDirectoriesImpl(action.list)
                ClearListener -> withContext(coroutineContextProvider.IO) { mediabrowser?.changeEventListener(null) }
                Release -> withContext(coroutineContextProvider.IO) {
                    try {
                        mediabrowser?.release()
                    } catch (e: Exception) {
                    }
                    mediabrowser = null
                }
                is BrowseUrl -> { danScanFolders = 0; danScanMedia = 0; danScanCancel = false   // Dan (2026-12-13): contoarele la inceputul listarii EFECTIVE
                    action.deferred.complete(browseUrlImpl(action.url, 0)) }
            }
        }
    }

    protected open fun initBrowser() {
        if (mediabrowser == null) {
            registerCreator { MediaBrowser(VLCInstance.getInstance(context), null, browserHandler) }
            mediabrowser = get(this)
            if (!showOnlyMultimedia) mediabrowser?.setIgnoreFileTypes(".")
        }
    }

    protected abstract suspend fun requestBrowsing(url: String?, eventListener: EventListener, interact : Boolean) : Unit?

    open fun fetch() {
        val list by lazy(LazyThreadSafetyMode.NONE) { prefetchLists[url] }
        when {
            url === null -> {
                browseRoot()
                parseSubDirectories()
            }
            !list.isNullOrEmpty() -> {
                dataset.value = list ?: return
                prefetchLists.remove(url)
                computeHeaders(list!!)
                parseSubDirectories()
            }
            else -> browse(url)
        }
    }

    protected open fun browse(url: String? = null) {
        if (url != null ) loading.postValue(true)
        browserActor.post(Browse(url))
    }

    protected open suspend fun browseImpl(url: String? = null) {
        if (url == null) coroutineScope {
            discoveryJob = launch(coroutineContextProvider.Main) { filesFlow(url).collect { findMedia(it)?.let { item -> addMedia(item) } } }
        } else {
            val files = filesFlow(url).mapNotNull { findMedia(it) }.toList().toMutableList()
            sort(files)
            dataset.value = files
            computeHeaders(files)
            parseSubDirectories(files)
            danNoteDvd(url, files)
        }
        if (url != null ) loading.postValue(false)
    }

    /**
     * Sort the files using the comparator. If the comparator is null (UPnP) it keeps the
     * files order (or reverse it in desc mode)
     *
     * @param files the files to sort
     */
    fun sort(files: MutableList<MediaLibraryItem>) {
        getComparator(if (isComparatorAboutFilename())  files.determineMaxNbOfDigits() else 0)?.let { files.apply { this.sortWith(it) } } ?: if (desc) files.apply { reverse() } else { }
    }

    suspend fun browseUrl(url: String): List<MediaLibraryItem> {
        // Dan (2026-12-13): lista de extensii ignorate a cititorului e schimbata temporar (fara poze) in browseUrlImpl;
        // aici se pune LA LOC dupa listare, ca file managerul care foloseste acelasi cititor (BaseBrowserFragment.playAll)
        // sa arate pozele in continuare.
        initBrowser()
        val savedIgnore = mediabrowser?.ignoreFileTypes
        val deferred = CompletableDeferred<List<MediaLibraryItem>>()
        browserActor.post(BrowseUrl(url, deferred))
        try {
            return deferred.await()
        } finally {
            if (savedIgnore != null) mediabrowser?.setIgnoreFileTypes(savedIgnore)
        }
    }

    /* Dan (2026-12-13): progresul listarii la playlist din folder (subfoldere parcurse, fisiere audio/video gasite) -
     * doar contoare, nicio citire in plus; chemat dupa fiecare folder. Fereastra de playlist il afiseaza (rar). */
    @Volatile var danScanProgress: ((folders: Int, media: Int) -> Unit)? = null
    @Volatile protected var danScanFolders = 0
    @Volatile protected var danScanMedia = 0
    /* Dan (2026-12-13): adancimea listarii pentru playlist din folder (Int.MAX_VALUE = infinit) si oprirea ei (alta
     * adancime aleasa in timpul listarii -> cea veche se opreste dupa folderul curent; se reseteaza la pornirea
     * urmatoarei listari, in browserActor). */
    @Volatile var danMaxDepth = Int.MAX_VALUE
    @Volatile var danScanCancel = false

    private suspend fun browseUrlImpl(url: String, level: Int): List<MediaLibraryItem> {
        // Dan (2026-12-13): FARA limita de timp - limita de 15 s pusa in Nr.133 taia listarea ORICARUI folder care dura
        // peste 15 s (si a celor care trimiteau inca nume) -> filme pierdute fara avertisment. Scoasa la cererea lui Dan;
        // blocajul real ("o data merge, o data nu") e reparat de cursa ascultatorului (numar de listare, filesFlow).
        // Dan (2026-12-13): CADEREA la playlist din folder mare (jurnal .253 12:09:50, "weak global reference table
        // overflow (max=51200)", 0000 ANIME HENTAI - zeci de mii de poze + filme): fiecare fisier listat vine ca obiect
        // Media retinut (retain in filesFlow) si NU era eliberat niciodata aici (findMedia il elibereaza, asta nu) ->
        // tabela de referinte a motorului se umplea -> Android oprea aplicatia. Acum fiecare fisier e verificat PE LOC:
        // obiectul motorului e eliberat imediat, iar in memorie raman DOAR filmele, muzica si subfolderele (pozele si
        // restul sunt aruncate - oricum nu intra in playlist).
        // Dan (2026-12-13): playlistul din folder IGNORA COMPLET pozele - cititorul nu le mai listeaza deloc (mai rapid la
        // folderele cu zeci de mii de poze). Doar pe cititorul acestui furnizor (fereastra de playlist are furnizorul ei);
        // file managerul isi pastreaza lista (cu poze).
        initBrowser()
        mediabrowser?.setIgnoreFileTypes(DAN_PLAYLIST_IGNORE)
        val medias = ArrayList<MediaLibraryItem>()
        val directories = ArrayList<MediaWrapper>()
        filesFlow(url).collect { media ->
            val mw = try { MLServiceLocator.getAbstractMediaWrapper(media) } catch (e: Exception) { null }
            media.release()
            when (mw?.type) {
                MediaWrapper.TYPE_AUDIO, MediaWrapper.TYPE_VIDEO -> medias.add(mw)
                MediaWrapper.TYPE_DIR -> directories.add(mw)
                else -> {}
            }
        }
        danScanFolders++
        danScanMedia += medias.size
        danScanProgress?.invoke(danScanFolders, danScanMedia)
        // Dan (2026-12-13): "Adancime cautare" - se intra in subfoldere doar cat nivelul < adancimea aleasa
        // (1 = folderul ales + subfolderele lui directe; infinit = tot arborele). Oprita (danScanCancel) = nu mai intra.
        if (level < danMaxDepth) for (dir in directories) {
            if (danScanCancel) break
            medias.addAll(browseUrlImpl(dir.uri.toString(), level + 1))
        }
        return medias.toList()
    }

    protected open suspend fun refreshImpl() {
        val files = filesFlow().mapNotNull { findMedia(it) }.toList() as MutableList<MediaLibraryItem>
        sort(files)
        dataset.value = files
        computeHeaders(files)
        parseSubDirectories(files)
        danNoteDvd(url, files)
        loading.postValue(false)
    }

    /** Dan (2026-12-24): folderul citit acum e DVD? (discul de pe iconul lui) - din lista deja citita, fara retea. */
    private fun danNoteDvd(url: String?, files: List<MediaLibraryItem>) {
        if (url == null) return
        try {
            val names = files.mapNotNull { (it as? MediaWrapper)?.let { mw -> (mw.uri?.lastPathSegment ?: mw.title ?: return@let null) to (mw.type == MediaWrapper.TYPE_DIR) } }
            org.videolan.vlc.util.DanDvdFolder.noteListing(context, url.toUri(), names)
        } catch (e: Exception) { }
    }

    private val danBrowseLock = Any()
    @Volatile private var danBrowseGen = 0

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun filesFlow(url: String? = this.url, interact : Boolean = true) = channelFlow<IMedia> {
        val listener = object : EventListener {
            override fun onMediaAdded(index: Int, media: IMedia) {
                if (!isClosedForSend) trySend(media.apply { retain() })
            }

            override fun onBrowseEnd() {
                if (!isClosedForSend) close()
            }

            override fun onMediaRemoved(index: Int, media: IMedia) {}
        }
        // Dan (2026-12-13): CURSA (playlist din folder cu subfoldere, "o data merge, o data se blocheaza"): ascultatorul
        // era scos IN FUNDAL, cu intarziere; intre timp pornea listarea folderului urmator pe acelasi mediabrowser, iar
        // changeEventListener(null) -> reset() o anula -> onBrowseEnd nu mai venea -> asteptare fara sfarsit.
        // Acum fiecare listare are un numar; scoaterea intarziata se face DOAR daca nu a pornit intre timp alta listare.
        val gen = synchronized(danBrowseLock) { ++danBrowseGen }
        requestBrowsing(url, listener, interact)
        awaitClose { if (url != null) AppScope.launch(coroutineContextProvider.IO) {
            synchronized(danBrowseLock) { if (danBrowseGen == gen) mediabrowser?.changeEventListener(null) } }
        }
    }.buffer(Channel.UNLIMITED)

    open fun addMedia(media: MediaLibraryItem) {
        getComparator(if (isComparatorAboutFilename())  dataset.value.determineMaxNbOfDigits() else 0)?.let { dataset.add(media, it) } ?: dataset.add(media)
    }

    open fun refresh() {
        if (url === null) {
            browseRoot()
            return
        }
        parsingJob?.cancel()
        parsingJob = null
        loading.postValue(true)
        browserActor.post(Refresh)
    }

    open fun computeHeaders(value: List<MediaLibraryItem>) {
        privateHeaders.clear()
        for ((position, item) in value.withIndex()) {
            val previous = when {
                position > 0 -> value[position - 1]
                else -> null
            }
            ModelsHelper.getHeader(context, Medialibrary.SORT_ALPHA, item, previous)?.let {
                privateHeaders.put(position, it)
            }
        }
        (liveHeaders as MutableLiveData).postValue(privateHeaders.clone())
    }

    internal open fun parseSubDirectories(list : List<MediaLibraryItem>? = null) {
        browserActor.post(ParseSubDirectories(list))
    }

    private suspend fun parseSubDirectoriesImpl(list : List<MediaLibraryItem>? = null) {
        if (list === null && dataset.value.isEmpty()) return
        val currentMediaList = list ?: withContext(coroutineContextProvider.Main) { dataset.value.toList() }
        val directories: MutableList<MediaWrapper> = ArrayList()
        val files: MutableList<MediaWrapper> = ArrayList()
        foldersContentMap.clear()
        coroutineScope { // allow child coroutine to be cancelled without closing the actor.
            parsingJob = launch (coroutineContextProvider.IO) {
                initBrowser()
                var currentParsedPosition = -1
                loop@ while (++currentParsedPosition < currentMediaList.size) {
                    if (!isActive) break@loop
                    //skip media that are not browsable
                    val item = currentMediaList[currentParsedPosition]
                    val current = when (item.itemType) {
                        MediaLibraryItem.TYPE_MEDIA -> {
                            val mw = item as MediaWrapper
                            if (mw.type != MediaWrapper.TYPE_DIR && mw.type != MediaWrapper.TYPE_PLAYLIST){
                                if (mw.length == 0L) {
                                    parseMediaSize(mw)?.let {
                                        withContext(coroutineContextProvider.Main) {
                                            item.description = if (it == 0L) "" else Formatter.formatFileSize(context, it)
                                            descriptionUpdate.value = Pair(currentParsedPosition, item.description)
                                        }
                                    }

                                }
                                continue@loop
                            }
                            if (mw.uri.scheme == "otg" || mw.uri.scheme == "content") continue@loop
                            mw
                        }
                        MediaLibraryItem.TYPE_STORAGE ->
                            MLServiceLocator.getAbstractMediaWrapper((item as Storage).uri).apply { type = MediaWrapper.TYPE_DIR }
                        else -> continue@loop
                    }
                    // retrieve subitems
                    val mediaList = filesFlow(current.uri.toString(), false).toList()
                    for (media in mediaList) {
                        val mw = findMedia(media) ?: continue
                        if (mw is MediaWrapper) {
                            val type = mw.type
                            if (type == MediaWrapper.TYPE_DIR) directories.add(mw)
                            else files.add(mw)
                        } else if (mw is Storage) directories.add(MLServiceLocator.getAbstractMediaWrapper(media))
                    }
                    // all subitems are in
                    getDescription(directories.size, files.size).takeIf { it.isNotEmpty() }?.let {
                        val position = currentParsedPosition
                        withContext(coroutineContextProvider.Main) {
                            item.description = it
                            descriptionUpdate.value = Pair(position, it)
                        }
                        directories.addAll(files)
                        @Suppress("UNCHECKED_CAST")
                        sort(directories as MutableList<MediaLibraryItem>)
                        withContext(coroutineContextProvider.Main) { foldersContentMap.put(item, directories.toMutableList()) }
                    }
                    directories.clear()
                    files.clear()
                }
            }
        }
        parsingJob = null
    }

    private fun parseMediaSize(mw:MediaWrapper):Long? {
        mw.uri?.path?.let {
            return File(it).length()
        }
        return null
    }

    fun hasSubfolders(media: MediaWrapper): Boolean = foldersContentMap.get(media)?.map { it as MediaWrapper }?.filter { it.type == MediaWrapper.TYPE_DIR }?.size ?: 0 > 0
    fun hasMedias(media: MediaWrapper): Boolean = foldersContentMap.get(media)?.map { it as MediaWrapper }?.filter { it.type != MediaWrapper.TYPE_DIR }?.size ?: 0 > 0

    open fun getDescription(folderCount: Int, mediaFileCount: Int): String {
        val res = context.resources
        val texts = ArrayList<String>()
        if (folderCount > 0)  texts.add("$folderCount $folderReplacementMarker")
        if (mediaFileCount > 0) texts.add("$mediaFileCount $fileReplacementMarker")
        if(texts.isEmpty()) texts.add(res.getString(R.string.empty_directory))
        return TextUtils.separatedString(texts.toTypedArray())
    }

    protected open suspend fun findMedia(media: IMedia): MediaLibraryItem? {
        val mw: MediaWrapper = try {
            MLServiceLocator.getAbstractMediaWrapper(media)
        } catch (e: Exception) {
            Log.e(TAG, "Unable to generate the media wrapper. It usually happen when the IMedia fields have some encoding issues", e)
            return null
        }
        media.release()
        if (!mw.isMedia()) {
            if (!showOnlyMultimedia || mw.isBrowserMedia()) return mw
            if (mw.isBrowserMedia()) return mw
            else if (showOnlyMultimedia) return null
        }
        val uri = mw.uri
        if ((mw.type == MediaWrapper.TYPE_AUDIO || mw.type == MediaWrapper.TYPE_VIDEO)) return withContext(coroutineContextProvider.IO) {
            medialibrary.getMedia(uri).apply {
                if (this != null && this.artworkURL.isNullOrEmpty() && mw.artworkURL?.isNotEmpty() == true) this.artworkURL = mw.artworkURL
                // Fix: a Medialibrary entry with no persisted slaves must not discard slaves the
                // native directory listing just found on the freshly-parsed mw (rdh_attach_slaves).
                if (this != null && this.slaves.isNullOrEmpty() && !mw.slaves.isNullOrEmpty()) this.setSlaves(mw.slaves)
            } ?: mw
        }
        return mw
    }

    fun browseRoot() = browserActor.post(BrowseRoot)

    abstract suspend fun browseRootImpl()

    open fun getFlags(interact : Boolean) : Int {
        // Dan (2026-09-28): FARA NoSlavesAutodetect. Pe server, rasfoirea e SINGURUL drum prin care
        // subtitrarea externa ajunge la film (item.c rdh_attach_slaves -> mw.slaves ->
        // PlayerController.setSlaves -> SlaveRepository); cautarea proprie a VLC la redare merge
        // doar local (subtitles.c, vlc_uri2path). Steagul pus pe 2026-09-26 (dd6563217) taiase
        // incarcarea automata. Ca .srt-urile sa ramana vizibile in file manager, rasfoirea trece
        // prin browseKeepingSubtitles() - vezi mai jos.
        var flags = if (interact) MediaBrowser.Flag.Interact else 0
        if (Settings.showHiddenFiles) flags = flags or MediaBrowser.Flag.ShowHiddenFiles
        return flags
    }

    /**
     * Dan (2026-09-28): rasfoire cu optiunea nativa ":dan-keep-slave-nodes" (item.c) - VLC
     * ataseaza subtitrarea la film, dar NU mai scoate fisierul ei din lista. Deci .srt-urile se
     * vad exact ca pana acum, iar filmul vine cu subtitrarea atasata.
     */
    protected fun MediaBrowser.browseKeepingSubtitles(uri: Uri, flags: Int) {
        val media = Media(VLCInstance.getInstance(context), uri)
        media.addOption(":dan-keep-slave-nodes")
        browse(media, flags)
        media.release()
    }

    open fun stop() {
        browserActor.trySend(Release)
        discoveryJob?.cancel()
        discoveryJob = null
        parsingJob?.cancel()
        parsingJob = null
    }

    protected fun clearListener() = browserActor.post(ClearListener)

    open fun release() {
        cancel()
        if (url != null) loading.postValue(false)
    }

    fun updateShowAllFiles(value: Boolean) {
        showOnlyMultimedia = value
        refresh()
    }

    protected fun getList(url: String) =  prefetchLists[url]

    protected fun removeList(url: String) =  prefetchLists.remove(url)

    fun saveList(media: MediaWrapper) = foldersContentMap[media]?.let { if (it.isNotEmpty()) prefetchLists[media.location] = it }

    fun isFolderEmpty(mw: MediaWrapper) = foldersContentMap[mw]?.isEmpty() != false

    companion object : DependencyProvider<BrowserProvider>() {
        private val browserHandler by lazy {
            val handlerThread = HandlerThread("vlc-provider", Process.THREAD_PRIORITY_DEFAULT + Process.THREAD_PRIORITY_LESS_FAVORABLE)
            handlerThread.start()
            Handler(handlerThread.looper)
        }
        private val prefetchLists = mutableMapOf<String, MutableList<MediaLibraryItem>>()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <E> SendChannel<E>.post(element: E) = isActive && !isClosedForSend && trySend(element).isSuccess
}

private sealed class BrowserAction
private class Browse(val url: String?) : BrowserAction()
private object BrowseRoot : BrowserAction()
private object Refresh : BrowserAction()
private class ParseSubDirectories(val list : List<MediaLibraryItem>? = null) : BrowserAction()
private object ClearListener : BrowserAction()
private object Release : BrowserAction()
private class BrowseUrl(val url: String, val deferred: CompletableDeferred<List<MediaLibraryItem>>) : BrowserAction()
