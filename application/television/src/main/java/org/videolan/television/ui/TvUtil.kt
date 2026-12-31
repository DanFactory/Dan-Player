/*****************************************************************************
 * TvUtil.java
 *
 * Copyright © 2014-2017 VLC authors, VideoLAN and VideoLabs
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

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.provider.MediaStore.Video.VideoColumns.CATEGORY
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.leanback.app.BackgroundManager
import androidx.leanback.widget.DiffCallback
import androidx.leanback.widget.ListRow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.medialibrary.interfaces.media.Playlist
import org.videolan.medialibrary.media.DummyItem
import org.videolan.medialibrary.media.MediaLibraryItem
import org.videolan.moviepedia.database.models.MediaMetadataWithImages
import org.videolan.resources.CATEGORY_ALBUMS
import org.videolan.resources.HEADER_CATEGORIES
import org.videolan.resources.HEADER_DIRECTORIES
import org.videolan.resources.HEADER_NETWORK
import org.videolan.resources.HEADER_SERVER
import org.videolan.resources.HEADER_STREAM
import org.videolan.resources.UPDATE_DESCRIPTION
import org.videolan.resources.UPDATE_SEEN
import org.videolan.resources.UPDATE_THUMB
import org.videolan.resources.UPDATE_TIME
import org.videolan.television.ui.audioplayer.AudioPlayerActivity
import org.videolan.television.ui.browser.TVActivity
import org.videolan.television.ui.browser.VerticalGridActivity
import org.videolan.television.ui.details.MediaListActivity
import org.videolan.tools.HttpImageLoader
import org.videolan.tools.KEY_VIDEO_APP_SWITCH
import org.videolan.tools.PLAYLIST_MODE_VIDEO
import org.videolan.tools.Settings
import org.videolan.tools.getposition
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.media.PlaylistManager
import org.videolan.vlc.R
import org.videolan.vlc.gui.DialogActivity
import org.videolan.vlc.gui.helpers.AudioUtil
import org.videolan.vlc.gui.helpers.BitmapUtil
import org.videolan.vlc.gui.helpers.UiTools
import org.videolan.vlc.media.MediaUtils
import org.videolan.vlc.providers.medialibrary.MedialibraryProvider
import org.videolan.vlc.util.ThumbnailsProvider
import org.videolan.vlc.util.getScreenHeight
import org.videolan.vlc.util.getScreenWidth
import org.videolan.vlc.viewmodels.browser.BrowserModel

object TvUtil {

    private const val TAG = "VLC/TvUtil"

    var diffCallback: DiffCallback<MediaLibraryItem> = object : DiffCallback<MediaLibraryItem>() {
        override fun areItemsTheSame(oldItem: MediaLibraryItem, newItem: MediaLibraryItem): Boolean {
            return oldItem.equals(newItem) && oldItem.title == newItem.title
        }

        @SuppressLint("DiffUtilEquals")
        override fun areContentsTheSame(oldItem: MediaLibraryItem, newItem: MediaLibraryItem): Boolean {
            if (oldItem.itemType == MediaLibraryItem.TYPE_DUMMY) return oldItem.description == newItem.description && oldItem.id == newItem.id
            val oldMedia = oldItem as? MediaWrapper
                    ?: return true
            val newMedia = newItem as? MediaWrapper
                    ?: return true
            return oldMedia === newMedia || (oldMedia.time == newMedia.time
                    && oldMedia.artworkMrl == newMedia.artworkMrl
                    && oldMedia.seen == newMedia.seen)
        }

        override fun getChangePayload(oldItem: MediaLibraryItem, newItem: MediaLibraryItem): Any {
            if (oldItem.itemType == MediaLibraryItem.TYPE_DUMMY) return UPDATE_DESCRIPTION
            val oldMedia = oldItem as MediaWrapper
            val newMedia = newItem as MediaWrapper
            if (oldMedia.time != newMedia.time) return UPDATE_TIME
            return if (oldMedia.artworkMrl != newMedia.artworkMrl) UPDATE_THUMB
            else UPDATE_SEEN
        }
    }

    var metadataDiffCallback = object : DiffCallback<MediaMetadataWithImages>() {
        override fun areItemsTheSame(oldItem: MediaMetadataWithImages, newItem: MediaMetadataWithImages) = oldItem.metadata.moviepediaId == newItem.metadata.moviepediaId

        override fun areContentsTheSame(oldItem: MediaMetadataWithImages, newItem: MediaMetadataWithImages) = oldItem.metadata.moviepediaId == newItem.metadata.moviepediaId && oldItem.metadata.title == newItem.metadata.title && oldItem.metadata.currentPoster == newItem.metadata.currentPoster
    }

    val listDiffCallback: DiffCallback<ListRow> = object : DiffCallback<ListRow>() {
        override fun areItemsTheSame(oldItem: ListRow, newItem: ListRow) = oldItem.contentDescription == newItem.contentDescription
        override fun areContentsTheSame(oldItem: ListRow, newItem: ListRow) = true
    }

    fun getOverscanHorizontal(context: Context) = context.resources.getDimensionPixelSize(R.dimen.tv_overscan_horizontal)
    fun getOverscanVertical(context: Context) = context.resources.getDimensionPixelSize(R.dimen.tv_overscan_vertical)

    fun playMedia(activity: Activity, media: MediaWrapper) {
        if (media.type == MediaWrapper.TYPE_AUDIO) {
            val tracks = ArrayList<MediaWrapper>()
            tracks.add(media)
            playMedia(activity, tracks)
        } else
            MediaUtils.openMedia(activity, media)
    }

    // Incarca ÎNTÂI media, abia APOI porneste UI-ul audio - aceeasi ordine ca playAudioList()
    // (folosita de Folder). Daca PIP e activ, NU mai pornim AudioPlayerActivity de aici - o face
    // VideoPlayerActivity.onDestroy(), garantat dupa teardown-ul complet al ferestrei video, ca sa
    // nu se suprapuna vizual cu inchiderea PIP (vezi pendingAudioHandoff).
    fun playMedia(activity: Activity, media: List<MediaWrapper>, position: Int = 0) {
        MediaUtils.openList(activity, media, position)
        if (PlaybackService.instance?.isInPiPMode?.value != true && media.getOrNull(position)?.type != MediaWrapper.TYPE_VIDEO) {
            activity.startActivity(Intent(activity, AudioPlayerActivity::class.java))
        }
    }

    // Dan: cand PIP e "PIP2"/"Auto" ("4"/"5"), o deschidere de playlist din afara ecranului de
    // detalii (cardul din istoric al modului "izolat", "Redare" din detalii) trebuie sa intre in
    // PIP la fel ca redarea din MediaListActivity. Replica EXACT markAutoPiPPlaylistSession() +
    // ramura shouldAutoPiP de acolo - nu atinge mecanismul PIP, doar seteaza aceleasi flag-uri
    // publice (autoPiPPlaylistSession / armAutoPiP). headTrack = prima piesa a playlist-ului.
    /**
     * Dan (2026-11-27): o piesa audio pornita din file manager / cardul History intra in fereastra
     * PIP doar cu PIP2 ("4") - si doar daca fereastra proprie se poate deschide (aceleasi conditii
     * ca in PlaylistManager.playIndex), altfel ramane playerul audio, ca pana acum.
     */
    fun danAudioPip2(context: Context): Boolean {
        val settings = Settings.getInstance(context)
        return settings.getString(KEY_VIDEO_APP_SWITCH, "0").let { it == "4" || it == "6" }   // Dan (2026-12-21): + Total
                && settings.getBoolean(org.videolan.tools.POPUP_FORCE_LEGACY, true)
                && org.videolan.vlc.util.Permissions.canDrawOverlays(context)
    }

    fun armPlaylistAutoPiP(context: Context, headTrack: MediaWrapper?) {
        val sw = Settings.getInstance(context).getString(KEY_VIDEO_APP_SWITCH, "0")
        val auto = sw == "4" || sw == "5" || sw == "6"
        PlaylistManager.autoPiPPlaylistSession = auto
        if (auto && headTrack != null && headTrack.type != MediaWrapper.TYPE_AUDIO && headTrack.id > 0L)
            PlaylistManager.armAutoPiP(headTrack.id)
    }

    fun playPlaylist(activity: Activity, playlist: Playlist, position: Int = 0) {
        MediaUtils.openPlaylist(activity, playlist.id, position)
        if (PlaybackService.instance?.isInPiPMode?.value != true && playlist.tracks.getOrNull(position)?.type != MediaWrapper.TYPE_VIDEO) {
            activity.startActivity(Intent(activity, AudioPlayerActivity::class.java))
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun openMedia(activity: FragmentActivity, item: Any?) {
        when (item) {
            is MediaWrapper -> when (item.type) {
                MediaWrapper.TYPE_DIR -> {
                    val intent = Intent(activity, VerticalGridActivity::class.java)
                    intent.putExtra(MainTvActivity.BROWSER_TYPE, if ("file" == item.uri.scheme) HEADER_DIRECTORIES else HEADER_NETWORK)
                    intent.data = item.uri
                    activity.startActivity(intent)
                }
                else -> {
                   MediaUtils.openMedia(activity, item)
                }
            }
            is DummyItem -> when (item.id) {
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
            is MediaLibraryItem -> openAudioCategory(activity, item)
        }
    }

    /**
     * Dan (2026-12-12): ce se poate deschide cu OK in file manager - video, audio, foldere, playlisturi, fluxuri si imagini.
     * Subtitrarile (.srt / .ass / ...) si orice alt fisier (.txt, .nfo, .html, .db ...) -> OK nu face NIMIC (inainte se
     * deschideau in player si, fara imagine, ajungeau in playerul audio).
     */
    /** Dan (2026-12-20): .svg / .json - OK nu le deschide, dar apasarea lunga da meniul (Wallpaper + Rasfoiti parintele). */
    fun danWallpaperOnly(item: MediaWrapper): Boolean = item.type != MediaWrapper.TYPE_DIR &&
            (item.uri?.lastPathSegment ?: item.title ?: "").substringAfterLast('.', "").lowercase() in
            org.videolan.vlc.gui.helpers.DAN_WALLPAPER_ONLY_EXTENSIONS

    fun danOpenable(item: MediaWrapper): Boolean = when (item.type) {
        MediaWrapper.TYPE_VIDEO, MediaWrapper.TYPE_AUDIO, MediaWrapper.TYPE_DIR,
        MediaWrapper.TYPE_PLAYLIST, MediaWrapper.TYPE_STREAM -> true
        MediaWrapper.TYPE_SUBTITLE -> false
        else -> (item.uri?.lastPathSegment ?: item.title ?: "").substringAfterLast('.', "").lowercase() in
                org.videolan.vlc.gui.helpers.DAN_IMAGE_EXTENSIONS
    }

    fun openMedia(activity: FragmentActivity, item: Any?, model: BrowserModel) {
        if (item is MediaWrapper && !danOpenable(item)) return
        when (item) {
            is MediaWrapper -> when (item.type) {
                MediaWrapper.TYPE_AUDIO -> {
                    // Dan (2026-12-12): lista = doar piesele AUDIO din folder (ca la filme, 27.11) - fara .srt / alte fisiere
                    val list = (model.dataset.getList().filterIsInstance<MediaWrapper>()).filter { it.type == MediaWrapper.TYPE_AUDIO }
                    val position = list.getposition(item)
                    // Dan (2026-11-27): PIP2 ("4") si pentru audio - acelasi mecanism ca playlistul
                    // (sesiunea autoPiPPlaylistSession -> PlaylistManager.playIndex deschide fereastra
                    // cu poza piesei), fara playerul audio pe tot ecranul. Auto ("5") neatins.
                    if (danAudioPip2(activity)) {
                        PlaylistManager.autoPiPPlaylistSession = true
                        MediaUtils.openList(activity, list, position)
                    } else playAudioList(activity, list, position)
                }
                MediaWrapper.TYPE_DIR -> {
                    val intent = Intent(activity, VerticalGridActivity::class.java)
                    intent.putExtra(MainTvActivity.BROWSER_TYPE, if ("file" == item.uri.scheme) HEADER_DIRECTORIES else HEADER_NETWORK)
                    intent.data = item.uri
                    activity.startActivity(intent)
                }
                else -> {
                    model.run {
                        if (!Settings.getInstance(activity).getBoolean(PLAYLIST_MODE_VIDEO, Settings.tvUI || !Settings.device.isTv)) {
                            MediaUtils.openMedia(activity, item)
                        } else {
                            // Dan (2026-11-27): pornind un FILM din file manager, lista de redare = doar filmele din folder (VLC original:
                            // tot ce nu e folder - si .srt, poze, alte fisiere; la finalul filmului urma un .srt -> ecran negru).
                            // Playlisturile nu trec pe aici (openPlaylist), neatinse.
                            val list = (dataset.getList().filterIsInstance<MediaWrapper>()).filter {
                                it.type != MediaWrapper.TYPE_DIR && danOpenable(it) && (item.type != MediaWrapper.TYPE_VIDEO || it.type == MediaWrapper.TYPE_VIDEO)
                            }
                            val position = list.getposition(item)
                            MediaUtils.openList(activity, list, position)
                        }
                    }
                }
            }
            is DummyItem -> when (item.id) {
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
            is MediaLibraryItem -> openAudioCategory(activity, item)
        }
    }

    @Suppress("UNCHECKED_CAST")
    suspend fun openMediaFromPaged(activity: FragmentActivity, item: Any?, provider: MedialibraryProvider<out MediaLibraryItem>) {
        when (item) {
            is MediaWrapper -> when (item.type) {
                MediaWrapper.TYPE_AUDIO -> {
                    provider.loadPagedList(activity, {
                        (provider.getAll().toList()).filter { it.itemType != MediaWrapper.TYPE_DIR } as ArrayList<MediaWrapper>
                    }, { list, _ ->
                        playAudioList(activity, list, list.getposition(item))
                    })
                }
                MediaWrapper.TYPE_DIR -> {
                    val intent = Intent(activity, VerticalGridActivity::class.java)
                    intent.putExtra(MainTvActivity.BROWSER_TYPE, if ("file" == item.uri.scheme) HEADER_DIRECTORIES else HEADER_NETWORK)
                    intent.data = item.uri
                    activity.startActivity(intent)
                }
                else -> {
                    provider.loadPagedList(activity, {
                        (provider.getAll().toList() as List<MediaWrapper>).filter { it.type != MediaWrapper.TYPE_DIR }
                    }, { list, _ ->
                        MediaUtils.openList(activity, list, list.getposition(item))
                    })
                }
            }
            is DummyItem -> when (item.id) {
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
            is MediaLibraryItem -> openAudioCategory(activity, item)
        }
    }

    fun showMediaDetail(activity: Context, mediaWrapper: MediaWrapper, fromHistory:Boolean = false,
                        fromListId: Long = -1L, fromListPos: Int = -1) {
        val intent = Intent(activity, DetailsActivity::class.java)
        intent.putExtra("media", mediaWrapper)
        intent.putExtra("item", MediaItemDetails(mediaWrapper.title, mediaWrapper.artistName, mediaWrapper.albumName, mediaWrapper.location, mediaWrapper.artworkURL))
        if (fromHistory) intent.putExtra(EXTRA_FROM_HISTORY, fromHistory)
        // Dan (2026-12-20): apasare lunga pe o piesa dintr-un playlist izolat -> playlistul si pozitia piesei
        if (fromListId > 0L && fromListPos >= 0) {
            intent.putExtra(EXTRA_FROM_LIST_ID, fromListId)
            intent.putExtra(EXTRA_FROM_LIST_POS, fromListPos)
        }
        activity.startActivity(intent)
    }

    private fun playAudioList(activity: Activity, list: List<MediaWrapper>, position: Int) {
        MediaUtils.openList(activity, list, position)
        val intent = Intent(activity, AudioPlayerActivity::class.java)
        activity.startActivity(intent)
    }

    fun openAudioCategory(context: Activity, mediaLibraryItem: MediaLibraryItem) {
        when (mediaLibraryItem.itemType) {
            MediaLibraryItem.TYPE_ALBUM, MediaLibraryItem.TYPE_PLAYLIST -> {
                val intent = Intent(context, MediaListActivity::class.java)
                intent.putExtra(EXTRA_ITEM, mediaLibraryItem)
                context.startActivity(intent)
            }
            MediaLibraryItem.TYPE_MEDIA -> {
                val list = ArrayList<MediaWrapper>().apply { add(mediaLibraryItem as MediaWrapper) }
                playAudioList(context, list, 0)
            }
            else -> {
                val intent = Intent(context, VerticalGridActivity::class.java)
                intent.putExtra(EXTRA_ITEM, mediaLibraryItem)
                intent.putExtra(CATEGORY, CATEGORY_ALBUMS)
                intent.putExtra(MainTvActivity.BROWSER_TYPE, HEADER_CATEGORIES)
                context.startActivity(intent)
            }
        }
    }
}

@RequiresApi(api = Build.VERSION_CODES.JELLY_BEAN_MR1)
fun CoroutineScope.updateBackground(activity: Activity, bm: BackgroundManager?, item: Any?) {
    clearBackground(activity, bm)
    if (bm === null || item === null)  return
    val screenRatio: Float = activity.getScreenWidth().toFloat() / activity.getScreenHeight()
    if (item is MediaLibraryItem) launch {
        val artworkMrl = item.artworkMrl
        if (!artworkMrl.isNullOrEmpty()) {
            val blurred = withContext(Dispatchers.IO) {
                var cover = AudioUtil.readCoverBitmap(Uri.decode(artworkMrl), 512)
                        ?: return@withContext null
                cover = BitmapUtil.centerCrop(cover, cover.width, (cover.width / screenRatio).toInt())
                UiTools.blurBitmap(cover, 10f)
            }
            if (!isActive) return@launch
            blurred?.let { danSetBackground(activity, bm, BitmapDrawable(activity.resources, it)) }
        } else if (item.itemType == MediaLibraryItem.TYPE_PLAYLIST) {
            val blurred = withContext(Dispatchers.IO) {
                var cover: Bitmap? = ThumbnailsProvider.getPlaylistOrGenreImage("playlist:${item.id}_512", item.tracks.toList(), 512)
                        ?: return@withContext null
                cover = cover?.let { BitmapUtil.centerCrop(it, it.width, (it.width / screenRatio).toInt()) }
                UiTools.blurBitmap(cover, 10f)
            }
            if (!isActive) return@launch
            blurred?.let { danSetBackground(activity, bm, BitmapDrawable(activity.resources, it)) }
        } else if (item is MediaWrapper && item.type == MediaWrapper.TYPE_ALL) {
           val blurred = withContext(Dispatchers.IO) {
                var cover: Bitmap? = AudioUtil.fetchCoverBitmap(item.uri.toString(), 512)
                        ?: return@withContext null
                cover = cover?.let { BitmapUtil.centerCrop(it, it.width, (it.width / screenRatio).toInt()) }
                UiTools.blurBitmap(cover, 10f)
            }
            if (!isActive) return@launch
            blurred?.let { danSetBackground(activity, bm, BitmapDrawable(activity.resources, it)) }
        }
    } else if (item is MediaMetadataWithImages) launch {
        val blurred = withContext(Dispatchers.IO) {
            var cover: Bitmap? = HttpImageLoader.downloadBitmap(item.metadata.currentPoster)
            cover?.let { cover = BitmapUtil.centerCrop(it, it.width, (it.width / screenRatio).toInt()) }
            UiTools.blurBitmap(cover, 10f)
        }
        if (!isActive) return@launch
        blurred?.let { danSetBackground(activity, bm, BitmapDrawable(activity.resources, it)) }

    }
}

/* Dan (2026-11-27): HDR psihovizual - fundalul file manager-ului si al playlistului (BackgroundManager)
 * inchis cu 50% cat e HDR. Se tine minte desenul original, ca la iesirea din HDR sa revina neschimbat. */
private val danBgOriginal = java.util.WeakHashMap<BackgroundManager, android.graphics.drawable.Drawable>()

fun danSetBackground(context: Context, bm: BackgroundManager, drawable: android.graphics.drawable.Drawable) {
    danBgOriginal[bm] = drawable
    if (!org.videolan.vlc.util.DanHdrUi.isDark()) { bm.drawable = drawable; return }
    // BackgroundManager isi copiaza imaginea dintr-un BitmapDrawable si PIERDE filtrul de culoare
    // (fundalul revenea luminos la pasul urmator in file manager) -> imaginea se inchide pe pixeli.
    if (drawable is BitmapDrawable && drawable.bitmap != null) {
        val src = drawable.bitmap
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val v = (255 * org.videolan.vlc.util.DanHdrUi.BACKGROUND).toInt()
        android.graphics.Canvas(out).drawBitmap(src, 0f, 0f, android.graphics.Paint().apply {
            colorFilter = android.graphics.PorterDuffColorFilter(android.graphics.Color.rgb(v, v, v), android.graphics.PorterDuff.Mode.MULTIPLY)
        })
        bm.drawable = BitmapDrawable(context.resources, out)
    } else bm.drawable = org.videolan.vlc.util.DanHdrUi.dim(drawable.constantState?.newDrawable() ?: drawable, org.videolan.vlc.util.DanHdrUi.BACKGROUND)
}

/** Reaplica fundalul curent dupa o schimbare HDR (ecranul ramane deschis). */
fun danReapplyBackground(context: Context, bm: BackgroundManager?) {
    // Dan (2026-11-27): ecranul de folder (VerticalGridActivity, tv_vertical_grid.xml) are radacina vopsita
    // separat cu tv_bg, PESTE fundalul BackgroundManager-ului - aceea e culoarea vazuta in foldere.
    (context as? Activity)?.findViewById<android.view.ViewGroup>(android.R.id.content)?.getChildAt(0)?.let { root ->
        if (root.background is android.graphics.drawable.ColorDrawable)
            root.setBackgroundColor(org.videolan.vlc.util.DanHdrUi.dim(ContextCompat.getColor(context, DanButtonTheme.contentBgColorRes(context)), org.videolan.vlc.util.DanHdrUi.BACKGROUND))
    }
    if (bm === null) return
    val original = danBgOriginal[bm]
    if (original != null) danSetBackground(context, bm, original)
    else bm.color = org.videolan.vlc.util.DanHdrUi.dim(ContextCompat.getColor(context, DanButtonTheme.contentBgColorRes(context)), org.videolan.vlc.util.DanHdrUi.BACKGROUND)
}

fun clearBackground(context: Context, bm: BackgroundManager?) {
    if (bm === null) return
    danBgOriginal.remove(bm)
    bm.color = org.videolan.vlc.util.DanHdrUi.dim(ContextCompat.getColor(context, DanButtonTheme.contentBgColorRes(context)), org.videolan.vlc.util.DanHdrUi.BACKGROUND)
    bm.drawable = null
}
